package com.example.voiceapitest

internal sealed interface PlaybackEnqueue {
    data class Start(val epoch: Int) : PlaybackEnqueue
    data object Queued : PlaybackEnqueue
    data object Rejected : PlaybackEnqueue
}

internal enum class PlaybackStep {
    Continue,
    Idle,
    Stopped,
}

internal class PlaybackChunk(
    val samples: FloatArray,
    val generation: Int,
)

internal data class CaptureStop<C>(
    val epoch: Int,
    val device: C?,
    val thread: Thread?,
)

internal data class PlaybackStop(
    val epoch: Int,
    val thread: Thread?,
)

/**
 * Single owner for capture and playback phases.
 * Device objects are published and retired under the same lock that guards the phase,
 * and callers join a thread only after releasing that lock.
 */
internal class AudioPipelineState<C, P> {
    private val lock = Object()
    private var capturePhase = Phase.Idle
    private var captureEpoch = 0
    private var captureDevice: C? = null
    private var captureThread: Thread? = null

    private var playbackPhase = Phase.Idle
    private var playbackEpoch = 0
    private var playbackGeneration = 0
    private var acceptedGeneration = 0
    private var playbackDevice: P? = null
    private var playbackThread: Thread? = null
    private val playbackQueue = ArrayDeque<FloatArray>()

    fun beginStartCapture(): Int? = synchronized(lock) {
        if (capturePhase != Phase.Idle) {
            null
        } else {
            capturePhase = Phase.Starting
            ++captureEpoch
        }
    }

    fun completeStartCapture(epoch: Int, device: C, thread: Thread): Boolean = synchronized(lock) {
        if (capturePhase != Phase.Starting || captureEpoch != epoch) {
            false
        } else {
            captureDevice = device
            captureThread = thread
            capturePhase = Phase.Running
            thread.start()
            true
        }
    }

    fun abortStartCapture(epoch: Int) {
        synchronized(lock) {
            if (capturePhase == Phase.Starting && captureEpoch == epoch) {
                capturePhase = Phase.Idle
                lock.notifyAll()
            }
        }
    }

    fun captureOpen(epoch: Int): Boolean = synchronized(lock) {
        capturePhase == Phase.Running && captureEpoch == epoch
    }

    fun isPlaybackActive(): Boolean = synchronized(lock) {
        playbackPhase == Phase.Running || playbackPhase == Phase.Stopping
    }

    fun isCapturing(): Boolean = synchronized(lock) {
        capturePhase == Phase.Starting ||
            capturePhase == Phase.Running ||
            capturePhase == Phase.Stopping
    }

    fun beginStopCapture(): CaptureStop<C>? = synchronized(lock) {
        when (capturePhase) {
            Phase.Idle -> null
            Phase.Stopping -> {
                waitUntilCaptureLeavesStopping()
                null
            }
            Phase.Starting, Phase.Running -> {
                val self = captureThread === Thread.currentThread()
                capturePhase = Phase.Stopping
                val device = captureDevice
                val thread = captureThread
                if (!self) {
                    captureDevice = null
                    captureThread = null
                }
                CaptureStop(captureEpoch, if (self) null else device, thread)
            }
        }
    }

    /**
     * Hands the running device to the capture loop so it can retire a failed source itself.
     * Returns null when the phase is no longer [Phase.Running] for [epoch], which is exactly what an
     * intentional [beginStopCapture] looks like from the loop, so a stop is never mistaken for a fault.
     */
    fun claimCaptureDevice(epoch: Int): C? = synchronized(lock) {
        if (capturePhase != Phase.Running || captureEpoch != epoch) {
            null
        } else {
            val device = captureDevice
            captureDevice = null
            device
        }
    }

    /**
     * The live capture device, so a stall watchdog can unblock it. Null while no capture runs and
     * also while a [beginStopCapture] holds the phase, which is what keeps the watchdog from
     * touching a device the stopper already owns.
     */
    fun currentCaptureDevice(): C? = synchronized(lock) { captureDevice }

    /** Publishes a replacement device for a still-running capture so [beginStopCapture] can stop it. */
    fun installCaptureDevice(epoch: Int, device: C): Boolean = synchronized(lock) {
        if (capturePhase != Phase.Running || captureEpoch != epoch) {
            false
        } else {
            captureDevice = device
            true
        }
    }

    /**
     * Ends the capture loop: returns the device the loop still owns, and leaves the phase [Phase.Idle]
     * unless a [beginStopCapture] owns the transition. An own-claimed device is already detached, so the
     * loop releases it exactly once.
     */
    fun finishCaptureLoop(epoch: Int): C? = synchronized(lock) {
        if (captureEpoch != epoch) return null
        val device = captureDevice
        when (capturePhase) {
            Phase.Running -> {
                captureDevice = null
                captureThread = null
                capturePhase = Phase.Idle
                lock.notifyAll()
                device
            }
            Phase.Stopping -> {
                if (device != null) {
                    captureDevice = null
                    captureThread = null
                    capturePhase = Phase.Idle
                    lock.notifyAll()
                }
                device
            }
            else -> null
        }
    }

    /** True while a [beginStopCapture] has claimed the phase, so tests can wait for it deterministically. */
    fun isCaptureStopping(): Boolean = synchronized(lock) {
        capturePhase == Phase.Stopping
    }

    fun finishStopCapture(epoch: Int) {
        synchronized(lock) {
            if (captureEpoch == epoch && capturePhase == Phase.Stopping) {
                capturePhase = Phase.Idle
                captureDevice = null
                captureThread = null
                lock.notifyAll()
            }
        }
    }

    fun acceptsPlayback(): Boolean = synchronized(lock) {
        playbackGeneration == acceptedGeneration && playbackPhase != Phase.Stopping
    }

    fun interruptPlayback(): P? = synchronized(lock) {
        playbackGeneration += 1
        playbackQueue.clear()
        if (playbackPhase == Phase.Stopping) null else playbackDevice
    }

    fun openPlayback() {
        synchronized(lock) {
            acceptedGeneration = playbackGeneration
        }
    }

    fun isPlaybackStale(generation: Int): Boolean = synchronized(lock) {
        generation != playbackGeneration
    }

    fun enqueuePlayback(chunk: FloatArray): PlaybackEnqueue = synchronized(lock) {
        if (playbackGeneration != acceptedGeneration) {
            PlaybackEnqueue.Rejected
        } else when (playbackPhase) {
            Phase.Idle -> {
                playbackPhase = Phase.Running
                playbackQueue.add(chunk)
                PlaybackEnqueue.Start(++playbackEpoch)
            }
            Phase.Running -> {
                playbackQueue.add(chunk)
                PlaybackEnqueue.Queued
            }
            Phase.Starting, Phase.Stopping -> PlaybackEnqueue.Rejected
        }
    }

    fun launchPlayback(epoch: Int, thread: Thread): Boolean = synchronized(lock) {
        if (playbackPhase != Phase.Running || playbackEpoch != epoch || playbackThread != null) {
            false
        } else {
            playbackThread = thread
            thread.start()
            true
        }
    }

    fun pollPlayback(epoch: Int): PlaybackChunk? = synchronized(lock) {
        if (playbackPhase != Phase.Running || playbackEpoch != epoch) {
            null
        } else {
            playbackQueue.removeFirstOrNull()?.let { samples ->
                PlaybackChunk(samples, playbackGeneration)
            }
        }
    }

    fun playbackDevice(epoch: Int): P? = synchronized(lock) {
        if (playbackPhase != Phase.Running || playbackEpoch != epoch) null else playbackDevice
    }

    fun currentPlaybackDevice(): P? = synchronized(lock) { playbackDevice }

    fun installPlaybackDevice(epoch: Int, device: P): Boolean = synchronized(lock) {
        if (playbackPhase != Phase.Running || playbackEpoch != epoch) {
            false
        } else {
            playbackDevice = device
            true
        }
    }

    fun continuePlayback(epoch: Int): PlaybackStep = synchronized(lock) {
        if (playbackEpoch != epoch || playbackPhase != Phase.Running) {
            PlaybackStep.Stopped
        } else if (playbackQueue.isNotEmpty()) {
            PlaybackStep.Continue
        } else {
            playbackPhase = Phase.Idle
            playbackThread = null
            lock.notifyAll()
            PlaybackStep.Idle
        }
    }

    fun beginStopPlayback(): PlaybackStop? = synchronized(lock) {
        when (playbackPhase) {
            Phase.Idle, Phase.Starting -> null
            Phase.Stopping -> {
                waitUntilPlaybackLeavesStopping()
                null
            }
            Phase.Running -> {
                playbackPhase = Phase.Stopping
                playbackQueue.clear()
                PlaybackStop(playbackEpoch, playbackThread)
            }
        }
    }

    fun finishStopPlayback(epoch: Int): P? = synchronized(lock) {
        if (playbackPhase != Phase.Stopping || playbackEpoch != epoch) {
            null
        } else {
            playbackPhase = Phase.Idle
            playbackThread = null
            val device = playbackDevice
            playbackDevice = null
            lock.notifyAll()
            device
        }
    }

    fun abandonPlayback(epoch: Int): P? = synchronized(lock) {
        if (playbackEpoch != epoch || playbackPhase != Phase.Running) {
            null
        } else {
            playbackPhase = Phase.Idle
            playbackThread = null
            playbackQueue.clear()
            val device = playbackDevice
            playbackDevice = null
            lock.notifyAll()
            device
        }
    }

    fun takeIdlePlaybackDevice(): P? = synchronized(lock) {
        if (playbackPhase != Phase.Idle) {
            null
        } else {
            val device = playbackDevice
            playbackDevice = null
            device
        }
    }

    private fun waitUntilCaptureLeavesStopping() {
        while (capturePhase == Phase.Stopping) {
            try {
                lock.wait()
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun waitUntilPlaybackLeavesStopping() {
        while (playbackPhase == Phase.Stopping) {
            try {
                lock.wait()
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private enum class Phase {
        Idle,
        Starting,
        Running,
        Stopping,
    }
}

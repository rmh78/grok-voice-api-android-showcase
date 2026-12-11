package com.example.voiceapitest

internal interface CaptureEffectHandle {
    fun enable()

    fun release()
}

internal interface CaptureEffectSource {
    val name: String

    fun isAvailable(): Boolean

    fun create(sessionId: Int): CaptureEffectHandle?
}

internal fun interface CaptureEffectLogger {
    fun failed(name: String, stage: String, error: Exception)
}

internal fun captureEffectFailure(name: String, stage: String, error: Exception): String =
    "$name $stage failed type=${error.javaClass.simpleName}"

internal class CaptureEffectSession(
    private val sources: List<CaptureEffectSource>,
    private val logger: CaptureEffectLogger,
) {
    private val lock = Any()
    private var heldEpoch = NO_EPOCH
    private var handles = emptyList<HeldEffect>()

    fun attach(epoch: Int, sessionId: Int) {
        val enabled = open(sessionId)
        var stale = false
        val displaced = synchronized(lock) {
            if (heldEpoch != NO_EPOCH && epoch < heldEpoch) {
                stale = true
                emptyList()
            } else {
                val previous = handles
                heldEpoch = epoch
                handles = enabled
                previous
            }
        }
        releaseAll(if (stale) enabled else displaced)
    }

    fun release(epoch: Int) {
        val held = synchronized(lock) {
            if (heldEpoch != epoch) return
            heldEpoch = NO_EPOCH
            val held = handles
            handles = emptyList()
            held
        }
        releaseAll(held)
    }

    private fun open(sessionId: Int): List<HeldEffect> {
        val enabled = ArrayList<HeldEffect>(sources.size)
        for (source in sources) {
            val handle = openOne(source, sessionId) ?: continue
            enabled.add(HeldEffect(source.name, handle))
        }
        return enabled
    }

    private fun openOne(source: CaptureEffectSource, sessionId: Int): CaptureEffectHandle? {
        val available = try {
            source.isAvailable()
        } catch (error: Exception) {
            logger.failed(source.name, AVAILABILITY, error)
            return null
        }
        if (!available) return null
        val created = try {
            source.create(sessionId)
        } catch (error: Exception) {
            logger.failed(source.name, CREATE, error)
            return null
        } ?: return null
        try {
            created.enable()
        } catch (error: Exception) {
            logger.failed(source.name, ENABLE, error)
            releaseHandle(source.name, created)
            return null
        }
        return created
    }

    private fun releaseAll(held: List<HeldEffect>) {
        for (effect in held) {
            releaseHandle(effect.name, effect.handle)
        }
    }

    private fun releaseHandle(name: String, handle: CaptureEffectHandle) {
        try {
            handle.release()
        } catch (error: Exception) {
            logger.failed(name, RELEASE, error)
        }
    }

    private class HeldEffect(
        val name: String,
        val handle: CaptureEffectHandle,
    )

    private companion object {
        const val NO_EPOCH = -1
        const val AVAILABILITY = "availability"
        const val CREATE = "create"
        const val ENABLE = "enable"
        const val RELEASE = "release"
    }
}

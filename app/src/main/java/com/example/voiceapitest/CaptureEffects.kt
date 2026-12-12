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
    private var availability = emptyMap<String, Boolean>()

    fun attach(epoch: Int, sessionId: Int) {
        val probing = LinkedHashMap<String, Boolean>(sources.size)
        val enabled = open(sessionId, probing)
        var stale = false
        val displaced = synchronized(lock) {
            if (heldEpoch != NO_EPOCH && epoch < heldEpoch) {
                stale = true
                emptyList()
            } else {
                val previous = handles
                heldEpoch = epoch
                handles = enabled
                availability = probing
                previous
            }
        }
        releaseAll(if (stale) enabled else displaced)
    }

    /** Effect names that are currently attached and enabled for the held epoch. */
    fun attachedNames(): List<String> = synchronized(lock) { handles.map { it.name } }

    /** Availability probed during the last successful [attach], for the `mic.open` diagnostic. */
    fun availability(): Map<String, Boolean> = synchronized(lock) { availability }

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

    private fun open(sessionId: Int, probing: MutableMap<String, Boolean>): List<HeldEffect> {
        val enabled = ArrayList<HeldEffect>(sources.size)
        for (source in sources) {
            val available = probe(source, probing)
            if (!available) continue
            val handle = openOne(source, sessionId) ?: continue
            enabled.add(HeldEffect(source.name, handle))
        }
        return enabled
    }

    private fun probe(source: CaptureEffectSource, probing: MutableMap<String, Boolean>): Boolean {
        val available = try {
            source.isAvailable()
        } catch (error: Exception) {
            logger.failed(source.name, AVAILABILITY, error)
            false
        }
        probing[source.name] = available
        return available
    }

    private fun openOne(source: CaptureEffectSource, sessionId: Int): CaptureEffectHandle? {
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

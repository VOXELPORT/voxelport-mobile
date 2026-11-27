package com.voxelport.android

import org.json.JSONObject

/** Automatic sleep: stop the server once nobody has played for a while, and start it again when a friend joins. */
data class SleepSettings(val auto: Boolean = true, val idleMin: Int = 20) {
    companion object {
        val IDLES = listOf(10, 20, 30, 60)
        val IDLE_RANGE = 5..360

        fun parse(text: String?): SleepSettings {
            val d = SleepSettings()
            if (text.isNullOrBlank()) return d
            val j = runCatching { JSONObject(text) }.getOrNull() ?: return d
            return SleepSettings(
                auto = if (j.has("auto") && j.get("auto") is Boolean) j.getBoolean("auto") else d.auto,
                idleMin = j.optInt("idleMin", d.idleMin).takeIf { it in IDLE_RANGE } ?: d.idleMin,
            )
        }
    }

    fun toJson(): String = JSONObject().put("auto", auto).put("idleMin", idleMin).toString()
}

/** Who is online, from the server's own console lines. */
object SleepLogic {
    private val colour = Regex("\u001B\\[[;\\d]*m")

    /** Who is online after replaying every join/leave line in [log], oldest first. */
    fun online(log: String): List<String> = Players.apply(emptyList(), log.lines().map { it.replace(colour, "") })
}

enum class SleepPhase { AWAKE, GOING_TO_SLEEP, ASLEEP, WAKING }

enum class SleepAction { NONE, SLEEP, START, TELL_AWAKE, WAKE_FAILED }

/**
 * When to put the server to sleep and when to start it again. Plain logic: whoever owns it feeds it what it sees
 * with [tick] and does what comes back.
 *
 * Time only counts as idle while the server could really sleep and be woken: public on a relay that can wake it, running,
 * answering its status ping, nothing working on its files, and the setting on. Both the ping and the log are asked who is
 * there, because a plugin can change the join messages and another can hide the ping's count.
 */
class SleepMachine(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var phase = SleepPhase.AWAKE
        private set
    private var idleSince = NEVER
    @Volatile private var wakeWanted = false
    private var wakingSince = 0L
    private var seenAlive = false
    private var reportedSilent = false

    /** [pingPlayers] is null when the server does not answer. [busy]: a backup or restore is working on the files. */
    @Synchronized
    fun tick(s: SleepSettings, wakeable: Boolean, alive: Boolean, pingPlayers: Int?, logPlayers: Int, busy: Boolean): SleepAction {
        when (phase) {
            SleepPhase.AWAKE -> {
                if (!s.auto || !wakeable || !alive || busy || pingPlayers == null || pingPlayers > 0 || logPlayers > 0) {
                    idleSince = NEVER
                    return SleepAction.NONE
                }
                if (idleSince == NEVER) idleSince = now()
                if (now() - idleSince < s.idleMin * 60_000L) return SleepAction.NONE
                idleSince = NEVER
                wakeWanted = false
                phase = SleepPhase.GOING_TO_SLEEP
                return SleepAction.SLEEP
            }
            SleepPhase.GOING_TO_SLEEP -> {
                if (alive) return SleepAction.NONE // still saving
                phase = SleepPhase.ASLEEP
                return startIfWanted(busy)
            }
            SleepPhase.ASLEEP -> {
                if (alive) { // started by hand
                    waking(seen = true)
                    return SleepAction.NONE
                }
                return startIfWanted(busy)
            }
            SleepPhase.WAKING -> {
                if (alive) seenAlive = true
                if (alive && pingPlayers != null) {
                    phase = SleepPhase.AWAKE
                    return SleepAction.TELL_AWAKE
                }
                if (!alive && (seenAlive || now() - wakingSince > APPEAR_MS)) {
                    phase = SleepPhase.ASLEEP
                    return SleepAction.WAKE_FAILED
                }
                // Running but silent: say so once, and keep waiting in case it is only slow.
                if (!reportedSilent && now() - wakingSince >= SILENT_MS) {
                    reportedSilent = true
                    return SleepAction.WAKE_FAILED
                }
                return SleepAction.NONE
            }
        }
    }

    /** Someone tried to join, or the person pressed Wake. */
    fun wake() {
        if (phase == SleepPhase.GOING_TO_SLEEP || phase == SleepPhase.ASLEEP) wakeWanted = true
    }

    /** Sharing stopped: there is nothing to wake. */
    @Synchronized
    fun reset() {
        phase = SleepPhase.AWAKE
        idleSince = NEVER
        wakeWanted = false
    }

    private fun startIfWanted(busy: Boolean): SleepAction {
        if (!wakeWanted || busy) return SleepAction.NONE
        waking(seen = false)
        return SleepAction.START
    }

    private fun waking(seen: Boolean) {
        phase = SleepPhase.WAKING
        wakeWanted = false
        wakingSince = now()
        seenAlive = seen
        reportedSilent = false
    }

    private companion object {
        const val NEVER = -1L
        const val APPEAR_MS = 30_000L
        const val SILENT_MS = 5 * 60_000L
    }
}

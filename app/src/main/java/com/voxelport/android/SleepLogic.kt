package com.voxelport.android

import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/** Automatic sleep settings: stop the server by itself once nobody has played for a while. Off until turned on. */
data class SleepSettings(val auto: Boolean = false, val idleMin: Int = 20) {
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

/**
 * Who is online, from the server's own console lines — plain logic, so it is unit-tested. The log has no
 * date in its timestamps, so "how long has it been empty" is not reconstructed from log text; [SleepSchedule]
 * tracks that itself (the last tick it saw anyone online), the same way [BackupSchedule] tracks the last backup.
 */
object SleepLogic {
    private val line = Regex("""]: ([A-Za-z0-9_.\-]{1,32}) (joined|left) the game\s*$""")

    /** Who is online after replaying every join/leave line in [log], oldest first. */
    fun online(log: String): List<String> {
        var now = emptyList<String>()
        for (l in log.lineSequence()) {
            val m = line.find(l) ?: continue
            val name = m.groupValues[1]
            now = if (m.groupValues[2] == "joined") (if (name in now) now else now + name) else now - name
        }
        return now
    }

    fun dueToSleep(settings: SleepSettings, emptyMs: Long): Boolean = settings.auto && emptyMs >= settings.idleMin * 60_000L
}

/**
 * Stops the server by itself once nobody has played for the configured idle time. Runs next to the server (in
 * its process), the same way [BackupSchedule] does: about once a minute it looks at who is online and, once
 * that has been empty for long enough, calls [stop] exactly once. [settings] is read fresh on every tick, so a
 * setting change in the UI takes effect without restarting anything.
 */
class SleepSchedule(private val log: File, private val settings: () -> SleepSettings, private val stop: () -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var ready = false
        internal set
    @Volatile private var stopped = false
    private var lastOccupiedAt = -1L // -1 until the first tick after readiness sets it to "now"
    private var asleep = false

    fun start() {
        thread(name = "vp-sleep", isDaemon = true) {
            while (!stopped) {
                Thread.sleep(if (ready) CHECK_MS else READY_CHECK_MS)
                if (!ready) { ready = BackupSchedule.serverReady(log); continue }
                runCatching { tick() }
            }
        }
    }

    fun stopWatching() { stopped = true }

    fun tick() {
        if (!ready || asleep) return
        if (lastOccupiedAt < 0) lastOccupiedAt = now()
        val text = runCatching { log.readText() }.getOrDefault("")
        if (SleepLogic.online(text).isNotEmpty()) { lastOccupiedAt = now(); return }
        if (SleepLogic.dueToSleep(settings(), emptyMs = now() - lastOccupiedAt)) {
            asleep = true
            stop()
        }
    }

    companion object {
        private const val CHECK_MS = 60_000L
        private const val READY_CHECK_MS = 5_000L
    }
}

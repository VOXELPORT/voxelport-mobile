package com.voxelport.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SleepLogicTest {
    @Test fun `settings default to off, 20 minutes`() {
        assertEquals(SleepSettings(false, 20), SleepSettings.parse(null))
        assertEquals(SleepSettings(false, 20), SleepSettings.parse(""))
        assertEquals(SleepSettings(false, 20), SleepSettings.parse("not json"))
    }

    @Test fun `stored settings are used and an out-of-range timeout falls back`() {
        assertEquals(SleepSettings(true, 30), SleepSettings.parse("""{"auto":true,"idleMin":30}"""))
        assertEquals(SleepSettings(false, 20), SleepSettings.parse("""{"auto":"yes","idleMin":1}"""))
        assertEquals(SleepSettings(true, 10), SleepSettings.parse(SleepSettings(true, 10).toJson()))
    }

    @Test fun `nobody online in a log with no join lines`() {
        assertEquals(emptyList<String>(), SleepLogic.online(""))
        assertEquals(emptyList<String>(), SleepLogic.online("[12:00:00 INFO]: Done (3.2s)! For help, type \"help\"\n"))
    }

    @Test fun `online players are read from every join and leave line, in order`() {
        assertEquals(listOf("Steve"), SleepLogic.online("[12:00:00 INFO]: Steve joined the game\n"))
        assertEquals(
            listOf("Alex"),
            SleepLogic.online("[12:00:00 INFO]: Steve joined the game\n[12:00:05 INFO]: Alex joined the game\n[12:00:10 INFO]: Steve left the game\n"),
        )
    }

    @Test fun `a Bedrock player's dotted name is tracked the same as any other`() {
        assertEquals(listOf(".Alex"), SleepLogic.online("[12:00:00 INFO]: .Alex joined the game\n"))
    }

    @Test fun `due to sleep only once idle for at least the setting, and only when turned on`() {
        val settings = SleepSettings(auto = true, idleMin = 20)
        assertFalse(SleepLogic.dueToSleep(settings, emptyMs = 19 * 60_000L))
        assertTrue(SleepLogic.dueToSleep(settings, emptyMs = 20 * 60_000L))
        assertFalse(SleepLogic.dueToSleep(settings.copy(auto = false), emptyMs = 60 * 60_000L))
    }
}

class SleepScheduleTest {
    private val cleanup = mutableListOf<File>()

    @After fun tidy() { cleanup.forEach { it.deleteRecursively() } }

    private fun log(): File {
        val dir = Files.createTempDirectory("vp-sleep-").toFile().also { cleanup += it }
        return File(dir, "console.log")
    }

    private class Stopped { var count = 0 }

    private fun schedule(log: File, clock: LongArray, settings: SleepSettings, stopped: Stopped) =
        SleepSchedule(log, { settings }, { stopped.count++ }, now = { clock[0] })

    @Test fun `does nothing while turned off, however long it is empty`() {
        val log = log()
        log.writeText("[12:00:00 INFO]: Done (3.2s)! For help, type \"help\"\n")
        val clock = longArrayOf(0L)
        val stopped = Stopped()
        val s = schedule(log, clock, SleepSettings(auto = false, idleMin = 10), stopped)
        s.ready = true
        s.tick()
        clock[0] += 60 * 60_000L
        s.tick()
        assertEquals(0, stopped.count)
    }

    @Test fun `sleeps once idle for the setting, counting from when the server became ready`() {
        val log = log()
        log.writeText("[12:00:00 INFO]: Done (3.2s)! For help, type \"help\"\n")
        val clock = longArrayOf(1_000_000L)
        val stopped = Stopped()
        val s = schedule(log, clock, SleepSettings(auto = true, idleMin = 10), stopped)
        s.ready = true
        s.tick() // readiness noticed now: the idle clock starts here

        clock[0] += 9 * 60_000L
        s.tick()
        assertEquals("not idle long enough yet", 0, stopped.count)

        clock[0] += 2 * 60_000L
        s.tick()
        assertEquals(1, stopped.count)
    }

    @Test fun `a player joining resets the idle clock, and leaving starts it again`() {
        val log = log()
        log.writeText("[12:00:00 INFO]: Done (3.2s)! For help, type \"help\"\n")
        val clock = longArrayOf(0L)
        val stopped = Stopped()
        val s = schedule(log, clock, SleepSettings(auto = true, idleMin = 10), stopped)
        s.ready = true
        s.tick()

        clock[0] += 8 * 60_000L
        log.appendText("[12:08:00 INFO]: Steve joined the game\n")
        s.tick() // seen online: idle clock resets

        clock[0] += 9 * 60_000L
        s.tick()
        assertEquals("someone is still on", 0, stopped.count)

        log.appendText("[12:17:00 INFO]: Steve left the game\n")
        s.tick() // seen empty again: idle clock starts over from now
        clock[0] += 9 * 60_000L
        s.tick()
        assertEquals("not idle long enough since the leave", 0, stopped.count)
        clock[0] += 2 * 60_000L
        s.tick()
        assertEquals(1, stopped.count)
    }

    @Test fun `only sleeps once per readiness, never calling stop twice in a row`() {
        val log = log()
        log.writeText("[12:00:00 INFO]: Done (3.2s)! For help, type \"help\"\n")
        val clock = longArrayOf(0L)
        val stopped = Stopped()
        val s = schedule(log, clock, SleepSettings(auto = true, idleMin = 10), stopped)
        s.ready = true
        s.tick()
        clock[0] += 11 * 60_000L
        s.tick()
        s.tick()
        s.tick()
        assertEquals(1, stopped.count)
    }

    @Test fun `does nothing before the server is marked ready`() {
        val log = log()
        val clock = longArrayOf(0L)
        val stopped = Stopped()
        val s = schedule(log, clock, SleepSettings(auto = true, idleMin = 10), stopped)
        s.tick()
        clock[0] += 60 * 60_000L
        s.tick()
        assertEquals(0, stopped.count)
    }
}

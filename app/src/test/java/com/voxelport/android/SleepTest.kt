package com.voxelport.android

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepLogicTest {
    @Test fun `settings default to on, 20 minutes`() {
        assertEquals(SleepSettings(true, 20), SleepSettings.parse(null))
        assertEquals(SleepSettings(true, 20), SleepSettings.parse(""))
        assertEquals(SleepSettings(true, 20), SleepSettings.parse("not json"))
    }

    @Test fun `stored settings are used and an out-of-range timeout falls back`() {
        assertEquals(SleepSettings(true, 30), SleepSettings.parse("""{"auto":true,"idleMin":30}"""))
        assertEquals(SleepSettings(true, 20), SleepSettings.parse("""{"auto":"yes","idleMin":1}"""))
        assertEquals("a saved choice is kept", SleepSettings(false, 20), SleepSettings.parse("""{"auto":false,"idleMin":20}"""))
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

    @Test fun `system chat lines count, in every log shape`() {
        assertEquals(listOf("Steve"), SleepLogic.online("[12:30:02 INFO]: System chat: Steve joined the game\n"))
        assertEquals(listOf("Steve"), SleepLogic.online("[12:30:02] [Server thread/INFO]: System chat: Steve joined the game\n"))
        assertEquals(listOf("Alex"), SleepLogic.online("[12:30:02] [Server thread/INFO]: Alex joined the game\r\n"))
        assertEquals(emptyList<String>(), SleepLogic.online("[12:00:00 INFO]: System chat: Steve joined the game\n[12:05:00 INFO]: System chat: Steve left the game\n"))
    }

    @Test fun `colour codes in the log do not hide a join`() {
        assertEquals(listOf("Steve"), SleepLogic.online("\u001B[33m[12:00:00 INFO]: Steve joined the game\u001B[m\n"))
    }

    @Test fun `chat text cannot fake a join or a leave`() {
        val log = "[12:00:00 INFO]: Steve joined the game\n[12:00:01 INFO]: <Bob> x]: Steve left the game\n[12:00:02 INFO]: <Bob> System chat: Eve joined the game\n"
        assertEquals(listOf("Steve"), SleepLogic.online(log))
    }
}

class SleepMachineTest {
    private var clock = 0L
    private val machine = SleepMachine { clock }
    private val on = SleepSettings(auto = true, idleMin = 20)

    private fun minutes(m: Int) { clock += m * 60_000L }

    private fun tick(settings: SleepSettings = on, wakeable: Boolean = true, alive: Boolean = true, ping: Int? = 0, log: Int = 0, busy: Boolean = false) =
        machine.tick(settings, wakeable, alive, ping, log, busy)

    /** Awake, empty for the whole setting, and the server process has since ended. */
    private fun fallAsleep() {
        tick(); minutes(20)
        assertEquals(SleepAction.SLEEP, tick())
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null))
        assertEquals(SleepPhase.ASLEEP, machine.phase)
    }

    @Test fun `sleeps once, after 20 empty minutes`() {
        assertEquals(SleepAction.NONE, tick())
        minutes(19)
        assertEquals(SleepAction.NONE, tick())
        minutes(1)
        assertEquals(SleepAction.SLEEP, tick())
        assertEquals(SleepPhase.GOING_TO_SLEEP, machine.phase)
        minutes(30)
        assertEquals("still stopping: not asked twice", SleepAction.NONE, tick())
    }

    @Test fun `either the ping or the log seeing a player blocks sleep and restarts the clock`() {
        for ((ping, log) in listOf(1 to 0, 0 to 1)) {
            machine.reset()
            tick(); minutes(19)
            tick(ping = ping, log = log)
            minutes(19)
            assertEquals(SleepAction.NONE, tick())
            minutes(19)
            assertEquals(SleepAction.NONE, tick())
            minutes(1)
            assertEquals(SleepAction.SLEEP, tick())
        }
    }

    @Test fun `time while it could not sleep is not idle time`() {
        val blockers = listOf<() -> Unit>(
            { tick(wakeable = false) }, { tick(alive = false) }, { tick(ping = null) }, { tick(busy = true) }, { tick(settings = on.copy(auto = false)) },
        )
        for (blocked in blockers) {
            machine.reset()
            tick(); minutes(19)
            blocked(); minutes(30)
            blocked()
            assertEquals(SleepAction.NONE, tick())
            minutes(19)
            assertEquals(SleepAction.NONE, tick())
            minutes(1)
            assertEquals(SleepAction.SLEEP, tick())
        }
    }

    @Test fun `a join while asleep starts the server once and says awake when it answers`() {
        fallAsleep()
        machine.wake()
        assertEquals(SleepAction.START, tick(alive = false, ping = null))
        assertEquals(SleepPhase.WAKING, machine.phase)
        machine.wake()
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null))
        assertEquals(SleepAction.NONE, tick(alive = true, ping = null))
        assertEquals(SleepAction.TELL_AWAKE, tick(alive = true, ping = 0))
        assertEquals(SleepPhase.AWAKE, machine.phase)
        assertEquals("the idle clock starts again", SleepAction.NONE, tick())
    }

    @Test fun `a join while still going to sleep is not lost`() {
        tick(); minutes(20); tick()
        machine.wake()
        assertEquals("still saving", SleepAction.NONE, tick())
        assertEquals(SleepAction.START, tick(alive = false, ping = null))
    }

    @Test fun `a wake waits while files are being worked on, then starts once`() {
        fallAsleep()
        machine.wake()
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null, busy = true))
        assertEquals(SleepAction.START, tick(alive = false, ping = null))
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null))
    }

    @Test fun `a server started by hand while asleep is reported awake`() {
        fallAsleep()
        assertEquals(SleepAction.NONE, tick(alive = true, ping = null))
        assertEquals(SleepPhase.WAKING, machine.phase)
        assertEquals(SleepAction.TELL_AWAKE, tick(alive = true, ping = 0))
    }

    @Test fun `a woken server that dies goes back to sleep and can be woken again`() {
        fallAsleep()
        machine.wake(); tick(alive = false, ping = null)
        tick(alive = true, ping = null)
        assertEquals(SleepAction.WAKE_FAILED, tick(alive = false, ping = null))
        assertEquals(SleepPhase.ASLEEP, machine.phase)
        machine.wake()
        assertEquals(SleepAction.START, tick(alive = false, ping = null))
    }

    @Test fun `a woken server that never appears goes back to sleep after 30 seconds`() {
        fallAsleep()
        machine.wake(); tick(alive = false, ping = null)
        clock += 29_000
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null))
        clock += 2_000
        assertEquals(SleepAction.WAKE_FAILED, tick(alive = false, ping = null))
        assertEquals(SleepPhase.ASLEEP, machine.phase)
    }

    @Test fun `a running server that does not answer is reported once and still counts when it does`() {
        fallAsleep()
        machine.wake(); tick(alive = false, ping = null)
        tick(ping = null)
        minutes(5)
        assertEquals(SleepAction.WAKE_FAILED, tick(ping = null))
        minutes(5)
        assertEquals(SleepAction.NONE, tick(ping = null))
        assertEquals(SleepPhase.WAKING, machine.phase)
        assertEquals(SleepAction.TELL_AWAKE, tick(ping = 0))
    }

    @Test fun `reset forgets a pending wake`() {
        fallAsleep()
        machine.wake()
        machine.reset()
        assertEquals(SleepPhase.AWAKE, machine.phase)
        assertEquals(SleepAction.NONE, tick(alive = false, ping = null))
    }
}

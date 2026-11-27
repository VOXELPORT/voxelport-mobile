# Android auto-sleep with wake-on-join: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans (inline). Steps use checkbox syntax.

**Goal:** An idle public server on a phone sleeps and is woken by a friend's join (build 25).

**Architecture:** The tunnel stays up while only the Minecraft process stops. `TunnelService` (app process) owns the
idle timer and the sleep/wake state machine; the Go library carries `asleep`/`awake`/`wake`; the relay already answers
for a sleeping tunnel.

**Tech Stack:** Go (`cli`, gomobile), Kotlin/Compose (`VoxelPort-Android`), Go relay (`relay-sleep-wake`).

**Spec:** `docs/superpowers/specs/2026-11-27-android-sleep-wake-design.md`

## Global Constraints
- Branch `feat/sleep-wake` in `VoxelPort-Android` and `cli`. Commits carry no Co-Authored-By trailer.
- `versionCode` 25, `versionName` stays `1.0.0`. English only.
- Default: auto-sleep on, 20 minutes, choices 10/20/30/60, range 5..360. A saved choice is kept.
- Sleep only while public, connected, relay announced `sleep: true`.
- Nothing is published, deployed or pushed before the user says to release.

## Review Focus
1. A join arrives while the server is still saving on the way to sleep: it must wake afterwards, not be lost.
2. A join arrives during a world restore, import, install or delete: the server must not start over half-written files.
3. The status ping reports 0 players or fails while people are on (hiding plugins, lag): must not sleep.
4. The relay connection drops while asleep: after reconnect the relay must hear `asleep` again.
5. The woken server crashes or never answers: return to asleep and say so, so the next join retries.

---

### Task 1: Tunnel protocol in `cli`
**Files:** Modify `tunnel/tunnel.go`, `mobile/mobile.go`; Test `tunnel/tunnel_test.go`
**Produces:** `(*Tunnel).SetAsleep(bool)`; events `wakeable` (Port 1 or 0, after each `port`) and `wake`;
`(*Host).SetAsleep(asleep bool)`; the same two kinds reach `Listener.OnEvent` (`port` = the 1/0 flag).

- [ ] Tests with the fake relay:
  `TestWakeableOnlyWhenRelaySaysSo` (port with `sleep:true` → `wakeable` Port 1; without → 0);
  `TestAsleepAwakeAndWake` (`SetAsleep(true)` → relay reads `asleep`; relay writes `wake` → event `wake`;
  `SetAsleep(false)` → `awake`);
  `TestAsleepResentAfterReconnect` (asleep, relay closes, new registration + `port` → `asleep` again);
  `TestAsleepSetBeforePortIsSent`.
- [ ] `go test ./...` fails (undefined `SetAsleep`).
- [ ] Implement: `msg.Sleep bool json:"sleep,omitempty"`; `Tunnel.asleep` under `mu`, sent after `port`;
  `wake` is a valid frame.
- [ ] `go test ./...` passes. Commit.

### Task 2: Relay says "phone"
**Files:** Modify `relay-sleep-wake/asleep.go`, `relay.go`; Test `asleep_test.go`
**Produces:** `hostDevice(client string) string` ("phone" for `android/` prefix, else "PC"); `client` keeps its device;
the two texts are built from it.

- [ ] Test: an `android/25` host's list text is `Sleeping to save resources on the host's phone.\nJoin to wake it up.`
  and join text says `host's phone`; `desktop/2.0.1` and unknown clients keep "PC". Fails first.
- [ ] Implement; `go test ./...` on Windows (the three Bedrock tests fail there already) and the full suite on Linux
  later in Task 6. Commit.

### Task 3: Pure sleep logic
**Files:** Modify `SleepLogic.kt`, `Players.kt`; Test `SleepTest.kt`
**Produces:**
```kotlin
data class SleepSettings(val auto: Boolean = true, val idleMin: Int = 20)   // parse/toJson unchanged
enum class SleepPhase { AWAKE, GOING_TO_SLEEP, ASLEEP, WAKING }
enum class SleepAction { NONE, SLEEP, START, TELL_AWAKE, WAKE_FAILED }
class SleepMachine(private val now: () -> Long) {
    val phase: SleepPhase
    fun tick(s: SleepSettings, wakeable: Boolean, alive: Boolean, pingPlayers: Int?, logPlayers: Int, busy: Boolean): SleepAction
    fun wake()     // a join, or the Wake button
    fun reset()    // tunnel stopped
}
```
`pingPlayers` null = the server does not answer. `busy` = files are being worked on. `SleepSchedule` and
`SleepLogic.dueToSleep` are removed. `Players.apply` matches only
`^\[[^\]]*\](?: \[[^\]]*\])?:\s*(?:System chat: )?NAME (joined|left) the game\s*$`; `SleepLogic.online` uses it.

- [ ] Tests (replace `SleepScheduleTest`; default assertions become `SleepSettings(true, 20)`):
  `system chat lines count`; `chat text cannot fake a leave` (`[12:00 INFO]: <Bob> x]: Steve left the game` keeps Steve);
  `sleeps once after 20 empty minutes`; `either ping or log players block sleep and restart the clock`;
  `time while not wakeable, not alive, or unanswered does not count`; `setting off never sleeps and does not bank time`;
  `going to sleep becomes asleep when the process ends`; `join while going to sleep starts after it ends`;
  `wake while busy waits, then starts once`; `manual start while asleep becomes waking`;
  `waking tells awake when the server answers`; `waking that dies or never answers in 180 s returns to asleep with WAKE_FAILED`.
- [ ] `gradlew testReleaseUnitTest` fails, implement, passes. Commit.

### Task 4: Services
**Files:** Modify `ServerService.kt`, `TunnelService.kt`; rebuild `app/libs/vpmobile.aar`
**Consumes:** Tasks 1 and 3.
**Produces:** `ServerService.ACTION_SLEEP` (backup-then-stop, tunnel untouched); `TunnelService.ACTION_WAKE`;
`TunnelState.sleep: SleepPhase`, `TunnelState.wakeable: Boolean`; `TunnelService.endSleep(ctx)` (stops sharing if not AWAKE).

- [ ] Rebuild the AAR with gomobile (steps in memory `voxelport-android-app`).
- [ ] Remove the schedule from `ServerService`; add `ACTION_SLEEP`.
- [ ] `TunnelService`: one loop, every 20 s when AWAKE and 2 s otherwise, feeds `SleepMachine`
  (`Mobile.pingLocal(25565)`, log tail via `SleepLogic.online`, `BackupRunner.isBusy()`), and applies actions:
  SLEEP → `setAsleep(true)` + `ACTION_SLEEP`; START → `ServerService` start with `prefs.ramMb`;
  TELL_AWAKE → `setAsleep(false)`; WAKE_FAILED → alert. `wake` event → `machine.wake()` and loop immediately.
  Notification text while asleep: "Server sleeping · a friend joining wakes it".
  Data-limit and Wi-Fi-only alerts do not claim the server is still running when it is asleep.
- [ ] `gradlew testReleaseUnitTest assembleDev` passes. Commit.

### Task 5: Screens
**Files:** Modify `MainActivity.kt`, `SettingsScreen.kt`, `BackupsScreen.kt`

- [ ] Home while `sleep != AWAKE`: status "Sleeping. A friend joining wakes it." (or "Waking up…"), buttons
  WAKE NOW (`ACTION_WAKE`) and STOP SHARING; no "stopped before it was ready" or fix card.
- [ ] Install, delete, restore and import call `TunnelService.endSleep` first (Review Focus 2).
- [ ] Settings text: "Sleeps while nobody is playing and wakes when a friend tries to join. Only while your server is public."
- [ ] `gradlew testReleaseUnitTest assembleDev` passes. Commit.

### Task 6: Test everything
- [ ] `cli`: `go test ./...`. Relay: full suite on Linux. Android: `gradlew testReleaseUnitTest assembleRelease`
  with `versionCode` 25.
- [ ] Phone (dev build, installed beside the real app), against a live relay, idle set to 10 min:
  stays up with a player or while private; sleeps when empty; list says sleeping; a join from the PC wakes it with the
  screen off and the app swiped away; second join gets in; a second sleep/wake cycle; WAKE NOW; STOP SHARING;
  Wi-Fi off/on while asleep then wake; notification stays correct.
- [ ] Self-review of the whole diff against Review Focus. Report results and what was not tested.

### Task 7: Release (only when the user says)
Relay to the four servers (same backup-and-verify procedure as 2026-11-27), push branches, publish APK then
`android.json` (previous pair kept), mirror with the website repo's `deploy/publish-android.sh`, Discord text on request.

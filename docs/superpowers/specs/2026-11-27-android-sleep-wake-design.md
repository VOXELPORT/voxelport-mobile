# Android auto-sleep with wake-on-join (build 25)

Approved 2026-11-27: ship the whole feature and the join-line fix together; test everything, then release.

## Intent
A phone hosting an empty server should save battery and heat, and still be joinable: a friend's join wakes it.
Matches desktop 2.0.1.

## Goals
- Sleep stops only the Minecraft server. The tunnel to the relay stays up and is told `asleep`.
- A join attempt makes the relay send `wake`; the phone starts the server and sends `awake` once it answers.
- On by default after 20 empty minutes (10/20/30/60 offered). A choice the user already saved is kept.
- Sleep only while public, connected, and on a relay that announced `sleep: true`. Never a private server
  (a change from build 24, which also stopped those).
- Never sleep with players on. Fix the missed `System chat:` join lines (also used by the Players tab).
- Players see "host's phone" for Android hosts.

## Non-goals
Desktop changes; waking a server whose app is closed or phone is off; Bedrock-only wake guarantees.

## Approaches
1. **Keep the tunnel, sleep only the server (chosen).** Only way a join can wake the phone; saves less than a full stop.
2. Full stop (build 24 today): saves most, cannot wake. Rejected: not the feature asked for.
3. Push notification to wake a closed app: needs a push service and accounts work. Rejected: far larger.

## How
- **cli (Go library):** `asleep`/`awake`/`wake` frames, the port reply's `sleep` flag, re-send `asleep` after a reconnect.
- **Idle timer moves to `TunnelService`** (app process). In build 24 it runs in the `:jvm` process, which cannot see
  the tunnel and may read stale preferences.
- **Players are counted two ways:** the server's status ping (works even if a plugin changes join messages) and the
  join/leave lines. Either one saying "someone is here" blocks sleep. A failed ping is not idle time.
- **ServerService** gets a sleep stop: same backup-then-stop, without stopping the tunnel.
- **UI:** a "Sleeping" state with Wake and Stop sharing; the start watchdog must not report sleep as a crash.
- **Relay:** the sleeping texts say "phone" when the host's client name starts with `android/`.

## Risks to prove on a real phone
- Android allowing the server's foreground service to start from the background on `wake` (screen off, app swiped away).
- The tunnel surviving a long sleep with the screen off.

## Left to the builder
Names, file layout, test structure, exact UI wording.

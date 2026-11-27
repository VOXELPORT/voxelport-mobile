package com.voxelport.android

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import com.voxelport.go.mobile.Host
import com.voxelport.go.mobile.Listener
import com.voxelport.go.mobile.Mobile
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the public tunnel is doing, for the UI (same process). */
data class TunnelState(
    val on: Boolean = false,
    val status: String = "",
    val port: Int = 0,
    val name: String = "",
    val address: String = "",
    val pingMs: Int = 0,
    /** The relay region in use ("in", "eu" or "la") and the host players type with the port; set once it is chosen. */
    val region: String = "",
    val host: String = "",
    val error: String = "",
    /** Why the last claim failed (taken, too many tries…); shown next to the name box. */
    val nameError: String = "",
    /** Non-fatal heads-up from the relay (Bedrock unavailable, nothing answering on the port…). */
    val notice: String = "",
    /** What the relay's operator announced ("the relay will restart"), until it is withdrawn or the tunnel stops. */
    val announcement: Announcement? = null,
    /** Whether this relay can wake a sleeping server. The server only sleeps while it can. */
    val wakeable: Boolean = false,
    /** Whether the server is running, stopped to save battery (a join wakes it), or on its way between the two. */
    val sleep: SleepPhase = SleepPhase.AWAKE,
)

/** An announcement from the relay. [dueAtMs] is when it happens (wall clock), 0 when no time was given. */
data class Announcement(val message: String, val dueAtMs: Long)

/** Keeps the server reachable through the VoxelPort relay (Go tunnel, gomobile). */
class TunnelService : Service() {
    private var host: Host? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var dataWatch: Job? = null
    private var noticeJob: Job? = null
    private var sleepWatch: Job? = null
    private var networkWatch: ConnectivityManager.NetworkCallback? = null
    private val sleeper = SleepMachine()
    /** Makes the sleep loop look at once instead of at its next turn (someone is waiting to join). */
    private val sleepNudge = Channel<Unit>(Channel.CONFLATED)
    /** The announcement last said in the game's chat, and when: a reconnect hands the same one over again. */
    private var lastSaid: Pair<String, Long>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DataMeter.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent.getBooleanExtra(EXTRA_BEDROCK, false))
            ACTION_CLAIM -> intent.getStringExtra(EXTRA_NAME)?.let { host?.claimName(it) }
            ACTION_RELEASE -> { host?.releaseName(); Prefs(this).claimName = ""; Prefs(this).claimRegion = ""; _state.update { it.copy(name = "", address = "", nameError = "") } }
            ACTION_STOP -> { stopTunnel(); stopSelf() }
            ACTION_WAKE -> wakeServer()
        }
        return START_NOT_STICKY
    }

    private fun start(bedrock: Boolean) {
        Notify.foreground(this, "Minecraft server is public", "Friends can join while this runs")
        if (host != null) return
        // The screen already refuses to start sharing over the limit; this is the same rule, enforced here too.
        val use = DataMeter.usage.value
        if (DataLogic.hostCheck(Prefs(this).dataLimitMb, use.bonusMb, use.mobile, DataMeter.net.value.metered) != DataLogic.HostCheck.OK) {
            stopSelf()
            return
        }
        // Everyone must be in the VoxelPort Discord to host publicly: the screen says so, and it is enforced here too.
        if (!AppAccount.mayHost(this)) {
            stopSelf()
            return
        }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoxelPort:tunnel").apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "VoxelPort:tunnel").apply { acquire() }
        val prefs = Prefs(this)
        _state.value = TunnelState(on = true, status = "Connecting…")
        host = Mobile.start("android/${Updater.installedCode(this)}", prefs.token, 25565, if (bedrock) 19132 else 0, prefs.claimName, NameRegion.forStart(prefs.claimName, prefs.claimRegion), object : Listener {
            override fun onEvent(kind: String, text: String, port: Long, name: String, address: String, pingMs: Long) {
                // The relay's operator announcing something: "port" carries the seconds until it happens.
                if (kind == "notice") { announce(text, port.toInt()); return }
                if (kind == "wake") { wakeServer(); return }
                _state.update { s ->
                    when (kind) {
                        "region" -> s.copy(region = text, host = address)
                        "port" -> s.copy(port = port.toInt(), status = "Public", error = "")
                        "name" -> { prefs.claimName = name; prefs.claimRegion = NameRegion.toRemember(name, s.region, prefs.claimRegion); s.copy(name = name, address = address, nameError = "") }
                        "name_error" -> s.copy(nameError = text)
                        "ping" -> s.copy(pingMs = pingMs.toInt())
                        // A status line means (re)connecting: until the relay says so again, it cannot wake anything.
                        "status" -> s.copy(status = text, wakeable = false)
                        "wakeable" -> s.copy(wakeable = port == 1L)
                        "log", "udp_error", "listing_error" -> s.copy(notice = text)
                        "fatal" -> s.copy(error = text, status = "Stopped")
                        "error" -> s.copy(error = text)
                        // "players" carries a joining player's IP address: never show it.
                        else -> s
                    }
                }
            }
        })
        DataMeter.beginSession()
        watchData(prefs)
        watchSleep(prefs)
        watchNetwork()
    }

    /** Wi-Fi to mobile data and back: reconnect at once instead of waiting for the dead connection to time out. */
    private fun watchNetwork() {
        unwatchNetwork()
        val moves = NetworkSwitch()
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (moves.available(network.networkHandle)) host?.reconnect()
            }
        }
        runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(watch) }
            .onSuccess { networkWatch = watch }
    }

    private fun unwatchNetwork() {
        networkWatch?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        networkWatch = null
    }

    private fun wakeServer() {
        sleeper.wake()
        sleepNudge.trySend(Unit)
    }

    /**
     * While public: puts an empty server to sleep and starts it again when someone wants to join. The tunnel stays up
     * all along, and this runs here because only this process knows what the relay can do.
     */
    private fun watchSleep(prefs: Prefs) {
        sleepWatch?.cancel()
        sleeper.reset()
        val files = Files(this)
        val backups = BackupRunner(BackupPlace.of(files), ServerService.appBuild(this))
        sleepWatch = scope.launch {
            while (isActive) {
                runCatching { sleepTick(prefs, files, backups) }
                withTimeoutOrNull(if (sleeper.phase == SleepPhase.AWAKE) SLEEP_CHECK_MS else WAKE_CHECK_MS) { sleepNudge.receive() }
            }
        }
    }

    private fun sleepTick(prefs: Prefs, files: Files, backups: BackupRunner) {
        val alive = ServerService.isAlive(this)
        val ping = if (alive) runCatching { JSONObject(Mobile.pingLocal(25565)).optInt("players", 0) }.getOrNull() else null
        val logged = if (alive && sleeper.phase == SleepPhase.AWAKE) runCatching { SleepLogic.online(files.log.readText()).size }.getOrDefault(0) else 0
        val s = _state.value
        val before = sleeper.phase
        when (sleeper.tick(prefs.sleep, s.wakeable && s.port > 0, alive, ping, logged, backups.isBusy())) {
            SleepAction.SLEEP -> {
                host?.setAsleep(true) // first, so someone joining right now is told it is sleeping and not left hanging
                ServerService.send(this, ServerService.ACTION_SLEEP)
            }
            SleepAction.START -> runCatching {
                ServerService.send(this, ServerService.ACTION_START) { putExtra(ServerService.EXTRA_RAM_MB, prefs.ramMb) }
            }.onFailure {
                Notify.alert(this, "A friend is trying to join", "Android did not let the server start by itself. Open VoxelPort and press Wake now.")
            }
            SleepAction.TELL_AWAKE -> {
                host?.setAsleep(false)
                Notify.update(this, "Minecraft server is public", "Friends can join while this runs")
            }
            SleepAction.WAKE_FAILED -> Notify.alert(this, "The server didn't wake up", "Open VoxelPort and look at the Console.")
            SleepAction.NONE -> {}
        }
        val phase = sleeper.phase
        // Said once the server's process is gone: it shares this notification and takes it with it.
        if (phase != before && phase == SleepPhase.ASLEEP) Notify.update(this, SLEEPING_TITLE, SLEEPING_TEXT)
        if (phase != before && phase == SleepPhase.WAKING) Notify.update(this, "Waking the server", "A friend wants to join")
        if (host != null) _state.update { it.copy(sleep = phase) }
    }

    /**
     * The relay's operator announced something (or withdrew it, with an empty [text]). It shows as a banner, is said in
     * the game's chat so players hear it too (now, 5 and 1 minutes before, and when due), and reaches the host as a
     * notification when the app is closed.
     */
    private fun announce(text: String, seconds: Int) {
        noticeJob?.cancel()
        noticeJob = null
        val message = NoticeLogic.chatSafe(text)
        if (message.isEmpty()) {
            lastSaid = null
            _state.update { it.copy(announcement = null) }
            return
        }
        val now = System.currentTimeMillis()
        val again = lastSaid?.let { it.first == message && now - it.second < NoticeLogic.REPEAT_QUIET_MS } == true
        if (!again) lastSaid = message to now
        val left = seconds.coerceAtLeast(0)
        _state.update { it.copy(announcement = Announcement(message, if (left > 0) now + left * 1000L else 0L)) }
        if (!again) Notify.announce(this, "VoxelPort announcement", message + if (left > 0) " (" + NoticeLogic.timeLeftPhrase(left.toLong()) + ")" else "")

        val plan = NoticeLogic.plan(message, left, again)
        if (plan.isEmpty()) return
        noticeJob = scope.launch {
            var elapsed = 0
            for ((at, line) in plan) {
                delay((at - elapsed) * 1000L)
                elapsed = at
                // Only when the server is running: sending a command would otherwise start its service.
                if (ServerService.isAlive(this@TunnelService)) {
                    runCatching { ServerService.send(this@TunnelService, ServerService.ACTION_COMMAND) { putExtra(ServerService.EXTRA_LINE, "say $line") } }
                }
            }
        }
    }

    /**
     * While public: keeps count of the data used, warns when the day's mobile limit is nearly
     * reached, and stops sharing (the server itself keeps running) when it is reached, or when
     * the phone drops to mobile data while the limit is "Wi‑Fi only".
     */
    private fun watchData(prefs: Prefs) {
        dataWatch?.cancel()
        dataWatch = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(5_000)
                DataMeter.sample()
                val use = DataMeter.usage.value
                val net = DataMeter.net.value
                val limit = prefs.dataLimitMb
                when (DataLogic.hostCheck(limit, use.bonusMb, use.mobile, net.metered)) {
                    DataLogic.HostCheck.OK -> {
                        if (net.metered && DataLogic.level(use.mobile, limit, use.bonusMb) == DataLogic.Level.WARN && DataMeter.firstWarningToday())
                            Notify.alert(
                                this@TunnelService, "Mobile data nearly used up",
                                t("VoxelPort has used {used} of today's {limit} on mobile data.", "used" to DataLogic.format(use.mobile), "limit" to t(DataLogic.limitLabel(limit))) + " " +
                                    t("Sharing stops at the limit. Connect to Wi‑Fi to keep your server public."),
                            )
                        // With the app closed, the notification is where you see who is playing, the address to share, and what hosting costs.
                        if (++ticks % 3 == 0) {
                            val now = _state.value
                            val address = now.address.ifEmpty { if (now.port > 0) "${now.host.ifEmpty { "play.voxelport.in" }}:${now.port}" else "" }
                            val players = runCatching { JSONObject(Mobile.pingLocal(25565)).optInt("players", -1) }.getOrDefault(-1)
                            val parts = listOfNotNull(
                                if (players >= 0) t("{n} players online", "n" to players) else null,
                                address.ifEmpty { null },
                                if (net.metered) t("{used} mobile data today", "used" to DataLogic.format(use.mobile)) else null,
                            )
                            if (address.isNotEmpty() && sleeper.phase == SleepPhase.AWAKE) Notify.update(this@TunnelService, "Minecraft server is public", parts.joinToString(" · "))
                        }
                    }
                    DataLogic.HostCheck.OVER_LIMIT -> {
                        Notify.alert(
                            this@TunnelService, "Stopped sharing your server",
                            t("Today's mobile-data limit ({limit}) is used up, so your server is no longer public.", "limit" to t(DataLogic.limitLabel(limit))) + " " +
                                stillThere(),
                        )
                        stopSharing(); return@launch
                    }
                    DataLogic.HostCheck.WIFI_ONLY -> {
                        Notify.alert(
                            this@TunnelService, "Stopped sharing your server",
                            t("Your phone is on mobile data and VoxelPort is set to Wi‑Fi only, so your server is no longer public.") + " " +
                                stillThere(),
                        )
                        stopSharing(); return@launch
                    }
                }
            }
        }
    }

    /** What is left on the phone when sharing is cut off. */
    private fun stillThere(): String =
        if (sleeper.phase == SleepPhase.AWAKE) t("It is still running on your phone. Connect to Wi‑Fi to make it public again.")
        else t("It was sleeping and stays stopped. Connect to Wi‑Fi, then press Play.")

    private fun stopSharing() {
        stopTunnel()
        stopSelf()
    }

    private fun stopTunnel() {
        dataWatch?.cancel()
        dataWatch = null
        noticeJob?.cancel()
        noticeJob = null
        lastSaid = null
        sleepWatch?.cancel()
        sleepWatch = null
        sleeper.reset()
        unwatchNetwork()
        host?.stop()
        host = null
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        _state.value = TunnelState()
    }

    override fun onDestroy() {
        stopTunnel()
        // The server's notification shares this one's id: if the server is still running, keep its notification.
        if (ServerService.isAlive(this)) {
            stopForeground(STOP_FOREGROUND_DETACH)
            Notify.update(this, "Minecraft server running", "Tap to open VoxelPort")
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_CLAIM = "claim"
        const val ACTION_RELEASE = "release"
        const val ACTION_WAKE = "wake"
        private const val SLEEP_CHECK_MS = 20_000L
        private const val WAKE_CHECK_MS = 2_000L
        private const val SLEEPING_TITLE = "Server sleeping"
        private const val SLEEPING_TEXT = "A friend joining wakes it"
        const val EXTRA_BEDROCK = "bedrock"
        const val EXTRA_NAME = "name"

        private val _state = MutableStateFlow(TunnelState())
        val state: StateFlow<TunnelState> = _state

        /** Before touching the server's files: a sleeping server must not be woken halfway through. */
        fun endSleep(ctx: Context) { if (_state.value.sleep != SleepPhase.AWAKE) send(ctx, ACTION_STOP) }

        /** Clears the name error once the user starts a new claim. */
        fun clearNameError() = _state.update { it.copy(nameError = "") }

        fun send(ctx: Context, action: String, extras: Intent.() -> Unit = {}) {
            val i = Intent(ctx, TunnelService::class.java).setAction(action).apply(extras)
            if (action == ACTION_START) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}

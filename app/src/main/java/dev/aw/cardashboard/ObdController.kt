package dev.aw.cardashboard

import androidx.core.content.edit

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.InputStream
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

import kotlin.math.sin

data class PairedDevice(val name: String, val address: String)
data class DashboardState(
    val vehicle: VehicleData = VehicleData(),
    val link: LinkStats = LinkStats(),
    val diagnostic: AdapterDiagnosticView = AdapterDiagnosticView(),
    val communication: CommunicationMode = CommunicationMode.OBD,
    val can: CanView = CanView(),
    val hudDisplayStale: Boolean? = null,
    val canLiveRequested: Boolean = false,
    val canUnlimitedExperimental: Boolean = false,
    val mode: PollingMode = PollingMode.RPM_PRIORITY,
    val timing: AdaptiveTiming = AdaptiveTiming.ATAT1,
    val appliedMode: PollingMode? = null,
    val timingRevision: Long = 0,
    val appliedTiming: AdaptiveTiming? = null,
    val settingError: String? = null,
    val benchmark: BenchmarkView = BenchmarkView(),
    val status: String = "未接続",
    val connected: Boolean = false,
    val bluetoothConnected: Boolean = false,
    val busy: Boolean = false,
    val demo: Boolean = false,
    val demoHud: Rx8CanValues? = null,
    val demoUpdatedNs: Long? = null,
    val communicationError: String? = null,
    val devices: List<PairedDevice> = emptyList(),
    val rpm: Float? = null,
    val speedKmh: Int? = null,
    val coolantC: Int? = null,
    val rpmHz: Float? = null,
    val rpmResponseMs: Float? = null,
    val rpmAverageMs: Float? = null,
    val logs: List<String> = listOf("アプリ起動。まずはデモで動作確認！")
)

class ObdController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    private val repository = VehicleDataRepository()
    private val _state = MutableStateFlow(DashboardState(
        mode = PollingMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: PollingMode.RPM_PRIORITY,
        timing = AdaptiveTiming.entries.firstOrNull { it.name == prefs.getString("timing", null) } ?: AdaptiveTiming.ATAT1))
    var drive = runCatching { DriveConfig.parse(prefs.getString("drive", "").orEmpty()) }.getOrDefault(DriveConfig())
        private set
    fun saveDrive(value: DriveConfig) = synchronized(lock) {
        drive = value
        repository.configure(value)
        prefs.edit { putString("drive", value.encode()) }
    }
    val state: StateFlow<DashboardState> = _state
    private val lock = Any()
    private val benchmarks = BenchmarkManager()
    private val canBenchmarks = CanBenchmarkManager()
    private val hudReception = HudReception()
    @Volatile private var liveSession: CanLiveSession? = null
    private val watchdog = CanWatchdog()
    var target = CanFilter.entries.firstOrNull { it.name == prefs.getString("filter", null) } ?: CanFilter.ENGINE
        set(value) { field = value; prefs.edit { putString("filter", value.name) } }
    fun startOfficial(address: String) {
        if (CanLiveSafety.registered(address, target) && !monitoring && !state.value.busy && liveSession == null)
            connect(address, CanLiveSession(null, officialAddress = address, filter = target))
        else log("CAN Live 保留・独立解析器による検証記録なし、または通信中")
    }
    fun startCanLive(address: String, seconds: Int?, experimentalUnlimitedConsent: Boolean = false) {
        if (liveSession != null || state.value.busy || monitoring || state.value.diagnostic.running || diagnosticRequested) return
        val request = CanLiveSession(seconds, experimentalUnlimitedConsent, filter = target)
        connect(address, request)
    }
    fun stopCanLive() {
        liveSession?.stop()
        disconnect()
    }
    private var activeAddress: String? = null
    @Volatile private var stoppingMonitor = false
    fun startCanExperiment() {
        if (!state.value.bluetoothConnected || !state.value.diagnostic.ecuVerified || state.value.busy || state.value.diagnostic.running || monitoring || state.value.communication != CommunicationMode.OBD) return
        activeAddress?.let { startCanLive(it,5) }
    }
    @Volatile private var monitoring = false
    @Volatile private var manualStop = false
    @Volatile private var monitorFailure: String? = null
    @Volatile private var diagnosticRequested = false
    @Volatile private var diagnosticStop = false
    @Volatile private var partialReply = ""
    private var retiringOperation: Job? = null
    fun startDiagnostics() {
        if (!state.value.bluetoothConnected || liveSession != null || monitoring || state.value.diagnostic.running) return
        diagnosticStop = false
        diagnosticRequested = true
        _state.update { it.copy(communication = CommunicationMode.OBD,
            diagnostic = AdapterDiagnosticView(running = true, adapterName = it.diagnostic.adapterName, message = "診断準備中")) }
    }
    fun stopDiagnostics() { diagnosticStop = true }
    private val lastPid = mutableMapOf<Pid, Long>()
    private class ModeSwitch : IOException("通信方式切替: Socket再初期化")
    init {
        repository.configure(drive)
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(if (monitoring) 50 else 125)
                synchronized(lock) {
                    val now = SystemClock.elapsedRealtimeNanos()
                    if (connection.phase !in listOf(LinkPhase.IDLE, LinkPhase.FAILED))
                        stats = stats.copy(elapsedSec = (now - startedAt) / 1_000_000_000)
                    if (stats != state.value.link) _state.update { it.copy(link = stats) }
                    val current = state.value
                    val vehicle = repository.snapshot(now, current.demo || current.bluetoothConnected && !manualStop,
                        current.communicationError != null)
                    val can = canBenchmarks.snapshot(now)
                    if (monitoring) {
                        val alive = current.communicationError == null && !manualStop && can.latest?.receivedNs?.let { now - it in 0 until HUD_STALE_NS } == true
                        _state.update { it.copy(vehicle = vehicle, can = can, hudDisplayStale = hudReception.tick(now), connected = alive, busy = false,
                            rpm = if (alive) can.values?.rpm else null,
                            speedKmh = if (alive) can.values?.speedKmh?.toInt() else null,
                            coolantC = vehicle[Signal.COOLANT]?.toInt(), rpmHz = vehicle.readings[Signal.RPM]?.hz?.toFloat(),
                            rpmResponseMs = null, rpmAverageMs = null,
                            status = if (alive) "CAN監視中（参考値）" else "CAN受信待ち／データ無効") }
                    } else {
                    val view = benchmarks.snapshot(now)
                    if (!_state.value.demo) _state.update { it.copy(
                        rpm = if (CommunicationHealth.fresh(now, lastPid[Pid.RPM])) it.rpm else null,
                        speedKmh = if (CommunicationHealth.fresh(now, lastPid[Pid.SPEED], 5_000_000_000L)) it.speedKmh else null,
                        coolantC = if (CommunicationHealth.fresh(now, lastPid[Pid.COOLANT], 6_000_000_000L)) it.coolantC else null,
                        connected = it.connected && CommunicationHealth.fresh(now, lastPid.values.maxOrNull())) }
                    _state.update { it.copy(vehicle = vehicle, benchmark = view, can = can,
                        rpmHz = if (it.connected) view.live.rpmHz.toFloat() else null,
                        rpmResponseMs = view.live.latestMs?.toFloat(),
                        rpmAverageMs = view.live.meanMs?.toFloat()) }
                    }
                }
            }
        }
    }
    fun selectMode(mode: PollingMode) = synchronized(lock) {
        if (!benchmarks.isRunning()) {
            prefs.edit { putString("mode", mode.name) }
            _state.update { it.copy(mode = mode, appliedMode = null) }
        }
    }
    fun selectTiming(timing: AdaptiveTiming) = synchronized(lock) {
        if (!benchmarks.isRunning()) prefs.edit { putString("timing",timing.name) }
        if (!benchmarks.isRunning()) _state.update { it.copy(timing = timing, timingRevision = it.timingRevision + 1, appliedTiming = null, settingError = null) }
    }
    fun startBenchmark() = synchronized(lock) {
        val value = _state.value
        if (value.communication == CommunicationMode.OBD && !monitoring && value.connected && !value.demo && value.appliedTiming == value.timing && value.appliedMode == value.mode)
            benchmarks.start(SystemClock.elapsedRealtimeNanos(), value.mode, value.timing)
    }
    fun stopBenchmark() = synchronized(lock) { benchmarks.stop(SystemClock.elapsedRealtimeNanos()) }
    private fun fresh(old: DashboardState, status: String = "未接続", busy: Boolean = false) =
        old.resetConnection(benchmarks.snapshot(SystemClock.elapsedRealtimeNanos())).copy(status = status, busy = busy,
            can = canBenchmarks.snapshot(SystemClock.elapsedRealtimeNanos()))
    private val sppUuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.JAPAN)

    private val transport = BluetoothTransport()
    private val connection = ConnectionManager()
    private var startedAt = 0L
    private var stats = LinkStats()
    private fun phase(id: Int, next: LinkPhase) = synchronized(lock) {
        if (id == session) {
            connection.transition(id, next)
            stats = stats.copy(phase = next)
            _state.update { it.copy(link = stats) }
        }
    }
    private fun fault(id: Int, reason: String) = synchronized(lock) {
        if (id == session) {
            stats = stats.copy(lastFault = reason.take(240),
                timeouts = stats.timeouts + if ("タイムアウト" in reason || "TIMEOUT" in reason) 1 else 0,
                stalls = stats.stalls + if ("STALLED" in reason) 1 else 0,
                parseErrors = stats.parseErrors + if ("PARSE" in reason) 1 else 0)
            sessionLog(id, reason.take(240))
        }
    }
    private var operation: Job? = null
    private val session get() = connection.generation
    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private fun hasConnectPermission() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun log(message: String) {
        val line = "${LocalTime.now().format(timeFormat)}  ${message.take(512)}"
        _state.update { it.copy(logs = (it.logs + line).takeLast(35)) }
    }

    // Session check and state update are atomic with respect to manual disconnect.
    private fun publish(id: Int, change: (DashboardState) -> DashboardState) = synchronized(lock) {
        if (id == session) _state.update(change)
    }
    private fun sessionLog(id: Int, message: String) = synchronized(lock) {
        if (id == session) log(message)
    }

    @SuppressLint("MissingPermission")
    fun refreshDevices() {
        try {
            check(hasConnectPermission()) { "Bluetooth接続権限が必要です" }
            val bluetooth = adapter ?: error("この端末にBluetoothがありません")
            check(bluetooth.isEnabled) { "BluetoothをONにしてください" }
            val devices = bluetooth.bondedDevices.orEmpty().map {
                PairedDevice(it.name ?: "名前なし", it.address)
            }.sortedWith(compareBy<PairedDevice> { !it.name.contains("OBD", true) }.thenBy { it.name })
            _state.update { it.copy(devices = devices) }
            log("ペアリング済みデバイス: ${devices.size}件")
        } catch (e: Exception) { log("Bluetooth: ${e.message}") }
    }

    private fun stopCurrent() = synchronized(lock) {

        hudReception.reset()
        liveSession?.stop()
        liveSession = null
        diagnosticRequested = false
        diagnosticStop = true
        _state.update { it.copy(diagnostic = it.diagnostic.copy(running = false, ecuVerified = false)) }
        benchmarks.disconnected(SystemClock.elapsedRealtimeNanos())
        canBenchmarks.disconnected(SystemClock.elapsedRealtimeNanos())
        lastPid.clear()
        monitoring = false
        repository.reset(Source.OBD2)
        connection.invalidate()
        stats = stats.copy(phase = LinkPhase.IDLE)
        retiringOperation = operation
        operation?.cancel()
        operation = null
        transport.abort()
    }

    fun disconnect() {
        if (monitoring) {
            manualStop = true
            _state.update { it.copy(connected = false, bluetoothConnected = false,
                vehicle = VehicleData(), can = it.can.copy(latest = null, values = null),
                rpm = null, speedKmh = null, status = "監視停止中…") }
            return
        }
        stopCurrent()
        _state.update { fresh(it) }
        log("手動切断（再接続しません）")
    }

    fun startDemo() {
        if (monitoring) { log("CAN監視を停止してからデモを開始してください"); return }
        stopCurrent()
        val id = session
        _state.update { fresh(it).copy(status = "デモモード（実車ではない）", demo = true, rpm = 1200f, speedKmh = 0, coolantC = 80) }
        synchronized(lock) { repository.reset(Source.DEMO,
            listOf(Signal.RPM,Signal.SPEED,Signal.PEDAL,Signal.COOLANT).associateWith { "SIM" }) }
        log("デモモード開始")
        operation = scope.launch {
            val start = SystemClock.elapsedRealtime()
            while (isActive && id == session) {
                val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                val values = Rx8CanValues((4800 + 4400 * sin(seconds * .55)).toFloat(),
                    (50 + 32 * sin(seconds * .24)).coerceAtLeast(0.0), (50 + 50 * sin(seconds * .85)).toFloat())
                val now = SystemClock.elapsedRealtimeNanos()
                val coolant = 83 + ((seconds / 7) % 11).toInt()
                synchronized(lock) { if (id == session) {
                    repository.put(Signal.RPM, values.rpm.toDouble(), now)
                    repository.put(Signal.SPEED, values.speedKmh, now)
                    repository.put(Signal.PEDAL, values.acceleratorPercent.toDouble(), now)
                    repository.put(Signal.COOLANT, coolant.toDouble(), now)
                    publish(id) { it.copy(rpm = values.rpm, speedKmh = values.speedKmh.toInt(),
                        coolantC = coolant, demoHud = values, demoUpdatedNs = now) }
                } }
                delay(50)
            }
        }
    }

    /** Only read-only Mode 01 requests and ELM adapter configuration commands. */
    fun connect(address: String, liveRequest: CanLiveSession? = null) {
        if (monitoring) return
        stopCurrent()
        startedAt = SystemClock.elapsedRealtimeNanos()
        stats = LinkStats()
        activeAddress = address
        liveSession = liveRequest
        _state.update { it.copy(communication = if (liveRequest != null) CommunicationMode.CAN else CommunicationMode.OBD) }
        manualStop = false
        val id = session
        if (!hasConnectPermission()) {
            liveRequest?.stop()
            liveSession = null
            _state.update { fresh(it, "接続エラー: Bluetooth接続権限が必要です").copy(communicationError = "Bluetooth接続権限が必要です") }
            log("Bluetooth接続権限が必要です")
            return
        }
        _state.update { fresh(it, "Bluetooth接続中…", true).copy(canLiveRequested = liveRequest != null,
            canUnlimitedExperimental = liveRequest?.let { r -> r.limitSeconds == null && r.experimentalUnlimitedConsent } == true) }
        _state.update { it.copy(diagnostic = AdapterDiagnosticView(adapterName = it.devices.firstOrNull { d -> d.address == address }?.name ?: "選択したアダプター")) }
        prefs.edit { putString("adapter", address) }
        log("接続開始")
        val previousOperation = retiringOperation
        retiringOperation = null
        operation = scope.launch(Dispatchers.IO) {
            previousOperation?.join()
            var attempt = 1
            while (attempt <= 3) {
                ensureActive()
                if (id != session) break
                try {
                    connection.exclusive(id) {
                        phase(id, LinkPhase.CONNECTING)
                        runConnection(address, id)
                        phase(id, if (state.value.communicationError == null) LinkPhase.IDLE else LinkPhase.FAILED)
                    }
                    break
                } catch (e: ModeSwitch) {
                    phase(id, LinkPhase.IDLE)
                    synchronized(lock) { if (id == session) {
                        benchmarks.disconnected(SystemClock.elapsedRealtimeNanos())
                        lastPid.clear()
                    } }
                    publish(id) { fresh(it, "通信方式切替・再初期化中", true) }
                    sessionLog(id, e.message ?: "再初期化")
                    sessionLog(id, "再接続待機 600ms（Socket・Reader終了確認後）")
                    delay(600)
                    continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    if (id != session) break
                    phase(id, LinkPhase.FAILED)
                    fault(id, e.message ?: "Bluetooth failure")
                    if (manualStop) {
                        publish(id) { fresh(it, "手動切断（再接続しません）") }
                        break
                    }
                    // Unsupported monitor setup is an explicit stop, never an endless retry.
                    if (!CommunicationHealth.retry(manualStop, state.value.communication, attempt)) attempt = 3
                    val reason = e.message ?: e.javaClass.simpleName
                    synchronized(lock) {
                        if (id != session) throw CancellationException()

                        liveSession?.stop(); liveSession = null
                        if (attempt < 3) stats = stats.copy(retries = stats.retries + 1)
                    }
                    publish(id) { it.copy(communication = CommunicationMode.OBD) }
                    sessionLog(id, "通信失敗 ($attempt/3): ${e.javaClass.simpleName}: $reason")
                    synchronized(lock) { if (id == session) benchmarks.disconnected(SystemClock.elapsedRealtimeNanos()) }
                    publish(id) { fresh(it,
                        busy = attempt < 3, status = if (attempt < 3)
                            "再試行中 ($attempt/3): $reason" else "接続エラー: $reason").copy(communicationError = reason) }
                    if (attempt < 3) { sessionLog(id, "再接続待機 ${BluetoothRecovery.waitMs(attempt)}ms"); delay(BluetoothRecovery.waitMs(attempt)) }
                    attempt++
                }
            }
            synchronized(lock) { if (id == session) diagnosticRequested = false }
            publish(id) { it.copy(diagnostic = it.diagnostic.copy(running = false)) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runConnection(address: String, id: Int): Unit = coroutineScope {
        val bluetooth = adapter ?: error("Bluetoothアダプターがありません")
        check(bluetooth.isEnabled) { "BluetoothをONにしてください" }
        val local = bluetooth.getRemoteDevice(address).createRfcommSocketToServiceRecord(sppUuid)
        synchronized(lock) {
            if (id != session) {
                local.close()
                throw CancellationException()
            }
            transport.attach(local)
        }
        var reader: Job? = null

        val replies = Channel<Reply>(8)
        try {
            publish(id) { it.copy(status = "Bluetooth接続中…") }
            val connectStart = SystemClock.elapsedRealtimeNanos()
            sessionLog(id, "Bluetooth接続開始 ${java.time.Instant.now()} session=$id")
            val connectExpired = AtomicBoolean(false)
            val guard = launch {
                delay(12000)
                connectExpired.set(true)
                local.close()
            }
            try {
                local.connect()
            } catch (e: IOException) {
                if (connectExpired.get()) throw IOException("Bluetooth接続タイムアウト（12秒）", e)
                throw e
            } finally { guard.cancelAndJoin() }
            ensureActive()
            phase(id, LinkPhase.INITIALIZING)
            sessionLog(id, "Bluetooth接続成功 ${(SystemClock.elapsedRealtimeNanos() - connectStart) / 1_000_000}ms（ECU未確認）")
            synchronized(lock) { if (id == session) repository.reset(if (liveSession != null) Source.CAN else Source.OBD2) }
            publish(id) { it.copy(bluetoothConnected = true, communicationError = null, status = "ELM327初期化中…") }
            synchronized(lock) { if (id == session) lastPid.clear() }
            val filterIds = liveSession?.filter?.ids ?: CanFilter.ENGINE.ids
            reader = launch(Dispatchers.IO) { readPrompts(local.inputStream, replies, id, filterIds) }
            var receivedNs = 0L
            var decodedPid: Double? = null
            suspend fun command(text: String, timeoutMs: Long): String {
                ensureActive()
                check(!monitoring) { "CAN受信中のコマンド/PID送信は禁止" }
                partialReply = ""
                val started = SystemClock.elapsedRealtimeNanos()
                val pid = Pid.entries.firstOrNull { it.command == text }
                fun record(end: Long, success: Boolean, timeout: Boolean = false) = synchronized(lock) {
                    if (id == session && pid != null) benchmarks.record(RequestSample(pid, started, end, success, timeout))
                }
                val raw = try {
                    transport.exchange(local,text,timeoutMs,replies)
                } catch (e: IOException) {
                    record(SystemClock.elapsedRealtimeNanos(),false,
                        e.message.orEmpty().let { "TIMEOUT" in it || "タイムアウト" in it })
                    throw e
                }
                ensureActive()
                receivedNs = raw.completedNs
                decodedPid = pid?.decode(raw.text)
                record(receivedNs,decodedPid != null)
                if (listOf("ERROR", "BUFFER FULL", "STOPPED", "UNABLE", "BUS BUSY").any { raw.text.contains(it,true) })
                    throw IOException("$text: ${brief(raw.text)}")
                return raw.text
            }
            suspend fun validated(text: String, timeoutMs: Long = 3000,
                valid: (String) -> Boolean): String {
                for (retry in 1..3) {
                    val raw = command(text, timeoutMs)
                    if (valid(raw)) return raw
                    publish(id) { it.copy(rpm = null, speedKmh = null, coolantC = null) }
                    val reason = ObdParser.failureReason(raw)
                    sessionLog(id, "$text → ${brief(raw)} / $reason ($retry/3)")
                    publish(id) { it.copy(connected = false, status = "再試行中 $text ($retry/3): $reason") }
                    if (retry == 3) throw IOException("$text: $reason")
                    delay(250)
                }
                error("unreachable")
            }
            ensureActive()
            val request = synchronized(lock) { if (id != session) throw CancellationException(); liveSession }
            val passive = request != null
            val selection = request?.filter ?: CanFilter.ENGINE
            for (init in if (passive) listOf("ATZ", "ATE0", "ATSP6") else ObdInitialization.commands) {
                val raw = validated(init, if (init == "ATZ") 6000 else 3000) {
                    if (init == "ATZ") it.contains("ELM327", ignoreCase = true)
                    else ObdParser.adapterOk(it, init)
                }
                sessionLog(id, "$init → ${brief(raw)}")
            }
            val registry = PidRegistry()
            if (!passive) {
                publish(id) { it.copy(status = "ECU通信確認中…") }
                val supported = validated("0100", 12000) { ObdParser.payload(it, "00", 4) != null }
                registry.discover(supported) { command(it, 3000) }
                synchronized(lock) { if (id == session) repository.obd(registry.supported) }
                sessionLog(id, "ECU通信成功: 0100 → ${brief(supported)}")
                publish(id) { it.copy(diagnostic = it.diagnostic.copy(ecuVerified = true)) }
                publish(id) { it.copy(connected = true, busy = false, status = "データ取得中") }
                synchronized(lock) { if (id == session) benchmarks.connected(SystemClock.elapsedRealtimeNanos()) }
            }
            suspend fun diagnose(text: String): CommandDiagnostic {
                val result = try {
                    AdapterDiagnostics.classify(text, command(text, 3000) + ">")
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    val kind = if (e.message.orEmpty().contains("タイムアウト")) ResponseKind.TIMEOUT else ResponseKind.DISCONNECTED
                    val failed = AdapterDiagnostics.classify(text, partialReply, kind)
                    publish(id) { it.copy(diagnostic = it.diagnostic.record(failed)) }
                    throw e
                }
                publish(id) { it.copy(diagnostic = it.diagnostic.record(result)) }
                sessionLog(id, "$text → ${result.support.label} (${result.kind})")
                return result
            }
            if (diagnosticRequested && !passive) {
                diagnosticRequested = false
                try {
                    for (text in AdapterDiagnostics.commands) {
                        if (diagnosticStop) break
                        diagnose(text)
                    }
                    publish(id) { it.copy(diagnostic = it.diagnostic.copy(message = if (diagnosticStop) "診断停止・通常OBD2へ復帰" else "診断完了・通常OBD2へ復帰。サイレント動作は未検証")) }
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    publish(id) { it.copy(diagnostic = it.diagnostic.copy(message = "診断通信異常・Socketを破棄して通常OBD2へ復帰")) }
                } finally {
                    publish(id) { it.copy(communication = CommunicationMode.OBD, diagnostic = it.diagnostic.copy(running = false)) }
                }
                throw ModeSwitch()
            }
            if (request != null) {
              try {
                val manager = CanManager(request)
                val info = manager.prepare(address, ::diagnose, { command(it,3000) }, { result ->
                    publish(id) { it.copy(diagnostic = it.diagnostic.record(result)) }
                    sessionLog(id, "${result.command} → ${result.kind} RAW=${brief(result.raw)}")
                }, { partialReply })
                check(id == session && state.value.communication == CommunicationMode.CAN && state.value.bluetoothConnected && !diagnosticRequested && !state.value.diagnostic.running) { "接続／ECU確認が無効・開始取消" }
                ensureActive()
                val pending = replies.tryReceive()
                check(!pending.isClosed && !pending.isSuccess) { "応答同期ずれ／切断" }

                canBenchmarks.experimentInfo = info
                monitorFailure = null
                stoppingMonitor = false
                canBenchmarks.connected(SystemClock.elapsedRealtimeNanos())
                hudReception.reset()
                synchronized(lock) {
                    if (id != session) throw CancellationException()
                    phase(id, LinkPhase.MONITOR)
                    repository.can(selection)
                    watchdog.start(SystemClock.elapsedRealtimeNanos())
                    monitoring = true
                }
                publish(id) { it.copy(connected = false, rpm = null, speedKmh = null, coolantC = null,
                    appliedMode = null, appliedTiming = null, status = "CAN受信待ち") }
                suspend fun monitorWrite(bytes: ByteArray) = transport.write(local,bytes,3000)
                val started = SystemClock.elapsedRealtimeNanos()
                val live = request
                try {
                    live.started(started)
                    live.limitSeconds?.let { canBenchmarks.start(started, it * 1_000_000_000L) }
                    canBenchmarks.experimentInfo = canBenchmarks.experimentInfo.copy(atma = "送信済み（未対応応答なし）")
                    monitorWrite("ATMA\r".toByteArray(Charsets.US_ASCII))
                    while (isActive && id == session && !manualStop && state.value.communication == CommunicationMode.CAN) {
                        watchdog.error(SystemClock.elapsedRealtimeNanos())?.let { if (monitorFailure == null) monitorFailure = it }
                        if (monitorFailure != null) {
                            fault(id, monitorFailure.orEmpty())
                            publish(id) { it.copy(communicationError = monitorFailure) }
                            break
                        }
                        if (!live.receiving(SystemClock.elapsedRealtimeNanos())) break
                        // Live lifetime is independent of the five-second benchmark deadline.
                        delay(20)
                    }
                    // Exactly one CR; no printable character followed by CR that could become a command.
                    phase(id, LinkPhase.STOPPING)
                    stoppingMonitor = true
                    manager.stopping()
                    try { MonitorStopProtocol.finish(replies.tryReceive().isSuccess,
                        write = { monitorWrite(it) }, prompt = { replies.receive(); Unit }) }
                    catch (e: TimeoutCancellationException) { throw IOException("TIMEOUT STOP: 監視停止の > 未復帰。Socket破棄・再初期化", e) }
                    val reason = monitorFailure ?: if (manualStop) "手動切断" else if (live.expired(SystemClock.elapsedRealtimeNanos())) "検証時間上限で停止" else "手動停止"
                    canBenchmarks.stop(SystemClock.elapsedRealtimeNanos(), reason)
                    sessionLog(id, "監視終了: $reason / > 復帰確認。Socketを再初期化")
                } catch (e: Exception) {
                    if (e !is CancellationException) canBenchmarks.error(SystemClock.elapsedRealtimeNanos())
                    canBenchmarks.stop(SystemClock.elapsedRealtimeNanos(), e.message ?: "通信異常／Socket破棄")
                    throw e
                } finally {
                    synchronized(lock) { if (id == session) {
                        canBenchmarks.stop(SystemClock.elapsedRealtimeNanos(), monitorFailure ?: "通信異常／Socket破棄")
                        monitoring = false
                        canBenchmarks.disconnected(SystemClock.elapsedRealtimeNanos())
                    } }
                    publish(id) { fresh(it, if (manualStop) "手動切断（再接続しません）" else "監視終了／再初期化") }
                }
                publish(id) { fresh(it, reasonForLive(monitorFailure)).copy(
                    communication = CommunicationMode.CAN, communicationError = monitorFailure) }
              } catch (e: CancellationException) { throw e
              } catch (e: Exception) {
                  fault(id, e.message ?: "CAN ERROR")
                  publish(id) { fresh(it, "CAN停止: ${e.message}").copy(
                      communication = CommunicationMode.CAN, communicationError = e.message ?: "CAN通信異常") }
              } finally {
                  request.stop()
                  synchronized(lock) { if (id == session) liveSession = null }
              }
              return@coroutineScope
            }
            phase(id, LinkPhase.OBD)
            val scheduler = ObdManager(registry)
            var consecutiveFailures = 0
            var attemptedRevision = -1L
            var lastFailureLog = 0L
            while (isActive && id == session) {
                if (state.value.communication != CommunicationMode.OBD || diagnosticRequested) throw ModeSwitch()
                val config = state.value
                val desired = config.timing
                if (attemptedRevision != config.timingRevision) {
                    attemptedRevision = config.timingRevision
                    val raw = command(desired.name, 3000)
                    val ok = ObdParser.adapterOk(raw, desired.name)
                    publish(id) { it.copy(appliedTiming = if (ok && it.timingRevision == config.timingRevision) desired else null,
                        settingError = if (ok) null else "${desired.name} 失敗: ${brief(raw)}") }
                    sessionLog(id, "${desired.name} → ${brief(raw)}")
                    check(ok || raw.trim() == "?") { "AT timing: ${brief(raw)}" }
                    synchronized(lock) { if (id == session) benchmarks.connected(SystemClock.elapsedRealtimeNanos()) }
                }
                val pid = synchronized(lock) {
                    if (id != session) throw CancellationException()
                    val value = _state.value
                    if (value.appliedMode != value.mode) {
                        benchmarks.connected(SystemClock.elapsedRealtimeNanos())
                        repository.obd(registry.supported)
                        _state.update { it.copy(appliedMode = it.mode, speedKmh = null, coolantC = null) }
                    }
                    scheduler.next(SystemClock.elapsedRealtimeNanos(), value.mode)
                }
                if (pid == null) {
                    check(registry.supported.isNotEmpty() && config.mode != PollingMode.RPM_ONLY) { "対象PID未対応" }
                    delay(20)
                    continue
                }
                val sent = SystemClock.elapsedRealtimeNanos()
                val raw = command(pid.command, 3000)
                val received = receivedNs
                scheduler.completed(received - sent)
                val decoded = decodedPid
                val valid = decoded != null
                if (!valid) {
                    if (raw.contains("NO DATA", true)) registry.supported.remove(pid)
                    fault(id, if (raw.contains("NO DATA", true)) "NO DATA ${pid.command}" else "PARSE ${pid.command}")
                }
                synchronized(lock) { if (id == session) {
                    repository.put(pid.signal, decoded, received)
                    if (valid) lastPid[pid] = received else lastPid.remove(pid)
                } }
                consecutiveFailures = if (valid) 0 else consecutiveFailures + 1
                if (consecutiveFailures >= 5) throw IOException("PID連続取得失敗（5回）")
                publish(id) {
                    it.copy(connected = valid, rpm = if (pid == Pid.RPM) decoded?.toFloat() else it.rpm,
                        speedKmh = if (pid == Pid.SPEED) decoded?.toInt() else it.speedKmh,
                        coolantC = if (pid == Pid.COOLANT) decoded?.toInt() else it.coolantC,
                        status = if (valid) "データ取得中" else "${pid.command}: ${ObdParser.failureReason(raw)}")
                }
                if (!valid && SystemClock.elapsedRealtimeNanos() - lastFailureLog >= 1_000_000_000L) {
                    lastFailureLog = SystemClock.elapsedRealtimeNanos()
                    sessionLog(id, "${pid.command} → ${brief(raw)}（連続エラーのログは最大1回/秒）")
                }
            }
        } finally {
            // Closing first interrupts blocking read/write; cancellation alone cannot.
            val closeStart = SystemClock.elapsedRealtimeNanos()
            BluetoothRecovery.retire(reader) { local.close() }
            sessionLog(id, "Socket終了・Reader終了 ${(SystemClock.elapsedRealtimeNanos() - closeStart) / 1_000_000}ms")

            replies.cancel()
            synchronized(lock) { transport.detach(local); if (id == session) lastPid.clear() }
        }
    }

    private suspend fun readPrompts(input: InputStream, replies: Channel<Reply>, id: Int, filterIds: Set<Int>) {
        val bytes = ByteArray(256)
        val framer = ElmFramer()
        try {
            while (currentCoroutineContext().isActive) {
                val count = input.read(bytes)
                if (monitoring && id == session) watchdog.lastRead = SystemClock.elapsedRealtimeNanos()
                if (count < 0) throw IOException("Bluetooth接続が切断されました")
                for (i in 0 until count) {
                    if (!BluetoothRecovery.accepts(session, id)) return
                    val char = (bytes[i].toInt() and 0xFF).toChar()
                    val text = framer.feed(char, monitoring) ?: continue
                    if (char == '>') {
                        if (monitoring && !stoppingMonitor && !manualStop && state.value.communication == CommunicationMode.CAN) {
                            val promptRaw = text.toString()
                            canBenchmarks.rawRow(SystemClock.elapsedRealtimeNanos(), promptRaw, null)
                            sessionLog(id, "CAN終端 RAW=$promptRaw >")
                            MonitorLine.error(promptRaw, false)?.let {
                                if (monitorFailure == null) canBenchmarks.error(SystemClock.elapsedRealtimeNanos())
                                monitorFailure = it
                                canBenchmarks.experimentInfo = canBenchmarks.experimentInfo.copy(atma = it)
                            }
                            if (monitorFailure == null) monitorFailure = "ATMA終了: ${brief(text.toString())}"
                            if (monitorFailure?.startsWith("ATMA終了") == true) canBenchmarks.error(SystemClock.elapsedRealtimeNanos())
                            publish(id) { it.copy(communicationError = monitorFailure) }
                        }
                        if (!replies.trySend(Reply(text, SystemClock.elapsedRealtimeNanos())).isSuccess) throw IOException("STALLED QUEUE: prompt overflow")
                    } else if (monitoring && (char == '\r' || char == '\n')) {
                        val line = text.toString().trim()
                        if (line.isNotEmpty()) {
                            val now = SystemClock.elapsedRealtimeNanos()
                            val failure = MonitorLine.error(line, stoppingMonitor)
                            if (failure != null) {
                                canBenchmarks.rawRow(now, line, null)
                                sessionLog(id, "CAN異常 RAW=$line / $failure")
                                publish(id) { it.copy(communicationError = failure) }
                                if (monitorFailure == null) canBenchmarks.error(now)
                                monitorFailure = failure
                                canBenchmarks.experimentInfo = canBenchmarks.experimentInfo.copy(atma = failure)
                            } else if (!MonitorLine.ignored(line, stoppingMonitor)) {
                                val frame = CanFrameParser.parse(line, now)
                                synchronized(lock) { if (id == session) {
                                    canBenchmarks.rawRow(now, line, frame)
                                    if (frame != null && frame.id !in filterIds) {
                                        monitorFailure = "CAN FILTER: unexpected ID ${frame.id.toString(16)}"
                                        canBenchmarks.error(now)
                                    } else if (frame != null && CanSignals.decode(frame) { key, value -> repository.put(key,value,now) }) {
                                        watchdog.lastFrame = now
                                        canBenchmarks.record(frame)
                                        if (frame.id == 0x201) hudReception.received(now)
                                    } else {
                                        canBenchmarks.invalid(now)
                                        stats = stats.copy(parseErrors = stats.parseErrors + 1)
                                    }
                                } }
                            }
                        }
                    }
                }
                if (!monitoring && id == session) partialReply = framer.partial()
            }
        } catch (e: Exception) {
            if (monitoring && id == session && e !is CancellationException) {
                monitorFailure = "CAN受信失敗: ${e.message}"
                publish(id) { it.copy(communicationError = monitorFailure, bluetoothConnected = false) }
                canBenchmarks.error(SystemClock.elapsedRealtimeNanos())
            }
            replies.close(IOException("READ: ${e.message}", e))
        } finally { replies.close() }
    }

    private fun reasonForLive(failure: String?) = failure?.let { "CAN停止: $it" } ?: "CAN監視停止（自動再開しません）"
    private fun brief(raw: String) = raw.replace('\r', ' ').replace('\n', ' ').trim().take(100).ifEmpty { "(空応答)" }
    fun close() {
        if (!monitoring) { stopCurrent(); scope.cancel(); return }
        // Keep the owner alive only long enough to restore the prompt and retire the reader.
        stopCanLive()
        val retiring = operation
        scope.launch {
            try { withTimeout(7500) { retiring?.join() } }
            finally { stopCurrent(); scope.cancel() }
        }
    }
}

/** Clears live telemetry and adapter acknowledgements, retaining user choices and completed results. */
fun DashboardState.resetConnection(view: BenchmarkView = BenchmarkView()) = DashboardState(
    link = link, devices = devices, logs = logs, mode = mode, timing = timing, benchmark = view,
    communication = communication, diagnostic = diagnostic.copy(ecuVerified = false),
    can = can.copy(latest = null, values = null, raw = emptyList()))

package dev.aw.cardashboard

import java.time.Instant
import kotlin.math.ceil
import kotlin.math.sqrt

data class CanStats(val seconds: Double = 0.0, val frames: Long = 0, val invalid: Long = 0,
    val errors: Long = 0, val hz: Double = 0.0, val rpmChangedHz: Double = 0.0,
    val latestMs: Double? = null, val meanMs: Double? = null, val minMs: Double? = null,
    val maxMs: Double? = null, val p95Ms: Double? = null, val stddevMs: Double? = null, val counts: Map<Int,Long> = emptyMap(),
    val traffic: CanTraffic = CanTraffic()) {
    val allHz get() = if (seconds > 0) traffic.received / seconds else 0.0
    val rpmHz get() = if (traffic.filter == null && counts.isEmpty()) hz
        else if (seconds > 0) (counts[0x201] ?: 0L) / seconds else 0.0
}
data class CanResult(val date: String, val stats: CanStats, val reason: String, val info: ExperimentInfo = ExperimentInfo(),
    val rows: List<RawCanRow> = emptyList(), val dropped: Long = 0) {
    fun rawCsv() = "received_monotonic_ns,can_id,dlc,Data0,Data1,Data2,Data3,Data4,Data5,Data6,Data7,raw,parsed\r\n" +
        rows.joinToString("\r\n") { csvCells(it.cells()) } + "\r\n"
    fun csv() = "date,communication,can_id,duration_s,frames,arrival_hz,rpm_changed_hz,mean_interval_ms,p95_interval_ms,max_interval_ms,invalid,errors,reason,elm,protocol,ATCSM1,filter,ATMA,raw_dropped,profile,requested,cf,cm,allowed_count,total_rx,all_hz,rpm_hz,excluded,violations,rx_bytes,buffer_full\r\n" +
        listOf(date, "CAN", stats.counts.keys.joinToString("+") { "0x%03X".format(it) }, stats.seconds, stats.frames, stats.hz, stats.rpmChangedHz,
            stats.meanMs, stats.p95Ms, stats.maxMs, stats.invalid, stats.errors, reason, info.elm, info.protocol, info.silent, info.filter, info.atma, dropped,
            stats.traffic.filter?.label,stats.traffic.filter?.ids?.idList(),stats.traffic.filter?.pattern?.canHex(),
            stats.traffic.filter?.mask?.canHex(),stats.traffic.filter?.capacity,stats.traffic.received,stats.allHz,
            stats.rpmHz,stats.traffic.discarded,stats.traffic.violations,stats.traffic.bytes,stats.traffic.bufferFull)
            .joinToString(",") { "\"${it.toString().replace("\"", "\"\"")}\"" } + "\r\n"
}
data class CanView(val live: CanStats = CanStats(), val running: Boolean = false,
    val result: CanResult? = null, val latest: CanFrame? = null, val values: Rx8CanValues? = null,
    val raw: List<String> = emptyList(), val previous: CanStats? = null) {
    val summary get() = if (live.traffic.filter != null || live.seconds > 0) live else previous ?: result?.stats ?: CanStats()
}

/** Fixed histogram (1 ms bins, overflow at 60s), O(1) receive cost and bounded memory. */
private class CanAccumulator(val start: Long, val filter: CanFilter) {
    private val counters = filter.ids.associateWith { IdCounter() }.toMutableMap()
    var bytes = 0L
    var bufferFull = 0L
    fun reject(frame: CanFrame, route: FrameRoute) {
        counters.getOrPut(frame.id) { IdCounter() }.receive(frame,route)
    }
    fun invalid(id: Int?) {
        invalid++
        if (id != null && id in filter.ids) counters.getValue(id).invalid()
    }
    val counts = mutableMapOf<Int, Long>()
    var frames = 0L; var invalid = 0L; var errors = 0L; var changes = 0L
    var last: Long? = null; var rpm: Float? = null
    var latest: Double? = null; var min: Double? = null; var max: Double? = null
    var sum = 0.0; var square = 0.0
    val histogram = LongArray(60001)
    fun record(f: CanFrame, value: Float?) {
        counters.getOrPut(f.id) { IdCounter() }.receive(f,FrameRoute.SIGNALS)
        counts[f.id] = (counts[f.id] ?: 0L) + 1
        last?.let {
            val ms = (f.receivedNs - it).coerceAtLeast(0) / 1e6
            latest = ms; min = minOf(min ?: ms, ms); max = maxOf(max ?: ms, ms)
            sum += ms; square += ms * ms; histogram[ceil(ms).toInt().coerceIn(0, 60000)]++
        }
        if (rpm != null && value != null && rpm != value) changes++
        if (value != null) rpm = value
        frames++; last = f.receivedNs
    }
    fun stats(now: Long): CanStats {
        val seconds = (now - start).coerceAtLeast(0) / 1e9
        val n = frames - 1
        val mean = if (n > 0) sum / n else null
        var p95: Double? = null
        if (n > 0) {
            var count = 0L
            val rank = ceil(n * .95).toLong()
            for (i in histogram.indices) { count += histogram[i]; if (count >= rank) { p95 = i.toDouble(); break } }
        }
        return CanStats(seconds, frames, invalid, errors, if (seconds > 0) frames / seconds else 0.0,
            if (seconds > 0) changes / seconds else 0.0, latest, mean, min, max, p95,
            mean?.let { sqrt((square / n - it * it).coerceAtLeast(0.0)) }, counts.toMap(),
            CanTraffic(filter,counters.mapValues { (id,counter) -> counter.snapshot(now,seconds,id) },bytes,bufferFull))
    }
}

class CanBenchmarkManager {
    @Volatile var experimentInfo = ExperimentInfo()
    private var durationNs = 30_000_000_000L
    private val rows = ArrayList<RawCanRow>()
    private var dropped = 0L
    @Synchronized fun rawRow(now: Long, text: String, frame: CanFrame?) {
        if (eligible(now) == null) return
        if (rows.size < 10000) rows.add(RawCanRow(now, text.take(256), frame)) else dropped++
    }
    private var previous: CanStats? = null
    private var live: CanAccumulator? = null
    private var run: CanAccumulator? = null
    private var date = ""
    private var result: CanResult? = null
    private var latest: CanFrame? = null
    private var values: Rx8CanValues? = null
    private val raw = ArrayDeque<String>()
    private val decoder = Rx8CanDecoder()
    @Synchronized fun connected(now: Long, filter: CanFilter = CanFilter.ENGINE) { previous = null; live = CanAccumulator(now,filter); latest = null; values = null; raw.clear() }
    @Synchronized fun start(now: Long, duration: Long = 30_000_000_000L) { if (live != null && run == null) {
        durationNs = duration; rows.clear(); dropped = 0; run = CanAccumulator(now,requireNotNull(live).filter); date = Instant.now().toString()
    } }
    private fun eligible(now: Long) = run?.takeIf { now >= it.start && now <= it.start + durationNs }
    @Synchronized fun record(frame: CanFrame) {
        if (frame.id !in 0..0x7ff) return
        val engine = if (frame.id == 0x201) decoder.decode(frame) else null
        if (engine != null) { latest = frame; values = engine }
        raw.addLast("${frame.receivedNs} ${frame.id.toString(16)} [${frame.data.size}] ${frame.hex}")
        while (raw.size > 35) raw.removeFirst()
        live?.record(frame, engine?.rpm); eligible(frame.receivedNs)?.record(frame, engine?.rpm)
    }
    @Synchronized fun invalid(now: Long, id: Int? = null) {
        live?.invalid(id)
        eligible(now)?.invalid(id)
    }
    @Synchronized fun bytes(now: Long, count: Int) {
        live?.let { it.bytes += count }
        eligible(now)?.let { it.bytes += count }
    }
    @Synchronized fun adapterError(now: Long, message: String) {
        if (message.contains("BUFFER FULL",true)) {
            live?.let { it.bufferFull++ }
            eligible(now)?.let { it.bufferFull++ }
        }
        error(now)
    }

    /** Caller holds the controller lock. Only selected, validated frames refresh the watchdog. */
    @Synchronized fun ingest(line: String, now: Long, repository: VehicleDataRepository): FrameRoute {
        val current = checkNotNull(live)
        val filter = current.filter
        val frame = CanFrameParser.parse(line,now)
        rawRow(now,line,frame)
        if (frame != null && frame.id !in filter.ids) {
            val route = if (filter.accepts(frame.id)) FrameRoute.EXCLUDED else FrameRoute.FILTER_FAULT
            current.reject(frame,route)
            eligible(now)?.reject(frame,route)
            if (route == FrameRoute.FILTER_FAULT) error(now)
            return route
        }
        if (frame == null || !CanSignals.decode(frame) { key,value -> repository.put(key,value,now) }) {
            val id = frame?.id ?: line.trimStart().take(3).takeIf { it.length == 3 }?.toIntOrNull(16)
            if (id != null && id in filter.ids) CanSignals.invalidate(id,now,repository)
            invalid(now,id)
            return FrameRoute.MALFORMED
        }
        record(frame)
        return if (frame.id == 0x201) FrameRoute.ENGINE else FrameRoute.SIGNALS
    }
    @Synchronized fun error(now: Long) { live?.let { it.errors++ }; run?.let { it.errors++ } }
    @Synchronized fun stop(now: Long, reason: String = "手動停止") {
        run?.let { result = CanResult(date, it.stats(minOf(now, it.start + durationNs)), reason, experimentInfo, rows.toList(), dropped) }; run = null
    }
    @Synchronized fun disconnected(now: Long) {
        live?.let { previous = it.stats(now) }
        stop(now, "監視終了／通信切断")
        live = null; latest = null; values = null; raw.clear()
    }
    @Synchronized fun snapshot(now: Long): CanView {
        run?.let { if (durationNs != CanExperiment.DURATION_NS && now >= it.start + durationNs) stop(it.start + durationNs, "${durationNs / 1_000_000_000}秒完了") }
        return CanView(live?.stats(now) ?: CanStats(), run != null, result, latest, values, raw.toList(), previous)
    }
}

package dev.aw.cardashboard

enum class FrameRoute { ENGINE, SIGNALS, EXCLUDED, MALFORMED, FILTER_FAULT }

data class IdStats(
    val latest: CanFrame?, val valid: Long, val discarded: Long, val violations: Long,
    val malformed: Long, val lastNs: Long?, val periodMs: Double?, val maxGapMs: Double?,
    val hz: Double, val state: Validity
) {
    val received get() = valid + discarded + violations
}

data class CanTraffic(
    val filter: CanFilter? = null, val byId: Map<Int,IdStats> = emptyMap(),
    val bytes: Long = 0, val bufferFull: Long = 0
) {
    val observed get() = byId.filterValues { it.received > 0 }.keys
    val discarded = byId.values.sumOf { it.discarded }
    val violations = byId.values.sumOf { it.violations }
    val received = byId.values.sumOf { it.received }
}

/** Only one latest accepted frame per ID. Malformed lines never advance a valid timestamp. */
internal class IdCounter {
    private var latest: CanFrame? = null
    private var lastNs: Long? = null
    private var period: Long? = null
    private var maxGap: Long? = null
    private var valid = 0L
    private var discarded = 0L
    private var violations = 0L
    private var malformed = 0L
    private var damaged = false

    fun invalid() { malformed++; damaged = true }
    fun receive(frame: CanFrame, route: FrameRoute) {
        lastNs?.let {
            period = (frame.receivedNs - it).coerceAtLeast(0)
            maxGap = maxOf(maxGap ?: 0, frame.receivedNs - it)
        }
        lastNs = frame.receivedNs
        damaged = false
        when (route) {
            FrameRoute.EXCLUDED -> discarded++
            FrameRoute.FILTER_FAULT -> violations++
            FrameRoute.ENGINE, FrameRoute.SIGNALS -> { valid++; latest = frame }
            FrameRoute.MALFORMED -> error("Use invalid()")
        }
    }
    fun snapshot(now: Long, seconds: Double, id: Int): IdStats {
        val last = lastNs
        val ttl = CanSignals.ttlMs[id] ?: 0L
        val state = when {
            violations > 0 -> Validity.ERROR
            discarded > 0 -> Validity.EXCLUDED
            damaged -> Validity.DECODE_ERROR
            last == null -> Validity.WAITING
            now - last !in 0 until ttl * 1_000_000 -> Validity.STALE
            else -> Validity.LIVE
        }
        return IdStats(latest,valid,discarded,violations,malformed,last,period?.div(1e6),maxGap?.div(1e6),
            if (seconds > 0) (valid+discarded+violations)/seconds else 0.0,state)
    }
}

fun DashboardState.summaryCsv(): String {
    val s = can.summary
    val t = s.traffic
    val f = t.filter
    val columns = "phase,seconds,retries,timeouts,stalls,parse_errors,valid,invalid,can_id,count,hz," +
        "profile,requested,cf,cm,allowed_count,observed,monitor_s,total_rx,all_hz,rpm_hz,rx_bytes,buffer_full," +
        "last_ns,period_ms,max_gap_ms,id_errors,id_discarded,id_violations,id_valid,state,frame_loss"
    val ids = t.byId.keys.sorted().ifEmpty { listOf(-1) }
    return columns + "\r\n" + ids.joinToString("\r\n") { id ->
        val row = t.byId[id]
        csvCells(listOf(link.phase,link.elapsedSec,link.retries,link.timeouts,link.stalls,link.parseErrors,
            s.frames,s.invalid,if(id<0) "" else id.canHex(),row?.received,row?.hz,f?.label,
            f?.ids?.idList(),f?.pattern?.canHex(),f?.mask?.canHex(),f?.capacity,t.observed.idList(),
            s.seconds,t.received,s.allHz,s.rpmHz,t.bytes,t.bufferFull,row?.lastNs,row?.periodMs,
            row?.maxGapMs,row?.malformed,row?.discarded,row?.violations,row?.valid,row?.state,"unknown"))
    }
}

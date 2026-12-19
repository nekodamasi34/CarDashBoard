package dev.aw.cardashboard

enum class Validity { LIVE, WAITING, STALE, UNSUPPORTED, EXCLUDED, DECODE_ERROR, ERROR, OFFLINE, DEMO }
enum class Source { OBD2, CAN, DEMO }

data class Reading(val value: Double?, val source: Source, val code: String, val ns: Long?,
    val ageMs: Long?, val hz: Double?, val status: Validity) {
    val verification get() = when(source) {
        Source.CAN -> "未検証・参考"
        Source.OBD2 -> "標準PID"
        Source.DEMO -> "模擬"
    }
}

data class VehicleData(val readings: Map<Signal, Reading> = emptyMap(), val gear: Int? = null) {
    operator fun get(key: Signal) = readings[key]?.value
}

/** Single owner under the controller lock. No unbounded sample history. */
class VehicleDataRepository {
    private data class Sample(val value: Double, val ns: Long, val hz: Double?)
    private val samples = mutableMapOf<Signal, Sample>()
    private val errors = mutableSetOf<Signal>()
    private var codes = emptyMap<Signal,String>()
    private var source = Source.OBD2
    private var estimator = GearEstimator()
    fun configure(config: DriveConfig) { estimator = GearEstimator(config) }
    fun reset(next: Source, active: Map<Signal,String> = emptyMap()) {
        samples.clear()
        errors.clear()
        estimator.clear()
        source = next
        codes = active
    }
    fun obd(pids: Set<Pid>) = reset(Source.OBD2,pids.associate { it.signal to it.command })
    fun can(filter: CanFilter) = reset(Source.CAN, CanSignals.definitions.filter { it.id in filter.ids }
        .associate { it.key to "0x%03X".format(it.id) })
    fun put(key: Signal, value: Double?, ns: Long) {
        val old = samples[key]
        if (old != null && ns < old.ns) return
        if (value == null) {
            errors.add(key)
        } else {
            errors.remove(key)
            val hz = old?.takeIf { ns > it.ns }?.let { 1e9 / (ns - it.ns) }
            samples[key] = Sample(value, ns, hz)
        }
    }
    fun snapshot(now: Long, online: Boolean, failed: Boolean): VehicleData {
        val rows = Signal.entries.associateWith { key ->
            val sample = samples[key]
            val age = sample?.let { (now - it.ns) / 1_000_000 }
            val status = when {
                failed -> Validity.ERROR
                !online -> Validity.OFFLINE
                key in errors -> if (source == Source.CAN) Validity.DECODE_ERROR else Validity.ERROR
                source == Source.CAN && key !in codes && key in CanSignals.codes -> Validity.EXCLUDED
                key !in codes -> Validity.UNSUPPORTED
                sample == null -> Validity.WAITING
                now < sample.ns || age!! >= key.ttlMs -> Validity.STALE
                source == Source.DEMO -> Validity.DEMO
                else -> Validity.LIVE
            }
            val valid = status == Validity.LIVE || status == Validity.DEMO
            Reading(if (valid) sample?.value else null, source, codes[key] ?: (if (source == Source.CAN) CanSignals.codes[key] else null) ?: "--",
                sample?.ns, age, if (valid) sample?.hz else null, status)
        }
        return VehicleData(rows, estimator.estimate(now, rows[Signal.RPM], rows[Signal.SPEED]))
    }
}

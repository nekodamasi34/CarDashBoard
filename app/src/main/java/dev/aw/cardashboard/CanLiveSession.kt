package dev.aw.cardashboard

/** Physical bus-analyzer evidence must be reviewed and recorded here before enabling continuous use.
 * ATCSM1 OK or ATMA reception alone is NOT evidence of no CAN transmission/ACK.
 * Record adapter/firmware, analyzer trace, ignition conditions and reviewer in the evidence field.
 */
object CanLiveSafety {
    // Reviewed records are compiled in, never restored from user preferences.
    private val records = emptyList<ListenOnlyEvidence>()
    val continuousAllowed get() = records.any { it.complete }
    fun registered(address: String, filter: CanFilter) =
        records.any { it.complete && it.address == address && it.filter == filter }
    fun verified(address: String, firmware: String, filter: CanFilter) =
        records.any { it.matches(address, firmware, filter) }
    val validationSeconds = listOf(5, 15, 30)
    fun permits(seconds: Int?, experimentalUnlimitedConsent: Boolean = false) =
        if (seconds == null) experimentalUnlimitedConsent else seconds in validationSeconds
}

/** User-owned live session, independent of benchmark capture and of Compose lifetime. */
class CanLiveSession(val limitSeconds: Int?, val experimentalUnlimitedConsent: Boolean = false,
    val officialAddress: String? = null, val filter: CanFilter = CanFilter.ENGINE) {
    val official get() = officialAddress != null
    init {
        require(if (officialAddress != null) limitSeconds == null && !experimentalUnlimitedConsent &&
            CanLiveSafety.registered(officialAddress, filter)
        else CanLiveSafety.permits(limitSeconds, experimentalUnlimitedConsent))
    }
    private val lifetime = CanReceiveLifetime(limitSeconds)
    @Volatile var requested = true
        private set
    fun started(now: Long) { check(requested); lifetime.start(now) }
    fun expired(now: Long) = lifetime.expired(now)
    fun stop() { requested = false }
    fun receiving(now: Long) = requested && lifetime.receiving(now)
}

/** Timing only; authorization remains exclusively in CanLiveSession/CanLiveSafety.
 * A null deadline never expires, including periods with no incoming frames.
 */
internal class CanReceiveLifetime(private val seconds: Int?) {
    private var startedNs: Long? = null
    fun start(now: Long) { check(startedNs == null); startedNs = now }
    fun expired(now: Long) = startedNs?.let { start ->
        seconds?.let { now - start >= it * 1_000_000_000L } ?: false
    } ?: false
    fun receiving(now: Long) = startedNs != null && !expired(now)
}

enum class CanFilter(val label: String, val ids: Set<Int>) {
    ENGINE("201", setOf(0x201)), PCM("420", setOf(0x420)),
    CLUSTER("430", setOf(0x430)), AIR("250", setOf(0x250)),
    STEERING("081", setOf(0x081)), BRAKE("292", setOf(0x292)),
    WHEELS("4B0", setOf(0x4B0)), PAIR("420 + 430", setOf(0x420, 0x430));
    val commands get() = if (this == PAIR) listOf("ATCF420", "ATCM7EF") else listOf("ATCRA$label")
}

internal data class ListenOnlyEvidence(val address: String, val firmware: String, val filter: CanFilter,
    val analyzer: String, val trace: String, val conditions: String, val reviewer: String,
    val noTx: Boolean, val noAck: Boolean) {
    val complete get() = noTx && noAck && listOf(address, firmware, analyzer, trace, conditions, reviewer).all { it.isNotBlank() }
    fun matches(device: String, version: String, selection: CanFilter) =
        complete && device == address && version == firmware && selection == filter
}

internal class CanWatchdog {
    @Volatile var lastRead = 0L
    @Volatile var lastFrame = 0L
    fun start(now: Long) { lastRead = now; lastFrame = now }
    fun error(now: Long): String? = when {
        now - lastRead >= 6_000_000_000L -> "STALLED READ"
        now - lastFrame >= 6_000_000_000L -> "STALLED PARSE: no valid CAN frame"
        else -> null
    }
}

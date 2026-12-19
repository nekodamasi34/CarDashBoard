package dev.aw.cardashboard

const val HUD_MAX_RPM = 10000f
const val HUD_REDLINE_RPM = 8500f
const val HUD_STALE_NS = 3_000_000_000L

enum class HudStatus(val label: String) {
    OFFLINE("Bluetooth未接続"), WAITING("CAN未受信"), LIVE("LIVE"),
    DEMO("DEMO · 実測ではありません"), STALE("STALE · データが古い"), ERROR("通信エラー")
}

data class HudState(
    val source: String, val status: HudStatus, val values: Rx8CanValues? = null,
    val lastUpdatedNs: Long? = null, val ageNs: Long? = null, val measuredHz: Double? = null,
    val dataFresh: Boolean = false, val staleCandidate: Boolean = false,
    val rpm: Float? = values?.rpm, val speed: Double? = values?.speedKmh,
    val pedal: Float? = values?.acceleratorPercent
)

/** Monotonic receive time only: animation frames never update telemetry or measured Hz. */
fun DashboardState.toHudState(nowNs: Long): HudState {
    if (demo) return HudState("DEMO", HudStatus.DEMO, demoHud, demoUpdatedNs,
        demoUpdatedNs?.let { (nowNs - it).coerceAtLeast(0) })
    val source = if (communication == CommunicationMode.CAN) "CAN" else "OBD2"
    if (communicationError != null || (communication == CommunicationMode.CAN && can.live.errors > 0))
        return HudState(source, HudStatus.ERROR)
    if (!bluetoothConnected) return HudState(source, HudStatus.OFFLINE)
    if (communication == CommunicationMode.OBD && vehicle.readings.isNotEmpty()) {
        val keys = listOf(Signal.RPM, Signal.SPEED, Signal.PEDAL)
        fun value(key: Signal) = vehicle.readings[key]?.let { row ->
            row.value?.takeIf { row.ns != null && nowNs - row.ns in 0 until key.ttlMs * 1_000_000 }
        }
        val status = when {
            keys.any { value(it) != null } -> HudStatus.LIVE
            keys.any { vehicle.readings[it]?.ns != null } -> HudStatus.STALE
            else -> HudStatus.WAITING
        }
        return HudState(source, status, dataFresh = status == HudStatus.LIVE,
            rpm = value(Signal.RPM)?.toFloat(), speed = value(Signal.SPEED), pedal = value(Signal.PEDAL)?.toFloat())
    }
    if (vehicle.readings[Signal.RPM]?.status == Validity.DECODE_ERROR) return HudState(source,HudStatus.ERROR)
    val frame = can.latest?.takeIf { communication == CommunicationMode.CAN }
    val rpmValue = vehicle[Signal.RPM]
    val speedValue = vehicle[Signal.SPEED]
    val pedalValue = vehicle[Signal.PEDAL]
    // Preserve Classic's last sample with the original stale banner.
    val values = if (rpmValue != null && speedValue != null && pedalValue != null)
        Rx8CanValues(rpmValue.toFloat(),speedValue,pedalValue.toFloat())
    else frame?.let { can.values ?: Rx8CanDecoder().decode(it) }
    if (frame == null || values == null) return HudState(source, HudStatus.WAITING)
    val age = (nowNs - frame.receivedNs).coerceAtLeast(0)
    val fresh = nowNs >= frame.receivedNs && age < HUD_STALE_NS
    val stale = nowNs < frame.receivedNs || hudDisplayStale == true || age >= HUD_STALE_NS + HUD_STALE_DELAY_NS
    return HudState("CAN", if (stale) HudStatus.STALE else HudStatus.LIVE,
        values, frame.receivedNs, age, can.live.rpmHz, fresh, !fresh && !stale)
}

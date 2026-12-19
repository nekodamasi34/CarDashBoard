package dev.aw.cardashboard

import kotlin.math.sin

/** A synthetic drive cycle. Never called from a Bluetooth session. */
object DemoTelemetry {
    private val gears = listOf(1,2,3,4,5,6,5,4,3,2)
    private val speeds = listOf(18.0,36.0,53.0,71.0,87.0,104.0,113.0,96.0,73.0,48.0,18.0)
    val codes = listOf(Signal.RPM,Signal.SPEED,Signal.PEDAL,Signal.COOLANT,Signal.IAT,Signal.VOLT,
        Signal.FUEL,Signal.LOAD,Signal.OIL,Signal.THROTTLE).associateWith { "SIM" }

    fun update(repo: VehicleDataRepository, config: DriveConfig, seconds: Double, now: Long): Rx8CanValues {
        val step = (seconds / 6) % gears.size
        val i = step.toInt()
        val fraction = step - i
        val speed = speeds[i] + fraction * (speeds[i+1]-speeds[i])
        val shift = (fraction * 12).coerceAtMost(1.0)
        val previous = config.ratio(gears[(i + gears.lastIndex) % gears.size])
        val rpm = speed * (previous + shift * (config.ratio(gears[i])-previous))
        val pedal = 39 + 26 * sin(seconds * .71) + 8 * sin(seconds * 1.6)
        repo.put(Signal.RPM,rpm,now)
        repo.put(Signal.SPEED,speed,now)
        repo.put(Signal.PEDAL,pedal,now)
        repo.put(Signal.COOLANT,88 + 4*sin(seconds*.1),now)
        repo.put(Signal.IAT,30 + 6*sin(seconds*.17),now)
        repo.put(Signal.VOLT,13.9 + .35*sin(seconds*.43),now)
        repo.put(Signal.FUEL,86 - (seconds/6)%70,now)
        repo.put(Signal.LOAD,50 + 33*sin(seconds*.57),now)
        repo.put(Signal.OIL,96 + 9*sin(seconds*.053),now)
        repo.put(Signal.THROTTLE,8 + .84*pedal + 4*sin(seconds*.91),now)
        return Rx8CanValues(rpm.toFloat(),speed,pedal.toFloat())
    }
}

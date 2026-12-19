package dev.aw.cardashboard

import kotlin.math.PI
import kotlin.math.abs

data class DriveConfig(val gears: List<Double> = listOf(3.760,2.269,1.539,1.187,1.0,.843),
    val finalDrive: Double = 4.444, val tire: String = "225/45R18",
    val correction: Double = 1.0, val tolerance: Double = .055) {
    private val sizes = requireNotNull(Regex("(\\d{3})/(\\d{2})R(\\d{2})").matchEntire(tire))
        .groupValues.drop(1).map { it.toInt() }
    init {
        require(gears.size == 6 && gears.all { it in .2..8.0 } && gears.zipWithNext().all { it.first > it.second })
        require(finalDrive in 1.0..8.0 && correction in .8..1.2 && tolerance in .01.. .075)
        require(sizes[0] in 125..395 && sizes[1] in 20..85 && sizes[2] in 12..24)
    }
    private val circumference = PI * (sizes[2]*25.4 + sizes[0]*sizes[1]*.02) / 1000
    fun ratio(gear: Int) = gears[gear-1] * finalDrive * 1000 / (60 * circumference) * correction
    fun calibrate(gear: Int, rpm: Double, speed: Double): DriveConfig {
        require(gear in 1..6 && speed >= 15 && rpm > 0)
        return copy(correction = correction * rpm / speed / ratio(gear))
    }
    fun encode() = listOf(gears.joinToString(","),finalDrive,tire,correction,tolerance).joinToString("|")
    companion object {
        fun parse(text: String): DriveConfig {
            val parts = text.split('|')
            require(parts.size == 5)
            return DriveConfig(parts[0].split(',').map { it.trim().toDouble() },parts[1].toDouble(),
                parts[2].uppercase(),parts[3].toDouble(),parts[4].toDouble())
        }
    }
}

class GearEstimator(private val config: DriveConfig = DriveConfig()) {
    private var candidate: Int? = null
    private var stable: Int? = null
    private var since = 0L
    private var lastPair = 0L
    fun clear(): Int? { candidate = null; stable = null; return null }
    fun estimate(now: Long, rpm: Reading?, speed: Reading?): Int? {
        val r = rpm?.value ?: return clear()
        val s = speed?.value ?: return clear()
        val a = rpm.ns ?: return clear()
        val b = speed.ns ?: return clear()
        if (rpm.source != speed.source || r < 700 || s < 12 ||
            now - minOf(a,b) !in 0..850_000_000L || abs(a-b) > 350_000_000L) return clear()
        val pair = minOf(a,b)
        if (pair - lastPair > 850_000_000L || pair < lastPair) clear()
        lastPair = pair
        val match = (1..6).singleOrNull { gear ->
            abs(r / s / config.ratio(gear) - 1) <= config.tolerance + if (stable == gear) .012 else 0.0
        } ?: return clear()
        if (match != candidate) { candidate = match; stable = null; since = pair }
        if (pair - since >= 350_000_000L) stable = match
        return stable
    }
}

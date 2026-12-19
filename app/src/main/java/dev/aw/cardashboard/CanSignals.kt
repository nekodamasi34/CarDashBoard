package dev.aw.cardashboard

/** Zero-based byte offsets, big endian words, bit 0 = LSB. See CAN_SIGNALS.md. */
data class CanSignal(val key: Signal, val id: Int, val byte: Int, val width: Int = 8,
    val scale: Double = 1.0, val offset: Double = 0.0, val bit: Int = 0,
    val signed: Boolean = false, val source: String = "opendbc") {
    val dlc = if (id == 0x420 || id == 0x430) 7..8 else 8..8
    fun read(data: List<Int>): Double {
        val raw = when (width) {
            1 -> data[byte] shr bit and 1
            16 -> (data[byte] * 256 + data[byte+1]).let { if (signed) it.toShort().toInt() else it }
            else -> data[byte]
        }
        val value = raw * scale + offset
        return when (key) {
            Signal.PEDAL -> value.coerceIn(0.0,100.0)
            Signal.SPEED -> value.coerceAtLeast(0.0)
            else -> value
        }
    }
}

object CanSignals {
    val definitions = listOf(
        CanSignal(Signal.RPM,0x201,0,16,.25), CanSignal(Signal.SPEED,0x201,4,16,.01,-100.0),
        CanSignal(Signal.PEDAL,0x201,6,8,.5), CanSignal(Signal.COOLANT,0x420,0,offset=-40.0),
        CanSignal(Signal.CEL,0x420,5,1,bit=6,source="Antipixel"),
        CanSignal(Signal.OIL_PRESSURE,0x420,4,1,source="Antipixel"),
        CanSignal(Signal.OIL_LEVEL,0x420,6,1,bit=7,source="Antipixel"),
        CanSignal(Signal.FUEL,0x430,0,scale=100.0/255),
        CanSignal(Signal.IAT,0x250,3,offset=-40.0), CanSignal(Signal.RAW,0x250,2),
        CanSignal(Signal.FILTERED,0x250,6), CanSignal(Signal.STEER,0x081,2,16,signed=true),
        CanSignal(Signal.BRAKE,0x292,5,1,bit=3), CanSignal(Signal.PARK,0x292,4,1,bit=6)
    ) + listOf(Signal.FL,Signal.FR,Signal.RL,Signal.RR).mapIndexed { i,key ->
        CanSignal(key,0x4B0,2*i,16,.01,-100.0)
    }
    private val groups = definitions.groupBy { it.id }
    val ttlMs = groups.mapValues { (_, signals) -> signals.minOf { it.key.ttlMs } }
    val codes = definitions.associate { it.key to "0x${it.id.canHex()}" }
    fun invalidate(id: Int, now: Long, repository: VehicleDataRepository) {
        groups[id]?.forEach { repository.put(it.key,null,now) }
    }
    fun decode(frame: CanFrame, accept: (Signal,Double) -> Unit): Boolean {
        val group = groups[frame.id] ?: return false
        if (frame.data.size !in group.first().dlc || frame.data.any { it !in 0..255 }) return false
        for (definition in group) accept(definition.key, definition.read(frame.data))
        return true
    }
}

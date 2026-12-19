package dev.aw.cardashboard

import java.util.Locale

fun Int.canHex() = "%03X".format(Locale.ROOT, this)
fun Collection<Int>.idList() = sorted().joinToString(" + ") { it.canHex() }

/** One immutable software selection and the most selective single 11-bit ELM mask covering it. */
class CanFilter private constructor(val name: String, val label: String, selected: Set<Int>) {
    val ids: Set<Int> = java.util.Collections.unmodifiableSet(selected.toSortedSet())
    private val first = ids.first()
    val mask = ids.fold(0x7FF) { bits, id -> bits and (id xor first).inv() }
    val pattern = first and mask
    val capacity = 1 shl (11 - Integer.bitCount(mask))
    val enabled = capacity <= MAX_ACCEPTED
    fun accepts(id: Int) = id in 0..0x7FF && id and mask == pattern
    val commands get(): List<String> {
        check(enabled)
        return if (ids.size == 1) listOf("ATCRA${first.canHex()}")
            else listOf("ATCF${pattern.canHex()}", "ATCM${mask.canHex()}")
    }
    val description = "$label · ${ids.idList()}\nCF ${pattern.canHex()} / CM ${mask.canHex()} · 許容 $capacity ID" +
        when {
            !enabled -> " · 帯域保護のため選択不可（上限 $MAX_ACCEPTED）"
            capacity > ids.size -> "\n対象外も最大 ${capacity-ids.size} ID 通過。帯域未検証・隔離ベンチ限定"
            else -> " · VP11 未検証"
        }

    override fun equals(other: Any?) = other is CanFilter && name == other.name && ids == other.ids
    override fun hashCode() = 31 * name.hashCode() + ids.hashCode()

    companion object {
        // Engineering limit, not a verified VP11 throughput specification.
        const val MAX_ACCEPTED = 64
        val supported = CanSignals.definitions.map { it.id }.distinct()
        val ENGINE = CanFilter("ENGINE","Engine",setOf(0x201))
        val PAIR = CanFilter("PAIR","Vehicle Status",setOf(0x420,0x430))
        val EXTENDED = CanFilter("EXTENDED","Extended",setOf(0x201,0x420,0x430,0x250))
        val presets = listOf(ENGINE,PAIR,EXTENDED)
        fun custom(ids: Set<Int>): CanFilter {
            require(ids.isNotEmpty() && ids.all { it in supported })
            return CanFilter("CUSTOM","Custom",ids)
        }
        fun restore(name: String?, saved: String?): CanFilter {
            presets.firstOrNull { it.name == name }?.let { return it }
            val old = mapOf("PCM" to 0x420,"CLUSTER" to 0x430,"AIR" to 0x250,
                "STEERING" to 0x081,"BRAKE" to 0x292,"WHEELS" to 0x4B0)
            old[name]?.let { return custom(setOf(it)) }
            if (name == "CUSTOM") return runCatching {
                custom(requireNotNull(saved).split(',').map { it.toInt(16) }.toSet()).also { require(it.enabled) }
            }.getOrDefault(ENGINE)
            return ENGINE
        }
    }
}

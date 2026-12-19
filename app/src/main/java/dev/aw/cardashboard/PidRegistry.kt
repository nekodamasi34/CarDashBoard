package dev.aw.cardashboard

enum class Signal(val title: String, val unit: String, val ttlMs: Long = 6000) {
    RPM("RPM","rpm",3000), SPEED("車速","km/h",3000), COOLANT("水温","°C"),
    PEDAL("アクセル","%",3000), THROTTLE("スロットル","%",3000),
    LOAD("負荷","%"), MAF("吸入空気量","g/s"), ADVANCE("点火時期","°"),
    IAT("吸気温","°C",15000), FUEL("燃料","%",15000), VOLT("ECU","V",15000),
    OIL("油温","°C",15000), SHORT("短期補正 B1","%",15000), LONG("長期補正 B1","%",15000),
    STEER("操舵角","°"), BRAKE("ブレーキ","bit"), PARK("パーキング","bit"),
    CEL("CEL","bit"), OIL_PRESSURE("油圧表示","bit"), OIL_LEVEL("油量表示","bit"),
    RAW("ペダル生値","raw"), FILTERED("ペダル処理値","raw"),
    FL("左前輪","km/h"), FR("右前輪","km/h"), RL("左後輪","km/h"), RR("右後輪","km/h")
}

enum class Pid(val command: String, val intervalMs: Long, val priority: Int,
    val bytes: Int = 1, val factor: Double = 1.0, val bias: Double = 0.0) {
    RPM("010C",0,4,2,.25), SPEED("010D",250,4),
    PEDAL("0149",400,3,1,100.0/255), THROTTLE("0111",400,3,1,100.0/255),
    COOLANT("0105",1000,2,1,1.0,-40.0), LOAD("0104",1200,2,1,100.0/255),
    MAF("0110",1200,2,2,.01), ADVANCE("010E",1200,2,1,.5,-64.0),
    VOLT("0142",4000,1,2,.001), IAT("010F",4000,1,1,1.0,-40.0),
    FUEL("012F",5000,1,1,100.0/255), OIL("015C",5000,1,1,1.0,-40.0),
    SHORT("0106",4000,1,1,100.0/128,-100.0), LONG("0107",4000,1,1,100.0/128,-100.0);

    val code = command.takeLast(2)
    val number = code.toInt(16)
    val signal = Signal.valueOf(name)
    fun decode(raw: String) = ObdParser.payload(raw, code, bytes)?.let {
        it.fold(0) { n, b -> n * 256 + b } * factor + bias
    }
}

class PidRegistry {
    val supported = mutableSetOf<Pid>()
    fun page(base: Int, raw: String): Boolean {
        val map = requireNotNull(ObdParser.payload(raw, "%02X".format(base), 4)) { "PARSE PID bitmap $base" }
        for (pid in Pid.entries) {
            val index = pid.number - base - 1
            if (index in 0..31 && map[index / 8] and (128 shr (index % 8)) != 0) supported.add(pid)
        }
        return map[3] and 1 != 0
    }
    suspend fun discover(first: String, request: suspend (String) -> String) {
        if (page(0, first) && page(32, request("0120"))) page(64, request("0140"))
    }
}

/** One outstanding request. Reserve alternate slots for RPM, age overdue work to avoid starvation. */
class ObdManager(private val registry: PidRegistry) {
    private val deadlines = mutableMapOf<Pid,Long>()
    private var mode: PollingMode? = null
    private var rpmTurn = true
    var averageNs = 0L
        private set
    fun completed(duration: Long) {
        averageNs = if (averageNs == 0L) duration else (averageNs * 7 + duration) / 8
    }
    fun next(now: Long, selected: PollingMode): Pid? {
        if (mode != selected) { mode = selected; deadlines.clear(); registry.supported.forEach { deadlines[it] = now }; rpmTurn = true }
        val rpm = Pid.RPM.takeIf { it in registry.supported }
        if (selected == PollingMode.RPM_ONLY) return rpm
        if (rpmTurn && rpm != null) { rpmTurn = false; return rpm }
        val next = registry.supported.filter { it != Pid.RPM && now >= (deadlines[it] ?: now) }
            .maxByOrNull { (now - (deadlines[it] ?: now)) + it.priority * 250_000_000L }
            ?: return rpm
        rpmTurn = true
        val period = when (next) {
            Pid.SPEED -> selected.speedNs
            Pid.COOLANT -> selected.coolantNs
            else -> next.intervalMs * 1_000_000L
        }
        deadlines[next] = now + maxOf(period, averageNs * (5 - next.priority))
        return next
    }
}

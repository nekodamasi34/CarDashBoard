package dev.aw.cardashboard

import androidx.core.content.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val mint = Color(0xFF54E3C1)
private val grey = Color(0xFFA1B1BF)
private fun Double?.display(decimals: Int = 1) = this?.let { String.format(Locale.US,"%.${decimals}f",it) } ?: "--"

enum class HudPage { Classic, Telemetry }
fun restoredPage(saved: Int) = saved.takeIf { it in HudPage.entries.indices } ?: 0

@Composable
fun HudPages(data: DashboardState, owner: ObdController, exit: () -> Unit, refresh: () -> Unit) {
    val pager = rememberPagerState(initialPage = restoredPage(owner.prefs.getInt("page",0))) { HudPage.entries.size }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { owner.prefs.edit { putInt("page",it) } }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager,Modifier.fillMaxSize()) { index ->
            when (HudPage.entries[index]) {
                HudPage.Classic -> HudScreen(data,exit,owner::startCanLive,owner::stopCanLive,refresh,owner::startDemo,owner.target)
                HudPage.Telemetry -> Telemetry(data,exit,owner::disconnect)
            }
        }
        if (owner.prefs.getBoolean("indicator",true)) Text(if (pager.currentPage == 0) "●  ○" else "○  ●",
            Modifier.align(Alignment.BottomCenter).padding(bottom=2.dp),color=grey,fontSize=9.sp)
    }
}

@Composable
private fun Telemetry(data: DashboardState, exit: () -> Unit, stop: () -> Unit) {
    val v = data.vehicle
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth > maxHeight
        val large = minOf(maxWidth.value / 8, maxHeight.value / 6).coerceIn(30f,76f)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
            verticalArrangement=Arrangement.spacedBy(if (wide) 5.dp else 18.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=exit) { Text("‹ 戻る") }
                Text(if (data.demo) "DEMO" else if (data.communication == CommunicationMode.CAN) "CAN · 未検証" else "OBD2",color=mint)
                Spacer(Modifier.weight(1f))
                TextButton(onClick=stop) { Text("停止") }
            }
            Text(data.status,color=grey,fontSize=12.sp,maxLines=1)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                listOf("RPM" to v[Signal.RPM].display(0),"km/h" to v[Signal.SPEED].display(0),
                    "推定 GEAR" to (v.gear?.toString() ?: "--")).forEachIndexed { index,pair ->
                    Column(Modifier.weight(if (index == 0) 1.5f else 1f)) {
                        Text(pair.first,color=grey,fontSize=13.sp)
                        Text(pair.second,color=if(index==2) mint else Color.White,fontWeight=FontWeight.Bold,
                            fontSize=(if(index==2) large*1.25f else large).sp,lineHeight=(large*1.4f).sp,maxLines=1)
                    }
                }
            }
            HorizontalDivider(color=Color.DarkGray)
            listOf(Signal.PEDAL,Signal.COOLANT,Signal.VOLT,Signal.IAT,Signal.LOAD,Signal.FUEL,Signal.OIL,Signal.THROTTLE)
                .chunked(if(wide) 4 else 2).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        group.forEach { key ->
                            Column(Modifier.weight(1f)) {
                                Text("${key.title} · ${key.unit}",color=grey,fontSize=13.sp)
                                Text(v[key].display(if(key == Signal.VOLT) 2 else 0),color=Color.White,
                                    fontSize=if(wide) 24.sp else 32.sp,fontWeight=FontWeight.SemiBold)
                            }
                        }
                    }
                }
        }
    }
}

@Composable
fun LiveRows(data: DashboardState, selected: CanFilter) {
    CanProfileInfo(data,selected,false)
    Text("推定ギア   ${data.vehicle.gear ?: "--"}", color=mint,fontSize=22.sp)
    Signal.entries.forEach { key ->
        val r = data.vehicle.readings[key]
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(key.title,color=Color.White)
                Text("${r?.value.display(2)} ${key.unit}",color=mint,fontWeight=FontWeight.Bold)
            }
            Text("${r?.source ?: "--"}  ${r?.code ?: "--"}   ${(r?.status ?: Validity.OFFLINE).description}   ${r?.verification ?: "--"}",
                color=grey,fontSize=12.sp)
            Text("${r?.hz.display(2)} Hz    ${r?.ageMs ?: "--"} ms 前",color=grey,fontSize=12.sp)
        }
        HorizontalDivider(color=Color(0xff233441))
    }
}

enum class PreferenceMode { OBD2, LIVE, LAB }

@Composable
fun <T> Choices(items: List<T>, value: T, name: (T) -> String, select: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            FilterChip(selected=value==item,onClick={ select(item) },label={ Text(name(item)) })
        }
    }
}

@Composable
fun SettingsPane(owner: ObdController, data: DashboardState) {
    val prefs = owner.prefs
    var adapter by remember { mutableStateOf(prefs.getString("adapter",null)) }
    var indicator by remember { mutableStateOf(prefs.getBoolean("indicator",true)) }
    Text("Bluetooth アダプター")
    data.devices.forEach { device -> TextButton(onClick={
        adapter = device.address
        prefs.edit { putString("adapter",adapter) }
    }) { Text((if(adapter == device.address) "✓ " else "") + device.name + " · " + device.address) } }
    Text("OBD2 ポーリング")
    Choices(PollingMode.entries,data.mode,{ it.label },owner::selectMode)
    Choices(AdaptiveTiming.entries,data.timing,{ it.name },owner::selectTiming)
    Text("CAN フィルター · 次回開始時に適用")
    ProfileSelector(owner)
    Text("HUD ページ表示")
    Switch(checked=indicator,onCheckedChange={ indicator=it; prefs.edit { putBoolean("indicator",it) } })
    Text("RX-8 Type S · 6MT  /  ${if(owner.drive.correction==1.0) "未校正" else "補正あり"}", color=mint)
    var gears by rememberSaveable { mutableStateOf(owner.drive.gears.joinToString(",")) }
    var final by rememberSaveable { mutableStateOf(owner.drive.finalDrive.toString()) }
    var tire by rememberSaveable { mutableStateOf(owner.drive.tire) }
    var tolerance by rememberSaveable { mutableStateOf(owner.drive.tolerance.toString()) }
    var correction by rememberSaveable { mutableStateOf(owner.drive.correction.toString()) }
    var sample by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    OutlinedTextField(gears,{gears=it},label={Text("1〜6速の比率（カンマ区切り）")})
    OutlinedTextField(final,{final=it},label={Text("最終減速比")})
    OutlinedTextField(tire,{tire=it},label={Text("タイヤサイズ")})
    OutlinedTextField(tolerance,{tolerance=it},label={Text("許容誤差 0.01〜0.075")})
    OutlinedTextField(correction,{correction=it},label={Text("補正係数 0.8〜1.2")})
    OutlinedTextField(sample,{sample=it},label={Text("任意の校正値 例  4,3000,70")})
    Text("定速時のギア,RPM,km/h を停車後に入力",color=grey)
    Button(onClick={
        result = runCatching {
            var config = DriveConfig.parse("$gears|$final|$tire|$correction|$tolerance")
            if (sample.isNotBlank()) {
                val parts=sample.split(',').map { it.trim() }
                require(parts.size==3)
                config=config.calibrate(parts[0].toInt(),parts[1].toDouble(),parts[2].toDouble())
            }
            owner.saveDrive(config)
            correction=config.correction.toString()
            sample=""
            "保存しました"
        }.getOrDefault("値または校正条件を確認してください")
    }) { Text("車両設定を保存") }
    Text(result)
}


private val Validity.description: String get() = when(this) {
    Validity.WAITING -> "未受信"
    Validity.STALE -> "期限切れ"
    Validity.UNSUPPORTED -> "信号未対応"
    Validity.EXCLUDED -> "監視対象外"
    Validity.DECODE_ERROR -> "デコードエラー"
    Validity.ERROR -> "通信エラー"
    else -> name
}

@Composable
private fun ProfileSelector(owner: ObdController) {
    var selection by remember { mutableStateOf(owner.target) }
    var custom by remember {
        mutableStateOf(if (selection.name == "CUSTOM") selection.ids
            else CanFilter.restore("CUSTOM",owner.prefs.getString("customIds",null)).ids)
    }
    var blocked by remember { mutableStateOf("") }
    fun choose(next: CanFilter) {
        if (!next.enabled) {
            blocked = next.description + "\n選択は変更していません"
            return
        }
        blocked = ""
        selection = next
        owner.target = next
        if (next.name == "CUSTOM") custom = next.ids
    }
    val profiles = remember(custom) { CanFilter.presets + CanFilter.custom(custom) }
    Choices(profiles,selection,{ it.label },::choose)
    if (selection.name == "CUSTOM") {
        CanFilter.supported.chunked(4).forEach { row ->
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                row.forEach { id ->
                    val on = id in custom
                    FilterChip(selected=on,enabled=!on || custom.size>1,onClick={
                        choose(CanFilter.custom(if (on) custom-id else custom+id))
                    }, label={ Text(id.canHex()) })
                }
            }
        }
    }
    Text(selection.description,color=mint,fontSize=14.sp)
    if (blocked.isNotEmpty()) Text(blocked,color=Color(0xFFFFBE55))
}

@Composable
fun CanProfileInfo(data: DashboardState, selected: CanFilter, details: Boolean) {
    val s = if (details) data.can.summary else data.can.live
    val t = s.traffic
    val filter = t.filter
    if (filter == null || selected != filter) Text("次回 CAN · " + selected.description,color=grey,fontSize=13.sp)
    if (filter == null) return
    Text((if(data.can.live.traffic.filter == null) "前回 " else "監視中 ") + filter.description,color=mint,fontSize=14.sp)
    Text("受信 ID  ${t.observed.idList().ifEmpty { "--" }}",color=grey,fontSize=13.sp)
    if (!details) return
    Text("全受信 ${t.received} · ${s.allHz.display()} Hz    RPM ${s.rpmHz.display()} Hz\n" +
        "SPP ${t.bytes} B · ${(if(s.seconds>0) t.bytes/s.seconds else null).display(0)} B/s\n" +
        "有効 ${s.frames}  対象外 ${t.discarded}  範囲外 ${t.violations}  BUFFER FULL ${t.bufferFull}\n" +
        "最終受信は端末起動後の秒数。欠落数は計測不可。",color=grey,fontSize=13.sp)
    var showExcluded by remember(filter) { mutableStateOf(false) }
    if (t.discarded > 0) TextButton(onClick={ showExcluded = !showExcluded }) {
        Text(if(showExcluded) "対象外 ID を折りたたむ" else "対象外 ID の内訳を表示")
    }
    t.byId.toSortedMap().forEach { (id,row) ->
        if (row.discarded > 0 && !showExcluded) return@forEach
        Text("0x${id.canHex()}  ${row.state.description}   ${row.received} 件   ${row.hz.display(2)} Hz\n" +
            "最終 ${row.lastNs?.div(1e9).display(3)} s   周期 ${row.periodMs.display()} / 最大 ${row.maxGapMs.display()} ms\n" +
            "不正 ${row.malformed}   破棄 ${row.discarded}   範囲外 ${row.violations}",fontSize=13.sp)
    }
}

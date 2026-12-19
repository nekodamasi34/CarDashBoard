package dev.aw.cardashboard

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MultiCanTest {
    private val engine = "201 8 2E E0 00 00 3E 80 64 00" // 3000 rpm, 60 km/h
    private val water = "420 7 78 00 00 00 01 40 80"
    private val fuel = "430 7 FF 00 00 00 00 00 00"
    private val air = "250 8 00 00 11 41 00 00 20 00"
    private val other = "200 1 01"
    private val second = 1_000_000_000L
    private val repo = VehicleDataRepository()
    private val rx = CanBenchmarkManager()

    private fun start(f: CanFilter = CanFilter.EXTENDED) {
        repo.can(f)
        rx.connected(0,f)
    }
    private fun send(line: String, ms: Long = 0) = rx.ingest(line,ms*1_000_000,repo)
    private fun data(ms: Long = 1000) = repo.snapshot(ms*1_000_000,true,false)

    @Test fun exactAndCoveringMasks() {
        assertEquals(listOf("ATCRA201"),CanFilter.ENGINE.commands)
        assertEquals(listOf("ATCF420","ATCM7EF"),CanFilter.PAIR.commands)
        val f = CanFilter.EXTENDED
        assertEquals(listOf("ATCF000","ATCM18E"),f.commands)
        assertEquals(64,(0..2047).count(f::accepts))
        assertEquals(setOf(0x201,0x420,0x430,0x250),f.ids)
        assertTrue(f.ids.all(f::accepts))
        assertFalse(f.accepts(0x800))
    }

    @Test fun everyCustomCombinationIsMinimalOrBlocked() {
        val supported = CanFilter.supported
        assertEquals(7,supported.size)
        for (bits in 1..127) {
            val ids = supported.filterIndexed { i,_ -> bits and (1 shl i) != 0 }.toSet()
            val f = CanFilter.custom(ids)
            assertTrue(ids.all(f::accepts))
            for (bit in 0..10) {
                val flag = 1 shl bit
                assertEquals(ids.map { it and flag }.distinct().size == 1,f.mask and flag != 0)
            }
            assertEquals(f.capacity,(0..2047).count(f::accepts))
            if (f.enabled) assertTrue(f.commands.isNotEmpty())
            else assertThrows(IllegalArgumentException::class.java) { CanLiveSession(5,filter=f) }
        }
        assertThrows(IllegalArgumentException::class.java) { CanFilter.custom(emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { CanFilter.custom(setOf(0x7ff)) }
        assertFalse(CanFilter.custom(supported.toSet()).enabled)
    }

    @Test fun settingsMigrationAndEvidenceAreSpecific() {
        assertEquals(setOf(0x430),CanFilter.restore("CLUSTER",null).ids)
        assertEquals(CanFilter.PAIR,CanFilter.restore("PAIR",null))
        val f=CanFilter.custom(setOf(0x201,0x250))
        assertEquals(f,CanFilter.restore("CUSTOM","250,201"))
        val evidence=ListenOnlyEvidence("fixture","fw",f,"test","test","test","test",true,true)
        assertFalse(evidence.matches("fixture","fw",CanFilter.EXTENDED))
        assertFalse(evidence.matches("fixture","fw",CanFilter.ENGINE))
        assertFalse(CanLiveSafety.registered("fixture",CanFilter.EXTENDED))
    }

    @Test fun extendedConfiguresBothCommandsWithoutFallback() = runBlocking {
        for (failed in listOf("ATCF000","ATCM18E","none")) {
            val calls=mutableListOf<String>()
            suspend fun exchange(text:String): String {
                calls.add(text)
                return when(text) {
                    failed -> "?"
                    "ATI" -> "ELM327 v1.5"
                    "ATDP" -> "ISO 15765-4 CAN 11/500"
                    "ATDPN" -> "6"
                    else -> "OK"
                }
            }
            val manager=CanManager(CanLiveSession(15,filter=CanFilter.EXTENDED))
            val result=runCatching {
                manager.prepare("fixture",{AdapterDiagnostics.classify(it,exchange(it)+">")},::exchange,{},{""})
            }
            assertEquals(failed=="none",result.isSuccess)
            assertEquals(if (failed=="none") "ATCM18E" else failed,calls.last())
            assertTrue(calls.all { it.startsWith("AT") && it !in listOf("ATMA","ATCRA","ATCM000") })
        }
    }

    @Test fun interleavingKeepsClassicAndTelemetryIndependent() {
        start()
        send(engine,100); send(water,200); send(fuel,300); send(air,400)
        val v=data()
        assertEquals(3000.0,v[Signal.RPM])
        assertEquals(60.0,v[Signal.SPEED])
        assertEquals(50.0,v[Signal.PEDAL])
        assertEquals(80.0,v[Signal.COOLANT])
        assertEquals(100.0,v[Signal.FUEL])
        assertEquals(25.0,v[Signal.IAT])
        assertEquals(Validity.UNSUPPORTED,v.readings[Signal.OIL]?.status)
        assertEquals(Validity.EXCLUDED,v.readings[Signal.STEER]?.status)
        assertNull(v[Signal.VOLT])
        assertNull(v[Signal.LOAD])
        val can=rx.snapshot(second)
        assertEquals(0x201,can.latest?.id)
        assertEquals(4,can.live.traffic.byId.values.count { it.latest!=null })
        val hud=DashboardState(communication=CommunicationMode.CAN,bluetoothConnected=true,
            vehicle=v,can=can).toHudState(second)
        assertEquals(3000f,hud.rpm)
        assertEquals(100_000_000L,hud.lastUpdatedNs)
        assertEquals(1.0,hud.measuredHz)
        assertEquals(4.0,can.live.allHz,0.0)
    }

    @Test fun excludedFramesDoNotRefreshSignalsOrWatchdog() {
        start(CanFilter.custom(setOf(0x201,0x420,0x250)))
        assertEquals(FrameRoute.EXCLUDED,send(fuel))
        assertNull(data()[Signal.FUEL])
        val s=rx.snapshot(second).live
        assertEquals(0L,s.frames)
        assertEquals(1L,s.traffic.discarded)
        assertEquals(setOf(0x430),s.traffic.observed)
        assertEquals(0L,s.errors)
    }

    @Test fun outOfMaskIsAnErrorNotAnExclusion() {
        start()
        assertEquals(FrameRoute.FILTER_FAULT,send("7FF 1 00"))
        val s=rx.snapshot(second).live
        assertEquals(1L,s.errors)
        assertEquals(1L,s.traffic.violations)
        assertEquals(0L,s.traffic.discarded)
    }

    @Test fun idTimingAndDiagnosticsCsv() {
        start()
        send(engine); send(water,10); send(engine,100); send(engine,400); send(other,500)
        rx.bytes(second,127)
        val can=rx.snapshot(second)
        val t=can.live.traffic
        val r=t.byId.getValue(0x201)
        assertEquals(300.0,r.periodMs)
        assertEquals(300.0,r.maxGapMs)
        assertEquals(3.0,r.hz,0.0)
        assertEquals(1.0,t.byId.getValue(0x420).hz,0.0)
        assertEquals(5.0,can.live.allHz,0.0)
        assertEquals(3.0,can.live.rpmHz,0.0)
        assertEquals(127L,t.bytes)
        val csv=DashboardState(can=can).summaryCsv()
        assertTrue(csv.contains("Extended") && csv.contains("18E") && csv.contains("unknown"))
        assertTrue(csv.contains("id_discarded") && csv.contains("max_gap_ms"))
    }

    @Test fun independentExpiryAndRecovery() {
        start()
        send(engine); send(water); send(fuel); send(air)
        send(water.replace("78","7A"),3100)
        val v=data(3200)
        assertNull(v[Signal.RPM])
        assertNull(v.gear)
        assertEquals(82.0,v[Signal.COOLANT])
        assertEquals(100.0,v[Signal.FUEL])
        assertEquals(Validity.STALE,rx.snapshot(4*second).live.traffic.byId[0x201]?.state)
        send(engine,9500)
        assertNull(data(9500)[Signal.COOLANT])
        assertEquals(100.0,data(9500)[Signal.FUEL])
        assertEquals(3000.0,data(9500)[Signal.RPM])
    }

    @Test fun corruptFramesInvalidateOnlyTheirSource() {
        start()
        send(engine); send(water)
        assertEquals(FrameRoute.MALFORMED,send("420 8 78 00",50))
        assertEquals(FrameRoute.MALFORMED,send("420 1 00",60))
        assertEquals(FrameRoute.MALFORMED,send("2018ZZ",65))
        assertEquals(Validity.DECODE_ERROR,data().readings[Signal.COOLANT]?.status)
        assertEquals(2L,rx.snapshot(second).live.traffic.byId[0x420]?.malformed)
        send(engine,90)
        assertEquals(3000.0,data()[Signal.RPM])
        assertNull(data()[Signal.COOLANT])
        send(water,100)
        assertEquals(80.0,data()[Signal.COOLANT])
    }

    @Test fun singleEngineCompatibility() {
        start(CanFilter.ENGINE)
        assertEquals(FrameRoute.ENGINE,send(engine))
        assertEquals(Validity.EXCLUDED,data().readings[Signal.COOLANT]?.status)
        assertEquals(FrameRoute.FILTER_FAULT,send(water))
        assertEquals(3000f,rx.snapshot(second).values?.rpm)
    }

    @Test fun bufferFullIsFatalAndCounted() {
        start()
        val reason=requireNotNull(MonitorLine.error(engine+" BUFFER FULL",false))
        rx.adapterError(second,reason)
        rx.disconnected(second)
        val s=rx.snapshot(2*second).summary
        assertEquals(1L,s.traffic.bufferFull)
        assertEquals(1L,s.errors)
        assertEquals(0L,s.frames)
    }

    @Test fun interleavedGearEstimateAndStalePair() {
        start()
        val raw=(DriveConfig().ratio(4)*60*4).toInt()
        val line=engine.replace("2E E0","%04X".format(raw))
        repeat(7) {
            val ms=it*100L
            send(line,ms); send(water,ms+1); send(fuel,ms+2); send(air,ms+3)
            data(ms+5)
        }
        assertEquals(4,data(700).gear)
        send(air,1600)
        assertNull(data(1600).gear)
    }

    @Test fun demoCyclesThroughAllGearsAndDoesNotLeak() {
        repo.reset(Source.DEMO,DemoTelemetry.codes)
        val seen=mutableSetOf<Int>()
        repeat(600) { i ->
            DemoTelemetry.update(repo,DriveConfig(),i/10.0,i*100_000_000L)
            val v=data(i*100L)
            v.gear?.let { seen.add(it) }
            assertTrue(DemoTelemetry.codes.keys.all { v[it]!=null })
        }
        assertEquals((1..6).toSet(),seen)
        start()
        assertTrue(data().readings.values.all { it.value==null })
        assertEquals(Validity.WAITING,data().readings[Signal.RPM]?.status)
    }

    @Test fun longStreamUsesBoundedHistory() {
        start()
        val lines=arrayOf(engine,water,air,fuel,other)
        rx.start(0,30*second)
        repeat(250_000) { i -> send(lines[i%5],i*100L) }
        val view=rx.snapshot(25000*second)
        assertEquals(35,view.raw.size)
        assertEquals(5,view.live.traffic.byId.size)
        assertEquals(200000L,view.live.frames)
        assertEquals(50000L,view.live.traffic.discarded)
        assertEquals(250000L,view.live.traffic.received)
        assertTrue(view.result!!.rows.size<=10000)
    }

    @Test fun splitAndJoinedElmRecordsExerciseTheReceivePath() {
        start()
        val framer=ElmFramer()
        val input=listOf(engine,water,other,fuel,air).joinToString("\r\n",postfix="\r")
        var ns=0L
        input.chunked(13).forEach { part ->
            rx.bytes(ns,part.length)
            for (c in part) {
                val line=framer.feed(c,true) ?: continue
                if (line.isNotEmpty()) rx.ingest(line,ns++,repo)
            }
        }
        val s=rx.snapshot(second).live
        assertEquals(input.length.toLong(),s.traffic.bytes)
        assertEquals(5L,s.traffic.received)
        assertEquals(4L,s.frames)
        assertEquals(1L,s.traffic.discarded)
        assertEquals(80.0,data()[Signal.COOLANT])
    }

    @Test fun rawCaptureLimitDoesNotEndReception() {
        start()
        rx.start(0,30*second)
        repeat(12000) { send(if(it%2==0) engine else water,it.toLong()) }
        val result=rx.snapshot(31*second).result!!
        assertEquals(10000,result.rows.size)
        assertEquals(2000L,result.dropped)
        assertTrue(result.csv().contains("Extended"))
        send(fuel,32000)
        assertEquals(12001L,rx.snapshot(33*second).live.frames)
        assertEquals(100.0,data(33000)[Signal.FUEL])
    }
}

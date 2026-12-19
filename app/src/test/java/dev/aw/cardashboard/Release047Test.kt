package dev.aw.cardashboard

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class Release047Test {
    @Test fun connectionGenerationAndExclusiveOwnership() = runBlocking {
        val manager = ConnectionManager()
        val history = mutableListOf<String>()
        val old = manager.generation
        val first = launch(start=CoroutineStart.UNDISPATCHED) {
            manager.exclusive(old) {
                manager.transition(old,LinkPhase.CONNECTING)
                manager.transition(old,LinkPhase.INITIALIZING)
                manager.transition(old,LinkPhase.MONITOR)
                assertThrows(IllegalStateException::class.java) { manager.transition(old,LinkPhase.OBD) }
                history.add("monitor")
                yield()
                history.add("retired")
            }
        }
        manager.invalidate()
        manager.transition(old,LinkPhase.FAILED)
        assertEquals(LinkPhase.IDLE,manager.phase)
        manager.exclusive(manager.generation) { history.add("reconnect") }
        manager.exclusive(old) { fail() }
        first.join()
        assertEquals(listOf("monitor","retired","reconnect"),history)
    }

    @Test fun fragmentedCoalescedAndBoundedInput() {
        val f=ElmFramer()
        val frames=listOf("41","0C0010>OK",">").flatMap { it.mapNotNull { c -> f.feed(c,false) } }
        assertEquals(listOf("410C0010","OK"),frames)
        assertThrows(IOException::class.java) { repeat(513) { f.feed('a',true) } }
    }

    @Test fun benchEvidenceBoundToHardwareFirmwareAndFilter() {
        val proof=ListenOnlyEvidence("fixture","test-fw",CanFilter.ENGINE,"sim","test","test","test",true,true)
        assertTrue(proof.matches("fixture","test-fw",CanFilter.ENGINE))
        assertFalse(proof.matches("fixture","other",CanFilter.ENGINE))
        assertFalse(proof.matches("fixture","test-fw",CanFilter.PAIR))
        assertFalse(proof.copy(noAck=false).complete)
        assertFalse(CanLiveSafety.registered("fixture",CanFilter.ENGINE))
        assertThrows(IllegalArgumentException::class.java) { CanLiveSession(null,true,"fixture") }
    }

    @Test fun watchdogDistinguishesStallsFromUnlimitedReception() {
        val w=CanWatchdog()
        w.start(0)
        assertEquals("STALLED READ",w.error(6_000_000_000))
        w.lastRead=6_000_000_000
        assertTrue(w.error(w.lastRead)!!.contains("PARSE"))
        val live=CanLiveSession(null,true)
        live.started(0)
        repeat(100000) {
            val t=it*1_000_000_000L
            w.lastFrame=t; w.lastRead=t
            assertNull(w.error(t)); assertTrue(live.receiving(t))
        }
        live.stop()
        assertFalse(live.receiving(w.lastRead))
    }

    @Test fun canSignalsDlcBitsSignsAndScaling() {
        fun decode(id:Int,vararg bytes:Int): Map<Signal,Double> {
            val map=mutableMapOf<Signal,Double>()
            CanSignals.decode(CanFrame(id,bytes.toList(),0)) { key,value -> map[key]=value }
            return map
        }
        assertEquals(80.0,decode(0x420,120,0,0,0,1,64,0)[Signal.COOLANT])
        assertEquals(1.0,decode(0x420,120,0,0,0,1,64,0)[Signal.CEL])
        assertEquals(100.0,decode(0x430,255,0,0,0,0,0,0,0)[Signal.FUEL])
        assertEquals(-2.0,decode(0x081,0,0,255,254,0,0,0,0)[Signal.STEER])
        assertEquals(25.0,decode(0x250,0,0,0,65,0,0,0,0)[Signal.IAT])
        assertEquals(1.0,decode(0x292,0,0,0,0,64,8,0,0)[Signal.BRAKE])
        assertEquals(0.0,decode(0x4B0,39,16,39,16,39,16,39,16)[Signal.RR])
        assertEquals(500.0,decode(0x201,7,208,0,0,39,16,0,0)[Signal.RPM])
        assertTrue(decode(0x420,120,0,0,0,1,64).isEmpty())
        assertTrue(decode(0x430,256,0,0,0,0,0,0).isEmpty())
        assertEquals(CanFilter.PAIR.ids,(0..0x7ff).filter { it and 0x7ef == 0x420 }.toSet())
    }

    @Test fun supportPagesAndAdaptivePolling() = runBlocking {
        val reg=PidRegistry()
        reg.discover("410000180001") { if(it=="0120") "412000020001" else "414040800010" }
        assertEquals(setOf(Pid.RPM,Pid.SPEED,Pid.FUEL,Pid.VOLT,Pid.PEDAL,Pid.OIL),reg.supported)
        assertEquals(12.0,Pid.VOLT.decode("41422EE0"))
        assertEquals(-10.0,Pid.ADVANCE.decode("410E6C"))
        assertNull(Pid.MAF.decode("411001"))
        val s=ObdManager(reg)
        s.completed(400_000_000)
        assertEquals(Pid.RPM,s.next(0,PollingMode.BALANCED))
        assertEquals(Pid.SPEED,s.next(0,PollingMode.BALANCED))
        assertEquals(Pid.RPM,s.next(250_000_000,PollingMode.BALANCED))
        assertNotEquals(Pid.SPEED,s.next(250_000_000,PollingMode.BALANCED))
        repeat(100) { assertEquals(Pid.RPM,s.next(it.toLong(),PollingMode.RPM_ONLY)) }
    }

    @Test fun receiveAgeHzAndSourceIsolation() {
        val repo=VehicleDataRepository()
        repo.can(CanFilter.ENGINE)
        repeat(200000) { repo.put(Signal.RPM,it.toDouble(),it*10_000_000L) }
        val now=199999*10_000_000L
        val r=repo.snapshot(now,true,false).readings.getValue(Signal.RPM)
        assertEquals(100.0,r.hz)
        assertNull(repo.snapshot(now+3_000_000_000,true,false)[Signal.RPM])
        assertEquals(Validity.ERROR,repo.snapshot(now,true,true).readings[Signal.RPM]?.status)
        repo.reset(Source.DEMO,mapOf(Signal.RPM to "SIM"))
        assertNull(repo.snapshot(now,true,false)[Signal.RPM])
        repo.put(Signal.RPM,0.0,now)
        assertEquals(Validity.DEMO,repo.snapshot(now,true,false).readings[Signal.RPM]?.status)
        repo.obd(setOf(Pid.SPEED))
        assertEquals(Validity.UNSUPPORTED,repo.snapshot(now,true,false).readings[Signal.RPM]?.status)
        assertNull(repo.snapshot(now,true,false)[Signal.RPM])
    }

    @Test fun allGearsShiftStopStaleAndSkew() {
        val config=DriveConfig()
        val estimator=GearEstimator(config)
        fun sample(v:Double,t:Long)=Reading(v,Source.CAN,"201",t,0,20.0,Validity.LIVE)
        fun read(g:Int,t:Long,s:Double=50.0,skew:Long=0)=estimator.estimate(t,
            sample(s*config.ratio(g),t),sample(s,t-skew))
        for(g in 1..6) {
            val t=g*1_000_000_000L
            assertNull(read(g,t))
            assertEquals(g,read(g,t+400_000_000L))
        }
        assertNull(read(6,6_500_000_000,skew=400_000_000))
        assertNull(read(1,7_000_000_000,0.0))
        assertNull(estimator.estimate(10_000_000_000,sample(2000.0,1),sample(55.0,1)))
    }

    @Test fun calibrationSettingsAndRotationRestoration() {
        val c=DriveConfig().calibrate(4,3000.0,70.0)
        assertEquals(c,DriveConfig.parse(c.encode()))
        assertEquals(3000.0,c.ratio(4)*70,.0001)
        assertThrows(IllegalArgumentException::class.java) { DriveConfig(tire="bad") }
        HudPage.entries.forEach { assertEquals(it,HudPage.entries[restoredPage(it.ordinal)]) }
        assertEquals(0,restoredPage(90))
    }

    @Test fun passiveSetupNeverSendsEcuRequestsAndRejectsFailedMask() = runBlocking {
        val calls=mutableListOf<String>()
        suspend fun exchange(cmd:String): String {
            calls.add(cmd)
            return when(cmd) {
                "ATI" -> "ELM327 v1.5"
                "ATDP" -> "ISO 15765-4 (CAN 11/500)"
                "ATDPN" -> "6"
                "ATCM7EF" -> "?"
                else -> "OK"
            }
        }
        suspend fun prepare(filter:CanFilter) = CanManager(CanLiveSession(5,filter=filter))
            .prepare("fixture",{ AdapterDiagnostics.classify(it,exchange(it)+">") },::exchange,{},{""})
        prepare(CanFilter.ENGINE)
        assertEquals("ATCRA201",calls.last())
        try { prepare(CanFilter.PAIR); fail() } catch (_:IllegalStateException) { }
        assertEquals("ATCM7EF",calls.last())
        assertTrue(calls.all { it.startsWith("AT") && it!="ATMA" })
    }

    @Test fun unlimitedSummarySurvivesDisconnectWithoutRetainingValues() {
        val manager=CanBenchmarkManager()
        manager.connected(0)
        manager.record(CanFrame(0x420,List(7){0},100))
        manager.record(CanFrame(0x430,List(7){1},200))
        manager.disconnected(1_000_000_000)
        val view=manager.snapshot(2_000_000_000)
        assertEquals(mapOf(0x420 to 1L,0x430 to 1L),view.summary.counts)
        assertNull(view.latest)
        assertNull(view.result)
        assertTrue(DashboardState(can=view).summaryCsv().contains("430"))
    }
}

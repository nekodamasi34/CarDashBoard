package dev.aw.cardashboard

/** One instance per RFCOMM connection. No mode 01 command belongs in this path. */
internal class CanManager(private val request: CanLiveSession) {
    private val session = CanMonitorSession()
    suspend fun prepare(address: String, diagnose: suspend (String) -> CommandDiagnostic,
        exchange: suspend (String) -> String, record: (CommandDiagnostic) -> Unit,
        partial: () -> String): ExperimentInfo {
        session.setup()
        val identity = diagnose("ATI")
        check(identity.kind == ResponseKind.INFORMATION) { "ATI: firmware unknown" }
        val firmware = AdapterDiagnostics.payload("ATI",identity.raw)
        val verified = request.official && request.officialAddress == address &&
            CanLiveSafety.verified(address,firmware,request.filter)
        check(!request.official || verified) { "CAN Live: 未検証ファームウェア" }
        val dp = AdapterDiagnostics.payload("ATDP",diagnose("ATDP").raw)
        val dpn = AdapterDiagnostics.payload("ATDPN",diagnose("ATDPN").raw)
        check(CommunicationHealth.protocol6(dp,dpn)) { "CAN 11bit/500kbpsを確認できません" }
        CanMonitorSetup.configure(exchange,record,partial)
        check(CommunicationHealth.protocol6(exchange("ATDP"),exchange("ATDPN"))) { "ATSP6後のプロトコル不一致" }
        val silent = diagnose("ATCSM1")
        check(silent.kind == ResponseKind.OK || !request.official && silent.kind == ResponseKind.UNSUPPORTED) {
            "ATCSM1: ${silent.kind}"
        }
        val filters = request.filter.commands.map { command ->
            diagnose(command).also { check(it.kind == ResponseKind.OK) { "$command: ${it.kind}" } }
        }
        check(request.requested && session.authorize(true,silent.support,filters.last().support,
            trustedEvidence = verified, experimentalConsent = !request.official)) { "CAN監視保留" }
        return ExperimentInfo(firmware,"$dp / $dpn",silent.raw,
            filters.joinToString { "${it.command}=${it.kind}" },"送信準備")
    }
    fun stopping() = session.stop()
}

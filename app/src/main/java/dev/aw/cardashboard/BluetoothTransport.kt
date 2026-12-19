package dev.aw.cardashboard

import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class LinkPhase { IDLE, CONNECTING, INITIALIZING, OBD, MONITOR, STOPPING, FAILED }

class ConnectionManager {
    private val owner = Mutex()
    @Volatile var phase = LinkPhase.IDLE
        private set
    @Volatile var generation = 0
        private set

    // The controller lock serializes generation changes and publication.
    fun invalidate() { generation++; phase = LinkPhase.IDLE }
    fun transition(id: Int, next: LinkPhase) {
        if (generation != id) return
        check(next == LinkPhase.FAILED || next == LinkPhase.IDLE || when (phase) {
            LinkPhase.IDLE, LinkPhase.FAILED -> next == LinkPhase.CONNECTING
            LinkPhase.CONNECTING -> next == LinkPhase.INITIALIZING
            LinkPhase.INITIALIZING -> next == LinkPhase.OBD || next == LinkPhase.MONITOR
            LinkPhase.MONITOR -> next == LinkPhase.STOPPING
            else -> false
        })
        phase = next
    }
    suspend fun exclusive(id: Int, operation: suspend () -> Unit) = owner.withLock {
        if (id == generation) operation()
    }
}

internal data class Reply(val text: String, val completedNs: Long)

internal class BluetoothTransport {
    /** A blocking RFCOMM write must be interrupted by closing this exact socket. */
    suspend fun write(local: BluetoothSocket, bytes: ByteArray, timeoutMs: Long) = coroutineScope {
        check(socket === local)
        val expired = AtomicBoolean(false)
        val guard = launch(Dispatchers.IO + NonCancellable) {
            delay(timeoutMs)
            expired.set(true)
            local.close()
        }
        try {
            local.outputStream.apply { write(bytes); flush() }
            if (expired.get()) throw IOException("TIMEOUT WRITE")
        } catch (e: IOException) {
            throw IOException(if (expired.get()) "TIMEOUT WRITE" else "WRITE: ${e.message}", e)
        } finally { withContext(NonCancellable) { guard.cancelAndJoin() } }
    }

    suspend fun exchange(local: BluetoothSocket, text: String, timeoutMs: Long, replies: Channel<Reply>): Reply {
        val unexpected = replies.tryReceive()
        if (unexpected.isClosed) throw IOException("READ: closed",unexpected.exceptionOrNull())
        if (unexpected.isSuccess) throw IOException("予期しない終端 >（同期ずれ）")
        write(local, (text + "\r").toByteArray(Charsets.US_ASCII),timeoutMs)
        return try {
            withTimeout(timeoutMs) { replies.receive() }
        } catch (e: TimeoutCancellationException) {
            throw IOException("WAIT_PROMPT $text 応答タイムアウト（終端 > 未受信）",e)
        }
    }

    @Volatile private var socket: BluetoothSocket? = null
    fun attach(local: BluetoothSocket) { check(socket == null); socket = local }
    fun detach(local: BluetoothSocket) { if (socket === local) socket = null }
    fun abort() {
        val old = socket
        socket = null
        try { old?.close() } catch (_: IOException) { }
    }
}

/** A prompt terminates an ELM reply. CR/LF terminate individual ATMA records. */
class ElmFramer {
    private val pending = StringBuilder()
    fun partial() = pending.toString()
    fun feed(c: Char, monitor: Boolean): String? {
        if (c == '>' || monitor && (c == '\r' || c == '\n')) {
            val result = pending.toString()
            pending.setLength(0)
            return result
        }
        if (pending.length >= if (monitor) 512 else 8192) throw IOException("PARSE: response overflow")
        pending.append(c)
        return null
    }
}

data class LinkStats(val phase: LinkPhase = LinkPhase.IDLE, val retries: Int = 0,
    val stalls: Int = 0, val timeouts: Int = 0, val elapsedSec: Long = 0,
    val lastFault: String = "", val parseErrors: Long = 0)

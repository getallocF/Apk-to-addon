package id.livecraft

import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.ArrayDeque
import java.util.UUID

/**
 * Local WebSocket bridge used by Minecraft Bedrock's /connect command.
 * The socket listens on all local address families so both localhost/IPv4
 * and localhost/IPv6 resolution work. Non-loopback clients are rejected.
 */
class McServer(private val status: (String) -> Unit) : WebSocketServer(InetSocketAddress(3000)) {
    private val clients = linkedSetOf<WebSocket>()
    private val pendingCommands = ArrayDeque<String>()
    private val maxPendingCommands = 100

    init {
        isReuseAddr = true
    }

    override fun onStart() {
        status("MC: server lokal siap di port 3000; jalankan /connect localhost:3000")
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        val address = conn.remoteSocketAddress?.address
        val host = address?.hostAddress.orEmpty()
        val local = address?.isLoopbackAddress == true || host.startsWith("::ffff:127.")
        if (!local) {
            conn.close(1008, "Local connections only")
            return
        }

        synchronized(this) {
            clients.add(conn)
            status("MC: tersambung ($host)")
            // Harmless command confirms that the addon is listening too.
            runCatching { conn.send(commandPacket("scriptevent pc:ping {}")) }
            while (pendingCommands.isNotEmpty() && conn.isOpen) {
                runCatching { conn.send(pendingCommands.removeFirst()) }
                    .onFailure { status("MC: gagal mengirim perintah: ${it.message}") }
            }
        }
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        synchronized(this) {
            clients.remove(conn)
            status("MC: terputus (kode $code${if (reason.isBlank()) "" else ": $reason"})")
        }
    }

    override fun onMessage(conn: WebSocket, message: String) {
        val packet = runCatching { JSONObject(message) }.getOrNull() ?: return
        val purpose = packet.optJSONObject("header")?.optString("messagePurpose").orEmpty()
        if (purpose == "error") {
            val body = packet.optJSONObject("body")
            val detail = body?.optString("statusMessage").orEmpty().ifBlank { "respons error dari Minecraft" }
            status("MC: $detail")
        } else if (purpose == "commandResponse") {
            val body = packet.optJSONObject("body")
            val detail = body?.optString("statusMessage").orEmpty()
            if (detail.isNotBlank()) status("MC: $detail")
        }
    }

    override fun onError(conn: WebSocket?, error: Exception) {
        status("MC server error: ${error.message ?: error.javaClass.simpleName}")
    }

    @Synchronized
    fun command(line: String) {
        val message = commandPacket(line)
        val active = clients.filter { it.isOpen }
        if (active.isEmpty()) {
            if (pendingCommands.size >= maxPendingCommands) pendingCommands.removeFirst()
            pendingCommands.addLast(message)
            status("MC: belum tersambung; ${pendingCommands.size} perintah menunggu /connect")
            return
        }

        active.forEach { client ->
            runCatching { client.send(message) }
                .onFailure { status("MC: gagal mengirim perintah: ${it.message}") }
        }
    }

    private fun commandPacket(line: String): String = JSONObject()
        .put(
            "header",
            JSONObject()
                .put("version", 1)
                .put("requestId", UUID.randomUUID().toString())
                .put("messagePurpose", "commandRequest")
                .put("messageType", "commandRequest")
        )
        .put(
            "body",
            JSONObject()
                .put("version", 1)
                .put("commandLine", line)
                .put("origin", JSONObject().put("type", "player"))
        )
        .toString()
}

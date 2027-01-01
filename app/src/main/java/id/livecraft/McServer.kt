package id.livecraft

import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.UUID

class McServer(private val status: (String) -> Unit) : WebSocketServer(InetSocketAddress("127.0.0.1", 3000)) {
    init { isReuseAddr = true }
    override fun onStart() {}
    override fun onOpen(c: WebSocket, h: ClientHandshake) = status("MC: tersambung")
    override fun onClose(c: WebSocket, code: Int, r: String, remote: Boolean) = status("MC: terputus")
    override fun onMessage(c: WebSocket, m: String) {}
    override fun onError(c: WebSocket?, e: Exception) = status("MC error: ${e.message}")

    fun command(line: String) {
        val msg = JSONObject()
            .put("header", JSONObject().put("version", 1).put("requestId", UUID.randomUUID().toString())
                .put("messagePurpose", "commandRequest").put("messageType", "commandRequest"))
            .put("body", JSONObject().put("version", 1).put("commandLine", line)
                .put("origin", JSONObject().put("type", "player")))
        broadcast(msg.toString())
    }
}

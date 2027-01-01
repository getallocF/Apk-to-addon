package id.livecraft

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import okhttp3.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class OverlayService : Service() {
    companion object { @Volatile var ready = false; @Volatile var state = "" }
    private val ui = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private var tiktok: WebSocket? = null
    private var running = false
    private var liveDataReady = false
    private lateinit var wm: WindowManager
    private lateinit var mc: McServer
    private lateinit var bubble: TextView
    private lateinit var panel: LinearLayout
    private lateinit var ttStatus: TextView
    private lateinit var mcStatus: TextView
    private lateinit var log: TextView
    private val lines = ArrayDeque<String>()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        ready = false
        if (running) { connect(); return START_NOT_STICKY }
        running = true
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("live", "Live", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "live").setContentTitle("LiveCraft aktif")
            .setSmallIcon(android.R.drawable.ic_media_play).build())
        buildOverlay()
        mc = McServer { s -> ui.post { mcStatus.text = s } }
        runCatching { mc.start() }
            .onFailure { mcStatus.text = "MC server gagal: ${it.message ?: it.javaClass.simpleName}" }
        connect()
        return START_NOT_STICKY
    }

    private fun params() = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }

    private fun buildOverlay() {
        wm = getSystemService(WindowManager::class.java)
        val pref = getSharedPreferences("cfg", MODE_PRIVATE)
        fun label(s: String) = TextView(this).apply { text = s; setTextColor(Color.WHITE) }
        fun toggle(s: String, k: String, change: (Boolean) -> Unit = {}) = Switch(this).apply {
            text = s; setTextColor(Color.WHITE); isChecked = pref.getBoolean(k, true)
            setOnCheckedChangeListener { _, v -> pref.edit().putBoolean(k, v).apply(); change(v) }
        }
        ttStatus = label("TikTok: menyambung..."); mcStatus = label("MC: ketik /connect localhost:3000")
        log = label("Belum ada gift")
        val scroll = ScrollView(this).apply { addView(log) }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(30, 30, 30, 30)
            setBackgroundColor(0xEE202020.toInt()); visibility = View.GONE
            addView(ttStatus); addView(mcStatus)
            addView(Button(context).apply { text = "Salin /connect"; setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("mc", "/connect localhost:3000"))
            } })
            addView(Button(context).apply { text = "Sambungkan ulang TikTok"; setOnClickListener { connect() } })
            addView(toggle("Pesan gift di world", "msg"))
            addView(toggle("Tampilkan log", "log") { scroll.visibility = if (it) View.VISIBLE else View.GONE })
            addView(scroll, LinearLayout.LayoutParams(650, 300))
            addView(Button(context).apply { text = "Stop"; setOnClickListener { stopSelf() } })
        }
        scroll.visibility = if (pref.getBoolean("log", true)) View.VISIBLE else View.GONE
        bubble = label("LC").apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE91E63.toInt()) }
        }
        val bp = params().apply { width = 130; height = 130; y = 200 }
        val pp = params().apply { x = 150; y = 40 }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        bubble.setOnTouchListener { _, e ->
            val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = bp.x; oy = bp.y; moved = false }
                MotionEvent.ACTION_MOVE -> if (moved || abs(dx) > 15 || abs(dy) > 15) {
                    moved = true; bp.x = ox + dx; bp.y = oy + dy; wm.updateViewLayout(bubble, bp)
                }
                MotionEvent.ACTION_UP -> if (!moved) panel.visibility = if (panel.visibility == View.GONE) View.VISIBLE else View.GONE
            }
            true
        }
        wm.addView(panel, pp); wm.addView(bubble, bp)
    }

    private var retryingSocket: WebSocket? = null

    private fun connect() {
        retryingSocket = null
        val previousSocket = tiktok
        tiktok = null
        previousSocket?.cancel()
        ready = false
        liveDataReady = false
        val pref = getSharedPreferences("cfg", MODE_PRIVATE)
        val username = pref.getString("user", "").orEmpty().trim().removePrefix("@")
        val apiKey = pref.getString("key", "").orEmpty().ifBlank { BuildConfig.EULER_KEY }
        if (username.isBlank() || apiKey.isBlank()) {
            state = "Username atau API key belum diisi"
            ttStatus.text = "TikTok: $state"
            return
        }

        state = "Membuka koneksi TikTok..."
        ttStatus.text = "TikTok: menyambung..."
        val url = "wss://ws.eulerstream.com?uniqueId=" + Uri.encode(username) +
            "&apiKey=" + Uri.encode(apiKey)
        val request = runCatching { Request.Builder().url(url).build() }.getOrElse {
            state = "URL koneksi tidak valid: ${it.message}"
            ttStatus.text = "TikTok: $state"
            return
        }

        val socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                ui.post {
                    if (ws !== tiktok) return@post
                    ready = true
                    state = "Koneksi WebSocket terbuka; menunggu info LIVE..."
                    ttStatus.text = "TikTok: koneksi terbuka, menunggu data LIVE..."
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                ui.post {
                    if (ws === tiktok) handle(text)
                }
            }

            override fun onFailure(ws: WebSocket, error: Throwable, response: Response?) {
                val detail = buildString {
                    append(error.message ?: error.javaClass.simpleName)
                    if (response != null) append(" (HTTP ").append(response.code).append(')')
                }
                retry(ws, null, detail)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                retry(ws, code, reason.ifBlank { "koneksi ditutup server" })
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                retry(ws, code, reason.ifBlank { "koneksi ditutup" })
            }
        })
        tiktok = socket
    }

    private fun retry(ws: WebSocket, code: Int?, why: String) {
        ui.post {
            if (!running || ws !== tiktok || retryingSocket === ws) return@post
            retryingSocket = ws
            ready = false
            liveDataReady = false
            val reason = when (code) {
                4400 -> "Username/parameter tidak valid"
                4401 -> "API key tidak valid atau akses paket ditolak"
                4403 -> "API key tidak memiliki izin"
                4404 -> "Akun TikTok tidak sedang LIVE atau username salah"
                4423 -> "LIVE dibatasi untuk akun tertentu ($why)"
                4429 -> "Batas koneksi/kuota EulerStream tercapai"
                4408 -> "Timeout keepalive"
                4556 -> "EulerStream gagal mengambil data LIVE"
                4557 -> "EulerStream gagal mengambil info room"
                else -> why
            }
            val codeText = code?.let { " [$it]" }.orEmpty()
            state = "$reason$codeText"
            ttStatus.text = "TikTok: $state"

            val delay = when (code) {
                4400, 4401, 4403, 4423 -> 0L
                4429 -> 60_000L
                4404 -> 30_000L
                else -> 15_000L
            }
            if (delay > 0L) {
                ui.postDelayed({
                    if (running && ws === tiktok && retryingSocket === ws) connect()
                }, delay)
            }
        }
    }

    private fun handle(text: String) {
        if (!running) return
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return
        val list = root.optJSONArray("messages")
        val events = ArrayList<JSONObject>()
        if (list != null) {
            for (index in 0 until list.length()) {
                list.optJSONObject(index)?.let(events::add)
            }
        } else if (root.has("type")) {
            // Also accept one-event-per-frame payloads.
            events.add(root)
        } else if (root.has("roomInfo") || root.has("workerInfo")) {
            markReady()
            return
        } else {
            return
        }

        markReady()
        for (event in events) {
            when (event.optString("type")) {
                "roomInfo", "workerInfo" -> Unit
                "WebcastGiftMessage" -> handleGift(event.optJSONObject("data") ?: event)
            }
        }
    }

    private fun markReady() {
        ready = true
        if (liveDataReady) return
        liveDataReady = true
        state = "Data LIVE diterima"
        ttStatus.text = "TikTok: tersambung dan menerima data LIVE"
        getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(this, "live")
            .setContentTitle("TikTok tersambung")
            .setContentText("Masuk world, lalu ketik /connect localhost:3000")
            .setSmallIcon(android.R.drawable.ic_media_play).build())
    }

    private fun handleGift(data: JSONObject) {
        val gift = data.optJSONObject("giftDetails") ?: data.optJSONObject("gift") ?: JSONObject()
        val giftType = gift.optInt("giftType", gift.optInt("type"))
        val repeatEnd = data.opt("repeatEnd").toString()
        // Combo gifts send cumulative updates. Process the final update only.
        if (giftType == 1 && repeatEnd !in listOf("1", "true")) return

        val user = data.optJSONObject("user")
        val who = user?.optString("nickname").orEmpty()
            .ifBlank { user?.optString("displayId").orEmpty() }
            .ifBlank { user?.optString("uniqueId").orEmpty() }
            .ifBlank { "TikTok user" }
        val giftName = gift.optString("giftName").ifBlank {
            gift.optString("name").ifBlank { "Gift ${data.optString("giftId", "?")}" }
        }
        val count = data.optInt("repeatCount", 1).coerceAtLeast(1)
        val line = SimpleDateFormat("HH:mm", Locale.US).format(Date()) + "  $who: $giftName x$count"
        lines.addFirst(line)
        if (lines.size > 100) lines.removeLast()
        log.text = lines.joinToString("\n")

        mc.command("scriptevent pc:gift " + JSONObject()
            .put("g", giftName)
            .put("i", data.optString("giftId", gift.optString("id")))
            .put("c", count)
            .put("u", who)
            .put("m", getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("msg", true)))
    }

    override fun onDestroy() {
        running = false; ready = false
        tiktok?.cancel()
        retryingSocket = null
        runCatching { mc.stop(500) }
        runCatching { wm.removeView(panel); wm.removeView(bubble) }
        super.onDestroy()
    }
}

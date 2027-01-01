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
        mc = McServer { s -> ui.post { mcStatus.text = s } }.also { it.start() }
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

    private fun connect() {
        tiktok?.cancel()
        val pref = getSharedPreferences("cfg", MODE_PRIVATE)
        val url = "wss://ws.eulerstream.com?uniqueId=" + Uri.encode(pref.getString("user", "")) +
            "&apiKey=" + Uri.encode(pref.getString("key", "").orEmpty().ifEmpty { BuildConfig.EULER_KEY })
        tiktok = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, r: Response) { ui.post { ttStatus.text = "TikTok: tersambung" } }
            override fun onMessage(ws: WebSocket, text: String) { ui.post { handle(text) } }
            override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = retry(ws, t.message ?: "gagal")
            override fun onClosing(ws: WebSocket, code: Int, reason: String) { ws.close(1000, null); retry(ws, "ditutup $code $reason") }
        })
    }

    private fun retry(ws: WebSocket, why: String) {
        ui.post {
            if (!running || ws !== tiktok) return@post
            state = why; ready = false; ttStatus.text = "TikTok: $why (coba lagi 15 dtk)"
            ui.postDelayed({ if (running && ws === tiktok) connect() }, 15000)
        }
    }

    private fun handle(text: String) {
        if (!running) return
        val list = runCatching { JSONObject(text).optJSONArray("messages") }.getOrNull() ?: return
        if (!ready) {
            ready = true
            getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(this, "live")
                .setContentTitle("TikTok tersambung").setContentText("Masuk world, ketik /connect localhost:3000")
                .setSmallIcon(android.R.drawable.ic_media_play).build())
        }
        for (n in 0 until list.length()) {
            val m = list.optJSONObject(n) ?: continue
            if (m.optString("type") != "WebcastGiftMessage") continue
            val d = m.optJSONObject("data") ?: continue
            val g = d.optJSONObject("giftDetails") ?: d.optJSONObject("gift") ?: JSONObject()
            // gift beruntun: tunggu sampai selesai supaya tidak dobel
            if (g.optInt("giftType", g.optInt("type")) == 1 && d.opt("repeatEnd").toString() !in listOf("1", "true")) continue
            val u = d.optJSONObject("user")
            val who = u?.optString("nickname").orEmpty().ifEmpty { u?.optString("uniqueId").orEmpty() }
            val gift = g.optString("giftName").ifEmpty { g.optString("name", "gift") }
            val count = d.optInt("repeatCount", 1).coerceAtLeast(1)
            lines.addFirst(SimpleDateFormat("HH:mm", Locale.US).format(Date()) + "  $who: $gift x$count")
            if (lines.size > 100) lines.removeLast()
            log.text = lines.joinToString("\n")
            mc.command("scriptevent pc:gift " + JSONObject().put("g", gift)
                .put("i", d.optString("giftId", g.optString("id"))).put("c", count).put("u", who)
                .put("m", getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("msg", true)))
        }
    }

    override fun onDestroy() {
        running = false; ready = false
        tiktok?.cancel()
        runCatching { mc.stop(500) }
        runCatching { wm.removeView(panel); wm.removeView(bubble) }
        super.onDestroy()
    }
}

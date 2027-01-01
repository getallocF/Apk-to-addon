package id.livecraft

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val pref by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        fun field(h: String, k: String) = EditText(this).apply { hint = h; isSingleLine = true; setText(pref.getString(k, "")) }
        val user = field("Username TikTok", "user")
        val key = field("API key EulerStream", "key")
        val play = Button(this).apply { text = "PLAY" }
        play.setOnClickListener {
            val u = user.text.toString().trim().removePrefix("@")
            val k = key.text.toString().trim()
            when {
                u.isEmpty() || (k.isEmpty() && BuildConfig.EULER_KEY.isEmpty()) -> toast("Data belum lengkap")
                mc() == null -> toast("Minecraft belum terpasang")
                !Settings.canDrawOverlays(this) -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                else -> {
                    pref.edit().putString("user", u).putString("key", k).apply()
                    startForegroundService(Intent(this, OverlayService::class.java))
                    waitLive()
                }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(60, 60, 60, 60)
            addView(TextView(context).apply { text = "LiveCraft"; textSize = 30f; gravity = Gravity.CENTER })
            addView(user)
            if (BuildConfig.EULER_KEY.isEmpty()) addView(key)
            addView(play)
            addView(Button(context).apply { text = "Pasang addon"; setOnClickListener { addon() } })
        })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    }

    private fun waitLive() {
        OverlayService.state = ""
        var open = true
        val d = AlertDialog.Builder(this).setTitle("Menyambung ke TikTok...").setMessage("Tunggu sebentar")
            .setNegativeButton("Batal") { _, _ -> open = false; stopService(Intent(this, OverlayService::class.java)) }
            .setCancelable(false).show()
        ui.post(object : Runnable {
            override fun run() {
                if (!open || isDestroyed) return
                if (OverlayService.ready) {
                    d.dismiss()
                    AlertDialog.Builder(this@MainActivity).setTitle("Tersambung!")
                        .setMessage("Koneksi WebSocket TikTok terbuka. Masuk ke world sendiri dengan Cheats aktif, aktifkan addon dan WebSockets, matikan Require Encrypted WebSockets, lalu ketik /connect localhost:3000. Akun tujuan harus sedang LIVE agar gift diterima.")
                        .setPositiveButton("Lanjut") { _, _ ->
                            if (pref.getBoolean("addon", false)) mc()?.let { startActivity(it) } else addon()
                        }.show()
                } else {
                    if (OverlayService.state.isNotEmpty()) d.setMessage(OverlayService.state + "\nPastikan akun sedang LIVE")
                    ui.postDelayed(this, 500)
                }
            }
        })
    }

    private fun mc() = packageManager.getLaunchIntentForPackage("com.mojang.minecraftpe")

    private fun addon() {
        val f = File(cacheDir, "Parkour.mcaddon")
        assets.open(f.name).use { i -> f.outputStream().use { i.copyTo(it) } }
        val open = Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(this, "$packageName.files", f), "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent(open).setPackage("com.mojang.minecraftpe")) }
            .recoverCatching { startActivity(Intent.createChooser(open, "Buka dengan Minecraft")) }
            .onSuccess { pref.edit().putBoolean("addon", true).apply() }
            .onFailure { toast("Gagal membuka addon") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

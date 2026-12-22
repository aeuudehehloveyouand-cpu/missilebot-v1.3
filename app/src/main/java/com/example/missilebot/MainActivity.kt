package com.example.missilebot
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
class MainActivity : AppCompatActivity() {
    private lateinit var st: TextView
    private lateinit var s: BotSettings
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        s = BotSettings(this)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48,48,48,48) }
        st = TextView(this).apply { text = "Статус: не запущен" }
        l.addView(st)
        l.addView(TextView(this).apply { text = "API: http://127.0.0.1:8080/status" })
        fun btn(t: String, cb: () -> Unit) = l.addView(Button(this).apply { text = t; setOnClickListener { cb() } })
        btn("1. Разрешить оверлей") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        btn("2. Включить Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("3. Запустить бота") {
            if (!Settings.canDrawOverlays(this)) { st.text = "Нет оверлея" }
            else if (!acc()) { st.text = "Нет Accessibility" }
            else { @Suppress("DEPRECATION") startActivityForResult((getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent(), 1001) }
        }
        btn("Остановить") { stopService(Intent(this, BotService::class.java)); st.text = "Остановлен" }
        fun seek(label: String, valIn: Long, max: Int, min: Int, cb: (Long) -> Unit) {
            val tv = TextView(this).apply { text = "$label: $valIn" }
            val sb = SeekBar(this).apply { this.max = max; progress = (valIn - min).toInt().coerceIn(0, max); setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, f: Boolean) { val v = p + min.toLong(); cb(v); tv.text = "$label: $v" }
                override fun onStartTrackingTouch(sb: SeekBar?) {}; override fun onStopTrackingTouch(sb: SeekBar?) {}
            }) }
            l.addView(tv); l.addView(sb)
        }
        seek("Интервал свайпов", s.swipeInterval, 900, 100) { s.swipeInterval = it }
        seek("Дистанция свайпа", s.swipeDistance.toLong(), 700, 100) { s.swipeDistance = it.toInt() }
        fun sw(t: String, c: Boolean, cb: (Boolean) -> Unit) = l.addView(Switch(this).apply { text = t; isChecked = c; setOnCheckedChangeListener { _, v -> cb(v) } })
        sw("Авто-старт", s.autoStart) { s.autoStart = it }
        sw("Авто-улучшение", s.autoUpgrade) { s.autoUpgrade = it }
        sw("Режим уклонения", s.flightMode == 1) { s.flightMode = if (it) 1 else 0 }
        setContentView(ScrollView(this).apply { addView(l) })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1002)
    }
    private fun acc(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { it.id.contains(packageName) }
    }
    @Deprecated("Deprecated") override fun onActivityResult(rq: Int, rc: Int, d: Intent?) {
        super.onActivityResult(rq, rc, d)
        if (rq == 1001 && rc == RESULT_OK && d != null) {
            val i = Intent(this, BotService::class.java).apply { putExtra("resultCode", rc); putExtra("data", d) }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            st.text = "Бот запущен"
        }
    }
}

package com.example.missilebot
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.*
import android.media.ImageReader
import android.media.projection.*
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import androidx.core.app.NotificationCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket

class BotService : Service() {
    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var ir: ImageReader? = null
    private var dl: DisplayManager.DisplayListener? = null
    private lateinit var wm: WindowManager
    private var ov: LinearLayout? = null
    private var statusView: TextView? = null
    private lateinit var s: BotSettings
    private lateinit var wt: HandlerThread
    private lateinit var wh: Handler
    private val mh = Handler(Looper.getMainLooper())
    private var last = 0L
    private var lastUi = 0L
    @Volatile private var enabled = true
    @Volatile private var run = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        s = BotSettings(this); enabled = s.enabled
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        wt = HandlerThread("bot").apply { start() }; wh = Handler(wt.looper)
        if (Build.VERSION.SDK_INT >= 26)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel("b", "Bot", NotificationManager.IMPORTANCE_LOW)
            )
        api()
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val code = i?.getIntExtra("resultCode", 0) ?: 0
        @Suppress("DEPRECATION") val data = i?.getParcelableExtra<Intent>("data")
        if (data != null) {
            val n = NotificationCompat.Builder(this, "b")
                .setContentTitle("MissileBot").setContentText("Работает")
                .setSmallIcon(android.R.drawable.ic_menu_compass).build()
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(1, n)
            mp = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
            mp?.registerCallback(object : MediaProjection.Callback() {}, wh)
            startCapture()
            registerDisplayListener()
            overlay()
        }
        return START_NOT_STICKY
    }

    private fun registerDisplayListener() {
        if (dl != null) return
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        dl = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                wh.post {
                    Thread.sleep(300)
                    startCapture()
                }
            }
        }
        dm.registerDisplayListener(dl, wh)
    }

    private fun startCapture() {
        try { vd?.release() } catch (_: Exception) {}
        try { ir?.close() } catch (_: Exception) {}
        vd = null; ir = null
        val dm = resources.displayMetrics
        val w = dm.widthPixels; val h = dm.heightPixels; val d = dm.densityDpi
        ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        vd = mp?.createVirtualDisplay("cap", w, h, d,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir?.surface, null, wh)
        ir?.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val now = System.currentTimeMillis()
            if (now - last < 120) { img.close(); return@setOnImageAvailableListener }
            last = now
            val pl = img.planes[0]; val buf = pl.buffer
            val ps = pl.pixelStride; val rs = pl.rowStride
            val pad = rs - ps * img.width
            val bm = Bitmap.createBitmap(img.width + pad / ps, img.height, Bitmap.Config.ARGB_8888)
            bm.copyPixelsFromBuffer(buf)
            val cr = Bitmap.createBitmap(bm, 0, 0, img.width, img.height)
            bm.recycle(); img.close()
            if (enabled) Detector.process(cr, s)
            updateUi()
            cr.recycle()
        }, wh)
    }

    private fun updateUi() {
        val now = System.currentTimeMillis()
        if (now - lastUi < 300) return
        lastUi = now
        val st = Detector.lastState.name
        val dg = Detector.lastDiag
        mh.post { statusView?.text = "$st\n$dg" }
    }

    private fun api() {
        run = true
        Thread {
            try {
                val ss = ServerSocket(8080)
                while (run) handle(ss.accept())
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
    }

    private fun handle(sock: Socket) {
        try {
            val line = BufferedReader(InputStreamReader(sock.getInputStream())).readLine() ?: return
            val p = line.split(" ").getOrNull(1) ?: "/"
            val u = Uri.parse("http://127.0.0.1$p")
            var body = json()
            when (u.path) {
                "/start" -> { enabled = true; s.enabled = true; body = "{\"enabled\":true}" }
                "/stop" -> { enabled = false; s.enabled = false; body = "{\"enabled\":false}" }
                "/state" -> body = "{\"state\":\"${Detector.lastState.name}\",\"diag\":\"${Detector.lastDiag}\"}"
                "/config" -> {
                    u.getQueryParameter("autoStart")?.let { s.autoStart = it == "1" || it == "true" }
                    u.getQueryParameter("autoUpgrade")?.let { s.autoUpgrade = it == "1" || it == "true" }
                    u.getQueryParameter("flightMode")?.toIntOrNull()?.let { s.flightMode = it }
                    u.getQueryParameter("interval")?.toLongOrNull()?.let { s.swipeInterval = it }
                    u.getQueryParameter("distance")?.toIntOrNull()?.let { s.swipeDistance = it }
                    body = json()
                }
            }
            sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n$body".toByteArray())
        } catch (_: Exception) {} finally { try { sock.close() } catch (_: Exception) {} }
    }

    private fun json() = "{\"enabled\":$enabled,\"autoStart\":${s.autoStart},\"autoUpgrade\":${s.autoUpgrade},\"flightMode\":${s.flightMode},\"swipeInterval\":${s.swipeInterval},\"swipeDistance\":${s.swipeDistance},\"state\":\"${Detector.lastState.name}\"}"

    private fun overlay() {
        if (ov != null) return
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(24, 16, 24, 16)
        }
        ll.addView(TextView(this).apply { text = "MissileBot (API :8080)"; setTextColor(Color.WHITE) })
        statusView = TextView(this).apply { text = "…"; setTextColor(Color.YELLOW); textSize = 12f }
        ll.addView(statusView)
        fun addSw(txt: String, chk: Boolean, cb: (Boolean) -> Unit) {
            ll.addView(Switch(this).apply { text = txt; setTextColor(Color.WHITE); isChecked = chk; setOnCheckedChangeListener { _, v -> cb(v) } })
        }
        addSw("Вкл", s.enabled) { enabled = it; s.enabled = it }
        addSw("Авто-старт", s.autoStart) { s.autoStart = it }
        addSw("Авто-улучшение", s.autoUpgrade) { s.autoUpgrade = it }
        addSw("Уклонение", s.flightMode == 1) { s.flightMode = if (it) 1 else 0 }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 50; y = 200 }
        mh.post { wm.addView(ll, lp); ov = ll }
    }

    override fun onDestroy() {
        run = false
        try { vd?.release() } catch (_: Exception) {}
        try { mp?.stop() } catch (_: Exception) {}
        try { ir?.close() } catch (_: Exception) {}
        dl?.let { try { (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(it) } catch (_: Exception) {} }
        ov?.let { mh.post { wm.removeView(it) } }
        wt.quitSafely()
        super.onDestroy()
    }
}

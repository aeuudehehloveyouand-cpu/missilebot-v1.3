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
    private lateinit var wm: WindowManager
    private var ov: LinearLayout? = null
    private var statusView: TextView? = null
    private lateinit var s: BotSettings
    private lateinit var wt: HandlerThread
    private lateinit var wh: Handler
    private val mh = Handler(Looper.getMainLooper())
    private var last = 0L
    private var lastUi = 0L
    private var serverSocket: ServerSocket? = null
    private val frameLock = Any()
    private var latestFrame: Bitmap? = null
    private val aiLock = Any()
    @Volatile private var aiLoopActive = false
    @Volatile private var destroyed = false
    @Volatile private var screenW = 0
    @Volatile private var screenH = 0
    @Volatile private var enabled = true
    @Volatile private var run = false

    private val aiRunnable: Runnable = object : Runnable {
        override fun run() {
            if (destroyed || !enabled || !s.aiEnabled || Detector.lastState != Detector.State.FLIGHT) {
                stopAiLoopAndRelease()
                return
            }
            val snap: Bitmap? = synchronized(frameLock) {
                val src = latestFrame
                if (src != null && !src.isRecycled) {
                    try {
                        val w = src.width; val h = src.height
                        val longest = maxOf(w, h)
                        if (longest > 768) {
                            val ratio = 768f / longest.toFloat()
                            val nw = (w * ratio).toInt().coerceAtLeast(1)
                            val nh = (h * ratio).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(src, nw, nh, true)
                        } else {
                            src.copy(Bitmap.Config.ARGB_8888, false)
                        }
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
            }
            if (snap != null && !snap.isRecycled) {
                val sw = if (screenW > 1) screenW else snap.width
                val sh = if (screenH > 1) screenH else snap.height
                try {
                    AiClient.sendFrame(snap, s) { action ->
                        if (!destroyed && enabled && s.aiEnabled && Detector.lastState == Detector.State.FLIGHT) {
                            Detector.executeAction(action, sw, sh)
                        }
                    }
                } finally {
                    if (!snap.isRecycled) snap.recycle()
                }
            }
            val interval = 1000L / s.aiFps.coerceIn(BotSettings.MIN_AI_FPS, BotSettings.MAX_AI_FPS)
            synchronized(aiLock) {
                if (!destroyed && aiLoopActive && enabled && s.aiEnabled && Detector.lastState == Detector.State.FLIGHT) {
                    wh.postDelayed(this, interval)
                } else {
                    aiLoopActive = false
                }
            }
        }
    }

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
            overlay()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        try {
            val dm = resources.displayMetrics
            val w = dm.widthPixels; val h = dm.heightPixels; val d = dm.densityDpi
            screenW = w; screenH = h
            ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            vd = mp?.createVirtualDisplay("cap", w, h, d,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir?.surface, null, wh)
            ir?.setOnImageAvailableListener({ r ->
                var cr: Bitmap? = null
                var crOwnedByLatest = false
                try {
                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        val now = System.currentTimeMillis()
                        if (now - last < 120) return@setOnImageAvailableListener
                        last = now
                        val pl = img.planes[0]; val buf = pl.buffer
                        val ps = pl.pixelStride; val rs = pl.rowStride
                        val pad = rs - ps * img.width
                        val padPixels = if (pad > 0 && ps > 0) pad / ps else 0
                        val bm = Bitmap.createBitmap(img.width + padPixels, img.height, Bitmap.Config.ARGB_8888)
                        try {
                            bm.copyPixelsFromBuffer(buf)
                            cr = if (padPixels == 0) {
                                bm
                            } else {
                                val cropped = Bitmap.createBitmap(bm, 0, 0, img.width, img.height)
                                bm.recycle()
                                cropped
                            }
                        } catch (e: Exception) {
                            if (cr !== bm && !bm.isRecycled) bm.recycle()
                            throw e
                        }
                    } finally {
                        img.close()
                    }
                    val frame = cr ?: return@setOnImageAvailableListener
                    screenW = frame.width; screenH = frame.height

                    val prevState = Detector.lastState
                    if (enabled) Detector.process(frame, s, skipAiInProcess = true)
                    val curState = Detector.lastState

                    if (!destroyed && enabled && s.aiEnabled && curState == Detector.State.FLIGHT) {
                        var old: Bitmap?
                        synchronized(frameLock) {
                            old = latestFrame
                            latestFrame = frame
                            crOwnedByLatest = true
                        }
                        old?.let { if (!it.isRecycled) it.recycle() }
                        ensureAiLoop()
                    } else if (prevState == Detector.State.FLIGHT || aiLoopActive) {
                        stopAiLoopAndRelease()
                    }
                    updateUi()
                } catch (_: Exception) {
                } finally {
                    if (!crOwnedByLatest && cr != null && !cr.isRecycled) {
                        cr.recycle()
                    }
                }
            }, wh)
        } catch (_: Exception) {}
    }

    private fun ensureAiLoop() {
        synchronized(aiLock) {
            if (destroyed || aiLoopActive || !enabled || !s.aiEnabled || Detector.lastState != Detector.State.FLIGHT) return
            aiLoopActive = true
            wh.removeCallbacks(aiRunnable)
            wh.post(aiRunnable)
        }
    }

    private fun stopAiLoopAndRelease() {
        synchronized(aiLock) {
            aiLoopActive = false
            wh.removeCallbacks(aiRunnable)
        }
        Detector.releaseHold()
        val old: Bitmap?
        synchronized(frameLock) {
            old = latestFrame
            latestFrame = null
        }
        old?.let { if (!it.isRecycled) it.recycle() }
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
                serverSocket = ss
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
                "/start" -> {
                    enabled = true; s.enabled = true
                    ensureAiLoop()
                    body = "{\"enabled\":true}"
                }
                "/stop" -> {
                    enabled = false; s.enabled = false
                    stopAiLoopAndRelease()
                    body = "{\"enabled\":false}"
                }
                "/state" -> body = "{\"state\":\"${Detector.lastState.name}\",\"diag\":\"${escapeJson(Detector.lastDiag)}\"}"
                "/config" -> {
                    u.getQueryParameter("autoStart")?.let { s.autoStart = it == "1" || it == "true" }
                    u.getQueryParameter("autoUpgrade")?.let { s.autoUpgrade = it == "1" || it == "true" }
                    u.getQueryParameter("flightMode")?.toIntOrNull()?.let { s.flightMode = it }
                    u.getQueryParameter("interval")?.toLongOrNull()?.let { s.swipeInterval = it }
                    u.getQueryParameter("distance")?.toIntOrNull()?.let { s.swipeDistance = it }
                    u.getQueryParameter("aiEnabled")?.let {
                        val v = it == "1" || it == "true"
                        s.aiEnabled = v
                        if (v) ensureAiLoop() else stopAiLoopAndRelease()
                    }
                    u.getQueryParameter("aiFps")?.toIntOrNull()?.let {
                        s.aiFps = it.coerceIn(BotSettings.MIN_AI_FPS, BotSettings.MAX_AI_FPS)
                    }
                    body = json()
                }
            }
            sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n$body".toByteArray())
        } catch (_: Exception) {} finally { try { sock.close() } catch (_: Exception) {} }
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "")

    private fun json() = "{\"enabled\":$enabled,\"autoStart\":${s.autoStart},\"autoUpgrade\":${s.autoUpgrade},\"flightMode\":${s.flightMode},\"swipeInterval\":${s.swipeInterval},\"swipeDistance\":${s.swipeDistance},\"aiEnabled\":${s.aiEnabled},\"aiFps\":${s.aiFps},\"state\":\"${Detector.lastState.name}\"}"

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
        addSw("Вкл", s.enabled) {
            enabled = it; s.enabled = it
            if (it) ensureAiLoop() else stopAiLoopAndRelease()
        }
        addSw("Авто-старт", s.autoStart) { s.autoStart = it }
        addSw("Авто-улучшение", s.autoUpgrade) { s.autoUpgrade = it }
        addSw("Уклонение", s.flightMode == 1) { s.flightMode = if (it) 1 else 0 }
        addSw("AI-режим", s.aiEnabled) {
            s.aiEnabled = it
            if (it) ensureAiLoop() else stopAiLoopAndRelease()
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 50; y = 200 }
        mh.post {
            if (!destroyed && ov == null) {
                try {
                    wm.addView(ll, lp)
                    ov = ll
                } catch (_: Exception) {}
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        run = false
        stopAiLoopAndRelease()
        try { serverSocket?.close() } catch (_: Exception) {}
        try { vd?.release() } catch (_: Exception) {}
        try { mp?.stop() } catch (_: Exception) {}
        try { ir?.close() } catch (_: Exception) {}
        val view = ov
        ov = null
        view?.let { mh.post { try { wm.removeView(it) } catch (_: Exception) {} } }
        wt.quitSafely()
        super.onDestroy()
    }
}


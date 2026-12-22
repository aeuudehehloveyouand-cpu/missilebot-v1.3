package com.example.missilebot
import android.graphics.Bitmap
import android.graphics.Color

object Detector {
    enum class State { MENU, FLIGHT, RESULT, UNKNOWN }
    @Volatile var lastState: State = State.UNKNOWN
    @Volatile var lastDiag: String = ""

    fun process(bmp: Bitmap, s: BotSettings) {
        val w = bmp.width; val h = bmp.height
        val sw = (w / 4).coerceAtLeast(1); val sh = (h / 4).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, false)
        val res = detect(small)
        lastState = res.first
        lastDiag = res.second
        val sx = w.toFloat() / sw; val sy = h.toFloat() / sh
        when (res.first) {
            State.MENU -> menu(small, sx, sy, s)
            State.FLIGHT -> flight(small, sx, sy, s)
            State.RESULT -> result(small, sx, sy)
            State.UNKNOWN -> {}
        }
        small.recycle()
    }

    private fun detect(b: Bitmap): Pair<State, String> {
        val w = b.width; val h = b.height
        var teal = 0; var t = 0
        for (y in h * 2 / 3 until h step 3) for (x in 0 until w step 3) {
            val c = b.getPixel(x, y); t++
            val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
            if (g > 130 && g > r + 30 && bl < g + 40) teal++
        }
        val tealPct = if (t > 0) teal * 100f / t else 0f

        var orange = 0; t = 0
        for (y in h / 6 until h / 2 step 3) for (x in w * 2 / 3 until w step 3) {
            val c = b.getPixel(x, y); t++
            val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
            if (r > 170 && g > 90 && g < r && bl < 90) orange++
        }
        val orangePct = if (t > 0) orange * 100f / t else 0f

        var sky = 0; t = 0
        for (y in 0 until h / 2 step 4) for (x in 0 until w step 4) {
            val c = b.getPixel(x, y); t++
            val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
            if (bl > 140 && bl > r + 20) sky++
        }
        val skyPct = if (t > 0) sky * 100f / t else 0f

        val diag = "t=${"%.1f".format(tealPct)} o=${"%.1f".format(orangePct)} s=${"%.1f".format(skyPct)}"
        val st = when {
            orangePct > 0.8f -> State.RESULT
            tealPct > 1.0f -> State.MENU
            skyPct > 10f -> State.FLIGHT
            else -> State.UNKNOWN
        }
        return st to diag
    }

    private fun menu(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val w = b.width; val h = b.height
        if (s.autoUpgrade) {
            for (fx in listOf(0.25f, 0.5f, 0.75f)) {
                BotAccessibilityService.tap(w * fx * sx, h * 0.82f * sy)
                Thread.sleep(350)
            }
        }
        if (s.autoStart) {
            BotAccessibilityService.tap(w * 0.5f * sx, h * 0.58f * sy)
            Thread.sleep(900)
        }
        Thread.sleep(1200)
    }

    private fun flight(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val now = System.currentTimeMillis()
        if (now - s.lastSwipe < s.swipeInterval) return
        s.lastSwipe = now
        val w = b.width; val h = b.height
        val cx = w * 0.5f * sx; val cy = h * 0.75f * sy; val d = s.swipeDistance.toFloat()
        if (s.flightMode == 0) {
            BotAccessibilityService.swipe(cx, cy, cx + s.swipeDir * d, cy, 200)
            s.swipeDir *= -1
        } else {
            var ld = 0; var rd = 0
            for (y in h / 4 until h * 3 / 4 step 4) {
                for (x in 0 until w / 2 step 4) if (isDark(b.getPixel(x, y))) ld++
                for (x in w / 2 until w step 4) if (isDark(b.getPixel(x, y))) rd++
            }
            if (ld > rd + 5) BotAccessibilityService.swipe(cx, cy, cx + d, cy, 150)
            else if (rd > ld + 5) BotAccessibilityService.swipe(cx, cy, cx - d, cy, 150)
        }
    }

    private fun isDark(c: Int) = Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 90

    private fun result(b: Bitmap, sx: Float, sy: Float) {
        BotAccessibilityService.tap(b.width * 0.86f * sx, b.height * 0.28f * sy)
        Thread.sleep(1200)
    }
}

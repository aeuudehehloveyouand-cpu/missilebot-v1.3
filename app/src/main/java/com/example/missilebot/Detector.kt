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
        val yStart = (h * 0.65f).toInt(); val yEnd = (h * 0.95f).toInt()
        val xStart = (w * 0.28f).toInt(); val xEnd = (w * 0.72f).toInt()
        for (y in yStart until yEnd step 2) {
            for (x in xStart until xEnd step 2) {
                val c = b.getPixel(x, y); t++
                val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
                if (g > 130 && g > r + 25 && bl > 60) teal++
            }
        }
        val tealPct = if (t > 0) teal * 100f / t else 0f

        var orange = 0; t = 0
        val oyS = (h * 0.30f).toInt(); val oyE = (h * 0.78f).toInt()
        val oxS = (w * 0.30f).toInt(); val oxE = (w * 0.70f).toInt()
        for (y in oyS until oyE step 2) {
            for (x in oxS until oxE step 2) {
                val c = b.getPixel(x, y); t++
                val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
                if (r > 180 && g > 110 && bl < 90) orange++
            }
        }
        val orangePct = if (t > 0) orange * 100f / t else 0f

        val diag = "t=${"%.1f".format(tealPct)} o=${"%.1f".format(orangePct)}"
        val st = when {
            tealPct > 1.8f -> State.MENU
            orangePct > 1.5f -> State.RESULT
            else -> State.FLIGHT
        }
        return st to diag
    }

    private fun menu(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val w = b.width; val h = b.height
        if (s.autoUpgrade) {
            for (fx in listOf(0.345f, 0.495f, 0.645f)) {
                BotAccessibilityService.tap(w * fx * sx, h * 0.87f * sy)
                Thread.sleep(250)
            }
        }
        if (s.autoStart) {
            BotAccessibilityService.tap(w * 0.50f * sx, h * 0.59f * sy)
            Thread.sleep(800)
        }
        Thread.sleep(800)
    }

    private fun flight(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val now = System.currentTimeMillis()
        if (now - s.lastSwipe < s.swipeInterval) return
        s.lastSwipe = now
        val w = b.width; val h = b.height
        val cx = w * 0.5f * sx; val cy = h * 0.70f * sy; val d = s.swipeDistance.toFloat()
        if (s.flightMode == 0) {
            BotAccessibilityService.swipe(cx, cy, cx + s.swipeDir * d, cy, 180)
            s.swipeDir *= -1
        } else {
            var ld = 0; var rd = 0
            val yS = (h * 0.25f).toInt(); val yE = (h * 0.70f).toInt()
            val xS = (w * 0.28f).toInt(); val xE = (w * 0.72f).toInt()
            val xm = (w * 0.50f).toInt()
            for (y in yS until yE step 3) {
                for (x in xS until xm step 3) if (isDark(b.getPixel(x, y))) ld++
                for (x in xm until xE step 3) if (isDark(b.getPixel(x, y))) rd++
            }
            if (ld > rd + 5) BotAccessibilityService.swipe(cx, cy, cx + d, cy, 150)
            else if (rd > ld + 5) BotAccessibilityService.swipe(cx, cy, cx - d, cy, 150)
        }
    }

    private fun isDark(c: Int) = Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 90

    private fun result(b: Bitmap, sx: Float, sy: Float) {
        BotAccessibilityService.tap(b.width * 0.50f * sx, b.height * 0.62f * sy)
        Thread.sleep(900)
    }
}

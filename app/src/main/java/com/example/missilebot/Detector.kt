package com.example.missilebot
import android.graphics.Bitmap
import android.graphics.Color
object Detector {
    enum class State { MENU, FLIGHT, RESULT, UNKNOWN }
    fun process(bmp: Bitmap, s: BotSettings) {
        val w = bmp.width; val h = bmp.height
        val sw = w / 4; val sh = h / 4
        if (sw < 1 || sh < 1) return
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, false)
        val st = detect(small)
        val sx = w.toFloat() / sw; val sy = h.toFloat() / sh
        when (st) {
            State.MENU -> menu(small, sx, sy, s)
            State.FLIGHT -> flight(small, sx, sy, s)
            State.RESULT -> result(small, sx, sy)
            State.UNKNOWN -> {}
        }
        small.recycle()
    }
    private fun detect(b: Bitmap): State {
        val w = b.width; val h = b.height
        var g = 0; var t = 0
        for (y in h*2/3 until h step 4) for (x in 0 until w step 4) {
            val c = b.getPixel(x, y); t++
            if (Color.green(c) > 180 && Color.red(c) < 100 && Color.blue(c) < 150) g++
        }
        if (t > 0 && g.toFloat()/t > 0.05f) return State.MENU
        var o = 0; t = 0
        for (y in h/4 until h*3/4 step 4) for (x in w/4 until w*3/4 step 4) {
            val c = b.getPixel(x, y); t++
            if (Color.red(c) > 200 && Color.green(c) > 120 && Color.blue(c) < 80) o++
        }
        if (t > 0 && o.toFloat()/t > 0.03f) return State.RESULT
        var bl = 0; t = 0
        for (y in 0 until h step 8) for (x in 0 until w step 8) {
            val c = b.getPixel(x, y); t++
            if (Color.blue(c) > 150 && Color.red(c) < 150) bl++
        }
        if (t > 0 && bl.toFloat()/t > 0.3f) return State.FLIGHT
        return State.UNKNOWN
    }
    private fun menu(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val w = b.width; val h = b.height
        if (s.autoUpgrade) for (fx in listOf(0.25f, 0.5f, 0.75f)) {
            BotAccessibilityService.tap((w*fx) * sx, (h*0.8f) * sy); Thread.sleep(300)
        }
        if (s.autoStart) {
            BotAccessibilityService.tap((w/2f) * sx, (h*0.58f) * sy); Thread.sleep(800)
        }
        Thread.sleep(1000)
    }
    private fun flight(b: Bitmap, sx: Float, sy: Float, s: BotSettings) {
        val now = System.currentTimeMillis()
        if (now - s.lastSwipe < s.swipeInterval) return
        s.lastSwipe = now
        val w = b.width; val h = b.height
        val cx = (w/2f) * sx; val cy = (h*0.75f) * sy; val d = s.swipeDistance.toFloat()
        if (s.flightMode == 0) {
            BotAccessibilityService.swipe(cx, cy, cx + s.swipeDir * d, cy, 200)
            s.swipeDir *= -1
        } else {
            var ld = 0; var rd = 0
            for (y in h/4 until h*3/4 step 4) {
                for (x in 0 until w/2 step 4) if (isDark(b.getPixel(x, y))) ld++
                for (x in w/2 until w step 4) if (isDark(b.getPixel(x, y))) rd++
            }
            if (ld > rd) BotAccessibilityService.swipe(cx, cy, cx + d, cy, 150)
            else if (rd > ld) BotAccessibilityService.swipe(cx, cy, cx - d, cy, 150)
        }
    }
    private fun isDark(c: Int) = Color.red(c) < 80 && Color.green(c) < 80 && Color.blue(c) < 80
    private fun result(b: Bitmap, sx: Float, sy: Float) {
        BotAccessibilityService.tap((b.width*0.85f) * sx, (b.height*0.28f) * sy)
        Thread.sleep(1000)
    }
}

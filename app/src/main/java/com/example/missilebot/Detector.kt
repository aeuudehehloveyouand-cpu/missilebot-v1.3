package com.example.missilebot
import android.graphics.Bitmap
import android.graphics.Color

object Detector {
    enum class State { MENU, FLIGHT, RESULT, UNKNOWN }
    @Volatile var lastState: State = State.UNKNOWN
    @Volatile var lastDiag: String = ""
    @Volatile var isHolding: Boolean = false
    @Volatile var lastAiActionDiag: String = ""
    @Volatile private var lastAiTime = 0L
    @Volatile private var prevState: State = State.UNKNOWN

    fun process(bmp: Bitmap, s: BotSettings, skipAiInProcess: Boolean = false) {
        if (bmp.isRecycled) return
        val w = bmp.width; val h = bmp.height
        if (w <= 0 || h <= 0) return
        val sw = (w / 4).coerceAtLeast(1); val sh = (h / 4).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, false)
        try {
            val res = detect(small)
            val newState = res.first
            if (prevState == State.FLIGHT && newState != State.FLIGHT) {
                releaseHold()
            }
            prevState = newState
            lastState = newState
            lastDiag = res.second
            val sx = w.toFloat() / sw; val sy = h.toFloat() / sh
            when (newState) {
                State.MENU -> menu(small, sx, sy, s)
                State.FLIGHT -> {
                    if (s.aiEnabled) {
                        val aiErr = AiClient.lastError
                        val extra = if (aiErr.isNotEmpty()) "err=$aiErr" else lastAiActionDiag
                        lastDiag = if (extra.isNotEmpty()) "${res.second} AI $extra" else "${res.second} AI"
                        if (!skipAiInProcess) {
                            val now = System.currentTimeMillis()
                            val interval = 1000L / s.aiFps.coerceIn(BotSettings.MIN_AI_FPS, BotSettings.MAX_AI_FPS)
                            if (now - lastAiTime >= interval) {
                                lastAiTime = now
                                AiClient.sendFrame(bmp, s) { action ->
                                    if (s.aiEnabled && lastState == State.FLIGHT) {
                                        executeAction(action, w, h)
                                    }
                                }
                            }
                        }
                    } else {
                        flightLocal(small, w, h, s, res.second)
                    }
                }
                State.RESULT -> result(small, sx, sy)
                State.UNKNOWN -> {}
            }
        } finally {
            if (small !== bmp && !small.isRecycled) small.recycle()
        }
    }

    fun executeAction(action: AiClient.Action, screenW: Int, screenH: Int) {
        if (screenW <= 1 || screenH <= 1) return
        val cx = screenW * 0.5f
        val cy = screenH * 0.70f
        when (action) {
            is AiClient.Action.Swipe -> {
                isHolding = false
                lastAiActionDiag = "sw(${action.dx.toInt()},${action.dy.toInt()})"
            }
            is AiClient.Action.Hold -> {
                isHolding = true
                lastAiActionDiag = "hold(${action.duration})"
            }
            is AiClient.Action.Release -> {
                isHolding = false
                lastAiActionDiag = "rel"
            }
            is AiClient.Action.None -> {
                return
            }
        }
        BotAccessibilityService.performAction(action, cx, cy, screenW.toFloat(), screenH.toFloat())
        isHolding = BotAccessibilityService.isHolding
    }

    fun releaseHold() {
        val wasHolding = isHolding || BotAccessibilityService.isHolding
        isHolding = false
        if (wasHolding) {
            BotAccessibilityService.release()
        }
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

    private fun flightLocal(b: Bitmap, screenW: Int, screenH: Int, s: BotSettings, baseDiag: String) {
        val w = b.width; val h = b.height

        // 1. Altitude analysis (upper third of game area)
        var skyCount = 0; var skyTotal = 0; var topDark = 0
        val ayS = (h * 0.05f).toInt(); val ayE = (h * 0.33f).toInt()
        val axS = (w * 0.28f).toInt(); val axE = (w * 0.72f).toInt()
        for (y in ayS until ayE step 3) {
            for (x in axS until axE step 3) {
                val c = b.getPixel(x, y); skyTotal++
                val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
                if (bl > 130 && bl > r + 25 && bl > g + 10) skyCount++
                if (isDark(c)) topDark++
            }
        }
        val skyPct = if (skyTotal > 0) skyCount * 100f / skyTotal else 0f
        val tooHigh = skyPct > 55f && topDark <= 2

        // 2. Fuel analysis (left/top region)
        var fuelWarn = 0; var fuelTotal = 0
        val fyS = (h * 0.05f).toInt(); val fyE = (h * 0.30f).toInt()
        val fxS = (w * 0.28f).toInt(); val fxE = (w * 0.55f).toInt()
        for (y in fyS until fyE step 3) {
            for (x in fxS until fxE step 3) {
                val c = b.getPixel(x, y); fuelTotal++
                val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c)
                val isYellow = r > 180 && g > 150 && bl < 100
                val isRed = r > 170 && g < 90 && bl < 90
                if (isYellow || isRed) fuelWarn++
            }
        }
        val fuelWarnPct = if (fuelTotal > 0) fuelWarn * 100f / fuelTotal else 0f
        val fuelLow = fuelWarnPct > 3f && fuelWarn >= 3

        // 3. Obstacle / hazard search in central area
        var ld = 0; var rd = 0
        val yS = (h * 0.25f).toInt(); val yE = (h * 0.72f).toInt()
        val xS = (w * 0.28f).toInt(); val xE = (w * 0.72f).toInt()
        val xm = (w * 0.50f).toInt()
        for (y in yS until yE step 3) {
            for (x in xS until xm step 3) {
                val c = b.getPixel(x, y)
                if (isDark(c) || isRedHazard(c)) ld++
            }
            for (x in xm until xE step 3) {
                val c = b.getPixel(x, y)
                if (isDark(c) || isRedHazard(c)) rd++
            }
        }

        val modeTag = if (tooHigh) "HI" else if (fuelLow) "LF" else "OK"
        lastDiag = "$baseDiag sky=${skyPct.toInt()}% f=${if (fuelLow) "LOW" else "ok"} l=$ld r=$rd $modeTag"

        val activelyHolding = BotAccessibilityService.isHolding
        if (!activelyHolding) isHolding = false
        if ((fuelLow || tooHigh) && activelyHolding) {
            releaseHold()
        }

        val now = System.currentTimeMillis()
        if (now - s.lastSwipe < s.swipeInterval) return
        s.lastSwipe = now

        val baseDist = s.swipeDistance.toFloat().coerceAtLeast(80f)
        val effDist = if (fuelLow) (baseDist * 0.55f).coerceAtLeast(80f) else baseDist
        val effDur = if (fuelLow) 110L else 160L

        when {
            tooHigh -> {
                executeAction(AiClient.Action.Swipe(0f, effDist, effDur), screenW, screenH)
            }
            s.flightMode == 1 && ld > rd + 5 -> {
                executeAction(AiClient.Action.Swipe(effDist, 0f, effDur), screenW, screenH)
            }
            s.flightMode == 1 && rd > ld + 5 -> {
                executeAction(AiClient.Action.Swipe(-effDist, 0f, effDur), screenW, screenH)
            }
            else -> {
                val zigDist = if (fuelLow) (effDist * 0.7f).coerceAtLeast(60f) else effDist
                executeAction(AiClient.Action.Swipe(s.swipeDir * zigDist, 0f, effDur), screenW, screenH)
                s.swipeDir *= -1
            }
        }
    }

    private fun isDark(c: Int) = Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 90
    private fun isRedHazard(c: Int) = Color.red(c) > 170 && Color.green(c) < 80 && Color.blue(c) < 80

    private fun result(b: Bitmap, sx: Float, sy: Float) {
        BotAccessibilityService.tap(b.width * 0.50f * sx, b.height * 0.62f * sy)
        Thread.sleep(900)
    }
}


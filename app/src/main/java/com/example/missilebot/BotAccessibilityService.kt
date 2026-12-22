package com.example.missilebot
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
class BotAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {
        release()
    }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        release()
        instance = null
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        release()
        instance = null
        super.onDestroy()
    }
    companion object {
        @Volatile var instance: BotAccessibilityService? = null; private set
        @Volatile var isHolding: Boolean = false; private set
        private val h = Handler(Looper.getMainLooper())
        private val holdLock = Any()
        private var activeHoldStroke: GestureDescription.StrokeDescription? = null
        private var activeHoldCompleted = false
        private var lastHoldX = 0f
        private var lastHoldY = 0f

        fun tap(x: Float, y: Float) {
            val s = instance ?: return
            if (!x.isFinite() || !y.isFinite()) return
            clearHoldState()
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50))
                .build()
            h.post {
                try { s.dispatchGesture(g, null, null) } catch (_: Exception) {}
            }
        }

        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, d: Long) {
            val s = instance ?: return
            if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) return
            val dur = d.coerceIn(10L, 5000L)
            clearHoldState()
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0, dur))
                .build()
            h.post {
                try { s.dispatchGesture(g, null, null) } catch (_: Exception) {}
            }
        }

        fun hold(x: Float, y: Float, duration: Long) {
            val s = instance ?: return
            if (!x.isFinite() || !y.isFinite()) return
            val dur = duration.coerceIn(50L, 5000L)
            val stroke = GestureDescription.StrokeDescription(
                Path().apply { moveTo(x, y) },
                0,
                dur,
                true
            )
            synchronized(holdLock) {
                activeHoldStroke = stroke
                activeHoldCompleted = false
                lastHoldX = x
                lastHoldY = y
                isHolding = true
            }
            val g = GestureDescription.Builder().addStroke(stroke).build()
            val cb = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    // Claim-once: clear hold state under lock so only one caller invokes releaseStroke().
                    val shouldRelease = synchronized(holdLock) {
                        if (activeHoldStroke === stroke) {
                            activeHoldStroke = null
                            activeHoldCompleted = false
                            isHolding = false
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldRelease) {
                        releaseStroke(stroke, x, y, completed = true)
                    }
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    synchronized(holdLock) {
                        if (activeHoldStroke === stroke) {
                            activeHoldStroke = null
                            activeHoldCompleted = false
                            isHolding = false
                        }
                    }
                }
            }
            h.post {
                try {
                    if (!s.dispatchGesture(g, cb, null)) {
                        synchronized(holdLock) {
                            if (activeHoldStroke === stroke) {
                                activeHoldStroke = null
                                activeHoldCompleted = false
                                isHolding = false
                            }
                        }
                    }
                } catch (_: Exception) {
                    synchronized(holdLock) {
                        if (activeHoldStroke === stroke) {
                            activeHoldStroke = null
                            activeHoldCompleted = false
                            isHolding = false
                        }
                    }
                }
            }
        }

        fun release() {
            val stroke: GestureDescription.StrokeDescription?
            val completed: Boolean
            val hx: Float
            val hy: Float
            synchronized(holdLock) {
                stroke = activeHoldStroke
                completed = activeHoldCompleted
                hx = lastHoldX
                hy = lastHoldY
                activeHoldStroke = null
                activeHoldCompleted = false
                isHolding = false
            }
            if (stroke != null) {
                releaseStroke(stroke, hx, hy, completed)
            }
        }

        fun performAction(action: AiClient.Action, cx: Float, cy: Float, maxW: Float, maxH: Float) {
            if (maxW <= 1f || maxH <= 1f || !cx.isFinite() || !cy.isFinite()) return
            val clampedCx = cx.coerceIn(1f, maxW - 1f)
            val clampedCy = cy.coerceIn(1f, maxH - 1f)
            when (action) {
                is AiClient.Action.Swipe -> {
                    val dx = if (action.dx.isFinite()) action.dx else 0f
                    val dy = if (action.dy.isFinite()) action.dy else 0f
                    val x2 = (clampedCx + dx).coerceIn(1f, maxW - 1f)
                    val y2 = (clampedCy + dy).coerceIn(1f, maxH - 1f)
                    swipe(clampedCx, clampedCy, x2, y2, action.duration.coerceIn(50L, 2000L))
                }
                is AiClient.Action.Hold -> {
                    hold(clampedCx, clampedCy, action.duration.coerceIn(50L, 5000L))
                }
                is AiClient.Action.Release -> release()
                is AiClient.Action.None -> {}
            }
        }

        private fun clearHoldState() {
            synchronized(holdLock) {
                activeHoldStroke = null
                activeHoldCompleted = false
                isHolding = false
            }
        }

        private fun releaseStroke(
            stroke: GestureDescription.StrokeDescription,
            x: Float,
            y: Float,
            completed: Boolean
        ) {
            synchronized(holdLock) {
                if (activeHoldStroke === stroke) {
                    activeHoldStroke = null
                    activeHoldCompleted = false
                    isHolding = false
                }
            }
            val s = instance ?: return
            h.post {
                try {
                    val endStroke = if (completed) {
                        stroke.continueStroke(Path().apply { moveTo(x, y) }, 0, 10, false)
                    } else {
                        // In-flight hold cannot call continueStroke before onCompleted;
                        // dispatching a short tap interrupts the active gesture cleanly.
                        GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 10, false)
                    }
                    val g = GestureDescription.Builder().addStroke(endStroke).build()
                    s.dispatchGesture(g, null, null)
                } catch (_: Exception) {}
            }
        }
    }
}


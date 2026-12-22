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
    override fun onInterrupt() {}
    companion object {
        var instance: BotAccessibilityService? = null; private set
        private val h = Handler(Looper.getMainLooper())
        fun tap(x: Float, y: Float) {
            val s = instance ?: return
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50)).build()
            h.post { s.dispatchGesture(g, null, null) }
        }
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, d: Long) {
            val s = instance ?: return
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0, d)).build()
            h.post { s.dispatchGesture(g, null, null) }
        }
    }
}

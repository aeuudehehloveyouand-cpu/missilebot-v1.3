package com.example.missilebot
import android.content.Context
class BotSettings(ctx: Context) {
    private val p = ctx.getSharedPreferences("bot", 0)
    var enabled: Boolean get() = p.getBoolean("enabled", true); set(v) = p.edit().putBoolean("enabled", v).apply()
    var autoStart: Boolean get() = p.getBoolean("autoStart", true); set(v) = p.edit().putBoolean("autoStart", v).apply()
    var autoUpgrade: Boolean get() = p.getBoolean("autoUpgrade", true); set(v) = p.edit().putBoolean("autoUpgrade", v).apply()
    var flightMode: Int get() = p.getInt("flightMode", 0); set(v) = p.edit().putInt("flightMode", v).apply()
    var swipeInterval: Long get() = p.getLong("swipeInterval", 400L); set(v) = p.edit().putLong("swipeInterval", v).apply()
    var swipeDistance: Int get() = p.getInt("swipeDistance", 300); set(v) = p.edit().putInt("swipeDistance", v).apply()
    var lastSwipe = 0L
    var swipeDir = 1
}

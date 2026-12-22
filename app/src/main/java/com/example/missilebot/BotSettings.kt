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
    var aiEnabled: Boolean get() = p.getBoolean("aiEnabled", false); set(v) = p.edit().putBoolean("aiEnabled", v).apply()
    var aiUrl: String get() = p.getString("aiUrl", DEFAULT_AI_URL) ?: DEFAULT_AI_URL; set(v) = p.edit().putString("aiUrl", v).apply()
    var aiKey: String get() = p.getString("aiKey", "") ?: ""; set(v) = p.edit().putString("aiKey", v).apply()
    var aiModel: String get() = p.getString("aiModel", DEFAULT_AI_MODEL) ?: DEFAULT_AI_MODEL; set(v) = p.edit().putString("aiModel", v).apply()
    var aiFps: Int
        get() = p.getInt("aiFps", 2).coerceIn(MIN_AI_FPS, MAX_AI_FPS)
        set(v) = p.edit().putInt("aiFps", v.coerceIn(MIN_AI_FPS, MAX_AI_FPS)).apply()
    @Volatile var lastSwipe = 0L
    @Volatile var swipeDir = 1

    companion object {
        const val DEFAULT_AI_URL = "https://api.openai.com/v1/chat/completions"
        const val DEFAULT_AI_MODEL = "gpt-4o-mini"
        const val MIN_AI_FPS = 1
        const val MAX_AI_FPS = 5
    }
}


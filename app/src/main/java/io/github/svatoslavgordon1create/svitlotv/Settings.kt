package io.github.svatoslavgordon1create.svitlotv

import android.content.Context

/** User settings, read live by the capture loop. */
object Settings {
    @Volatile var brightness = 100      // %
    @Volatile var smoothing = 1         // 0 = швидко, 1 = середньо, 2 = плавно
    @Volatile var fx4d = 1              // 0 = вимк, 1 = звичайний, 2 = сильний
    @Volatile var saturation = 1        // 0 = природні, 1 = яскраві, 2 = дуже яскраві
    @Volatile var edge = 35             // % of the screen width each side looks at

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("svitlo_tv", Context.MODE_PRIVATE)
        brightness = p.getInt("brightness", 100)
        smoothing = p.getInt("smoothing", 1)
        fx4d = p.getInt("fx4d", 1)
        saturation = p.getInt("saturation", 1)
        edge = p.getInt("edge", 35)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences("svitlo_tv", Context.MODE_PRIVATE).edit()
            .putInt("brightness", brightness).putInt("smoothing", smoothing)
            .putInt("fx4d", fx4d).putInt("saturation", saturation).putInt("edge", edge)
            .apply()
    }
}

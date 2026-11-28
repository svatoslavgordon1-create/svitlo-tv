package io.github.svatoslavgordon1create.svitlotv

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** A light the AI picked for a mood: colours + one of the motions below. */
class Mood(
    val name: String,
    val colors: List<FloatArray>,
    val motion: String,
    val speed: Float,
    val offset: Float,
    val brightness: Int,
    val explanation: String,
)

/** Same motions as the phone app (index.html → PAT), so the AI can use one vocabulary for both. */
object MoodEngine {
    val MOTIONS = listOf("flow", "xfade", "pulse", "breathe", "drift", "sparkle", "comet", "wave", "updown",
        "pendulum", "mirror", "twinkle", "pingpong", "heart", "chase", "jump", "glitch", "strobe")

    private fun fract(x: Double) = x - floor(x)
    private fun rnd(k: Double) = fract(sin(k * 12.9898 + 78.233) * 43758.5453)
    private fun noise(x: Double): Double {
        val i = floor(x); val f = x - i; val u = f * f * (3 - 2 * f)
        return rnd(i) * (1 - u) + rnd(i + 1) * u
    }
    private fun clamp(x: Double, a: Double = 0.0, b: Double = 1.0) = max(a, min(b, x))
    private fun mix(a: FloatArray, b: FloatArray, k: Double) =
        FloatArray(3) { (a[it] + (b[it] - a[it]) * k).toFloat() }
    private fun sc(c: FloatArray, k: Double) = FloatArray(3) { (c[it] * k).toFloat() }
    private val BLACK = floatArrayOf(0f, 0f, 0f)
    private val WHITE = floatArrayOf(255f, 255f, 255f)

    private fun palAt(p: List<FloatArray>, x0: Double): FloatArray {
        val x = fract(x0) * p.size
        val i = floor(x).toInt()
        return mix(p[i % p.size], p[(i + 1) % p.size], x - i)
    }
    private fun palStep(p: List<FloatArray>, x: Double): FloatArray {
        val n = p.size
        val k = ((floor(x).toInt() % n) + n) % n
        return p[k]
    }
    private fun heartK(p: Double) = when {
        p < .1 -> p / .1
        p < .2 -> 1 - (p - .1) / .1 * .65
        p < .3 -> .35 + (p - .2) / .1 * .65
        else -> max(.04, 1 - (p - .3) * 1.6)
    }

    /** Colour of stick [i] (0/1) at time [t] seconds. */
    fun color(m: Mood, t: Double, i: Int): FloatArray {
        val p = m.colors
        val s = m.speed.toDouble()
        val o = m.offset.toDouble()
        val odd = i % 2
        return when (m.motion) {
            "flow" -> palAt(p, t * .15 * s + i * o)
            "jump" -> palStep(p, floor(t * 1.2 * s + i * o * 2))
            "pulse" -> { val x = t * .6 * s + i * o; sc(palStep(p, floor(x)), sin(fract(x) * PI).pow(2)) }
            "breathe" -> { val x = t * .22 * s + i * o; sc(palStep(p, floor(x)), .03 + .97 * sin(fract(x) * PI).pow(2)) }
            "drift" -> sc(palAt(p, noise(t * .25 * s + i * o * 20) * 2), .5 + .5 * noise(t * .7 * s + i * 9 + 50))
            "sparkle" -> { val q = floor(t * 10 * s); if (rnd(q * 7.1 + i * 131) > .8) palStep(p, q + i) else sc(palAt(p, t * .05 * s + i * o), .22) }
            "comet" -> { val x = t * .8 * s + i * o; sc(palStep(p, floor(x)), (1 - fract(x)).pow(3)) }
            "wave" -> sc(palAt(p, t * .05 * s), (1 + sin(t * 2 * s - i * o * 2 * PI)) / 2)
            "strobe" -> { val x = t * 8 * s + i * o; if (fract(x) < .3) palStep(p, floor(x / 6) + i) else BLACK }
            "glitch" -> { val q = floor(t * 7 * s); val r = rnd(q * 3.1 + i * 99 * o)
                when { r > .93 -> WHITE; r > .6 -> palStep(p, floor(rnd(q + i) * p.size)); else -> palStep(p, floor(t * .4 * s)) } }
            "chase" -> palAt(p, (t - i * o * 4) * .15 * s)
            "xfade" -> { val x = t * .35 * s; val st = floor(x); val q = x - st
                val e = clamp(q * 2.4 - i * o * 1.8); mix(palStep(p, st), palStep(p, st + 1), e * e * (3 - 2 * e)) }
            "updown" -> { val x = t * .4 * s + odd * o; sc(palStep(p, floor(x)), sin(fract(x) * PI).pow(2)) }
            "pendulum" -> { val k = (1 + sin(t * 1.6 * s)) / 2; val v = if (odd == 1) k else 1 - k; sc(palAt(p, t * .05 * s + i * o * .5), v * v) }
            "mirror" -> palAt(p, t * .12 * s + odd * o)
            "twinkle" -> { val q = floor(t * 7 * s); val k = floor(q / 2) + i; if (q.toInt() % 2 == 1) sc(palStep(p, k), .18) else palStep(p, k) }
            "pingpong" -> { val c = palStep(p, floor(t * .75 * s)); if (floor(t * 1.5 * s).toInt() % 2 == odd) c else sc(c, .04) }
            "heart" -> { val x = (t * s + i * .15) / 1.2; sc(palStep(p, floor(x)), heartK(fract(x) * 1.2)) }
            else -> palAt(p, t * .15 * s + i * o)
        }
    }
}

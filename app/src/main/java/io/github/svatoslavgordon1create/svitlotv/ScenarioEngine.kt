package io.github.svatoslavgordon1create.svitlotv

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The same JSON scenario engine as the phone app (index.html → sanitizeScenario / scenarioColor):
 * background + up to 6 layers (glow, pulse, comet, flash, flicker, sparkle, wave), each giving a
 * colour for stick i at time t, blended with max / add / over. Pure data, no code from the AI runs.
 */
class Layer(
    val type: String, val colors: List<FloatArray>, val blend: String, val intensity: Double,
    val startMs: Double, val endMs: Double,
    val cycleMs: Double, val smooth: Boolean, val stickOffset: Double,
    val periodMs: Double, val attackMs: Double, val holdMs: Double, val decayMs: Double, val min: Double, val colorStep: Boolean,
    val direction: String, val travelMs: Double, val tailMs: Double, val pauseMs: Double,
    val explode: Boolean, val explodeMs: Double, val explodeColor: FloatArray,
    val random: Boolean, val ratePerMin: Double, val flashMs: Double, val doubleProb: Double, val bothProb: Double,
    val speed: Double, val depth: Double, val density: Double,
)

class Scenario(
    val name: String, val explanation: String, val loopMs: Double,
    val background: FloatArray, val brightness: Int, val layers: List<Layer>,
)

object ScenarioEngine {
    val LAYERS = listOf("glow", "pulse", "comet", "flash", "flicker", "sparkle", "wave")
    val BLENDS = listOf("max", "add", "over")
    private val HEX = Regex("^#[0-9a-fA-F]{6}$")

    private fun hex(s: String?): FloatArray? {
        val t = s?.trim() ?: return null
        if (!HEX.matches(t)) return null
        val v = t.substring(1).toInt(16)
        return floatArrayOf(((v shr 16) and 255).toFloat(), ((v shr 8) and 255).toFloat(), (v and 255).toFloat())
    }
    private fun JSONObject.num(k: String, d: Double, a: Double, b: Double): Double {
        val v = optDouble(k, d)
        return if (v.isNaN() || v.isInfinite()) d else v.coerceIn(a, b)
    }

    /** Any JSON from the AI → a safe scenario with sane limits (unknown layers and bad colours are dropped). */
    fun sanitize(o: JSONObject): Scenario {
        val loop = o.num("loop_ms", 8000.0, 500.0, 120000.0)
        val layers = mutableListOf<Layer>()
        val arr = o.optJSONArray("layers") ?: JSONArray()
        for (k in 0 until min(6, arr.length())) {
            val L = arr.optJSONObject(k) ?: continue
            val type = L.optString("type")
            if (type !in LAYERS) continue
            val cs = mutableListOf<FloatArray>()
            val ca = L.optJSONArray("colors")
            if (ca != null) for (j in 0 until min(7, ca.length())) hex(ca.optString(j))?.let { cs += it }
            if (cs.isEmpty()) cs += floatArrayOf(255f, 255f, 255f)
            layers += Layer(
                type = type, colors = cs,
                blend = L.optString("blend", "max").let { if (it in BLENDS) it else "max" },
                intensity = L.num("intensity", 1.0, 0.0, 1.0),
                startMs = L.num("start_ms", 0.0, 0.0, loop), endMs = L.num("end_ms", loop, 0.0, loop),
                cycleMs = L.num("cycle_ms", 0.0, 0.0, 120000.0), smooth = L.optBoolean("smooth", true),
                stickOffset = L.num("stick_offset", 0.0, 0.0, 1.0),
                periodMs = L.num("period_ms", 2000.0, 60.0, 120000.0), attackMs = L.num("attack_ms", 300.0, 0.0, 60000.0),
                holdMs = L.num("hold_ms", 0.0, 0.0, 60000.0), decayMs = L.num("decay_ms", 700.0, 0.0, 60000.0),
                min = L.num("min", 0.0, 0.0, 1.0), colorStep = L.optBoolean("color_step", false),
                direction = L.optString("direction", "1to2").let { if (it in listOf("1to2", "2to1", "bounce", "random")) it else "1to2" },
                travelMs = L.num("travel_ms", 1200.0, 100.0, 60000.0), tailMs = L.num("tail_ms", 600.0, 0.0, 60000.0),
                pauseMs = L.num("pause_ms", 800.0, 0.0, 120000.0), explode = L.optBoolean("explode", false),
                explodeMs = L.num("explode_ms", 1500.0, 100.0, 60000.0),
                explodeColor = hex(L.optString("explode_color")) ?: floatArrayOf(255f, 255f, 255f),
                random = L.optBoolean("random", true), ratePerMin = L.num("rate_per_min", 12.0, 0.2, 1200.0),
                flashMs = L.num("flash_ms", 80.0, 10.0, 5000.0), doubleProb = L.num("double_prob", 0.4, 0.0, 1.0),
                bothProb = L.num("both_prob", 0.5, 0.0, 1.0), speed = L.num("speed", 1.0, 0.05, 10.0),
                depth = L.num("depth", 0.6, 0.0, 1.0), density = L.num("density", 0.3, 0.0, 1.0),
            )
        }
        if (layers.isEmpty()) {
            return sanitize(JSONObject("""{"name":"${o.optString("name", "Сценарій").replace("\"", "")}","layers":[{"type":"glow","colors":["#ff6a00","#ffd200"],"cycle_ms":6000}]}"""))
        }
        return Scenario(
            name = o.optString("name", "Сценарій").take(40),
            explanation = o.optString("explanation", "").take(300),
            loopMs = loop,
            background = hex(o.optString("background")) ?: floatArrayOf(0f, 0f, 0f),
            brightness = o.num("brightness", 90.0, 5.0, 100.0).toInt(),
            layers = layers,
        )
    }

    // ---------- maths shared with the phone engine ----------
    private fun fract(x: Double) = x - floor(x)
    private fun rnd(k: Double) = fract(sin(k * 12.9898 + 78.233) * 43758.5453)
    private fun noise(x: Double): Double { val i = floor(x); val f = x - i; val u = f * f * (3 - 2 * f); return rnd(i) * (1 - u) + rnd(i + 1) * u }
    private fun clamp(x: Double) = max(0.0, min(1.0, x))
    private fun mix(a: FloatArray, b: FloatArray, k: Double) = FloatArray(3) { (a[it] + (b[it] - a[it]) * k).toFloat() }
    private fun ex(x: Double) = exp(-max(0.0, x))
    private val BLACK = floatArrayOf(0f, 0f, 0f)
    private val WHITE = floatArrayOf(255f, 255f, 255f)
    private fun palAt(p: List<FloatArray>, x0: Double): FloatArray { val x = fract(x0) * p.size; val i = floor(x).toInt(); return mix(p[i % p.size], p[(i + 1) % p.size], x - i) }
    private fun palStep(p: List<FloatArray>, x: Double): FloatArray { val n = p.size; return p[((floor(x).toInt() % n) + n) % n] }
    private fun palLin(p: List<FloatArray>, k0: Double): FloatArray { val k = clamp(k0) * (p.size - 1); val i = min(p.size - 2, floor(k).toInt()); return mix(p[i], p[i + 1], k - i) }
    private fun envelope(x0: Double, a: Double, h: Double, d: Double): Double {
        var x = x0
        if (x < 0) return 0.0
        if (x < a) return if (a > 0) x / a else 1.0
        x -= a
        if (x < h) return 1.0
        x -= h
        return if (d > 0) max(0.0, 1 - x / d).pow(2) else 0.0
    }

    private fun layer(L: Layer, i: Int, t: Double): Pair<FloatArray, Double> {
        val C = L.colors; val n = C.size; val odd = i % 2; val other = 1 - odd
        when (L.type) {
            "glow" -> {
                if (L.cycleMs <= 0 || n == 1) return C[0] to 1.0
                val x = t / L.cycleMs + odd * L.stickOffset
                return (if (L.smooth) palAt(C, x) else palStep(C, floor(x * n))) to 1.0
            }
            "pulse" -> {
                val ph = t + odd * L.stickOffset * L.periodMs
                val k = floor(ph / L.periodMs); val x = ph - k * L.periodMs
                val e = envelope(x, L.attackMs, L.holdMs, L.decayMs)
                return (if (L.colorStep) palStep(C, k) else C[0]) to (L.min + (1 - L.min) * e)
            }
            "wave" -> {
                val v = (1 + sin(2 * PI * (t / L.periodMs - odd * L.stickOffset))) / 2
                return (if (n > 1) palAt(C, t / (L.periodMs * 4)) else C[0]) to (L.min + (1 - L.min) * v)
            }
            "comet" -> {
                val cyc = L.travelMs + (if (L.explode) L.explodeMs else 0.0) + L.pauseMs
                val k = floor(t / cyc); val x = t - k * cyc
                var dir = L.direction
                if (dir == "bounce") dir = if (k.toLong() % 2 == 1L) "2to1" else "1to2"
                if (dir == "random") dir = if (rnd(k * 7.3) > .5) "2to1" else "1to2"
                val order = if (dir == "1to2") odd else other
                val hit = L.travelMs * (if (order == 0) .3 else .8)
                val head = C[0]; val tail = if (n > 1) C[1] else C[0]
                var c: FloatArray; var v: Double
                if (x < hit) { c = head; v = ex((hit - x) / (L.travelMs * .12)) }
                else {
                    val d = x - hit
                    v = if (L.tailMs > 0) ex(d / (L.tailMs / 2.5)) else 0.0
                    c = mix(tail, head, ex(d / (L.tailMs / 5 + 1)))
                }
                if (L.explode) {
                    val xe = x - L.travelMs
                    if (xe >= 0 && xe < L.explodeMs) {
                        val q = xe / L.explodeMs
                        val ev = if (xe < 70) 1.0 else (1 - q).pow(1.6)
                        var cc = if (xe < 70) WHITE else mix(L.explodeColor, tail, q * .6)
                        if (q > .1 && q < .8 && rnd(floor(t / 35) * 1.37 + i * 9) > .72) cc = mix(cc, WHITE, .6)
                        if (ev > v) { c = cc; v = ev }
                    }
                }
                return c to v
            }
            "flash" -> {
                var v = 0.0
                if (!L.random) v = envelope(t % L.periodMs, 0.0, L.flashMs, L.decayMs)
                else {
                    val slot = 60000.0 / L.ratePerMin
                    for (back in 0..2) {
                        val k = floor(t / slot) - back
                        val ev = k * slot + rnd(k * 1.7 + 3) * slot * .6
                        val x = t - ev
                        val both = rnd(k * 3.1 + 5) < L.bothProb
                        val who = if (rnd(k * 5.3 + 1) > .5) 1 else 0
                        if (!both && who != odd) continue
                        var e = envelope(x, 0.0, L.flashMs, L.decayMs)
                        if (rnd(k * 9.7 + 2) < L.doubleProb) e = max(e, .8 * envelope(x - L.flashMs * 2.6, 0.0, L.flashMs, L.decayMs))
                        v = max(v, e)
                    }
                }
                return C[0] to v
            }
            "flicker" -> {
                val k = noise(t / 1000 * 6 * L.speed + i * 31) * .6 + noise(t / 1000 * 17 * L.speed + i * 7) * .4
                return (if (n > 1) palLin(C, k) else C[0]) to ((1 - L.depth) + L.depth * k)
            }
            "sparkle" -> {
                var v = 0.0; var c = C[0]
                val slot = max(30.0, L.flashMs)
                for (back in 0..2) {
                    val k = floor(t / slot) - back
                    if (rnd(k * 4.1 + i * 17) < L.density) {
                        val e = envelope(t - k * slot, 0.0, L.flashMs * .4, L.decayMs)
                        if (e > v) { v = e; c = C[floor(rnd(k * 2.9 + i) * n).toInt() % n] }
                    }
                }
                return c to v
            }
        }
        return BLACK to 0.0
    }

    /** Colour of stick [i] at [tSec] seconds, 0..255 per channel. */
    fun color(s: Scenario, i: Int, tSec: Double): FloatArray {
        val t = max(0.0, tSec * 1000); val tl = t % s.loopMs
        var out = s.background.copyOf()
        for (L in s.layers) {
            if (tl < L.startMs || tl > L.endMs) continue
            val (c, v0) = layer(L, i, t)
            val v = clamp(v0) * L.intensity
            if (v <= 0) continue
            out = when (L.blend) {
                "add" -> FloatArray(3) { min(255f, (out[it] + c[it] * v).toFloat()) }
                "over" -> mix(out, c, v)
                else -> FloatArray(3) { max(out[it], (c[it] * v).toFloat()) }
            }
        }
        val b = s.brightness / 100f
        return FloatArray(3) { out[it] * b }
    }
}

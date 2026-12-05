package io.github.svatoslavgordon1create.svitlotv

import android.content.Context
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.WebSearchTool20260209
import org.json.JSONArray
import org.json.JSONObject

/**
 * Asks Claude (with web search) to write a full light scenario (JSON, see ScenarioEngine)
 * for a description like «падаюча комета з фіолетовим хвостом». Blocking: call off the main thread.
 * Scenarios are kept in a small local database (SharedPreferences, JSON array).
 */
object AiMood {
    private const val SYSTEM = """Ти світлодизайнер і програміст світлових сценаріїв для двох RGB LED-палок за телевізором.
Кожна палка світиться ОДНИМ кольором на всю довжину; палка 1 зліва, палка 2 справа. «Рух», «напрямок», «хвіст» і «падіння» передаються часом: щось спалахує на одній палці, потім на іншій, і згасає з хвостом.
Користувач описує ефект, настрій, подію, фільм, пісню чи парфум. Якщо це назва конкретної речі і ти не впевнений у її характері, коротко пошукай в інтернеті.
Потім обов'язково виклич create_scenario рівно один раз з повним сценарієм.
Сценарій: loop_ms, background (#RRGGBB, часто #000000), brightness (5–100), layers (1–6, змішуються по черзі).
Шар: type, colors (1–7 #RRGGBB), blend (max | add | over), intensity (0–1), start_ms/end_ms (вікно в циклі), і параметри типу:
- glow: cycle_ms (0 — статично), smooth, stick_offset (0–1).
- pulse: period_ms, attack_ms, hold_ms, decay_ms, min (0–1), stick_offset (0.5 — по черзі), color_step.
- comet: colors[0] голова, colors[1] хвіст; direction 1to2 | 2to1 | bounce | random; travel_ms, tail_ms (довжина хвоста), pause_ms, explode, explode_ms, explode_color.
- flash: random (true — гроза; false — регулярно з period_ms), rate_per_min, flash_ms, decay_ms, double_prob, both_prob.
- flicker: speed (0.2–5), depth (0–1), colors від тьмяного до яскравого.
- sparkle: density (0–1), flash_ms, decay_ms.
- wave: period_ms, stick_offset, min.
Гроза = темно-синій flicker + flash (random, double_prob≈0.5). Падаюча комета = comet на чорному фоні (+ explode, якщо просять вибух).
Кольори насичені, гарні на світлодіодах. name — 2–4 слова українською, explanation — 1–2 речення українською."""

    private fun p(vararg kv: Pair<String, Any>) = JsonValue.from(mapOf(*kv))

    private val LAYER_SCHEMA = mapOf(
        "type" to "object",
        "required" to listOf("type", "colors"),
        "properties" to mapOf(
            "type" to mapOf("type" to "string", "enum" to ScenarioEngine.LAYERS),
            "colors" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
            "blend" to mapOf("type" to "string", "enum" to ScenarioEngine.BLENDS),
            "intensity" to mapOf("type" to "number"), "start_ms" to mapOf("type" to "integer"), "end_ms" to mapOf("type" to "integer"),
            "cycle_ms" to mapOf("type" to "integer"), "smooth" to mapOf("type" to "boolean"), "stick_offset" to mapOf("type" to "number"),
            "period_ms" to mapOf("type" to "integer"), "attack_ms" to mapOf("type" to "integer"), "hold_ms" to mapOf("type" to "integer"),
            "decay_ms" to mapOf("type" to "integer"), "min" to mapOf("type" to "number"), "color_step" to mapOf("type" to "boolean"),
            "direction" to mapOf("type" to "string", "enum" to listOf("1to2", "2to1", "bounce", "random")),
            "travel_ms" to mapOf("type" to "integer"), "tail_ms" to mapOf("type" to "integer"), "pause_ms" to mapOf("type" to "integer"),
            "explode" to mapOf("type" to "boolean"), "explode_ms" to mapOf("type" to "integer"), "explode_color" to mapOf("type" to "string"),
            "random" to mapOf("type" to "boolean"), "rate_per_min" to mapOf("type" to "number"), "flash_ms" to mapOf("type" to "integer"),
            "double_prob" to mapOf("type" to "number"), "both_prob" to mapOf("type" to "number"),
            "speed" to mapOf("type" to "number"), "depth" to mapOf("type" to "number"), "density" to mapOf("type" to "number"),
        ),
    )

    private val TOOL: Tool = Tool.builder()
        .name("create_scenario")
        .description("Створити й увімкнути світловий сценарій на двох LED-палках.")
        .inputSchema(Tool.InputSchema.builder()
            .properties(Tool.InputSchema.Properties.builder()
                .putAdditionalProperty("name", p("type" to "string"))
                .putAdditionalProperty("explanation", p("type" to "string"))
                .putAdditionalProperty("loop_ms", p("type" to "integer"))
                .putAdditionalProperty("background", p("type" to "string"))
                .putAdditionalProperty("brightness", p("type" to "integer"))
                .putAdditionalProperty("layers", p("type" to "array", "items" to LAYER_SCHEMA))
                .build())
            .required(listOf("name", "explanation", "loop_ms", "background", "brightness", "layers"))
            .build())
        .build()

    class AiError(message: String) : Exception(message)

    /** Returns the scenario JSON (already sanitized when it is played). */
    fun generate(apiKey: String, prompt: String, webSearch: Boolean): JSONObject {
        // an Anthropic key (sk-ant-…) goes to Claude; anything else is a Google key (AIza… or the newer AQ.… format) for Gemini
        if (apiKey.startsWith("sk-ant")) return claude(apiKey, prompt, webSearch)
        return gemini(apiKey, prompt, webSearch)
    }

    // ---------- Gemini (Google AI Studio, free tier) ----------
    private const val GEM = "https://generativelanguage.googleapis.com/v1beta"
    @Volatile private var gemModel: String? = null

    private fun http(method: String, url: String, key: String, body: String?): Pair<Int, String> {
        val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
        c.requestMethod = method
        c.connectTimeout = 15000; c.readTimeout = 90000
        c.setRequestProperty("x-goog-api-key", key)
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        c.disconnect()
        return code to text
    }

    private fun gemErr(code: Int, text: String): AiError {
        val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") ?: "" } catch (_: Exception) { "" }
        return AiError(when {
            code == 400 && msg.contains("API key", true) -> "Ключ не підходить: перевір ключ нейромережі"
            code == 429 -> "Безкоштовний ліміт Gemini на зараз вичерпано: спробуй за хвилину або завтра"
            code == 403 -> "Gemini відмовив у доступі: ${msg.take(120)}"
            else -> "Gemini: помилка $code ${msg.take(120)}"
        })
    }

    /** Newest free Flash-Lite model (largest daily quota), otherwise Flash. */
    private fun pickModel(key: String): String {
        gemModel?.let { return it }
        val (code, text) = http("GET", "$GEM/models?pageSize=200", key, null)
        if (code !in 200..299) throw gemErr(code, text)
        val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
        val names = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { m ->
            val n = m.optString("name")
            val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
            methods.contains("generateContent") && n.contains("gemini") && n.contains("flash") &&
                !Regex("image|tts|audio|live|thinking|exp|embedding|vision|omni").containsMatchIn(n)
        }.map { it.optString("name").removePrefix("models/") }
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val best = names.maxByOrNull { (if (it.contains("flash-lite")) 1000.0 else 0.0) + ver(it) * 10 - (if (it.contains("preview")) 1 else 0) }
            ?: throw AiError("Gemini не знайшов доступної моделі для цього ключа")
        gemModel = best
        return best
    }

    private fun gemini(key: String, prompt: String, webSearch: Boolean): JSONObject {
        val model = pickModel(key)
        val sys = SYSTEM.replace("Потім обов'язково виклич create_scenario рівно один раз з повним сценарієм.",
            "Потім відповідай ЛИШЕ одним JSON-об'єктом сценарію, без ``` і без іншого тексту. Поля: name, explanation, loop_ms, background, brightness, layers.")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", if (webSearch) JSONObject().put("temperature", 0.9) else JSONObject().put("temperature", 0.9).put("responseMimeType", "application/json"))
        if (webSearch) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val (code, text) = http("POST", "$GEM/models/$model:generateContent", key, body.toString())
        if (code == 404) gemModel = null
        if (code !in 200..299) throw gemErr(code, text)
        val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw AiError("Gemini не відповів, спробуй ще раз")
        val out = (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text") ?: "" }
        val a = out.indexOf('{'); val b = out.lastIndexOf('}')
        if (a < 0 || b <= a) throw AiError("Gemini повернув не сценарій: ${out.take(100)}")
        return JSONObject(out.substring(a, b + 1))
    }

    // ---------- Claude (Anthropic) ----------
    private fun claude(apiKey: String, prompt: String, webSearch: Boolean): JSONObject {
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
        try {
            val b = MessageCreateParams.builder()
                .model("claude-opus-5-5")
                .maxTokens(12000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build())
            if (webSearch) b.addTool(WebSearchTool20260209.builder().maxUses(3L).build())
            b.addTool(TOOL)
            b.addUserMessage(prompt)
            repeat(3) {
                val msg = client.messages().create(b.build())
                if (msg.stopReason().map { it == StopReason.REFUSAL }.orElse(false)) {
                    throw AiError("Нейромережа відмовилась відповідати на цей запит")
                }
                for (block in msg.content()) {
                    val tu = block.toolUse().orElse(null) ?: continue
                    if (tu.name() == "create_scenario") return JSONObject(jsonMapper().writeValueAsString(tu._input()))
                }
                b.addMessage(msg.toParam())
                if (msg.stopReason().map { it == StopReason.END_TURN }.orElse(false)) b.addUserMessage("Тепер виклич create_scenario.")
            }
            throw AiError("Нейромережа не повернула сценарій, спробуй ще раз")
        } catch (e: UnauthorizedException) {
            throw AiError("Ключ не підходить: перевір ключ нейромережі")
        } catch (e: RateLimitException) {
            throw AiError("Забагато запитів, спробуй за хвилину")
        } catch (e: AnthropicServiceException) {
            throw AiError("Помилка сервера (${e.statusCode()}): ${e.message ?: ""}".take(200))
        } finally {
            client.close()
        }
    }

    // ---------- local database of scenarios ----------

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("svitlo_tv", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<JSONObject> {
        val arr = try { JSONArray(prefs(ctx).getString("scenarios", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    fun save(ctx: Context, s: JSONObject, prompt: String) {
        s.put("prompt", prompt.take(200))
        s.put("created", System.currentTimeMillis())
        val list = all(ctx).filter { it.optString("name") != s.optString("name") }.toMutableList()
        list += s
        prefs(ctx).edit().putString("scenarios", JSONArray(list.takeLast(100)).toString()).apply()
    }

    fun delete(ctx: Context, name: String) {
        val list = all(ctx).filter { it.optString("name") != name }
        prefs(ctx).edit().putString("scenarios", JSONArray(list).toString()).apply()
    }
}

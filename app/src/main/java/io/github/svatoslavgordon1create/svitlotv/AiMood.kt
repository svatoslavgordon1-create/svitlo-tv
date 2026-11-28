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

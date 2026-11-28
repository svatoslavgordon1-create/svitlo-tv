package io.github.svatoslavgordon1create.svitlotv

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.WebSearchTool20260209
import org.json.JSONObject

/** Asks Claude (with web search) for a light that matches the user's mood. Blocking: call off the main thread. */
object AiMood {
    private const val SYSTEM = """Ти світлодизайнер для двох RGB LED-палок (кожна палка світиться одним кольором на всю довжину; палок дві, вони стоять за телевізором).
Користувач описує настрій, подію, місце, фільм, пісню або парфум. Підбери світло, яке передає цей настрій.
Якщо в запиті є назва конкретної речі (парфум, фільм, пісня, бренд, місце) і ти не впевнений у її характері, пошукай в інтернеті: для парфуму — ноти й настрій, для фільму чи пісні — атмосферу.
Потім обов'язково виклич інструмент set_light рівно один раз.
Рухи (motion): flow — кольори плавно перетікають; xfade — колір перетікає з однієї палки в іншу; pulse — пульсація; breathe — повільне дихання;
drift — живе тихе мерехтіння; sparkle — іскри; comet — спалах і згасання; wave — хвиля між палками; updown — розгоряється й гасне, палки по черзі;
pendulum — світло гойдається між палками; mirror — палки в протилежних кольорах; twinkle — мерехтіння; pingpong — світло перестрибує;
heart — серцебиття; chase — колір наздоганяє колір; jump — різкі стрибки кольорів; glitch — збої; strobe — стробоскоп (тільки для дуже енергійного).
Кольори добирай насичені й такі, що гарно виглядають на світлодіодах (уникай сірих і брудних відтінків).
speed: 0.2 дуже повільно … 1 звичайно … 3 дуже швидко. offset: 0 — палки однакові, 0.5 — зсунуті, 1 — максимально різні.
brightness: 5–100. Назва й пояснення — українською, пояснення 1–2 речення."""

    private fun prop(vararg kv: Pair<String, Any>) = JsonValue.from(mapOf(*kv))

    private val TOOL: Tool = Tool.builder()
        .name("set_light")
        .description("Увімкнути на двох LED-палках анімацію, що передає настрій користувача.")
        .strict(true)
        .inputSchema(Tool.InputSchema.builder()
            .properties(Tool.InputSchema.Properties.builder()
                .putAdditionalProperty("name", prop("type" to "string", "description" to "Коротка назва українською, 2–4 слова"))
                .putAdditionalProperty("colors", prop("type" to "array", "items" to mapOf("type" to "string"), "description" to "Від 2 до 7 кольорів #RRGGBB"))
                .putAdditionalProperty("motion", prop("type" to "string", "enum" to MoodEngine.MOTIONS))
                .putAdditionalProperty("speed", prop("type" to "number", "description" to "0.2–3"))
                .putAdditionalProperty("offset", prop("type" to "number", "description" to "0–1"))
                .putAdditionalProperty("brightness", prop("type" to "integer", "description" to "5–100"))
                .putAdditionalProperty("explanation", prop("type" to "string", "description" to "1–2 речення українською"))
                .build())
            .required(listOf("name", "colors", "motion", "speed", "offset", "brightness", "explanation"))
            .putAdditionalProperty("additionalProperties", JsonValue.from(false))
            .build())
        .build()

    class AiError(message: String) : Exception(message)

    fun generate(apiKey: String, prompt: String, webSearch: Boolean): Mood {
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
        try {
            val b = MessageCreateParams.builder()
                .model("claude-opus-5-5")
                .maxTokens(8000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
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
                    if (tu.name() == "set_light") return parse(jsonMapper().writeValueAsString(tu._input()))
                }
                // searched but did not finish (pause_turn) or answered in text: continue the same conversation
                b.addMessage(msg.toParam())
                if (msg.stopReason().map { it == StopReason.END_TURN }.orElse(false)) b.addUserMessage("Тепер виклич set_light.")
            }
            throw AiError("Нейромережа не повернула анімацію, спробуй ще раз")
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

    private fun parse(json: String): Mood {
        val o = JSONObject(json)
        val colors = mutableListOf<FloatArray>()
        val arr = o.optJSONArray("colors")
        if (arr != null) for (i in 0 until minOf(7, arr.length())) {
            val s = arr.optString(i).trim()
            if (Regex("^#[0-9a-fA-F]{6}$").matches(s)) {
                val v = s.substring(1).toInt(16)
                colors += floatArrayOf(((v shr 16) and 255).toFloat(), ((v shr 8) and 255).toFloat(), (v and 255).toFloat())
            }
        }
        if (colors.isEmpty()) colors += floatArrayOf(255f, 106f, 0f)
        if (colors.size == 1) colors += colors[0]
        val motion = o.optString("motion").let { if (it in MoodEngine.MOTIONS) it else "flow" }
        return Mood(
            name = o.optString("name", "Мій настрій").take(40),
            colors = colors,
            motion = motion,
            speed = o.optDouble("speed", 1.0).toFloat().coerceIn(.2f, 3f),
            offset = o.optDouble("offset", .5).toFloat().coerceIn(0f, 1f),
            brightness = o.optInt("brightness", 80).coerceIn(5, 100),
            explanation = o.optString("explanation", ""),
        )
    }
}

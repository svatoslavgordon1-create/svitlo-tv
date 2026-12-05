package io.github.svatoslavgordon1create.svitlotv

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

/** TV screen: big buttons you move between with the remote's arrows. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var startBtn: Button
    private lateinit var briBtn: Button
    private lateinit var fxBtn: Button
    private lateinit var smoothBtn: Button
    private lateinit var satBtn: Button
    private lateinit var edgeBtn: Button
    private lateinit var moodBtn: Button
    private var testStep = 0

    private val mint = Color.rgb(124, 242, 214)
    private val ink = Color.rgb(240, 239, 248)
    private val mute = Color.rgb(150, 148, 175)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Settings.load(this)
        Sticks.init(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(36), dp(56), dp(36))
        }
        col.addView(text("Світло ТВ", 34f, ink, bold = true))
        col.addView(text("Ambilight для твоїх LED-палок: палки світяться кольорами з екрана", 18f, mute))
        status = text("", 18f, mint).also { it.setPadding(0, dp(18), 0, dp(10)) }
        col.addView(status)

        col.addView(button("🔍  Знайти й підключити палки") { scan() })
        startBtn = button("▶  Увімкнути Ambilight") { toggleAmbilight() }
        col.addView(startBtn)
        briBtn = button("") { Settings.brightness = next(Settings.brightness, listOf(25, 50, 75, 100)); changed() }
        fxBtn = button("") { Settings.fx4d = (Settings.fx4d + 1) % 3; changed() }
        smoothBtn = button("") { Settings.smoothing = (Settings.smoothing + 1) % 3; changed() }
        satBtn = button("") { Settings.saturation = (Settings.saturation + 1) % 3; changed() }
        edgeBtn = button("") { Settings.edge = next(Settings.edge, listOf(20, 35, 50)); changed() }
        listOf(briBtn, fxBtn, smoothBtn, satBtn, edgeBtn).forEach { col.addView(it) }
        col.addView(button("⇄  Поміняти палки місцями") { Sticks.swap(); toast("Палки помінялись місцями") })
        moodBtn = button("✨  Нова анімація від ШІ") { if (MoodService.running) stopMood() else askMood() }
        col.addView(moodBtn)
        col.addView(button("📚  Мої сценарії") { showSaved() })
        col.addView(button("🔑  Ключ нейромережі") { askKey() })
        col.addView(button("🎨  Перевірка кольорів") { testColours() })
        col.addView(button("⏏  Відпустити палки (щоб керувати з телефона)") { release() })
        col.addView(text(
            "Як це працює: застосунок бачить зменшену копію картинки. Ліва палка = лівий край екрана, права = правий. " +
            "Режим 4DX дає різкий спалах на вибухах і блискавках.\n\n" +
            "Обмеження: Netflix, Disney+ та інші захищені сервіси Android показує застосункам чорним, " +
            "тоді палки гаснуть. Добре працює YouTube, фільми з флешки, VLC, Kodi, IPTV та ігри на самому ТВ.\n\n" +
            "Палка слухає лише один пристрій: якщо вона підключена до телефона, спершу від'єднай її там.",
            15f, mute).also { it.setPadding(0, dp(22), 0, 0) })

        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(Color.rgb(6, 6, 11)) })
        changed()
        askPermissions()
        startBtn.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        Sticks.onChange = { refresh() }
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        Sticks.onChange = null
        main.removeCallbacks(tick)
    }

    private val tick = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 1000) }
    }

    // ---------- actions ----------

    private fun scan() {
        if (!Sticks.bluetoothOn()) { toast("Увімкни Bluetooth у налаштуваннях телевізора"); return }
        status.text = "Шукаю палки… (6 секунд). Вимкни їх на телефоні, якщо підключені."
        Sticks.scanAndConnect { n ->
            when {
                n < 0 -> toast("Bluetooth недоступний або немає дозволу")
                n == 0 -> toast("Палок не знайдено. Увімкни їх і від'єднай від телефона")
                else -> toast("Знайдено палок: $n")
            }
            refresh()
        }
    }

    private fun toggleAmbilight() {
        if (AmbilightService.running) {
            startService(Intent(this, AmbilightService::class.java).setAction(AmbilightService.ACTION_STOP))
            main.postDelayed({ refresh() }, 300)
            return
        }
        if (Sticks.sticks.isEmpty()) {
            if (Sticks.hasSaved()) Sticks.connectSaved() else { toast("Спершу знайди палки"); return }
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
        } catch (e: Exception) {
            toast("Цей телевізор не дозволяє захоплення екрана")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) { toast("Без дозволу на запис екрана Ambilight не працює"); return }
        if (MoodService.running) startService(Intent(this, MoodService::class.java).setAction(MoodService.ACTION_STOP))
        val i = Intent(this, AmbilightService::class.java)
            .putExtra(AmbilightService.EXTRA_CODE, resultCode)
            .putExtra(AmbilightService.EXTRA_DATA, data)
        ContextCompat.startForegroundService(this, i)
        toast("Ambilight увімкнено. Можеш іти дивитись фільм")
        main.postDelayed({ refresh() }, 500)
        // go back to the TV's home screen so the picture is the film, not this menu
        main.postDelayed({ moveTaskToBack(true) }, 1500)
    }

    // ---------- ✨ light for a mood (Claude) ----------

    private val prefs get() = getSharedPreferences("svitlo_tv", Context.MODE_PRIVATE)

    private fun input(hint: String, value: String, secret: Boolean = false) = android.widget.EditText(this).apply {
        setText(value)
        this.hint = hint
        setSingleLine(true)
        if (secret) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    /** The key typed on this TV, otherwise the one built into the owner's private APK. */
    private fun aiKey(): String = (prefs.getString("aiKey", "") ?: "").ifBlank { BuildConfig.GEMINI_KEY }

    private fun askKey() {
        val e = input("AIza… або sk-ant-…", prefs.getString("aiKey", "") ?: "", secret = true)
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ключ нейромережі")
            .setMessage((if (BuildConfig.GEMINI_KEY.isNotBlank()) "У цій збірці вже є твій ключ Gemini: тут можна нічого не вводити.\n\n" else "") +
                "Безкоштовно: ключ Gemini з aistudio.google.com (починається з AIza). Платно: ключ Claude з console.anthropic.com (sk-ant-). Зберігається лише на цьому телевізорі.")
            .setView(e)
            .setPositiveButton("Зберегти") { _, _ ->
                prefs.edit().putString("aiKey", e.text.toString().trim()).apply()
                toast(if (e.text.isBlank()) "Ключ видалено" else "Ключ збережено")
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun askMood() {
        val key = aiKey()
        if (key.isBlank()) { toast("Спершу введи ключ нейромережі"); askKey(); return }
        if (Sticks.sticks.isEmpty()) {
            if (Sticks.hasSaved()) Sticks.connectSaved() else { toast("Спершу знайди палки"); return }
        }
        val e = input("«падаюча комета з фіолетовим хвостом», «гроза з блискавками»", prefs.getString("lastMood", "") ?: "")
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("✨ Нова анімація від ШІ")
            .setMessage("Опиши ефект або настрій (можна сказати в мікрофон пульта). Нейромережа складе сценарій, увімкне його й збереже в «Мої сценарії».")
            .setView(e)
            .setPositiveButton("Створити") { _, _ -> runMood(key, e.text.toString().trim()) }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun runMood(key: String, prompt: String) {
        if (prompt.isBlank()) return
        prefs.edit().putString("lastMood", prompt).apply()
        status.text = "✨ Думаю над «$prompt»… (до хвилини, якщо шукаю в інтернеті)"
        moodBtn.isEnabled = false
        Thread {
            val result = try { Result.success(AiMood.generate(key, prompt, webSearch = true)) } catch (e: Exception) { Result.failure(e) }
            main.post {
                moodBtn.isEnabled = true
                result.onSuccess { json ->
                    val s = ScenarioEngine.sanitize(json)
                    json.put("name", s.name)
                    AiMood.save(this, json, prompt)     // local database: replay any time from «Мої сценарії»
                    play(s)
                    toast("✨ ${s.name}: ${s.explanation}")
                }.onFailure { err ->
                    toast(if (err is AiMood.AiError) err.message ?: "Помилка" else "Немає зв'язку з нейромережею: ${err.message ?: err}")
                }
                main.postDelayed({ refresh() }, 400)
            }
        }.start()
    }

    private fun play(s: Scenario) {
        if (AmbilightService.running) startService(Intent(this, AmbilightService::class.java).setAction(AmbilightService.ACTION_STOP))
        if (Sticks.sticks.isEmpty() && Sticks.hasSaved()) Sticks.connectSaved()
        MoodService.current = s
        ContextCompat.startForegroundService(this, Intent(this, MoodService::class.java))
        main.postDelayed({ refresh() }, 400)
    }

    /** Saved AI scenarios: play one, or delete it. */
    private fun showSaved() {
        val list = AiMood.all(this).reversed()
        if (list.isEmpty()) { toast("Ще немає збережених сценаріїв: створи перший через «Світло за настроєм»"); return }
        val names = list.map { it.optString("name") }.toTypedArray()
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("📚 Мої сценарії (${list.size})")
            .setItems(names) { _, which ->
                val json = list[which]
                android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(json.optString("name"))
                    .setMessage(json.optString("explanation") + (if (json.has("prompt")) "\n\nЗапит: «${json.optString("prompt")}»" else ""))
                    .setPositiveButton("▶ Увімкнути") { _, _ -> play(ScenarioEngine.sanitize(json)) }
                    .setNeutralButton("🗑 Видалити") { _, _ -> AiMood.delete(this, json.optString("name")); toast("Видалено") }
                    .setNegativeButton("Назад", null)
                    .show()
            }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun stopMood() {
        startService(Intent(this, MoodService::class.java).setAction(MoodService.ACTION_STOP))
        main.postDelayed({ refresh() }, 300)
    }

    private fun testColours() {
        if (Sticks.readyCount() == 0) { toast("Палки не підключені"); return }
        if (AmbilightService.running) { toast("Спершу зупини Ambilight"); return }
        val colours = listOf(intArrayOf(255, 0, 0), intArrayOf(0, 255, 0), intArrayOf(0, 0, 255), intArrayOf(255, 255, 255))
        val c = colours[testStep % colours.size]
        testStep++
        for (i in 0..1) Sticks.setColor(i, c[0], c[1], c[2])
        toast(listOf("Червоний", "Зелений", "Синій", "Білий")[(testStep - 1) % 4] + " — натисни ще раз для наступного")
    }

    private fun release() {
        if (AmbilightService.running) startService(Intent(this, AmbilightService::class.java).setAction(AmbilightService.ACTION_STOP))
        Sticks.disconnectAll()
        toast("Палки відпущені: тепер можна підключити їх з телефона")
        refresh()
    }

    // ---------- ui ----------

    private fun changed() {
        Settings.save(this)
        briBtn.text = "☀  Яскравість: ${Settings.brightness}%"
        fxBtn.text = "💥  Режим 4DX: " + listOf("вимкнено", "звичайний", "сильний")[Settings.fx4d]
        smoothBtn.text = "〰  Реакція: " + listOf("швидка", "середня", "плавна")[Settings.smoothing]
        satBtn.text = "🎨  Кольори: " + listOf("природні", "яскраві", "дуже яскраві")[Settings.saturation]
        edgeBtn.text = "↔  Скільки екрана бачить кожна палка: ${Settings.edge}%"
        refresh()
    }

    private fun refresh() {
        val amb = if (AmbilightService.running) "Ambilight: працює" + (if (AmbilightService.status.startsWith("Екран чорний")) " (екран чорний: захищений сервіс?)" else "")
                  else "Ambilight: вимкнено"
        val mood = MoodService.current
        val moodLine = if (MoodService.running && mood != null) "\nЗа настроєм: ${mood.name}" else ""
        status.text = "Палки: " + Sticks.statusText() + "\n" + amb + moodLine
        startBtn.text = if (AmbilightService.running) "■  Зупинити Ambilight" else "▶  Увімкнути Ambilight"
        if (::moodBtn.isInitialized) moodBtn.text = if (MoodService.running) "■  Зупинити ШІ-анімацію" else "✨  Нова анімація від ШІ"
    }

    private fun next(v: Int, list: List<Int>) = list[(list.indexOf(v).coerceAtLeast(0) + 1) % list.size]

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        setPadding(dp(22), dp(12), dp(22), dp(12))
        isFocusable = true
        isFocusableInTouchMode = false
        fun shape(fill: Int, stroke: Int) = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat(); setColor(fill); setStroke(dp(3), stroke)
        }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(mint, mint))
            addState(intArrayOf(android.R.attr.state_pressed), shape(mint, mint))
            addState(intArrayOf(), shape(Color.rgb(21, 21, 34), Color.rgb(48, 48, 74)))
        }
        setOnFocusChangeListener { v, has -> (v as Button).setTextColor(if (has) Color.rgb(4, 34, 27) else ink) }
        setTextColor(ink)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- permissions ----------

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            need += Manifest.permission.BLUETOOTH_SCAN
            need += Manifest.permission.BLUETOOTH_CONNECT
        } else need += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) afterPermissions() else requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) afterPermissions()
    }

    private fun afterPermissions() {
        if (Sticks.hasSaved() && Sticks.sticks.isEmpty()) Sticks.connectSaved()
        refresh()
    }

    companion object {
        private const val REQ_CAPTURE = 10
        private const val REQ_PERMS = 11
    }
}

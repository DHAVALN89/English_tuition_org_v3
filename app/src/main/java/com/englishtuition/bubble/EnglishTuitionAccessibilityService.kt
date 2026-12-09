package com.englishtuition.bubble

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class EnglishTuitionAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var panelView: View? = null

    private var tvPanelStatus: TextView? = null
    private var panelResultsScroll: ScrollView? = null
    private var panelResultsContainer: LinearLayout? = null
    private var btnPanelLang: Button? = null
    private var btnPanelMode: Button? = null
    private var btnPanelMic: Button? = null

    private var lastEditableNode: AccessibilityNodeInfo? = null
    private var lastSpokenText = ""
    private var isListening = false
    private var speechRecognizer: SpeechRecognizer? = null

    private val languages = listOf("English", "Hindi", "Marathi", "Arabic", "Spanish", "French")
    private val langCodes = listOf("EN", "HI", "MR", "AR", "ES", "FR")
    private var currentLangIndex = 0
    private var isWorkMode = true

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        tts = TextToSpeech(this, this)
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        isWorkMode = (prefs.getString(MainActivity.KEY_MODE, MainActivity.DEFAULT_MODE) == "Work")
        showFloatingBubble()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("en", "IN")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val source = event.source ?: return
        if (source.isEditable) {
            lastEditableNode = source
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        stopVoiceInput()
        removeOverlayViews()
        tts?.stop()
        tts?.shutdown()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun themedInflater(): LayoutInflater {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_EnglishTuition)
        return LayoutInflater.from(themedContext)
    }

    private fun showFloatingBubble() {
        if (bubbleView != null) return

        val view = themedInflater().inflate(R.layout.overlay_bubble, null)
        view.alpha = 0.85f

        val screenWidth = resources.displayMetrics.widthPixels
        val bubblePx = dp(46)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - bubblePx - dp(8)
            y = dp(240)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    view.alpha = 1.0f
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        isDragging = true
                        params.x = (initialX + dx).coerceIn(0, screenWidth - bubblePx)
                        params.y = (initialY + dy).coerceAtLeast(dp(40))
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.alpha = 0.85f
                    if (!isDragging) {
                        togglePanel()
                    } else {
                        // Snap smoothly to nearest left or right edge
                        params.x = if (params.x + bubblePx / 2 < screenWidth / 2) {
                            dp(6)
                        } else {
                            screenWidth - bubblePx - dp(6)
                        }
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = view
        windowManager.addView(view, params)
    }

    private fun togglePanel() {
        if (panelView != null) {
            hidePanel()
        } else {
            showPanel()
        }
    }

    private fun wakeUpServer() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val baseUrl = prefs.getString(MainActivity.KEY_BASE_URL, MainActivity.DEFAULT_BASE_URL)
            ?: MainActivity.DEFAULT_BASE_URL
        executor.execute {
            try {
                val req = Request.Builder().url("$baseUrl/health").get().build()
                httpClient.newCall(req).execute().close()
            } catch (_: Exception) {
            }
        }
    }

    private fun showPanel() {
        if (panelView != null) return
        wakeUpServer()

        val view = themedInflater().inflate(R.layout.overlay_panel, null)
        tvPanelStatus = view.findViewById(R.id.tvPanelStatus)
        panelResultsScroll = view.findViewById(R.id.panelResultsScroll)
        panelResultsContainer = view.findViewById(R.id.panelResultsContainer)
        btnPanelLang = view.findViewById(R.id.btnPanelLang)
        btnPanelMode = view.findViewById(R.id.btnPanelMode)
        btnPanelMic = view.findViewById(R.id.btnPanelMic)

        btnPanelLang?.text = langCodes[currentLangIndex]
        updateModeButtonVisual()

        view.findViewById<Button>(R.id.btnPanelClose).setOnClickListener {
            stopVoiceInput()
            hidePanel()
        }

        btnPanelMode?.setOnClickListener {
            isWorkMode = !isWorkMode
            val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(MainActivity.KEY_MODE, if (isWorkMode) "Work" else "Personal").apply()
            updateModeButtonVisual()
            tvPanelStatus?.text = if (isWorkMode) {
                "💼 Work Mode: Executive & professional tones."
            } else {
                "😊 Personal Mode: Warm, natural WhatsApp tone."
            }
        }

        btnPanelMic?.setOnClickListener {
            if (isListening) {
                stopVoiceInput()
            } else {
                startVoiceInput()
            }
        }

        btnPanelLang?.setOnClickListener {
            currentLangIndex = (currentLangIndex + 1) % languages.size
            btnPanelLang?.text = langCodes[currentLangIndex]
            tvPanelStatus?.text = "Target language: ${languages[currentLangIndex]}"
        }

        view.findViewById<Button>(R.id.btnPanelSpeak).setOnClickListener {
            val activeText = if (lastSpokenText.isNotBlank()) lastSpokenText else getActiveInputText()
            if (activeText.isNotBlank()) {
                speakOut(activeText)
            } else {
                tvPanelStatus?.text = "Type a message first to hear pronunciation."
            }
        }

        view.findViewById<Button>(R.id.btnPanelFix).setOnClickListener { runAiAction("analyze") }
        view.findViewById<Button>(R.id.btnPanelDraft).setOnClickListener { runAiAction("draft") }
        view.findViewById<Button>(R.id.btnPanelTranslate).setOnClickListener { runAiAction("translate") }
        view.findViewById<Button>(R.id.btnPanelReply).setOnClickListener { runAiAction("reply") }

        view.findViewById<TextView>(R.id.chipYes).setOnClickListener { runAiAction("reply", "Agree / Say Yes") }
        view.findViewById<TextView>(R.id.chipBusy).setOnClickListener { runAiAction("reply", "Busy right now, will reply later") }
        view.findViewById<TextView>(R.id.chipAsk).setOnClickListener { runAiAction("reply", "Ask for more details / clarify") }
        view.findViewById<TextView>(R.id.chipNo).setOnClickListener { runAiAction("reply", "Politely decline / say no") }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            y = dp(70)
        }

        panelView = view
        windowManager.addView(view, params)
    }

    private fun updateModeButtonVisual() {
        btnPanelMode?.text = if (isWorkMode) "💼 Work" else "😊 Personal"
    }

    private fun startVoiceInput() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            tvPanelStatus?.text = "🎤 Open 'English Tuition Assistant' app and tap 'Allow Microphone' first."
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvPanelStatus?.text = "🎤 Voice recognition unavailable on this device. Use Gboard's 🎤 mic."
            return
        }

        mainHandler.post {
            try {
                stopVoiceInput()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        btnPanelMic?.text = "⏹"
                        tvPanelStatus?.text = "🎙️ Listening... speak in English or Hinglish!"
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        tvPanelStatus?.text = "⏳ Processing speech..."
                    }

                    override fun onError(error: Int) {
                        isListening = false
                        btnPanelMic?.text = "🎤"
                        tvPanelStatus?.text = "🎤 Didn't catch that (code $error). Tap 🎤 to try again."
                    }

                    override fun onResults(results: Bundle?) {
                        isListening = false
                        btnPanelMic?.text = "🎤"
                        val spoken = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            ?: ""
                        if (spoken.isNotBlank()) {
                            insertTextIntoActiveBox(spoken, closePanel = false)
                            tvPanelStatus?.text = "🎤 Heard: "$spoken" — now tap ✨ Fix, 📝 Draft, or 🌐 Transl!"
                        } else {
                            tvPanelStatus?.text = "🎤 No speech detected. Tap 🎤 to try again."
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                isListening = false
                btnPanelMic?.text = "🎤"
                tvPanelStatus?.text = "🎤 Mic error: ${e.message}"
            }
        }
    }

    private fun stopVoiceInput() {
        isListening = false
        btnPanelMic?.text = "🎤"
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun hidePanel() {
        panelView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        panelView = null
    }

    private fun removeOverlayViews() {
        hidePanel()
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
    }

    private fun findActiveEditableNode(): AccessibilityNodeInfo? {
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
            if (focused.isEditable) return focused
        }
        for (window in windows) {
            val root = window.root ?: continue
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
                if (focused.isEditable) return focused
            }
        }
        rootInActiveWindow?.let { root ->
            findEditableInTree(root)?.let { return it }
        }
        lastEditableNode?.let { node ->
            if (node.refresh() && node.isEditable) return node
        }
        return null
    }

    private fun findEditableInTree(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableInTree(child)
            if (found != null) return found
        }
        return null
    }

    private fun getActiveInputText(): String {
        val node = findActiveEditableNode() ?: return ""
        val text = node.text?.toString()?.trim() ?: ""
        val hint = node.hintText?.toString()?.trim() ?: ""
        return if (text.isNotEmpty() && text != hint) text else ""
    }

    private fun readVisibleChatMessages(): String {
        val collected = LinkedHashSet<String>()
        val root = rootInActiveWindow ?: return ""
        collectChatTexts(root, collected)
        val filtered = collected.filter { msg ->
            msg.length >= 3 &&
                !msg.matches(Regex("^\d{1,2}:\d{2}(\s?[APap][Mm])?$")) &&
                msg != "Type a message" &&
                msg != "Message" &&
                msg != "English Tuition AI"
        }
        return filtered.takeLast(12).joinToString("\n")
    }

    private fun collectChatTexts(node: AccessibilityNodeInfo, out: MutableSet<String>) {
        if (!node.isVisibleToUser) return
        if (!node.isEditable) {
            val txt = node.text?.toString()?.trim()
            if (!txt.isNullOrBlank() && txt.length in 3..500) {
                out.add(txt)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectChatTexts(child, out)
        }
    }

    private fun insertTextIntoActiveBox(newText: String, closePanel: Boolean = true) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("English Tuition", newText))

        val node = findActiveEditableNode()
        var replaced = false
        if (node != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
            }
            replaced = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }

        lastSpokenText = newText
        if (closePanel) {
            if (replaced) {
                Toast.makeText(this, "✅ Inserted!", Toast.LENGTH_SHORT).show()
                hidePanel()
            } else {
                Toast.makeText(this, "📋 Copied! Tap Paste in your chat.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun runAiAction(action: String, replyIntent: String = "") {
        val inputText = getActiveInputText()
        val chatContext = if (action == "reply" || (action == "translate" && inputText.isBlank())) {
            readVisibleChatMessages()
        } else {
            ""
        }

        if ((action == "analyze" || action == "draft") && inputText.isBlank()) {
            tvPanelStatus?.text = "Type a message in WhatsApp/Gmail (or tap 🎤 to speak) first."
            return
        }
        if (action == "translate" && inputText.isBlank() && chatContext.isBlank()) {
            tvPanelStatus?.text = "Type a message or open a chat to translate."
            return
        }
        if (action == "reply" && chatContext.isBlank() && inputText.isBlank()) {
            tvPanelStatus?.text = "Open a WhatsApp or Gmail conversation first, then tap 💬 Reply."
            return
        }

        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val baseUrl = prefs.getString(MainActivity.KEY_BASE_URL, MainActivity.DEFAULT_BASE_URL)
            ?: MainActivity.DEFAULT_BASE_URL
        val orgKey = prefs.getString(MainActivity.KEY_ORG_KEY, MainActivity.DEFAULT_ORG_KEY)
            ?: MainActivity.DEFAULT_ORG_KEY
        val audience = prefs.getString(MainActivity.KEY_AUDIENCE, MainActivity.DEFAULT_AUDIENCE)
            ?: MainActivity.DEFAULT_AUDIENCE
        val targetLang = languages[currentLangIndex]
        val chatMode = if (isWorkMode) "Work" else "Personal"

        tvPanelStatus?.text = when (action) {
            "reply" -> "⏳ Reading chat & crafting $chatMode replies..."
            "translate" -> "⏳ Translating to $targetLang..."
            else -> "⏳ Thinking ($chatMode mode)..."
        }
        panelResultsScroll?.visibility = View.GONE

        executor.execute {
            try {
                val jsonBody = JSONObject().apply {
                    when (action) {
                        "analyze" -> put("text", inputText)
                        "draft" -> put("prompt", inputText)
                        "translate" -> put("text", if (inputText.isNotBlank()) inputText else chatContext)
                        "reply" -> {
                            put("conversation", chatContext)
                            put("user_note", inputText)
                            put("intent", replyIntent)
                        }
                    }
                    put("target_language", targetLang)
                    put("audience", audience)
                    put("mode", chatMode)
                }

                val endpoint = "$baseUrl/$action"
                val request = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("X-Org-Key", orgKey)
                    .post(jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                var respCode = 0
                var respStr = ""
                for (attempt in 1..2) {
                    httpClient.newCall(request).execute().use { response ->
                        respCode = response.code
                        respStr = response.body?.string() ?: ""
                    }
                    if (respCode in 200..299 || (respCode != 502 && respCode != 503)) {
                        break
                    }
                    Thread.sleep(1800)
                }

                if (respCode !in 200..299) {
                    mainHandler.post {
                        tvPanelStatus?.text = "❌ Error $respCode: ${respStr.take(120)}"
                    }
                    return@execute
                }

                val json = JSONObject(respStr)
                val cards = mutableListOf<Pair<String, String>>()
                val bannerText: String

                when (action) {
                    "analyze" -> {
                        val score = json.optInt("communication_score", 0)
                        val tip = json.optString("coaching_tip", "")
                        bannerText = "Score: $score/10 • $tip"
                        cards.add("Corrected" to json.optString("corrected_text"))
                        cards.add(if (isWorkMode) "Executive" else "Natural" to json.optString("executive_tone"))
                        cards.add(if (isWorkMode) "Diplomatic" else "Warm & Polite" to json.optString("diplomatic_tone"))
                        cards.add(if (isWorkMode) "Professional" else "Friendly" to json.optString("professional_tone"))
                        cards.add("Short & Clear" to json.optString("concise_draft"))
                    }
                    "draft" -> {
                        bannerText = "Tap any draft to insert:"
                        cards.add(if (isWorkMode) "Executive Draft" else "Natural Draft" to json.optString("executive_draft"))
                        cards.add(if (isWorkMode) "Client-Ready" else "Warm Message" to json.optString("client_ready_draft"))
                        cards.add("Polite / Diplomatic" to json.optString("diplomatic_draft"))
                        cards.add("Short Message" to json.optString("short_draft"))
                    }
                    "translate" -> {
                        val detected = json.optString("detected_language", "Auto")
                        bannerText = "🌐 $detected → $targetLang (tap to insert):"
                        cards.add("Natural Translation" to json.optString("natural_translation"))
                        cards.add("Polite / Formal" to json.optString("polite_translation"))
                        cards.add("Casual / Chat" to json.optString("casual_translation"))
                    }
                    else -> {
                        val intentTag = if (replyIntent.isNotBlank()) " ($replyIntent)" else ""
                        bannerText = "💬 $chatMode Replies$intentTag:"
                        cards.add(if (isWorkMode) "Executive Reply" else "Natural Reply" to json.optString("executive_reply"))
                        cards.add("Polite / Diplomatic" to json.optString("diplomatic_reply"))
                        cards.add("Friendly / Warm" to json.optString("friendly_reply"))
                        cards.add("Quick 1-Line Reply" to json.optString("short_reply"))
                    }
                }

                mainHandler.post {
                    tvPanelStatus?.text = bannerText
                    renderResultCards(cards)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    tvPanelStatus?.text = "❌ Network error: ${e.message}"
                }
            }
        }
    }

    private fun renderResultCards(cards: List<Pair<String, String>>) {
        val container = panelResultsContainer ?: return
        container.removeAllViews()

        for ((title, content) in cards) {
            if (content.isBlank()) continue

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.chip_bg)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    insertTextIntoActiveBox(content, closePanel = true)
                }
            }

            val tvTitle = TextView(this).apply {
                text = "$title  •  Tap to insert"
                setTextColor(Color.parseColor("#1D4ED8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val tvBody = TextView(this).apply {
                text = content
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(3), 0, 0)
            }

            card.addView(tvTitle)
            card.addView(tvBody)
            container.addView(card)
        }

        panelResultsScroll?.visibility = View.VISIBLE
    }

    private fun speakOut(text: String) {
        val locale = when (languages[currentLangIndex]) {
            "Hindi" -> Locale("hi", "IN")
            "Marathi" -> Locale("mr", "IN")
            "Arabic" -> Locale("ar", "AE")
            "Spanish" -> Locale("es", "ES")
            "French" -> Locale("fr", "FR")
            else -> Locale("en", "IN")
        }
        tts?.language = locale
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "et_bubble_tts")
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}

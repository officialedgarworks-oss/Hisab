package com.zafa.hisab.ui.ai.live

import android.content.Context
import android.util.Log
import com.zafa.hisab.data.remote.AiFinancialSnapshot
import com.zafa.hisab.data.remote.HisabAiAgent
import com.zafa.hisab.data.remote.SupabaseClient
import com.zafa.hisab.data.remote.SupabaseException
import com.zafa.hisab.ui.ai.HisabFinancialToolEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real-time Gemini Live API client connecting directly to BidiGenerateContentConstrained
 * using short-lived, single-use ephemeral tokens minted by the Supabase `hisab-ai-live-token`
 * Edge Function. GEMINI_API_KEY never enters the Android client.
 */
class GeminiLiveClient(
    private val context: Context,
    private val isBanglaUi: () -> Boolean,
) : LiveVoiceProvider {
    private val tag = "GeminiLiveClient"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // streaming WebSocket
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(LiveVoiceSnapshot())
    override val state: StateFlow<LiveVoiceSnapshot> = _state.asStateFlow()

    private var webSocket: WebSocket? = null
    private var audioEngine: LiveAudioEngine? = null
    private var sessionJob: Job? = null
    private var snapshotProvider: (() -> AiFinancialSnapshot)? = null
    private var toolExecutor: (suspend (LiveFunctionCall) -> JSONObject)? = null
    private var lastLanguageHint: String = "auto"

    private val userClosed = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val setupDone = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)
    private val sessionGeneration = AtomicInteger(0)

    private var pendingUserTurnBuffer = StringBuilder()
    private var pendingAiTurnBuffer = StringBuilder()
    private val maxReconnectAttempts = 2

    override fun startSession(
        snapshotProvider: () -> AiFinancialSnapshot,
        languageHint: String,
        toolExecutor: suspend (LiveFunctionCall) -> JSONObject,
    ) {
        if (released.get()) return
        this.snapshotProvider = snapshotProvider
        this.toolExecutor = toolExecutor
        this.lastLanguageHint = languageHint
        userClosed.set(false)
        setupDone.set(false)
        reconnectAttempts.set(0)
        pendingUserTurnBuffer = StringBuilder()
        pendingAiTurnBuffer = StringBuilder()

        _state.update {
            it.copy(
                state = LiveVoiceState.CONNECTING,
                errorMessage = null,
                shouldFallbackToText = false,
                currentUserPartial = "",
                currentAiPartial = "",
                reconnectAttempt = 0,
                sessionStartedAtMillis = System.currentTimeMillis(),
            )
        }
        connectInternal(isReconnect = false)
    }

    private fun connectInternal(isReconnect: Boolean) {
        val gen = sessionGeneration.incrementAndGet()
        sessionJob?.cancel()
        closeWebSocketQuietly()

        sessionJob = scope.launch {
            try {
                if (isReconnect) {
                    _state.update {
                        it.copy(
                            state = LiveVoiceState.RECONNECTING,
                            reconnectAttempt = reconnectAttempts.get(),
                        )
                    }
                }
                val token = fetchEphemeralToken(lastLanguageHint)
                if (gen != sessionGeneration.get() || userClosed.get() || released.get()) return@launch

                _state.update {
                    it.copy(
                        modelActive = token.model.removePrefix("models/"),
                        remainingQuotaToday = token.remainingQuotaToday,
                        maxQuotaToday = token.maxQuotaToday,
                    )
                }

                val engine = ensureAudioEngine()
                val req = Request.Builder().url(token.wsUrl).build()
                val socket = wsClient.newWebSocket(req, createSocketListener(gen, token, engine))
                webSocket = socket
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != sessionGeneration.get() || userClosed.get() || released.get()) return@launch
                Log.w(tag, "Live session start failed [${e.javaClass.simpleName}]")
                val classified = classifyLiveError(e, isBanglaUi())
                audioEngine?.stopRecording()
                _state.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        errorMessage = classified.first,
                        shouldFallbackToText = classified.second,
                        inputRms = 0f,
                        outputRms = 0f,
                    )
                }
            }
        }
    }

    private suspend fun fetchEphemeralToken(languageHint: String): LiveSessionToken {
        val reqBody = JSONObject().put("languageHint", languageHint)
        val resp = SupabaseClient.invokeEdgeFunction("hisab-ai-live-token", reqBody)
        val tokenStr = resp.optString("token").trim()
        val wsUrl = resp.optString("wsUrl").trim()
        val model = resp.optString("model").trim()
        if (tokenStr.isEmpty() || wsUrl.isEmpty() || !wsUrl.startsWith("wss://")) {
            throw SupabaseException(502, "Live token response was incomplete.", "LIVE_UNAVAILABLE")
        }
        return LiveSessionToken(
            token = tokenStr,
            wsUrl = wsUrl,
            model = model.ifBlank { "models/gemini-live-1" },
            apiVersion = resp.optString("apiVersion", "v1beta"),
            voiceName = resp.optString("voiceName", "Aoede"),
            expiresAt = resp.optString("expiresAt", ""),
            remainingQuotaToday = resp.takeIf { it.has("remainingQuotaToday") }?.optInt("remainingQuotaToday"),
            maxQuotaToday = resp.takeIf { it.has("maxQuotaToday") }?.optInt("maxQuotaToday"),
        )
    }

    private fun ensureAudioEngine(): LiveAudioEngine {
        audioEngine?.let { return it }
        return LiveAudioEngine(
            context = context,
            onMicChunk = { bytes, length, rms ->
                _state.update { it.copy(inputRms = rms) }
                if (length > 0 && setupDone.get() && !userClosed.get()) {
                    val b64 = GeminiLiveProtocol.encodePcmBase64(bytes, length)
                    webSocket?.send(GeminiLiveProtocol.buildRealtimeAudioMessage(b64))
                }
            },
            onOutputRms = { rms ->
                _state.update { it.copy(outputRms = rms) }
            },
            onAudioError = { msg ->
                Log.w(tag, "Audio error: $msg")
                if (!userClosed.get()) {
                    _state.update {
                        it.copy(
                            state = LiveVoiceState.ERROR,
                            errorMessage = if (isBanglaUi()) "মাইক্রোফোন অডিওতে সমস্যা হয়েছে।" else msg,
                            shouldFallbackToText = true,
                        )
                    }
                }
            },
        ).also { engine ->
            engine.setMicMuted(_state.value.isMicMuted)
            engine.setSpeakerMuted(_state.value.isSpeakerMuted)
            audioEngine = engine
        }
    }

    private fun createSocketListener(
        gen: Int,
        token: LiveSessionToken,
        engine: LiveAudioEngine,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(ws: WebSocket, response: Response) {
            if (gen != sessionGeneration.get() || userClosed.get()) {
                ws.close(1000, "stale")
                return
            }
            val snap = snapshotProvider?.invoke()
            val compactCtx = snap?.let { HisabAiAgent.buildFinancialContext(it) }.orEmpty()
            val sysInstruction = GeminiLiveProtocol.buildLiveSystemInstruction(
                compactFinancialContext = compactCtx,
                preferredLanguageHint = lastLanguageHint,
            )
            val setupMsg = GeminiLiveProtocol.buildSetupMessage(
                model = token.model,
                systemInstruction = sysInstruction,
                voiceName = token.voiceName,
                toolDeclarations = HisabFinancialToolEngine.toolDeclarationsJson(),
            )
            ws.send(setupMsg)
        }

        override fun onMessage(ws: WebSocket, text: String) {
            if (gen != sessionGeneration.get() || userClosed.get()) return
            val events = GeminiLiveProtocol.parseServerMessage(text)
            for (ev in events) {
                handleServerEvent(gen, ev, engine, ws)
            }
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            if (gen != sessionGeneration.get() || userClosed.get() || released.get()) return
            Log.w(tag, "Live WebSocket failed code=${response?.code ?: 0}")
            setupDone.set(false)
            engine.stopRecording()
            engine.interruptPlayback()
            val code = response?.code ?: 0
            val attempt = reconnectAttempts.incrementAndGet()
            if (attempt <= maxReconnectAttempts && code !in setOf(401, 403, 404, 429)) {
                scope.launch {
                    delay(800L * attempt)
                    if (gen == sessionGeneration.get() && !userClosed.get() && !released.get()) {
                        connectInternal(isReconnect = true)
                    }
                }
            } else {
                val (msg, fallback) = classifyLiveError(
                    SupabaseException(code.takeIf { it > 0 } ?: 503, t.message ?: "Live connection closed."),
                    isBanglaUi(),
                )
                _state.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        errorMessage = msg,
                        shouldFallbackToText = fallback,
                        inputRms = 0f,
                        outputRms = 0f,
                    )
                }
            }
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            if (gen != sessionGeneration.get()) return
            setupDone.set(false)
            engine.stopRecording()
            if (userClosed.get() || released.get()) {
                _state.update {
                    it.copy(
                        state = LiveVoiceState.ENDED,
                        inputRms = 0f,
                        outputRms = 0f,
                    )
                }
            } else if (code != 1000) {
                val attempt = reconnectAttempts.incrementAndGet()
                if (attempt <= maxReconnectAttempts) {
                    scope.launch {
                        delay(700L * attempt)
                        if (gen == sessionGeneration.get() && !userClosed.get() && !released.get()) {
                            connectInternal(isReconnect = true)
                        }
                    }
                } else {
                    _state.update {
                        it.copy(
                            state = LiveVoiceState.ERROR,
                            errorMessage = if (isBanglaUi()) {
                                "লাইভ সংযোগ বিচ্ছিন্ন হয়েছে। চাইলে চ্যাটে চালিয়ে যেতে পারেন।"
                            } else {
                                "Live voice disconnected. You can reconnect or continue in text chat."
                            },
                            shouldFallbackToText = true,
                        )
                    }
                }
            }
        }
    }

    private fun handleServerEvent(
        gen: Int,
        ev: GeminiServerEvent,
        engine: LiveAudioEngine,
        ws: WebSocket,
    ) {
        when (ev) {
            is GeminiServerEvent.SetupComplete -> {
                setupDone.set(true)
                reconnectAttempts.set(0)
                val started = engine.startRecording()
                _state.update {
                    it.copy(
                        state = if (started) LiveVoiceState.LISTENING else LiveVoiceState.ERROR,
                        errorMessage = if (started) null else it.errorMessage,
                    )
                }
            }

            is GeminiServerEvent.AudioChunk -> {
                if (_state.value.state != LiveVoiceState.SPEAKING) {
                    _state.update { it.copy(state = LiveVoiceState.SPEAKING, errorMessage = null) }
                }
                engine.playPcm24k(ev.pcm24k)
            }

            is GeminiServerEvent.InputTranscript -> {
                pendingUserTurnBuffer.append(ev.text)
                _state.update {
                    it.copy(
                        currentUserPartial = pendingUserTurnBuffer.toString().trim(),
                        state = if (it.state == LiveVoiceState.SPEAKING) it.state else LiveVoiceState.LISTENING,
                    )
                }
            }

            is GeminiServerEvent.OutputTranscript -> {
                commitPendingUserTurnIfAny()
                pendingAiTurnBuffer.append(ev.text)
                _state.update {
                    it.copy(currentAiPartial = pendingAiTurnBuffer.toString().trim())
                }
            }

            is GeminiServerEvent.ModelText -> {
                commitPendingUserTurnIfAny()
                if (pendingAiTurnBuffer.isEmpty()) {
                    pendingAiTurnBuffer.append(ev.text)
                    _state.update { it.copy(currentAiPartial = pendingAiTurnBuffer.toString().trim()) }
                }
            }

            is GeminiServerEvent.ToolCall -> {
                commitPendingUserTurnIfAny()
                _state.update { it.copy(state = LiveVoiceState.PROCESSING) }
                val exec = toolExecutor
                if (exec != null) {
                    scope.launch {
                        for (call in ev.calls) {
                            if (gen != sessionGeneration.get() || userClosed.get()) return@launch
                            val result = runCatching { exec(call) }.getOrElse { err ->
                                JSONObject().put("error", err.message ?: "Tool execution failed.")
                            }
                            ws.send(GeminiLiveProtocol.buildToolResponseMessage(call.id, call.name, result))
                        }
                    }
                }
            }

            is GeminiServerEvent.ToolCallCancellation -> Unit

            is GeminiServerEvent.Interrupted -> {
                engine.interruptPlayback()
                commitPendingAiTurnIfAny(suffix = " …")
                _state.update {
                    it.copy(
                        state = LiveVoiceState.INTERRUPTED,
                        outputRms = 0f,
                    )
                }
                scope.launch {
                    delay(350L)
                    if (gen == sessionGeneration.get() && _state.value.state == LiveVoiceState.INTERRUPTED) {
                        _state.update { it.copy(state = LiveVoiceState.LISTENING) }
                    }
                }
            }

            is GeminiServerEvent.GenerationComplete -> Unit

            is GeminiServerEvent.TurnComplete -> {
                commitPendingUserTurnIfAny()
                commitPendingAiTurnIfAny()
                _state.update {
                    it.copy(
                        state = if (userClosed.get()) LiveVoiceState.ENDED else LiveVoiceState.LISTENING,
                        outputRms = 0f,
                    )
                }
            }

            is GeminiServerEvent.GoAway -> {
                if (!userClosed.get() && reconnectAttempts.incrementAndGet() <= maxReconnectAttempts) {
                    scope.launch { connectInternal(isReconnect = true) }
                }
            }

            is GeminiServerEvent.Error -> {
                _state.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        errorMessage = ev.message,
                        shouldFallbackToText = true,
                    )
                }
            }

            is GeminiServerEvent.Unknown -> Unit
        }
    }

    private fun commitPendingUserTurnIfAny() {
        val text = pendingUserTurnBuffer.toString().trim()
        pendingUserTurnBuffer = StringBuilder()
        if (text.isEmpty()) return
        val seg = LiveTranscriptSegment(
            id = "lv_u_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            speaker = LiveSpeaker.USER,
            text = text,
        )
        _state.update {
            it.copy(
                currentUserPartial = "",
                transcript = (it.transcript + seg).takeLast(40),
            )
        }
    }

    private fun commitPendingAiTurnIfAny(suffix: String = "") {
        val raw = pendingAiTurnBuffer.toString().trim()
        pendingAiTurnBuffer = StringBuilder()
        if (raw.isEmpty()) return
        val seg = LiveTranscriptSegment(
            id = "lv_a_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            speaker = LiveSpeaker.AI,
            text = raw + suffix,
        )
        _state.update {
            it.copy(
                currentAiPartial = "",
                transcript = (it.transcript + seg).takeLast(40),
            )
        }
    }

    override fun setMicMuted(muted: Boolean) {
        audioEngine?.setMicMuted(muted)
        _state.update {
            it.copy(
                isMicMuted = muted,
                inputRms = if (muted) 0f else it.inputRms,
            )
        }
        if (muted && setupDone.get()) {
            webSocket?.send(GeminiLiveProtocol.buildAudioStreamEndMessage())
        }
    }

    override fun setSpeakerMuted(muted: Boolean) {
        audioEngine?.setSpeakerMuted(muted)
        _state.update {
            it.copy(
                isSpeakerMuted = muted,
                outputRms = if (muted) 0f else it.outputRms,
            )
        }
    }

    override fun sendTextInSession(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !setupDone.get()) return
        val seg = LiveTranscriptSegment(
            id = "lv_u_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            speaker = LiveSpeaker.USER,
            text = clean,
        )
        _state.update {
            it.copy(
                state = LiveVoiceState.PROCESSING,
                transcript = (it.transcript + seg).takeLast(40),
            )
        }
        webSocket?.send(GeminiLiveProtocol.buildClientTextMessage(clean))
    }

    override fun interruptAiSpeech() {
        audioEngine?.interruptPlayback()
        commitPendingAiTurnIfAny(suffix = " …")
        if (_state.value.state == LiveVoiceState.SPEAKING) {
            _state.update {
                it.copy(state = LiveVoiceState.INTERRUPTED, outputRms = 0f)
            }
            scope.launch {
                delay(280L)
                if (!userClosed.get() && _state.value.state == LiveVoiceState.INTERRUPTED) {
                    _state.update { it.copy(state = LiveVoiceState.LISTENING) }
                }
            }
        }
    }

    private fun closeWebSocketQuietly() {
        val ws = webSocket
        webSocket = null
        setupDone.set(false)
        runCatching { ws?.close(1000, "ended") }
    }

    override fun endSession() {
        userClosed.set(true)
        sessionGeneration.incrementAndGet()
        sessionJob?.cancel()
        audioEngine?.stopRecording()
        audioEngine?.interruptPlayback()
        commitPendingUserTurnIfAny()
        commitPendingAiTurnIfAny()
        closeWebSocketQuietly()
        _state.update {
            it.copy(
                state = LiveVoiceState.ENDED,
                inputRms = 0f,
                outputRms = 0f,
                currentUserPartial = "",
                currentAiPartial = "",
            )
        }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        userClosed.set(true)
        sessionGeneration.incrementAndGet()
        sessionJob?.cancel()
        closeWebSocketQuietly()
        audioEngine?.release()
        audioEngine = null
        scope.cancel()
    }

    companion object {
        fun classifyLiveError(error: Throwable, isBn: Boolean): Pair<String, Boolean> {
            val msg = error.message.orEmpty().lowercase()
            return when {
                error is SupabaseException && error.statusCode == 404 -> (
                    if (isBn) "Supabase-এ hisab-ai-live-token ফাংশনটি এখনও ডিপ্লয় করা হয়নি। এখন চ্যাট মোডে চালিয়ে যান।"
                    else "Live voice gateway (hisab-ai-live-token) is not deployed yet. Switch to text chat anytime."
                    ) to true

                error is SupabaseException && (error.statusCode == 401 || error.errorCode == "AUTH_REQUIRED") -> (
                    if (isBn) "লাইভ ভয়েস ব্যবহার করতে আগে সাইন ইন করুন।"
                    else "Please sign in to start a live voice session."
                    ) to false

                error is SupabaseException && error.errorCode == "SUPABASE_NOT_CONFIGURED" -> (
                    if (isBn) "Supabase কনফিগার করা নেই।"
                    else "Supabase is not configured yet."
                    ) to false

                "gemini_api_key" in msg -> (
                    if (isBn) "Supabase Edge Function-এ GEMINI_API_KEY সেট করা নেই।"
                    else "Live voice requires GEMINI_API_KEY configured in Supabase Edge Function secrets."
                    ) to true

                error is SupabaseException && error.statusCode == 429 || "quota" in msg -> (
                    if (isBn) "আজকের লাইভ ভয়েস সীমা পূর্ণ হয়েছে। টেক্সট চ্যাটে চালিয়ে যেতে পারেন।"
                    else "Live voice quota reached for now. You can continue in text chat."
                    ) to true

                "unknownhost" in msg || "unable to resolve host" in msg || "failed to connect" in msg -> (
                    if (isBn) "ইন্টারনেট সংযোগ নেই। সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"
                    else "No internet connection. Check your network and try again."
                    ) to true

                else -> (
                    if (isBn) "লাইভ ভয়েস এখন চালু করা যায়নি। টেক্সট চ্যাট ব্যবহার করতে পারেন।"
                    else "Live voice is unavailable right now. You can switch to text chat."
                    ) to true
            }
        }
    }
}

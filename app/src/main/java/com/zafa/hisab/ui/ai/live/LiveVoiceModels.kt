package com.zafa.hisab.ui.ai.live

import com.zafa.hisab.data.remote.AiFinancialSnapshot
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Full lifecycle states for Hisab AI real-time bidirectional voice sessions.
 */
enum class LiveVoiceState {
    IDLE,
    CONNECTING,
    LISTENING,
    PROCESSING,
    SPEAKING,
    INTERRUPTED,
    RECONNECTING,
    ERROR,
    ENDED,
}

enum class LiveSpeaker {
    USER,
    AI,
    SYSTEM,
}

data class LiveTranscriptSegment(
    val id: String,
    val speaker: LiveSpeaker,
    val text: String,
    val isPartial: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis(),
)

data class LiveSessionToken(
    val token: String,
    val wsUrl: String,
    val model: String,
    val apiVersion: String = "v1beta",
    val voiceName: String = "Aoede",
    val expiresAt: String = "",
    val remainingQuotaToday: Int? = null,
    val maxQuotaToday: Int? = null,
)

data class LiveFunctionCall(
    val id: String,
    val name: String,
    val args: JSONObject,
)

data class LiveVoiceSnapshot(
    val state: LiveVoiceState = LiveVoiceState.IDLE,
    val isMicMuted: Boolean = false,
    val isSpeakerMuted: Boolean = false,
    val inputRms: Float = 0f,
    val outputRms: Float = 0f,
    val currentUserPartial: String = "",
    val currentAiPartial: String = "",
    val transcript: List<LiveTranscriptSegment> = emptyList(),
    val modelActive: String = "",
    val remainingQuotaToday: Int? = null,
    val maxQuotaToday: Int? = null,
    val reconnectAttempt: Int = 0,
    val errorMessage: String? = null,
    val shouldFallbackToText: Boolean = false,
    val sessionStartedAtMillis: Long = 0L,
)

/**
 * Provider-agnostic abstraction for real-time bidirectional voice assistants.
 * Enables switching models or providers without changing Hisab UI or financial tools.
 */
interface LiveVoiceProvider {
    val state: StateFlow<LiveVoiceSnapshot>

    fun startSession(
        snapshotProvider: () -> AiFinancialSnapshot,
        languageHint: String,
        toolExecutor: suspend (LiveFunctionCall) -> JSONObject,
    )

    fun setMicMuted(muted: Boolean)
    fun setSpeakerMuted(muted: Boolean)
    fun sendTextInSession(text: String)
    fun interruptAiSpeech()
    fun endSession()
    fun release()
}

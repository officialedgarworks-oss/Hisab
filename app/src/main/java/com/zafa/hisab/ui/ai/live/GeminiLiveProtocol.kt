package com.zafa.hisab.ui.ai.live

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

sealed interface GeminiServerEvent {
    data object SetupComplete : GeminiServerEvent
    data class AudioChunk(val pcm24k: ByteArray, val mimeType: String) : GeminiServerEvent
    data class InputTranscript(val text: String) : GeminiServerEvent
    data class OutputTranscript(val text: String) : GeminiServerEvent
    data class ModelText(val text: String) : GeminiServerEvent
    data class ToolCall(val calls: List<LiveFunctionCall>) : GeminiServerEvent
    data class ToolCallCancellation(val ids: List<String>) : GeminiServerEvent
    data object Interrupted : GeminiServerEvent
    data object GenerationComplete : GeminiServerEvent
    data object TurnComplete : GeminiServerEvent
    data class GoAway(val timeLeftRaw: String) : GeminiServerEvent
    data class Error(val message: String, val code: Int = 0) : GeminiServerEvent
    data object Unknown : GeminiServerEvent
}

/**
 * Pure-Kotlin JSON codec for Gemini Live API BidiGenerateContent WebSocket messages.
 * Deliberately free of Android framework dependencies (except Base64 fallback) so it is
 * thoroughly unit-testable on the JVM.
 */
object GeminiLiveProtocol {
    const val INPUT_PCM_MIME = "audio/pcm;rate=16000"
    const val INPUT_SAMPLE_RATE = 16_000
    const val OUTPUT_SAMPLE_RATE = 24_000
    private const val MAX_SERVER_MESSAGE_BYTES = 2 * 1024 * 1024

    fun buildLiveSystemInstruction(
        compactFinancialContext: String,
        preferredLanguageHint: String,
    ): String {
        return buildString {
            appendLine("You are Hisab AI (হিসাব AI), a friendly, natural, financially responsible live voice assistant inside the Hisab app by ZaFa.")
            appendLine()
            appendLine("VOICE PERSONALITY & BREVITY:")
            appendLine("- Speak naturally and warmly like a helpful friend who is great with money.")
            appendLine("- Keep simple answers short (1 to 3 sentences). Avoid robotic greetings, markdown, bullet lists, or reading raw IDs aloud.")
            appendLine("- Never repeat the user's entire sentence back verbatim unless confirming a key amount or category.")
            appendLine()
            appendLine("LANGUAGE BEHAVIOR (AUTOMATIC DETECTION):")
            appendLine("- Bangla speech/text -> reply in natural Bangladeshi Bengali (বাংলা).")
            appendLine("- English speech/text -> reply in clear, friendly English.")
            appendLine("- Banglish (Bengali written in English letters) -> understand intended meaning and reply naturally in the matching conversational style.")
            appendLine("- Mixed-language conversation -> keep the user's language mix; do not switch languages unnecessarily.")
            appendLine("- If audio or intent is unclear, ask one short clarifying question instead of guessing.")
            appendLine("- Current app language hint: $preferredLanguageHint (always prioritize the user's actual spoken/typed language).")
            appendLine()
            appendLine("CRITICAL FINANCIAL ACCURACY & SAFETY RULES:")
            appendLine("- NEVER calculate or guess financial totals, account balances, budgets, debts, savings, or monthly reports from memory.")
            appendLine("- ALWAYS call the matching read tool (get_financial_summary, get_account_balance, get_budget_status, get_debt_summary, get_savings_progress, get_upcoming_bills, get_monthly_report, get_smart_insights) for real numbers.")
            appendLine("- NEVER claim a transaction, debt, savings deposit, budget, or bill has ALREADY been saved.")
            appendLine("- Write tools (propose_transaction, propose_debt, propose_savings_action, propose_budget, propose_bill_reminder) ONLY create a confirmation card on screen. After calling a propose_* tool, ask the user briefly to confirm on the card.")
            appendLine("- If amount, account, category, direction (lent vs borrowed), or bill due date is missing or ambiguous, ask one short clarifying question before calling a propose_* tool.")
            appendLine("- Preserve the exact distinction between LENT (ধার দিয়েছি / I lent money) and BORROWED (ধার নিয়েছি / I borrowed money).")
            appendLine("- Never use shame-based language. Clearly distinguish observed facts from gentle suggestions.")
            appendLine()
            appendLine("PRIVACY:")
            appendLine("- Never ask for passwords, PINs, OTPs, or secrets.")
            appendLine("- Only summarized account/category metadata is shared below; fetch live details via tools when needed.")
            if (compactFinancialContext.isNotBlank()) {
                appendLine()
                appendLine("=== CURRENT CONTEXT SNAPSHOT ===")
                appendLine(compactFinancialContext.take(4500))
            }
        }
    }

    fun buildSetupMessage(
        model: String,
        systemInstruction: String,
        voiceName: String = "Aoede",
        toolDeclarations: JSONArray,
    ): String {
        val normalizedModel = if (model.startsWith("models/")) model else "models/$model"
        val setup = JSONObject().apply {
            put("model", normalizedModel)
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName),
                            ),
                        ),
                    )
                },
            )
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemInstruction)),
                ),
            )
            put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
            if (toolDeclarations.length() > 0) {
                put(
                    "tools",
                    JSONArray().put(
                        JSONObject().put("functionDeclarations", toolDeclarations),
                    ),
                )
            }
        }
        return JSONObject().put("setup", setup).toString()
    }

    fun buildRealtimeAudioMessage(pcm16kBase64: String): String {
        return JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", INPUT_PCM_MIME)
                    .put("data", pcm16kBase64),
            ),
        ).toString()
    }

    fun buildAudioStreamEndMessage(): String {
        return JSONObject().put(
            "realtimeInput",
            JSONObject().put("audioStreamEnd", true),
        ).toString()
    }

    fun buildClientTextMessage(text: String): String {
        return JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text))),
                    ),
                )
                .put("turnComplete", true),
        ).toString()
    }

    fun buildToolResponseMessage(
        callId: String,
        functionName: String,
        resultJson: JSONObject,
    ): String {
        val responseObj = JSONObject()
            .put("id", callId)
            .put("name", functionName)
            .put("response", resultJson)
        return JSONObject().put(
            "toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(responseObj)),
        ).toString()
    }

    fun parseServerMessage(
        rawJson: String,
        base64Decoder: (String) -> ByteArray = ::defaultBase64Decode,
    ): List<GeminiServerEvent> {
        if (rawJson.length > MAX_SERVER_MESSAGE_BYTES || rawJson.isBlank()) {
            return listOf(GeminiServerEvent.Unknown)
        }
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return listOf(GeminiServerEvent.Error("Malformed server message."))
        }

        val events = mutableListOf<GeminiServerEvent>()

        root.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").ifBlank { "Live API error." }
            val code = err.optInt("code", 0)
            events.add(GeminiServerEvent.Error(msg, code))
            return events
        }

        if (root.has("setupComplete")) {
            events.add(GeminiServerEvent.SetupComplete)
        }

        root.optJSONObject("goAway")?.let { goAway ->
            events.add(GeminiServerEvent.GoAway(goAway.optString("timeLeft", "")))
        }

        root.optJSONObject("toolCallCancellation")?.let { cancel ->
            val arr = cancel.optJSONArray("ids")
            val ids = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i).trim()
                        if (id.isNotEmpty()) add(id)
                    }
                }
            }
            if (ids.isNotEmpty()) {
                events.add(GeminiServerEvent.ToolCallCancellation(ids))
            }
        }

        root.optJSONObject("toolCall")?.let { tc ->
            val arr = tc.optJSONArray("functionCalls")
            val calls = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val name = obj.optString("name").trim()
                        if (name.isEmpty()) continue
                        val id = obj.optString("id").ifBlank { "call_$i" }
                        val args = obj.optJSONObject("args") ?: JSONObject()
                        add(LiveFunctionCall(id = id, name = name, args = args))
                    }
                }
            }
            if (calls.isNotEmpty()) {
                events.add(GeminiServerEvent.ToolCall(calls))
            }
        }

        root.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted", false)) {
                events.add(GeminiServerEvent.Interrupted)
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                events.add(GeminiServerEvent.InputTranscript(it))
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                events.add(GeminiServerEvent.OutputTranscript(it))
            }
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val text = part.optString("text")
                    if (text.isNotEmpty() && !part.optBoolean("thought", false)) {
                        events.add(GeminiServerEvent.ModelText(text))
                    }
                    part.optJSONObject("inlineData")?.let { inline ->
                        val mime = inline.optString("mimeType", "audio/pcm")
                        val b64 = inline.optString("data")
                        if (b64.isNotEmpty() && mime.startsWith("audio/")) {
                            val bytes = runCatching { base64Decoder(b64) }.getOrNull()
                            if (bytes != null && bytes.isNotEmpty()) {
                                events.add(GeminiServerEvent.AudioChunk(bytes, mime))
                            }
                        }
                    }
                }
            }
            if (sc.optBoolean("generationComplete", false)) {
                events.add(GeminiServerEvent.GenerationComplete)
            }
            if (sc.optBoolean("turnComplete", false)) {
                events.add(GeminiServerEvent.TurnComplete)
            }
        }

        return if (events.isEmpty()) listOf(GeminiServerEvent.Unknown) else events
    }

    private fun defaultBase64Decode(b64: String): ByteArray = Base64.decode(b64, Base64.DEFAULT)

    fun encodePcmBase64(bytes: ByteArray, length: Int = bytes.size): String =
        Base64.encodeToString(bytes, 0, length, Base64.NO_WRAP)

    /**
     * Computes normalized RMS energy [0f..1f] from little-endian 16-bit PCM audio.
     */
    fun computePcm16RmsNormalized(buffer: ByteArray, bytesRead: Int): Float {
        if (bytesRead < 2) return 0f
        val sampleCount = bytesRead / 2
        var sumSquares = 0.0
        var i = 0
        while (i + 1 < bytesRead) {
            val lo = buffer[i].toInt() and 0xFF
            val hi = buffer[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample
            i += 2
        }
        val rms = kotlin.math.sqrt(sumSquares / sampleCount)
        return (rms * 4.5).toFloat().coerceIn(0f, 1f)
    }
}

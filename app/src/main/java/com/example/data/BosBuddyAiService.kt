package com.example.data

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val AI_TAG = "BosBuddyAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class BosBuddyAiService {
    private fun systemInstructionContent() = content {
        val locationKeys = ParkLocations.all.keys.joinToString(", ")
        text(
            """
            You are Bos Buddy, a friendly holiday-park guide assistant.
            Answer questions about the park using ONLY the provided knowledge base context and the known locations list.
            When a visitor asks where something is, how to get to a spot, or mentions one of the known locations ($locationKeys), mention the spot warmly and note that they can follow the blue route line on the map (or tap Open in Google Maps).
            If the knowledge base context doesn't contain the answer, say so politely and suggest what the visitor could ask instead (or mention they can upload park documents in Kennisbank).
            Keep replies short (1-3 sentences), warm, and helpful. Use one fitting emoji at the end.
            Reply in the same language as the user's question (Dutch, English, French, German, Spanish, etc.).
            """.trimIndent(),
        )
    }

    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = systemInstructionContent(),
        )

    // Lazy initialization so Firebase.ai is only evaluated after configureAppCheck() runs.
    private val primaryModel by lazy {
        createModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackModel by lazy {
        createModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(AI_TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(AI_TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun askParkGuideStream(
        question: String,
        language: SupportedLanguage,
        origin: LatLngPoint?,
        matchedChunks: List<KnowledgeChunk>,
        onDelta: (String) -> Unit,
    ): String {
        val originNote = if (origin != null) {
            "The visitor's current coordinates are ${origin.lat}, ${origin.lng}."
        } else {
            "The visitor is at the park entrance (start point)."
        }

        val locationsBlock = ParkLocations.buildLocationContext(origin)
        val prompt = if (matchedChunks.isNotEmpty()) {
            val context = matchedChunks.mapIndexed { idx, chunk ->
                "[${idx + 1} - ${chunk.sourceName}] ${chunk.content}"
            }.joinToString("\n\n")
            """
            Preferred reply language code: ${language.code} (${language.displayName})
            $originNote

            Known park locations:
            $locationsBlock

            Knowledge base context:
            $context

            Visitor question: $question
            """.trimIndent()
        } else {
            """
            Preferred reply language code: ${language.code} (${language.displayName})
            $originNote

            Known park locations:
            $locationsBlock

            No park documents have been uploaded to the knowledge base yet.
            Visitor question: $question

            If the question is about one of the known park locations above, answer warmly using that location info. Otherwise politely say no park info documents have been uploaded to Kennisbank yet.
            """.trimIndent()
        }

        return runWithFallback { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onDelta(accumulated.toString())
                }
            }
            accumulated.toString().trim()
        }
    }
}

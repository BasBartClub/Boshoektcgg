package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.data.SupportedLanguage
import java.util.Locale

class VoiceAssistantManager(
    private val context: Context,
) {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingUtterance: Pair<String, SupportedLanguage>? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningInternal = false

    fun warmUpTts() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.setSpeechRate(0.95f)
                tts?.setPitch(1.0f)
                val queued = pendingUtterance
                pendingUtterance = null
                if (queued != null) {
                    speak(queued.first, queued.second)
                }
            }
        }
    }

    fun speak(text: String, language: SupportedLanguage) {
        val cleanText = text.replace(Regex("https?://\\S+"), "").trim()
        if (cleanText.length < 3) return
        if (tts == null) {
            pendingUtterance = cleanText to language
            warmUpTts()
            return
        }
        val engine = tts ?: return
        if (!ttsReady) {
            pendingUtterance = cleanText to language
            return
        }
        val locale = Locale.forLanguageTag(language.localeTag)
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.getDefault())
        }
        engine.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, "bos_buddy_utterance")
    }

    fun stopSpeaking() {
        tts?.stop()
    }

    fun isSpeechRecognitionAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun startListening(
        language: SupportedLanguage,
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit,
        onListeningStateChange: (Boolean) -> Unit,
    ) {
        if (!isSpeechRecognitionAvailable()) {
            onError("Spraakherkenning is niet beschikbaar op dit apparaat.")
            onListeningStateChange(false)
            return
        }
        if (isListeningInternal) {
            stopListening(onListeningStateChange)
            return
        }
        stopSpeaking()

        try {
            speechRecognizer?.destroy()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListeningInternal = true
                        onListeningStateChange(true)
                    }

                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        isListeningInternal = false
                        onListeningStateChange(false)
                    }

                    override fun onError(error: Int) {
                        isListeningInternal = false
                        onListeningStateChange(false)
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                "Microfoontoegang geweigerd."
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                "Spraak niet verstaan. Typ je vraag."
                            else ->
                                "Spraakherkenning mislukt. Typ je vraag."
                        }
                        onError(msg)
                    }

                    override fun onResults(results: Bundle?) {
                        isListeningInternal = false
                        onListeningStateChange(false)
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = matches?.firstOrNull()?.trim().orEmpty()
                        if (best.isNotEmpty()) {
                            onFinalResult(best)
                        } else {
                            onError("Spraak niet verstaan. Typ je vraag.")
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotEmpty()) {
                            onPartialResult(partial)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                },
            )

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(intent)
            isListeningInternal = true
            onListeningStateChange(true)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start SpeechRecognizer", e)
            isListeningInternal = false
            onListeningStateChange(false)
            onError("Spraakherkenning kon niet worden gestart.")
        }
    }

    fun stopListening(onListeningStateChange: (Boolean) -> Unit) {
        isListeningInternal = false
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        onListeningStateChange(false)
    }

    fun release() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
    }

    companion object {
        private const val TAG = "VoiceAssistant"
    }
}

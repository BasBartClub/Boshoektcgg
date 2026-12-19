package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BosBuddyAiService
import com.example.data.DefaultParkGuideContent
import com.example.data.KnowledgeChunk
import com.example.data.KnowledgeRepository
import com.example.data.KnowledgeRetriever
import com.example.data.KnowledgeSource
import com.example.data.LatLngPoint
import com.example.data.NavStep
import com.example.data.ParkLocation
import com.example.data.ParkLocations
import com.example.data.RoutingService
import com.example.data.SupportedLanguage
import com.example.data.detectLanguage
import com.example.data.haversineMeters
import com.example.data.stripHtml
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

sealed interface KbListUiState<out T> {
    data object Loading : KbListUiState<Nothing>
    data class Success<T>(val data: T) : KbListUiState<T>
    data class Error(val message: String) : KbListUiState<Nothing>
}

data class SpeechEvent(
    val text: String,
    val language: SupportedLanguage,
)

data class BosBuddyUiState(
    val responseMessage: String = "Welkom! Ik help je de weg vinden op het park.",
    val inputText: String = "",
    val language: SupportedLanguage = SupportedLanguage.NL,
    val isThinking: Boolean = false,
    val isListening: Boolean = false,
    val voiceOutputEnabled: Boolean = true,
    val aiErrorMessage: String? = null,
    val matchedChunksCount: Int = 0,
    val userCoords: LatLngPoint = ParkLocations.startPoint,
    val isGpsLive: Boolean = false,
    val activeDestKey: String? = null,
    val activeButtonId: String? = null,
    val navText: String = "Kies een bestemming",
    val stepCounterText: String = "0",
    val navSteps: List<NavStep> = emptyList(),
    val fullRoutePolyline: List<LatLngPoint> = emptyList(),
    val currentStepIndex: Int = 0,
    val isTurnByTurn: Boolean = false,
    val kbBusy: Boolean = false,
    val kbStatusMessage: String? = null,
)

class BosBuddyViewModel(
    private val knowledgeRepository: KnowledgeRepository,
    private val aiService: BosBuddyAiService,
    private val routingService: RoutingService,
    private val currentUserId: String,
) : ViewModel() {

    private val _uiState = MutableStateFlow(BosBuddyUiState())
    val uiState: StateFlow<BosBuddyUiState> = _uiState.asStateFlow()

    private val _speechEvents = MutableSharedFlow<SpeechEvent>(extraBufferCapacity = 4)
    val speechEvents: SharedFlow<SpeechEvent> = _speechEvents.asSharedFlow()

    // Two-Tier Flow Unwrapping for Firestore sources & chunks
    val sourcesState: StateFlow<KbListUiState<List<KnowledgeSource>>> =
        knowledgeRepository.observeSources(currentUserId)
            .map<List<KnowledgeSource>, KbListUiState<List<KnowledgeSource>>> { KbListUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing knowledge sources", rootError)
                emit(KbListUiState.Error(rootError.message ?: "Kan kennisbankbronnen niet laden."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = KbListUiState.Loading,
            )

    private val chunksState: StateFlow<KbListUiState<List<KnowledgeChunk>>> =
        knowledgeRepository.observeChunks(currentUserId)
            .map<List<KnowledgeChunk>, KbListUiState<List<KnowledgeChunk>>> { KbListUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing knowledge chunks", rootError)
                emit(KbListUiState.Error(rootError.message ?: "Kan kennisbankstukjes niet laden."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = KbListUiState.Loading,
            )

    private var routeJob: Job? = null
    private var queryJob: Job? = null

    init {
        // Keep chunks subscription active while ViewModel is alive
        viewModelScope.launch {
            chunksState.collect {}
        }
    }

    fun onInputChange(value: String) {
        _uiState.update { it.copy(inputText = value) }
    }

    fun cycleLanguage() {
        val all = SupportedLanguage.entries
        _uiState.update { state ->
            val next = all[(all.indexOf(state.language) + 1) % all.size]
            state.copy(language = next)
        }
    }

    fun setLanguage(language: SupportedLanguage) {
        _uiState.update { it.copy(language = language) }
    }

    fun toggleVoiceOutput() {
        _uiState.update { it.copy(voiceOutputEnabled = !it.voiceOutputEnabled) }
    }

    fun setListening(listening: Boolean, promptMessage: String? = null) {
        _uiState.update { state ->
            state.copy(
                isListening = listening,
                responseMessage = promptMessage ?: state.responseMessage,
            )
        }
    }

    fun showVoiceError(message: String) {
        _uiState.update { it.copy(isListening = false, responseMessage = message) }
    }

    fun onUserLocationUpdated(point: LatLngPoint) {
        _uiState.update { state ->
            state.copy(userCoords = point, isGpsLive = true)
        }
        recomputeCurrentStep(point)
    }

    fun clearRoute() {
        routeJob?.cancel()
        _uiState.update {
            it.copy(
                activeDestKey = null,
                activeButtonId = null,
                navSteps = emptyList(),
                fullRoutePolyline = emptyList(),
                currentStepIndex = 0,
                isTurnByTurn = false,
                navText = "Kies een bestemming",
                stepCounterText = "0",
            )
        }
    }

    fun onCategoryClick(id: String) {
        val location = ParkLocations.all[id]
        if (location != null) {
            startRoute(id)
            val pretty = ParkLocations.prettyName(id)
            val lang = _uiState.value.language
            val navAnnouncement = when (lang) {
                SupportedLanguage.EN -> "Guiding you to ${location.label}. Follow the blue line on the map."
                SupportedLanguage.FR -> "Je vous guide vers ${location.label}. Suivez la ligne bleue sur la carte."
                SupportedLanguage.DE -> "Ich bringe dich zu ${location.label}. Folge der blauen Linie auf der Karte."
                SupportedLanguage.ES -> "Te llevo a ${location.label}. Sigue la línea azul en el mapa."
                SupportedLanguage.NL -> "Ik breng je naar $pretty. Volg de blauwe lijn op de kaart."
            }
            _uiState.update { it.copy(responseMessage = navAnnouncement, aiErrorMessage = null) }
            emitSpeechIfEnabled(navAnnouncement, lang)

            val aiPrompt = when (lang) {
                SupportedLanguage.EN -> "Tell me briefly about ${location.label}."
                SupportedLanguage.FR -> "Parle-moi brièvement de ${location.label}."
                SupportedLanguage.DE -> "Erzähl mir kurz etwas über ${location.label}."
                SupportedLanguage.ES -> "Cuéntame brevemente sobre ${location.label}."
                SupportedLanguage.NL -> "Vertel me kort iets over $pretty."
            }
            askQuestion(aiPrompt, preserveActiveButton = id)
        } else {
            val infoBtn = ParkLocations.infoButtons.find { it.id == id }
            if (infoBtn != null) {
                _uiState.update { it.copy(activeButtonId = id) }
                askQuestion(infoBtn.query, preserveActiveButton = id)
            }
        }
    }

    fun startRoute(destKey: String) {
        val destination: ParkLocation = ParkLocations.all[destKey] ?: return
        val origin = _uiState.value.userCoords
        val lang = _uiState.value.language

        val directMeters = haversineMeters(origin, destination.coords).roundToInt().coerceAtLeast(1)
        val estimatedFootsteps = max(1, (directMeters / 0.75).roundToInt())
        val distStr = RoutingService.formatDistance(directMeters)

        _uiState.update {
            it.copy(
                activeDestKey = destKey,
                activeButtonId = destKey,
                navSteps = emptyList(),
                fullRoutePolyline = listOf(origin, destination.coords),
                currentStepIndex = 0,
                isTurnByTurn = false,
                stepCounterText = "~$estimatedFootsteps",
                navText = "Route naar ${ParkLocations.prettyName(destKey)} — $distStr",
            )
        }

        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            val result = routingService.fetchWalkingRoute(origin, destination, lang)
            if (_uiState.value.activeDestKey != destKey) return@launch
            val firstInstruction = result.steps.firstOrNull()?.instruction
                ?.let(::stripHtml)
                ?: "Route naar ${ParkLocations.prettyName(destKey)} — ${RoutingService.formatDistance(result.distanceMeters)}"

            val counterText = if (result.isTurnByTurn && result.steps.isNotEmpty()) {
                "1 / ${result.steps.size}"
            } else {
                "~${max(1, (result.distanceMeters / 0.75).roundToInt())}"
            }

            _uiState.update {
                it.copy(
                    navSteps = result.steps,
                    fullRoutePolyline = result.fullPolyline,
                    currentStepIndex = 0,
                    isTurnByTurn = result.isTurnByTurn,
                    navText = firstInstruction,
                    stepCounterText = counterText,
                )
            }
            recomputeCurrentStep(_uiState.value.userCoords)
        }
    }

    fun advanceStepManually() {
        val state = _uiState.value
        if (state.navSteps.size <= 1) return
        val nextIdx = (state.currentStepIndex + 1) % state.navSteps.size
        val step = state.navSteps[nextIdx]
        val instr = stripHtml(step.instruction)
        _uiState.update {
            it.copy(
                currentStepIndex = nextIdx,
                navText = instr,
                stepCounterText = "${nextIdx + 1} / ${state.navSteps.size}",
            )
        }
        emitSpeechIfEnabled(instr, state.language)
    }

    private fun recomputeCurrentStep(user: LatLngPoint) {
        val state = _uiState.value
        val steps = state.navSteps
        if (steps.isEmpty() || !state.isTurnByTurn) {
            val destKey = state.activeDestKey ?: return
            val dest = ParkLocations.all[destKey] ?: return
            val meters = haversineMeters(user, dest.coords).roundToInt().coerceAtLeast(1)
            val footsteps = max(1, (meters / 0.75).roundToInt())
            _uiState.update {
                it.copy(
                    stepCounterText = "~$footsteps",
                    navText = "Route naar ${ParkLocations.prettyName(destKey)} — ${RoutingService.formatDistance(meters)}",
                )
            }
            return
        }

        var best = state.currentStepIndex
        var bestDist = Double.POSITIVE_INFINITY
        for (i in state.currentStepIndex until steps.size) {
            val pts = steps[i].polyline.ifEmpty { listOf(steps[i].start, steps[i].end) }
            var minD = Double.POSITIVE_INFINITY
            for (p in pts) {
                val d = haversineMeters(user, p)
                if (d < minD) minD = d
            }
            if (minD < bestDist) {
                bestDist = minD
                best = i
            }
        }
        val cur = steps.getOrNull(state.currentStepIndex)
        if (cur != null && haversineMeters(user, cur.end) < 12.0 && state.currentStepIndex < steps.size - 1) {
            best = max(best, state.currentStepIndex + 1)
        }

        if (best != state.currentStepIndex) {
            val instr = stripHtml(steps[best].instruction)
            _uiState.update {
                it.copy(
                    currentStepIndex = best,
                    navText = instr,
                    stepCounterText = "${best + 1} / ${steps.size}",
                )
            }
            emitSpeechIfEnabled(instr, state.language)
        }
    }

    fun askQuestion(rawQuery: String, preserveActiveButton: String? = null) {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return

        val detected = detectLanguage(trimmed)
        val allChunks = (chunksState.value as? KbListUiState.Success)?.data.orEmpty()
        val matched = KnowledgeRetriever.findTopMatches(trimmed, allChunks, topK = 5)
        val origin = _uiState.value.userCoords

        // Also check if the user explicitly mentioned a park location to auto-highlight route
        val mentionedLocation = ParkLocations.all.keys
            .filter { it != "start" }
            .firstOrNull { key ->
                val lower = trimmed.lowercase()
                lower.contains(key) || lower.contains(ParkLocations.prettyName(key))
            }
        if (mentionedLocation != null && preserveActiveButton == null && _uiState.value.activeDestKey != mentionedLocation) {
            startRoute(mentionedLocation)
        }

        queryJob?.cancel()
        queryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    language = detected,
                    inputText = "",
                    isThinking = true,
                    aiErrorMessage = null,
                    matchedChunksCount = matched.size,
                    activeButtonId = preserveActiveButton ?: it.activeButtonId,
                    responseMessage = "Even kijken in de kennisbank…",
                )
            }
            try {
                val fullReply = aiService.askParkGuideStream(
                    question = trimmed,
                    language = detected,
                    origin = origin,
                    matchedChunks = matched,
                    onDelta = { partial ->
                        _uiState.update { it.copy(responseMessage = partial) }
                    },
                )
                if (fullReply.isNotBlank()) {
                    _uiState.update {
                        it.copy(
                            responseMessage = fullReply,
                            isThinking = false,
                            aiErrorMessage = null,
                        )
                    }
                    if (fullReply.length > 8) {
                        emitSpeechIfEnabled(fullReply, detected)
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isThinking = false,
                            aiErrorMessage = "De AI-gids gaf een leeg antwoord terug.",
                            responseMessage = "De AI-gids gaf een leeg antwoord terug. Probeer het opnieuw.",
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI query timed out after fallback attempt", e)
                val msg = "De AI-gids reageerde niet op tijd. Probeer het opnieuw."
                _uiState.update {
                    it.copy(isThinking = false, aiErrorMessage = msg, responseMessage = msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI query failed", e)
                val msg = e.localizedMessage ?: "Er ging iets mis bij het ophalen van het antwoord."
                _uiState.update {
                    it.copy(
                        isThinking = false,
                        aiErrorMessage = msg,
                        responseMessage = "Sorry, er ging iets mis: $msg",
                    )
                }
            }
        }
    }

    fun ingestDocument(sourceName: String, sizeBytes: Long, rawText: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(kbBusy = true, kbStatusMessage = "Verwerken van $sourceName…")
            }
            val result = knowledgeRepository.ingestDocument(
                userId = currentUserId,
                sourceName = sourceName,
                sizeBytes = sizeBytes,
                rawText = rawText,
            )
            result.fold(
                onSuccess = { chunkCount ->
                    _uiState.update {
                        it.copy(
                            kbBusy = false,
                            kbStatusMessage = "Klaar! $chunkCount stukjes opgeslagen uit $sourceName.",
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            kbBusy = false,
                            kbStatusMessage = "Opslaan mislukt: ${error.localizedMessage ?: error.message}",
                        )
                    }
                },
            )
        }
    }

    fun seedDefaultParkGuide() {
        ingestDocument(
            sourceName = DefaultParkGuideContent.SOURCE_NAME,
            sizeBytes = DefaultParkGuideContent.TEXT.toByteArray(Charsets.UTF_8).size.toLong(),
            rawText = DefaultParkGuideContent.TEXT,
        )
    }

    fun deleteSource(sourceId: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(kbBusy = true, kbStatusMessage = "Bron verwijderen…")
            }
            val result = knowledgeRepository.deleteSource(currentUserId, sourceId)
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(kbBusy = false, kbStatusMessage = "Bron en alle stukjes verwijderd.")
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            kbBusy = false,
                            kbStatusMessage = "Verwijderen mislukt: ${error.localizedMessage ?: error.message}",
                        )
                    }
                },
            )
        }
    }

    fun clearKbStatus() {
        _uiState.update { it.copy(kbStatusMessage = null) }
    }

    private fun emitSpeechIfEnabled(text: String, language: SupportedLanguage) {
        if (_uiState.value.voiceOutputEnabled) {
            _speechEvents.tryEmit(SpeechEvent(text = text, language = language))
        }
    }

    companion object {
        private const val TAG = "BosBuddyViewModel"
    }
}

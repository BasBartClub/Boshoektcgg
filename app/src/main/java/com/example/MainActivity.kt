package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.BosBuddyAiService
import com.example.data.KnowledgeRepository
import com.example.data.RoutingService
import com.example.firebase.authStateFlow
import com.example.firebase.configureAppCheck
import com.example.firebase.signOut
import com.example.ui.BosBuddyViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.KnowledgeBaseScreen
import com.example.ui.screens.ParkGuideScreen
import com.example.ui.theme.BosBuddyTheme
import com.example.voice.VoiceAssistantManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

private enum class BosBuddyTab {
    GUIDE,
    KNOWLEDGE_BASE,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // CRITICAL: Initialize Firebase App Check BEFORE setContent / ViewModels / any Firebase call.
        configureAppCheck(this, intent)

        setContent {
            BosBuddyTheme {
                BosBuddyRootApp()
            }
        }
    }
}

@Composable
private fun BosBuddyRootApp() {
    val context = LocalContext.current
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val currentUser by Firebase.auth.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = Firebase.auth.currentUser)

    val user = currentUser
    if (user == null) {
        AuthScreen(credentialManager = credentialManager)
    } else {
        // Scope ViewModel & state strictly to the authenticated user's UID
        key(user.uid) {
            AuthenticatedBosBuddyApp(
                userId = user.uid,
                userEmail = user.email,
                credentialManager = credentialManager,
            )
        }
    }
}

@Composable
private fun AuthenticatedBosBuddyApp(
    userId: String,
    userEmail: String?,
    credentialManager: CredentialManager,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val viewModel: BosBuddyViewModel = viewModel(
        key = userId,
        factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY]
                    ?: throw IllegalStateException("Application unavailable for ViewModel factory")
                BosBuddyViewModel(
                    knowledgeRepository = KnowledgeRepository(app),
                    aiService = BosBuddyAiService(),
                    routingService = RoutingService(),
                    currentUserId = userId,
                )
            }
        },
    )

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sourcesState by viewModel.sourcesState.collectAsStateWithLifecycle()

    val voiceManager = remember(context) { VoiceAssistantManager(context) }
    DisposableEffect(voiceManager) {
        onDispose { voiceManager.release() }
    }

    LaunchedEffect(voiceManager) {
        androidx.compose.runtime.withFrameNanos { }
        kotlinx.coroutines.delay(500L)
        voiceManager.warmUpTts()
    }

    LaunchedEffect(viewModel, voiceManager) {
        viewModel.speechEvents.collect { event ->
            voiceManager.speak(event.text, event.language)
        }
    }

    var selectedTab by rememberSaveable { mutableStateOf(BosBuddyTab.GUIDE) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 840.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == BosBuddyTab.GUIDE,
                            onClick = { selectedTab = BosBuddyTab.GUIDE },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Explore,
                                    contentDescription = stringResource(R.string.nav_guide),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_guide)) },
                            modifier = Modifier.testTag("nav_tab_guide"),
                        )
                        NavigationBarItem(
                            selected = selectedTab == BosBuddyTab.KNOWLEDGE_BASE,
                            onClick = { selectedTab = BosBuddyTab.KNOWLEDGE_BASE },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.MenuBook,
                                    contentDescription = stringResource(R.string.nav_knowledge_base),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_knowledge_base)) },
                            modifier = Modifier.testTag("nav_tab_kb"),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        NavigationRailItem(
                            selected = selectedTab == BosBuddyTab.GUIDE,
                            onClick = { selectedTab = BosBuddyTab.GUIDE },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Explore,
                                    contentDescription = stringResource(R.string.nav_guide),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_guide)) },
                            modifier = Modifier.testTag("rail_tab_guide"),
                        )
                        NavigationRailItem(
                            selected = selectedTab == BosBuddyTab.KNOWLEDGE_BASE,
                            onClick = { selectedTab = BosBuddyTab.KNOWLEDGE_BASE },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.MenuBook,
                                    contentDescription = stringResource(R.string.nav_knowledge_base),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_knowledge_base)) },
                            modifier = Modifier.testTag("rail_tab_kb"),
                        )
                    }
                }

                when (selectedTab) {
                    BosBuddyTab.GUIDE -> {
                        ParkGuideScreen(
                            state = uiState,
                            voiceManager = voiceManager,
                            isWide = useNavigationRail,
                            onInputChange = viewModel::onInputChange,
                            onSubmitQuery = { query -> viewModel.askQuestion(query) },
                            onCategoryClick = viewModel::onCategoryClick,
                            onCycleLanguage = viewModel::cycleLanguage,
                            onToggleVoiceOutput = viewModel::toggleVoiceOutput,
                            onAdvanceStep = viewModel::advanceStepManually,
                            onClearRoute = viewModel::clearRoute,
                            onUserLocationUpdated = viewModel::onUserLocationUpdated,
                            onListeningStateChange = viewModel::setListening,
                            onVoiceError = viewModel::showVoiceError,
                            onOpenKnowledgeBase = { selectedTab = BosBuddyTab.KNOWLEDGE_BASE },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    BosBuddyTab.KNOWLEDGE_BASE -> {
                        KnowledgeBaseScreen(
                            state = uiState,
                            sourcesState = sourcesState,
                            userEmail = userEmail,
                            onNavigateBack = { selectedTab = BosBuddyTab.GUIDE },
                            onIngestDocument = viewModel::ingestDocument,
                            onSeedDefaultParkGuide = viewModel::seedDefaultParkGuide,
                            onDeleteSource = viewModel::deleteSource,
                            onClearStatus = viewModel::clearKbStatus,
                            onSignOut = {
                                voiceManager.stopSpeaking()
                                signOut(
                                    credentialManager = credentialManager,
                                    scope = scope,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

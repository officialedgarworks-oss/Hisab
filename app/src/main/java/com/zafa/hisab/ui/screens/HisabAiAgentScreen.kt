package com.zafa.hisab.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.zafa.hisab.data.remote.AiFinancialSnapshot
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.i18n.aiAgentStringsFor
import com.zafa.hisab.ui.HisabUiState
import com.zafa.hisab.ui.ai.AiChatMessage
import com.zafa.hisab.ui.ai.AiPendingActionCard
import com.zafa.hisab.ui.ai.AiProposedAction
import com.zafa.hisab.ui.ai.AiRole
import com.zafa.hisab.ui.ai.HisabFinancialToolEngine
import com.zafa.hisab.ui.ai.HisabVoiceController
import com.zafa.hisab.ui.ai.LiveToolOutcome
import com.zafa.hisab.ui.ai.VoiceState
import com.zafa.hisab.ui.ai.live.GeminiLiveClient
import com.zafa.hisab.ui.components.HisabText
import com.zafa.hisab.ui.theme.HisabSpacing
import com.zafa.hisab.ui.theme.LocalHisabExtraColors

@Composable
fun HisabAiAgentScreen(
    state: HisabUiState,
    initialVoiceMode: Boolean = false,
    onBack: () -> Unit,
    onSendMessage: (text: String, fromVoice: Boolean) -> Unit,
    onRetryMessage: (messageId: String) -> Unit,
    onConfirmAction: (messageId: String) -> Unit,
    onCancelAction: (messageId: String) -> Unit,
    onUndoAction: (messageId: String) -> Unit,
    onClearConversation: () -> Unit,
    onOpenManualEntry: () -> Unit,
    onEditAction: (messageId: String, updated: AiProposedAction) -> Unit = { _, _ -> },
    onStageLiveAction: (card: AiPendingActionCard, summary: String) -> String = { _, _ -> "" },
    onBuildLiveSnapshot: () -> AiFinancialSnapshot? = { null },
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val lang = state.prefs.language
    val aiStrings = remember(lang) { aiAgentStringsFor(lang) }
    val session = state.aiAgentState

    var draftText by remember { mutableStateOf("") }
    var voicePanelOpen by remember { mutableStateOf(false) }
    var liveModeActive by remember { mutableStateOf(initialVoiceMode) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var lastSpokenMsgId by remember {
        mutableStateOf(session.messages.lastOrNull { it.role == AiRole.ASSISTANT }?.id)
    }

    val liveClient = remember(context) {
        GeminiLiveClient(
            context = context,
            isBanglaUi = { lang == AppLanguage.BN },
        )
    }
    val liveState by liveClient.state.collectAsState()

    val voiceController = remember(context) {
        HisabVoiceController(
            context = context,
            onFinalTranscript = { transcript ->
                if (transcript.isNotBlank()) {
                    onSendMessage(transcript, true)
                }
            },
        )
    }
    val voiceState by voiceController.state.collectAsState()

    fun startLiveVoiceSession() {
        val initialSnap = onBuildLiveSnapshot() ?: return
        liveClient.startSession(
            snapshotProvider = { onBuildLiveSnapshot() ?: initialSnap },
            languageHint = if (lang == AppLanguage.BN) "bn" else "auto",
            toolExecutor = { call ->
                val snap = onBuildLiveSnapshot() ?: initialSnap
                when (val outcome = HisabFinancialToolEngine.executeToolCall(call, snap)) {
                    is LiveToolOutcome.ReadResult -> outcome.json
                    is LiveToolOutcome.ProposedAction -> {
                        onStageLiveAction(outcome.card, outcome.assistantSummary)
                        outcome.responseJson
                    }
                }
            },
        )
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(voiceController, liveClient, lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    voiceController.cancelListening()
                    voiceController.stopSpeaking()
                    liveClient.endSession()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            voiceController.release()
            liveClient.release()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted && liveModeActive) {
            startLiveVoiceSession()
        } else if (granted && voicePanelOpen) {
            voiceController.startListening(lang, aiStrings)
        } else if (!granted && voicePanelOpen) {
            voiceController.markError(aiStrings.voicePermissionBody)
        }
    }

    val systemVoiceFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                onSendMessage(text, true)
            }
        }
    }

    fun startVoiceCapture() {
        voicePanelOpen = true
        if (!hasMicPermission) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceController.startListening(lang, aiStrings)
    }

    fun openLiveVoice() {
        voiceController.cancelListening()
        voiceController.stopSpeaking()
        voicePanelOpen = false
        liveModeActive = true
        if (!hasMicPermission) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startLiveVoiceSession()
    }

    fun launchSystemRecognizer() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (lang == AppLanguage.BN) "bn-BD" else "en-US")
            putExtra(RecognizerIntent.EXTRA_PROMPT, aiStrings.voiceTapToSpeak)
        }
        runCatching { systemVoiceFallbackLauncher.launch(intent) }
    }

    LaunchedEffect(initialVoiceMode) {
        if (initialVoiceMode) {
            openLiveVoice()
        }
    }

    LaunchedEffect(session.isProcessing) {
        if (session.isProcessing && voicePanelOpen) {
            voiceController.markProcessing()
        } else if (!session.isProcessing && voiceState.state == VoiceState.PROCESSING) {
            voiceController.markIdle()
        }
    }

    LaunchedEffect(session.messages.lastOrNull()?.id, voicePanelOpen, liveModeActive) {
        val latest = session.messages.lastOrNull() ?: return@LaunchedEffect
        if (!liveModeActive && voicePanelOpen && latest.role == AiRole.ASSISTANT && latest.id != lastSpokenMsgId) {
            lastSpokenMsgId = latest.id
            voiceController.speak(latest.text, lang)
        }
    }

    if (liveModeActive) {
        HisabLiveVoiceScreen(
            liveState = liveState,
            pendingCards = session.messages.filter { it.pendingAction != null },
            hasMicPermission = hasMicPermission,
            language = lang,
            useBanglaDigits = state.prefs.useBanglaDigits,
            strings = aiStrings,
            onRequestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onStartOrReconnect = {
                if (hasMicPermission) startLiveVoiceSession()
                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onToggleMicMute = { liveClient.setMicMuted(!liveState.isMicMuted) },
            onToggleSpeakerMute = { liveClient.setSpeakerMuted(!liveState.isSpeakerMuted) },
            onInterrupt = { liveClient.interruptAiSpeech() },
            onEndSession = { liveClient.endSession() },
            onSwitchToTextChat = {
                liveClient.endSession()
                liveModeActive = false
            },
            onConfirmAction = onConfirmAction,
            onEditAction = onEditAction,
            onCancelAction = onCancelAction,
            onUndoAction = onUndoAction,
            onOpenManual = {
                liveClient.endSession()
                liveModeActive = false
                onOpenManualEntry()
            },
            onBack = {
                liveClient.endSession()
                liveModeActive = false
                onBack()
            },
        )
        return
    }

    val listState = rememberLazyListState()
    LaunchedEffect(session.messages.size, session.isProcessing) {
        if (session.messages.isNotEmpty()) {
            listState.animateScrollToItem(session.messages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(extra.heroEnd.copy(alpha = if (extra.isDark) 0.55f else 0.0f), extra.background, extra.background),
                ),
            )
            .imePadding()
            .testTag("hisab_ai_screen"),
    ) {
        // Refined Top Header
        Surface(
            color = extra.surface.copy(alpha = 0.96f),
            border = BorderStroke(0.8.dp, extra.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("ai_back_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = aiStrings.backLabel,
                        tint = extra.textPrimary,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(extra.brandPrimary, extra.secondary),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Spacer(Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HisabText(
                            text = aiStrings.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = extra.textPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = extra.primarySoft,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (voicePanelOpen) extra.income else extra.primary),
                                )
                                HisabText(
                                    text = if (lang == AppLanguage.BN) "বাংলা · EN" else "EN · BN",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extra.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    HisabText(
                        text = if (session.isProcessing) aiStrings.thinkingStatus else aiStrings.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = extra.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    onClick = { openLiveVoice() },
                    shape = CircleShape,
                    color = extra.primarySoft,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("ai_voice_mode_toggle"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Mic,
                            contentDescription = aiStrings.liveVoiceTitle,
                            tint = extra.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                if (session.messages.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            voiceController.stopSpeaking()
                            onClearConversation()
                        },
                        modifier = Modifier.testTag("ai_clear_chat_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = aiStrings.clearChatLabel,
                            tint = extra.textSecondary,
                        )
                    }
                }
            }
        }

        // Scrollable Conversation or Redesigned Welcome State
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .testTag("ai_chat_list"),
                contentPadding = PaddingValues(
                    horizontal = HisabSpacing.screenHorizontal,
                    vertical = 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (session.messages.isEmpty()) {
                    item {
                        AiWelcomeEmptyState(
                            title = aiStrings.emptyTitle,
                            subtitle = aiStrings.emptySubtitle,
                            quickPromptsHeader = aiStrings.quickPromptsHeader,
                            prompts = aiStrings.quickPrompts,
                            privacyNote = aiStrings.privacyNote,
                            enabled = !session.isProcessing,
                            onPromptClick = { prompt -> onSendMessage(prompt, false) },
                        )
                    }
                } else {
                    items(session.messages, key = { it.id }) { msg ->
                        AiMessageBubble(
                            msg = msg,
                            isBangla = lang == AppLanguage.BN,
                            strings = aiStrings,
                            useBanglaDigits = state.prefs.useBanglaDigits,
                            retryEnabled = !session.isProcessing,
                            onRetry = { onRetryMessage(msg.id) },
                            onConfirm = { onConfirmAction(msg.id) },
                            onEdit = { updated -> onEditAction(msg.id, updated) },
                            onCancel = { onCancelAction(msg.id) },
                            onUndo = { onUndoAction(msg.id) },
                            onOpenManual = onOpenManualEntry,
                        )
                    }
                }

                if (session.isProcessing) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_thinking_indicator"),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AiAvatarBadge()
                            Surface(
                                shape = RoundedCornerShape(
                                    topStart = 6.dp,
                                    topEnd = 18.dp,
                                    bottomStart = 18.dp,
                                    bottomEnd = 18.dp,
                                ),
                                color = extra.surface,
                                border = BorderStroke(1.dp, extra.border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AiThinkingDots()
                                    HisabText(
                                        text = aiStrings.thinkingStatus,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = extra.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact Floating Voice Dock (never crowds conversation)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = HisabSpacing.screenHorizontal, vertical = if (voicePanelOpen) 6.dp else 0.dp),
        ) {
            AiVoiceModePanel(
                visible = voicePanelOpen,
                voice = voiceState,
                strings = aiStrings,
                hasMicPermission = hasMicPermission,
                onRequestPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onStartListening = { voiceController.startListening(lang, aiStrings) },
                onStopListening = { voiceController.stopListening() },
                onToggleMute = { voiceController.toggleMute() },
                onLaunchSystemFallback = { launchSystemRecognizer() },
                onEndVoice = {
                    voiceController.cancelListening()
                    voiceController.stopSpeaking()
                    voicePanelOpen = false
                },
            )
        }

        // Unified Bottom Composer Bar
        Surface(
            color = extra.surface,
            border = BorderStroke(0.8.dp, extra.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        placeholder = {
                            HisabText(
                                text = aiStrings.inputPlaceholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = extra.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = false,
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = extra.primary,
                            unfocusedBorderColor = extra.border,
                            focusedContainerColor = extra.subtleSurface,
                            unfocusedContainerColor = extra.subtleSurface,
                            focusedTextColor = extra.textPrimary,
                            unfocusedTextColor = extra.textPrimary,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (draftText.isNotBlank() && !session.isProcessing) {
                                    onSendMessage(draftText, false)
                                    draftText = ""
                                }
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ai_input_field"),
                    )

                    Surface(
                        onClick = {
                            if (voiceState.state == VoiceState.LISTENING) {
                                voiceController.stopListening()
                            } else {
                                startVoiceCapture()
                            }
                        },
                        shape = CircleShape,
                        color = if (voiceState.state == VoiceState.LISTENING) extra.expenseSoft else extra.primarySoft,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ai_composer_mic_btn"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = if (voiceState.state == VoiceState.LISTENING) aiStrings.voiceTapToStop else aiStrings.speakButton,
                                tint = if (voiceState.state == VoiceState.LISTENING) extra.expense else extra.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    val canSend = draftText.isNotBlank() && !session.isProcessing
                    Surface(
                        onClick = {
                            if (canSend) {
                                onSendMessage(draftText, false)
                                draftText = ""
                            }
                        },
                        enabled = canSend,
                        shape = CircleShape,
                        color = if (canSend) extra.brandPrimary else extra.subtleSurface,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ai_send_btn"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Send,
                                contentDescription = aiStrings.sendLabel,
                                tint = if (canSend) onPrimary else extra.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onOpenManualEntry,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_open_manual_entry_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.EditNote,
                            contentDescription = null,
                            tint = extra.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        HisabText(
                            text = aiStrings.manualEntryShortcut,
                            style = MaterialTheme.typography.labelMedium,
                            color = extra.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiAvatarBadge(modifier: Modifier = Modifier) {
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(extra.brandPrimary, extra.secondary)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.AutoAwesome,
            contentDescription = null,
            tint = onPrimary,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun AiWelcomeEmptyState(
    title: String,
    subtitle: String,
    quickPromptsHeader: String,
    prompts: List<String>,
    privacyNote: String,
    enabled: Boolean,
    onPromptClick: (String) -> Unit,
) {
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val promptIcons: List<ImageVector> = remember {
        listOf(
            Icons.Outlined.Restaurant,
            Icons.Outlined.Insights,
            Icons.Outlined.AccountBalanceWallet,
            Icons.Outlined.Insights,
            Icons.Outlined.Savings,
            Icons.Outlined.CalendarMonth,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(extra.primarySoft, Color.Transparent),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(listOf(extra.brandPrimary, extra.secondary)),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = title,
                    tint = onPrimary,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            HisabText(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = extra.textPrimary,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            HisabText(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = extra.textSecondary,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(4.dp))

        HisabText(
            text = quickPromptsHeader,
            style = MaterialTheme.typography.labelMedium,
            color = extra.textSecondary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            prompts.take(6).chunked(2).forEachIndexed { rowIdx, pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEachIndexed { colIdx, prompt ->
                        val idx = rowIdx * 2 + colIdx
                        val icon = promptIcons[idx % promptIcons.size]
                        Surface(
                            onClick = { if (enabled) onPromptClick(prompt) },
                            enabled = enabled,
                            shape = RoundedCornerShape(16.dp),
                            color = extra.surface,
                            border = BorderStroke(1.dp, extra.border),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 68.dp)
                                .testTag("ai_prompt_chip_$idx"),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(extra.primarySoft),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = extra.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                HisabText(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extra.textPrimary,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = extra.subtleSurface,
            border = BorderStroke(0.8.dp, extra.border),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = extra.textSecondary,
                    modifier = Modifier.size(13.dp),
                )
                HisabText(
                    text = privacyNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = extra.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AiMessageBubble(
    msg: AiChatMessage,
    isBangla: Boolean,
    strings: com.zafa.hisab.i18n.AiAgentStrings,
    useBanglaDigits: Boolean,
    retryEnabled: Boolean,
    onRetry: () -> Unit,
    onConfirm: () -> Unit,
    onEdit: (AiProposedAction) -> Unit,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    onOpenManual: () -> Unit,
) {
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    when (msg.role) {
        AiRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                    color = extra.brandPrimary,
                    modifier = Modifier.widthIn(max = 300.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (msg.fromVoice) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = null,
                                tint = onPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        HisabText(
                            text = msg.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = onPrimary,
                        )
                    }
                }
            }
        }

        AiRole.ASSISTANT -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                AiAvatarBadge(modifier = Modifier.padding(top = 2.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp),
                        color = extra.surface,
                        border = BorderStroke(1.dp, extra.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (msg.isFactGrounded || msg.isSuggestion || msg.needsClarification) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (msg.isFactGrounded) {
                                        AiBadgePill(strings.factBadge, extra.income, extra.incomeSoft)
                                    }
                                    if (msg.isSuggestion) {
                                        AiBadgePill(strings.suggestionBadge, extra.warning, extra.warningSoft)
                                    }
                                    if (msg.needsClarification) {
                                        AiBadgePill(strings.needsClarificationBadge, extra.primary, extra.primarySoft)
                                    }
                                }
                            }

                            HisabText(
                                text = msg.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = extra.textPrimary,
                            )

                            AiHighlightsBlock(strings.highlightsTitle, msg.highlights)
                            AiCategorySummaryBlock(strings.categoryBreakdownTitle, msg.categorySummary)

                            if (!msg.modelUsed.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = extra.subtleSurface,
                                ) {
                                    HisabText(
                                        text = "${strings.modelAttributionPrefix}: ${msg.modelUsed}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = extra.textSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }

                    msg.pendingAction?.let { card ->
                        AiActionConfirmationCard(
                            messageId = msg.id,
                            card = card,
                            strings = strings,
                            useBanglaDigits = useBanglaDigits,
                            onConfirm = onConfirm,
                            onCancel = onCancel,
                            onUndo = onUndo,
                            onOpenManual = onOpenManual,
                            onEdit = onEdit,
                        )
                    }
                }
            }
        }

        AiRole.ERROR -> {
            val isConfigOrAuth = msg.text.contains("Supabase", ignoreCase = true) ||
                msg.text.contains("GEMINI_API_KEY", ignoreCase = true) ||
                msg.text.contains("sign in", ignoreCase = true) ||
                msg.text.contains("সাইন ইন", ignoreCase = true)
            val errTitle = when {
                isConfigOrAuth && isBangla -> "সেটআপ বা সাইন ইন প্রয়োজন"
                isConfigOrAuth -> "Setup or sign-in required"
                isBangla -> "উত্তর পাওয়া যায়নি"
                else -> "Couldn't reach Hisab AI"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(extra.expenseSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = extra.expense,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
                    color = extra.surface,
                    border = BorderStroke(1.dp, extra.expense.copy(alpha = 0.28f)),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_error_card_${msg.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HisabText(
                            text = errTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = extra.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        HisabText(
                            text = msg.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = extra.textSecondary,
                        )
                        if (!msg.retryQuery.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Surface(
                                    onClick = onRetry,
                                    enabled = retryEnabled,
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (retryEnabled) extra.primarySoft else extra.subtleSurface,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("ai_retry_btn_${msg.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Refresh,
                                            contentDescription = strings.retryLabel,
                                            tint = if (retryEnabled) extra.primary else extra.textSecondary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        HisabText(
                                            text = strings.retryLabel,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (retryEnabled) extra.primary else extra.textSecondary,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

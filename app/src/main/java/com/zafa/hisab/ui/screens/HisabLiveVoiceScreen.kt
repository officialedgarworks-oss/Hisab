package com.zafa.hisab.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zafa.hisab.i18n.AiAgentStrings
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.ui.ai.AiActionStatus
import com.zafa.hisab.ui.ai.AiChatMessage
import com.zafa.hisab.ui.ai.AiProposedAction
import com.zafa.hisab.ui.ai.live.LiveSpeaker
import com.zafa.hisab.ui.ai.live.LiveVoiceSnapshot
import com.zafa.hisab.ui.ai.live.LiveVoiceState
import com.zafa.hisab.ui.components.HisabText
import com.zafa.hisab.ui.theme.HisabSpacing
import com.zafa.hisab.ui.theme.LocalHisabExtraColors
import com.zafa.hisab.ui.theme.LocalReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun liveVoiceStateLabel(state: LiveVoiceState, strings: AiAgentStrings): String = when (state) {
    LiveVoiceState.IDLE -> strings.liveStateIdle
    LiveVoiceState.CONNECTING -> strings.liveStateConnecting
    LiveVoiceState.LISTENING -> strings.liveStateListening
    LiveVoiceState.PROCESSING -> strings.liveStateProcessing
    LiveVoiceState.SPEAKING -> strings.liveStateSpeaking
    LiveVoiceState.INTERRUPTED -> strings.liveStateInterrupted
    LiveVoiceState.RECONNECTING -> strings.liveStateReconnecting
    LiveVoiceState.ERROR -> strings.liveStateError
    LiveVoiceState.ENDED -> strings.liveStateEnded
}

@Composable
fun HisabLiveVoiceScreen(
    liveState: LiveVoiceSnapshot,
    pendingCards: List<AiChatMessage>,
    hasMicPermission: Boolean,
    language: AppLanguage,
    useBanglaDigits: Boolean,
    strings: AiAgentStrings,
    onRequestMicPermission: () -> Unit,
    onStartOrReconnect: () -> Unit,
    onToggleMicMute: () -> Unit,
    onToggleSpeakerMute: () -> Unit,
    onInterrupt: () -> Unit,
    onEndSession: () -> Unit,
    onSwitchToTextChat: () -> Unit,
    onConfirmAction: (String) -> Unit,
    onEditAction: (String, AiProposedAction) -> Unit,
    onCancelAction: (String) -> Unit,
    onUndoAction: (String) -> Unit,
    onOpenManual: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler {
        onEndSession()
        onBack()
    }

    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    var transcriptExpanded by remember { mutableStateOf(false) }

    val stateLabel = remember(liveState.state, strings) { liveVoiceStateLabel(liveState.state, strings) }
    val orbColor = when (liveState.state) {
        LiveVoiceState.LISTENING -> extra.income
        LiveVoiceState.SPEAKING -> extra.brandPrimary
        LiveVoiceState.PROCESSING, LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING -> extra.secondary
        LiveVoiceState.INTERRUPTED -> extra.warning
        LiveVoiceState.ERROR -> extra.expense
        else -> extra.primary
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        orbColor.copy(alpha = if (extra.isDark) 0.22f else 0.10f),
                        extra.background,
                        extra.background,
                    ),
                ),
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("hisab_live_voice_screen"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        onEndSession()
                        onBack()
                    },
                    modifier = Modifier.testTag("live_back_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = strings.backLabel,
                        tint = extra.textPrimary,
                    )
                }

                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = orbColor,
                            modifier = Modifier.size(16.dp),
                        )
                        HisabText(
                            text = strings.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = extra.textPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = orbColor.copy(alpha = 0.14f),
                        ) {
                            HisabText(
                                text = strings.liveVoiceTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = orbColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    HisabText(
                        text = if (language == AppLanguage.BN) "বাংলা · Banglish · EN" else "EN · Banglish · বাংলা",
                        style = MaterialTheme.typography.labelSmall,
                        color = extra.textSecondary,
                    )
                }

                Surface(
                    onClick = onSwitchToTextChat,
                    shape = CircleShape,
                    color = extra.surface,
                    border = BorderStroke(0.8.dp, extra.border),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("live_header_text_btn"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Chat,
                            contentDescription = strings.liveSwitchToText,
                            tint = extra.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Central Studio Area (Orb + Live Caption + Pending Cards)
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = HisabSpacing.screenHorizontal, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item {
                    Spacer(Modifier.height(8.dp))
                    // Animated Voice Orb
                    val activeRms = when (liveState.state) {
                        LiveVoiceState.LISTENING -> liveState.inputRms
                        LiveVoiceState.SPEAKING -> liveState.outputRms
                        else -> 0f
                    }
                    Box(
                        modifier = Modifier
                            .size(230.dp)
                            .semantics { contentDescription = stateLabel }
                            .testTag("live_voice_orb"),
                        contentAlignment = Alignment.Center,
                    ) {
                        HisabLiveVoiceOrb(
                            state = liveState.state,
                            rmsNormalized = activeRms,
                            accentColor = orbColor,
                            secondaryColor = extra.secondary,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Surface(
                            onClick = {
                                when {
                                    !hasMicPermission -> onRequestMicPermission()
                                    liveState.state == LiveVoiceState.SPEAKING -> onInterrupt()
                                    liveState.state == LiveVoiceState.IDLE ||
                                        liveState.state == LiveVoiceState.ENDED ||
                                        liveState.state == LiveVoiceState.ERROR -> onStartOrReconnect()
                                    else -> onToggleMicMute()
                                }
                            },
                            shape = CircleShape,
                            color = orbColor,
                            tonalElevation = 6.dp,
                            modifier = Modifier
                                .size(92.dp)
                                .testTag("live_orb_action_btn"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                val icon = when {
                                    !hasMicPermission || liveState.isMicMuted -> Icons.Outlined.MicOff
                                    liveState.state == LiveVoiceState.SPEAKING -> Icons.Outlined.Stop
                                    liveState.state == LiveVoiceState.LISTENING -> Icons.Outlined.GraphicEq
                                    else -> Icons.Outlined.Mic
                                }
                                Icon(
                                    imageVector = icon,
                                    contentDescription = stateLabel,
                                    tint = onPrimary,
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }
                    }
                }

                item {
                    // Status Chip + Caption
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = extra.surface,
                        border = BorderStroke(0.8.dp, orbColor.copy(alpha = 0.35f)),
                        modifier = Modifier.testTag("live_state_badge"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(orbColor),
                            )
                            HisabText(
                                text = stateLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = extra.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (liveState.remainingQuotaToday != null) {
                                HisabText(
                                    text = "· ${liveState.remainingQuotaToday}/${liveState.maxQuotaToday ?: 30}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extra.textSecondary,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    val liveCaption = when {
                        !hasMicPermission -> strings.voicePermissionBody
                        liveState.state == LiveVoiceState.ERROR && !liveState.errorMessage.isNullOrBlank() -> liveState.errorMessage
                        liveState.currentAiPartial.isNotBlank() -> liveState.currentAiPartial
                        liveState.currentUserPartial.isNotBlank() -> "\"${liveState.currentUserPartial}\""
                        liveState.state == LiveVoiceState.IDLE -> strings.liveHintSubtitle
                        else -> liveState.transcript.lastOrNull()?.text ?: strings.liveHintSubtitle
                    }
                    HisabText(
                        text = liveCaption,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (liveState.state == LiveVoiceState.ERROR) extra.expense else extra.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                    )
                }

                // Mic Permission CTA
                if (!hasMicPermission) {
                    item {
                        Button(
                            onClick = onRequestMicPermission,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extra.brandPrimary,
                                contentColor = onPrimary,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("live_grant_mic_btn"),
                        ) {
                            HisabText(strings.voicePermissionGrant, style = MaterialTheme.typography.labelLarge, color = onPrimary)
                        }
                    }
                }

                // Graceful Fallback Banner when Live API is unavailable
                if (liveState.state == LiveVoiceState.ERROR) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = extra.surface,
                            border = BorderStroke(1.dp, extra.expense.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_error_banner"),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = extra.expense,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    HisabText(
                                        text = liveState.errorMessage ?: strings.errorGeneric,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = extra.textPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onStartOrReconnect,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, extra.border),
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("live_retry_btn"),
                                    ) {
                                        Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp), tint = extra.primary)
                                        Spacer(Modifier.width(6.dp))
                                        HisabText(strings.retryLabel, style = MaterialTheme.typography.labelMedium, color = extra.primary)
                                    }
                                    Button(
                                        onClick = onSwitchToTextChat,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = extra.brandPrimary),
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("live_fallback_text_btn"),
                                    ) {
                                        HisabText(strings.liveSwitchToText, style = MaterialTheme.typography.labelMedium, color = onPrimary)
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating Confirmation-Gated Action Cards (supports multiple pending previews!)
                val visibleCards = pendingCards.filter { it.pendingAction != null }.takeLast(4)
                if (visibleCards.isNotEmpty()) {
                    items(visibleCards, key = { it.id }) { msg ->
                        msg.pendingAction?.let { card ->
                            AiActionConfirmationCard(
                                messageId = msg.id,
                                card = card,
                                strings = strings,
                                useBanglaDigits = useBanglaDigits,
                                onConfirm = { onConfirmAction(msg.id) },
                                onEdit = { updated -> onEditAction(msg.id, updated) },
                                onCancel = { onCancelAction(msg.id) },
                                onUndo = { onUndoAction(msg.id) },
                                onOpenManual = onOpenManual,
                            )
                        }
                    }
                }

                // Expandable Transcript
                if (liveState.transcript.isNotEmpty()) {
                    item {
                        Surface(
                            onClick = { transcriptExpanded = !transcriptExpanded },
                            shape = RoundedCornerShape(16.dp),
                            color = extra.surface,
                            border = BorderStroke(0.8.dp, extra.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_transcript_toggle"),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    HisabText(
                                        text = "${strings.liveTranscriptLabel} (${liveState.transcript.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = extra.textSecondary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Icon(
                                        imageVector = if (transcriptExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                        contentDescription = strings.liveTranscriptLabel,
                                        tint = extra.textSecondary,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = transcriptExpanded,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        liveState.transcript.takeLast(12).forEach { seg ->
                                            val isUser = seg.speaker == LiveSpeaker.USER
                                            HisabText(
                                                text = (if (isUser) "You: " else "Hisab AI: ") + seg.text,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (isUser) extra.primary else extra.textPrimary,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Ergonomic Voice Control Bar
            Surface(
                color = extra.surface,
                border = BorderStroke(0.8.dp, extra.border),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Mute / Unmute Microphone
                    Surface(
                        onClick = onToggleMicMute,
                        shape = CircleShape,
                        color = if (liveState.isMicMuted) extra.expenseSoft else extra.subtleSurface,
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("live_mic_mute_btn"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (liveState.isMicMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                                contentDescription = if (liveState.isMicMuted) strings.liveMicMuted else strings.liveMicUnmuted,
                                tint = if (liveState.isMicMuted) extra.expense else extra.textPrimary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Speaker Mute
                    Surface(
                        onClick = onToggleSpeakerMute,
                        shape = CircleShape,
                        color = if (liveState.isSpeakerMuted) extra.warningSoft else extra.subtleSurface,
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("live_speaker_mute_btn"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (liveState.isSpeakerMuted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                                contentDescription = if (liveState.isSpeakerMuted) strings.voiceUnmuteLabel else strings.voiceMuteLabel,
                                tint = if (liveState.isSpeakerMuted) extra.warning else extra.textPrimary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Interrupt AI when speaking (or reconnect when idle/ended)
                    if (liveState.state == LiveVoiceState.SPEAKING) {
                        Surface(
                            onClick = onInterrupt,
                            shape = RoundedCornerShape(999.dp),
                            color = extra.warningSoft,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 64.dp, minHeight = 52.dp)
                                .testTag("live_interrupt_btn"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Outlined.Stop, contentDescription = strings.liveInterruptLabel, tint = extra.warning, modifier = Modifier.size(20.dp))
                                HisabText(strings.liveInterruptLabel, style = MaterialTheme.typography.labelMedium, color = extra.warning, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    // End Conversation
                    Surface(
                        onClick = {
                            onEndSession()
                            onBack()
                        },
                        shape = CircleShape,
                        color = extra.expense,
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("live_end_session_btn"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.CallEnd,
                                contentDescription = strings.liveEndButton,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HisabLiveVoiceOrb(
    state: LiveVoiceState,
    rmsNormalized: Float,
    accentColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val smoothRms by animateFloatAsState(
        targetValue = if (reduced) 0f else rmsNormalized.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 260f),
        label = "live_orb_rms",
    )

    val phase = if (reduced) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "live_orb_motion")
        val p by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = when (state) {
                        LiveVoiceState.SPEAKING -> 1800
                        LiveVoiceState.CONNECTING, LiveVoiceState.RECONNECTING, LiveVoiceState.PROCESSING -> 1400
                        else -> 3600
                    },
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "live_orb_phase",
        )
        p
    }

    val breathe = if (reduced) {
        0f
    } else {
        val t = rememberInfiniteTransition(label = "live_orb_breathe")
        val b by t.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "live_orb_breathe_val",
        )
        b
    }

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseRadius = size.minDimension * 0.24f

        // Soft ambient radial glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.28f + smoothRms * 0.22f),
                    secondaryColor.copy(alpha = 0.10f),
                    Color.Transparent,
                ),
                center = center,
                radius = size.minDimension * 0.50f,
            ),
            center = center,
            radius = size.minDimension * 0.50f,
        )

        // Outer concentric pulse rings
        val ring1Radius = baseRadius * (1.28f + breathe * 0.14f + smoothRms * 0.25f)
        val ring2Radius = baseRadius * (1.58f + (1f - breathe) * 0.12f + smoothRms * 0.34f)
        drawCircle(
            color = accentColor.copy(alpha = 0.26f),
            radius = ring1Radius,
            center = center,
            style = Stroke(width = 2.5f),
        )
        drawCircle(
            color = secondaryColor.copy(alpha = 0.16f),
            radius = ring2Radius,
            center = center,
            style = Stroke(width = 1.6f),
        )

        // Radial audio-reactive waveform ticks around the orb
        val barCount = 36
        val tickInner = baseRadius * 1.12f
        val showWave = state == LiveVoiceState.LISTENING ||
            state == LiveVoiceState.SPEAKING ||
            state == LiveVoiceState.PROCESSING ||
            state == LiveVoiceState.CONNECTING ||
            state == LiveVoiceState.RECONNECTING
        if (showWave) {
            for (i in 0 until barCount) {
                val angle = (2.0 * PI * i / barCount) + phase * 0.35
                val wave = ((sin(angle * 3.0 + phase * 2.0) + 1.0) * 0.5).toFloat()
                val barLen = when (state) {
                    LiveVoiceState.LISTENING, LiveVoiceState.SPEAKING ->
                        6f + wave * (14f + smoothRms * 46f)
                    else ->
                        5f + wave * 14f
                }
                val start = Offset(
                    x = center.x + (tickInner * cos(angle)).toFloat(),
                    y = center.y + (tickInner * sin(angle)).toFloat(),
                )
                val end = Offset(
                    x = center.x + ((tickInner + barLen) * cos(angle)).toFloat(),
                    y = center.y + ((tickInner + barLen) * sin(angle)).toFloat(),
                )
                drawLine(
                    color = accentColor.copy(alpha = 0.40f + wave * 0.48f),
                    start = start,
                    end = end,
                    strokeWidth = 4f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

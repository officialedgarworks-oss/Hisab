package com.zafa.hisab.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zafa.hisab.core.MoneyMath
import com.zafa.hisab.i18n.AiAgentStrings
import com.zafa.hisab.ui.ai.AiActionStatus
import com.zafa.hisab.ui.ai.AiCategorySummaryItem
import com.zafa.hisab.ui.ai.AiPendingActionCard
import com.zafa.hisab.ui.ai.AiProposedAction
import com.zafa.hisab.ui.ai.VoiceState
import com.zafa.hisab.ui.ai.VoiceUiSnapshot
import com.zafa.hisab.ui.components.HisabText
import com.zafa.hisab.ui.components.MoneyText
import com.zafa.hisab.ui.components.PremiumCard
import com.zafa.hisab.ui.theme.LocalHisabExtraColors
import com.zafa.hisab.ui.theme.LocalReducedMotion

@Composable
internal fun AiBadgePill(
    label: String,
    ink: Color,
    background: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = background,
        border = BorderStroke(1.dp, ink.copy(alpha = 0.22f)),
        modifier = modifier,
    ) {
        HisabText(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ink,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun AiThinkingDots(modifier: Modifier = Modifier) {
    val extra = LocalHisabExtraColors.current
    val reduced = LocalReducedMotion.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reduced) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(extra.primary.copy(alpha = 0.7f)),
                )
            }
        } else {
            val transition = rememberInfiniteTransition(label = "ai_thinking_dots")
            repeat(3) { idx ->
                val pulse by transition.animateFloat(
                    initialValue = 0.35f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 560, delayMillis = idx * 140),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "ai_dot_$idx",
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .scale(0.8f + pulse * 0.25f)
                        .alpha(pulse)
                        .clip(CircleShape)
                        .background(extra.primary),
                )
            }
        }
    }
}

@Composable
internal fun AiHighlightsBlock(
    title: String,
    items: List<String>,
) {
    val extra = LocalHisabExtraColors.current
    if (items.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(extra.subtleSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HisabText(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = extra.textSecondary,
            fontWeight = FontWeight.SemiBold,
        )
        items.forEach { bullet ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 7.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(extra.primary),
                )
                HisabText(
                    text = bullet,
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun AiCategorySummaryBlock(
    title: String,
    items: List<AiCategorySummaryItem>,
) {
    val extra = LocalHisabExtraColors.current
    if (items.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(extra.subtleSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HisabText(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = extra.textSecondary,
            fontWeight = FontWeight.SemiBold,
        )
        items.forEachIndexed { idx, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    HisabText(
                        text = row.categoryName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = extra.textPrimary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (row.note.isNotBlank()) {
                        HisabText(
                            text = row.note,
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                MoneyText(
                    text = row.amountDisplay,
                    style = MaterialTheme.typography.bodyMedium,
                    color = extra.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (idx < items.lastIndex) {
                HorizontalDivider(color = extra.border, thickness = 0.8.dp)
            }
        }
    }
}

@Composable
internal fun AiActionConfirmationCard(
    messageId: String,
    card: AiPendingActionCard,
    strings: AiAgentStrings,
    useBanglaDigits: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    onOpenManual: () -> Unit,
    onEdit: ((AiProposedAction) -> Unit)? = null,
) {
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val act = card.action
    var showEditDialog by remember(messageId) { mutableStateOf(false) }
    val header = when (act) {
        is AiProposedAction.CreateTransaction -> strings.confirmActionTitleCreateTx
        is AiProposedAction.EditTransaction -> strings.confirmActionTitleEditTx
        is AiProposedAction.CreateDebt -> strings.confirmActionTitleCreateDebt
        is AiProposedAction.CreateBudget -> strings.confirmActionTitleCreateBudget
        is AiProposedAction.AdjustBudget -> strings.confirmActionTitleAdjustBudget
        is AiProposedAction.CreateGoal -> strings.confirmActionTitleCreateGoal
        is AiProposedAction.ContributeSavingsGoal -> strings.confirmActionTitleContributeGoal
        is AiProposedAction.CreateBill -> strings.confirmActionTitleCreateBill
    }
    val statusColor = when (card.status) {
        AiActionStatus.SAVED -> extra.income
        AiActionStatus.FAILED -> extra.expense
        AiActionStatus.CANCELLED, AiActionStatus.UNDONE -> extra.textSecondary
        else -> extra.primary
    }

    PremiumCard(
        contentPadding = 14.dp,
        cornerRadius = 20.dp,
        borderColor = statusColor.copy(alpha = 0.3f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ai_action_card_$messageId"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(statusColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (card.status) {
                                AiActionStatus.SAVED -> Icons.Outlined.CheckCircle
                                AiActionStatus.FAILED -> Icons.Outlined.ErrorOutline
                                else -> Icons.Outlined.AutoAwesome
                            },
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    HisabText(
                        text = header,
                        style = MaterialTheme.typography.titleSmall,
                        color = extra.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (card.status == AiActionStatus.SAVED) {
                    AiBadgePill(strings.actionSavedStatus, extra.income, extra.incomeSoft)
                } else if (card.status == AiActionStatus.CANCELLED) {
                    AiBadgePill(strings.actionCancelledStatus, extra.textSecondary, extra.subtleSurface)
                } else if (card.status == AiActionStatus.UNDONE) {
                    AiBadgePill(strings.actionUndoneStatus, extra.textSecondary, extra.subtleSurface)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(extra.subtleSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                when (act) {
                    is AiProposedAction.CreateTransaction -> {
                        DetailRow(strings.fieldType, act.txType)
                        DetailRow(strings.fieldAmount, MoneyMath.formatMoney(act.amountMinor, act.currency, useBanglaDigits), highlight = true)
                        if (act.txType != "TRANSFER") DetailRow(strings.fieldCategory, act.categoryLabel)
                        val accText = if (!act.toAccountLabel.isNullOrBlank()) "${act.accountLabel} → ${act.toAccountLabel}" else act.accountLabel
                        DetailRow(strings.fieldAccount, accText)
                        DetailRow(strings.fieldDate, act.dateDisplay)
                        if (act.description.isNotBlank()) DetailRow(strings.fieldNote, act.description)
                    }
                    is AiProposedAction.EditTransaction -> {
                        DetailRow(strings.fieldPrevious, act.previousSummary)
                        DetailRow(strings.fieldType, act.txType)
                        DetailRow(strings.fieldAmount, MoneyMath.formatMoney(act.amountMinor, act.currency, useBanglaDigits), highlight = true)
                        if (act.txType != "TRANSFER") DetailRow(strings.fieldCategory, act.categoryLabel)
                        val accText = if (!act.toAccountLabel.isNullOrBlank()) "${act.accountLabel} → ${act.toAccountLabel}" else act.accountLabel
                        DetailRow(strings.fieldAccount, accText)
                        DetailRow(strings.fieldDate, act.dateDisplay)
                    }
                    is AiProposedAction.CreateDebt -> {
                        val isLent = act.direction == "LENT"
                        DetailRow(strings.fieldPerson, act.personName)
                        DetailRow(
                            strings.fieldType,
                            if (isLent) strings.debtDirectionLent else strings.debtDirectionBorrowed,
                        )
                        DetailRow(
                            strings.fieldAmount,
                            MoneyMath.formatMoney(act.amountMinor, act.currency, useBanglaDigits),
                            highlight = true,
                        )
                        if (act.dueDateMillis != null && act.dateDisplay.isNotBlank()) {
                            DetailRow(strings.fieldDate, act.dateDisplay)
                        }
                        if (act.notes.isNotBlank()) DetailRow(strings.fieldNote, act.notes)
                    }
                    is AiProposedAction.CreateBudget -> {
                        DetailRow(strings.fieldNote, act.name)
                        DetailRow(strings.fieldAmount, MoneyMath.formatMoney(act.amountMinor, act.currency, useBanglaDigits), highlight = true)
                        DetailRow(strings.fieldPeriod, act.period)
                        DetailRow(strings.fieldCategory, act.categoryLabel)
                    }
                    is AiProposedAction.AdjustBudget -> {
                        DetailRow(strings.fieldNote, act.name)
                        DetailRow(strings.fieldPrevious, MoneyMath.formatMoney(act.previousLimitMinor, act.currency, useBanglaDigits))
                        DetailRow(strings.fieldAmount, MoneyMath.formatMoney(act.newLimitMinor, act.currency, useBanglaDigits), highlight = true)
                        DetailRow(strings.fieldPeriod, act.period)
                    }
                    is AiProposedAction.CreateGoal -> {
                        DetailRow(strings.fieldNote, act.title)
                        DetailRow(strings.fieldTarget, MoneyMath.formatMoney(act.targetMinor, act.currency, useBanglaDigits), highlight = true)
                        if (act.savedMinor > 0L) {
                            DetailRow(strings.fieldSaved, MoneyMath.formatMoney(act.savedMinor, act.currency, useBanglaDigits))
                        }
                        DetailRow(strings.fieldDate, act.dateDisplay)
                    }
                    is AiProposedAction.ContributeSavingsGoal -> {
                        DetailRow(strings.fieldNote, act.goalTitle)
                        DetailRow(strings.fieldSaved, MoneyMath.formatMoney(act.currentSavedMinor, act.currency, useBanglaDigits))
                        DetailRow(strings.fieldAmount, "+${MoneyMath.formatMoney(act.addAmountMinor, act.currency, useBanglaDigits)}", highlight = true)
                        DetailRow(strings.fieldTarget, MoneyMath.formatMoney(act.targetMinor, act.currency, useBanglaDigits))
                    }
                    is AiProposedAction.CreateBill -> {
                        DetailRow(strings.fieldNote, act.title)
                        DetailRow(strings.fieldAmount, MoneyMath.formatMoney(act.amountMinor, act.currency, useBanglaDigits), highlight = true)
                        DetailRow(strings.fieldType, act.billType)
                        DetailRow(strings.fieldSchedule, act.schedule)
                        DetailRow(strings.fieldAccount, act.accountLabel)
                        DetailRow(strings.fieldDate, act.dateDisplay)
                    }
                }
            }

            if (!card.errorMessage.isNullOrBlank()) {
                HisabText(
                    text = card.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.expense,
                )
            }

            when (card.status) {
                AiActionStatus.PENDING, AiActionStatus.FAILED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = onConfirm,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extra.brandPrimary,
                                contentColor = onPrimary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("ai_confirm_btn_$messageId"),
                        ) {
                            HisabText(
                                text = strings.confirmAndSave,
                                style = MaterialTheme.typography.labelLarge,
                                color = onPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, extra.border),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("ai_cancel_btn_$messageId"),
                        ) {
                            HisabText(
                                text = strings.cancelLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = extra.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                    if (onEdit != null || act is AiProposedAction.CreateTransaction) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (onEdit != null) {
                                TextButton(
                                    onClick = { showEditDialog = true },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("ai_edit_btn_$messageId"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = strings.editActionLabel,
                                        tint = extra.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    HisabText(
                                        text = strings.editActionLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = extra.primary,
                                    )
                                }
                            }
                            if (act is AiProposedAction.CreateTransaction) {
                                TextButton(
                                    onClick = onOpenManual,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("ai_manual_shortcut_$messageId"),
                                ) {
                                    HisabText(
                                        text = strings.editManuallyLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = extra.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
                AiActionStatus.SAVING -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = extra.primary,
                        )
                    }
                }
                AiActionStatus.SAVED -> {
                    if (card.undoRecord != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = onUndo,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("ai_undo_btn_$messageId"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Undo,
                                    contentDescription = strings.undoLabel,
                                    tint = extra.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                HisabText(
                                    text = strings.undoLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = extra.primary,
                                )
                            }
                        }
                    }
                }
                AiActionStatus.CANCELLED, AiActionStatus.UNDONE -> Unit
            }
        }
    }

    if (showEditDialog && onEdit != null) {
        AiActionEditDialog(
            action = act,
            strings = strings,
            onDismiss = { showEditDialog = false },
            onSave = { updated ->
                onEdit(updated)
                showEditDialog = false
            },
        )
    }
}

@Composable
private fun AiActionEditDialog(
    action: AiProposedAction,
    strings: AiAgentStrings,
    onDismiss: () -> Unit,
    onSave: (AiProposedAction) -> Unit,
) {
    val extra = LocalHisabExtraColors.current
    val initialMinor = when (action) {
        is AiProposedAction.CreateTransaction -> action.amountMinor
        is AiProposedAction.EditTransaction -> action.amountMinor
        is AiProposedAction.CreateDebt -> action.amountMinor
        is AiProposedAction.CreateBudget -> action.amountMinor
        is AiProposedAction.AdjustBudget -> action.newLimitMinor
        is AiProposedAction.CreateGoal -> action.targetMinor
        is AiProposedAction.ContributeSavingsGoal -> action.addAmountMinor
        is AiProposedAction.CreateBill -> action.amountMinor
    }
    val initialText = when (action) {
        is AiProposedAction.CreateTransaction -> action.description
        is AiProposedAction.EditTransaction -> action.description
        is AiProposedAction.CreateDebt -> action.personName
        is AiProposedAction.CreateBudget -> action.name
        is AiProposedAction.AdjustBudget -> action.name
        is AiProposedAction.CreateGoal -> action.title
        is AiProposedAction.ContributeSavingsGoal -> action.goalTitle
        is AiProposedAction.CreateBill -> action.title
    }
    val textFieldLabel = when (action) {
        is AiProposedAction.CreateDebt -> strings.fieldPerson
        else -> strings.fieldNote
    }

    var amountText by remember(action) {
        val major = initialMinor / 100.0
        mutableStateOf(if (initialMinor % 100L == 0L) (initialMinor / 100L).toString() else major.toString())
    }
    var labelText by remember(action) { mutableStateOf(initialText) }
    var debtDirection by remember(action) {
        mutableStateOf((action as? AiProposedAction.CreateDebt)?.direction ?: "LENT")
    }
    var amountError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = extra.surface,
        title = {
            HisabText(
                text = strings.editActionLabel,
                style = MaterialTheme.typography.titleMedium,
                color = extra.textPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = {
                        amountText = it
                        amountError = false
                    },
                    label = { HisabText(strings.fieldAmount) },
                    isError = amountError,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_edit_amount_input"),
                )
                if (action !is AiProposedAction.ContributeSavingsGoal) {
                    OutlinedTextField(
                        value = labelText,
                        onValueChange = { labelText = it },
                        label = { HisabText(textFieldLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ai_edit_label_input"),
                    )
                }
                if (action is AiProposedAction.CreateDebt) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isLent = debtDirection == "LENT"
                        Surface(
                            onClick = { debtDirection = "LENT" },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isLent) extra.primarySoft else extra.subtleSurface,
                            border = BorderStroke(1.dp, if (isLent) extra.primary else extra.border),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("ai_edit_debt_lent_btn"),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                HisabText(
                                    text = strings.debtDirectionLent,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isLent) extra.primary else extra.textSecondary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Surface(
                            onClick = { debtDirection = "BORROWED" },
                            shape = RoundedCornerShape(12.dp),
                            color = if (!isLent) extra.expenseSoft else extra.subtleSurface,
                            border = BorderStroke(1.dp, if (!isLent) extra.expense else extra.border),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("ai_edit_debt_borrowed_btn"),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                HisabText(
                                    text = strings.debtDirectionBorrowed,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!isLent) extra.expense else extra.textSecondary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val minor = MoneyMath.parseToMinorUnits(amountText)
                    if (minor == null || minor <= 0L) {
                        amountError = true
                        return@Button
                    }
                    val trimmed = labelText.trim()
                    val updated = when (action) {
                        is AiProposedAction.CreateTransaction -> action.copy(
                            amountMinor = minor,
                            description = trimmed.ifBlank { action.description },
                        )
                        is AiProposedAction.EditTransaction -> action.copy(
                            amountMinor = minor,
                            description = trimmed.ifBlank { action.description },
                        )
                        is AiProposedAction.CreateDebt -> action.copy(
                            amountMinor = minor,
                            personName = trimmed.ifBlank { action.personName },
                            direction = debtDirection,
                        )
                        is AiProposedAction.CreateBudget -> action.copy(
                            amountMinor = minor,
                            name = trimmed.ifBlank { action.name },
                        )
                        is AiProposedAction.AdjustBudget -> action.copy(
                            newLimitMinor = minor,
                            name = trimmed.ifBlank { action.name },
                        )
                        is AiProposedAction.CreateGoal -> action.copy(
                            targetMinor = minor,
                            title = trimmed.ifBlank { action.title },
                        )
                        is AiProposedAction.ContributeSavingsGoal -> action.copy(
                            addAmountMinor = minor,
                        )
                        is AiProposedAction.CreateBill -> action.copy(
                            amountMinor = minor,
                            title = trimmed.ifBlank { action.title },
                        )
                    }
                    onSave(updated)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("ai_edit_save_btn"),
            ) {
                HisabText(strings.confirmAndSave, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                HisabText(strings.cancelLabel, style = MaterialTheme.typography.labelLarge, color = extra.textSecondary)
            }
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String, highlight: Boolean = false) {
    val extra = LocalHisabExtraColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HisabText(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = extra.textSecondary,
        )
        Spacer(Modifier.width(12.dp))
        HisabText(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = if (highlight) extra.primary else extra.textPrimary,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact floating voice dock that stays out of the way of chat history.
 * Expands gracefully only when mic permission or system voice fallback is needed.
 */
@Composable
internal fun AiVoiceModePanel(
    visible: Boolean,
    voice: VoiceUiSnapshot,
    strings: AiAgentStrings,
    hasMicPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onToggleMute: () -> Unit,
    onLaunchSystemFallback: () -> Unit,
    onEndVoice: () -> Unit,
) {
    val extra = LocalHisabExtraColors.current
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + expandVertically(tween(220)),
        exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
    ) {
        val idlePulse = if (!reduced && voice.state == VoiceState.SPEAKING) {
            val infinite = rememberInfiniteTransition(label = "ai_voice_pulse")
            val pulse by infinite.animateFloat(
                initialValue = 1f,
                targetValue = 1.14f,
                animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
                label = "ai_voice_ring",
            )
            pulse
        } else {
            1f
        }
        val ringScale = when {
            reduced -> 1f
            voice.state == VoiceState.LISTENING -> 1f + voice.rmsNormalized * 0.28f
            voice.state == VoiceState.SPEAKING -> idlePulse
            else -> 1f
        }
        val stateLabel = when {
            !hasMicPermission -> strings.voicePermissionTitle
            voice.state == VoiceState.LISTENING -> strings.voiceListening
            voice.state == VoiceState.PROCESSING -> strings.voiceProcessing
            voice.state == VoiceState.SPEAKING -> strings.voiceSpeaking
            voice.isMuted -> strings.voiceMuted
            else -> strings.voiceIdle
        }
        val activeColor = if (voice.state == VoiceState.LISTENING) extra.expense else extra.brandPrimary
        val glowColor = if (voice.state == VoiceState.LISTENING) extra.expenseSoft else extra.primarySoft

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = extra.elevated,
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    listOf(extra.primary.copy(alpha = 0.35f), extra.border),
                ),
            ),
            tonalElevation = 3.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_voice_panel"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier.size(52.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .scale(ringScale)
                                .clip(CircleShape)
                                .background(glowColor),
                        )
                        Surface(
                            onClick = {
                                when {
                                    !hasMicPermission -> onRequestPermission()
                                    voice.state == VoiceState.LISTENING -> onStopListening()
                                    else -> onStartListening()
                                }
                            },
                            shape = CircleShape,
                            color = activeColor,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("ai_voice_mic_btn"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (voice.state == VoiceState.PROCESSING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = onPrimary,
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (voice.state == VoiceState.LISTENING) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                        contentDescription = if (voice.state == VoiceState.LISTENING) strings.voiceTapToStop else strings.voiceTapToSpeak,
                                        tint = onPrimary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        HisabText(
                            text = stateLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = extra.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val detailLine = when {
                            !hasMicPermission -> strings.voicePermissionBody
                            !voice.errorMessage.isNullOrBlank() -> voice.errorMessage
                            voice.partialTranscript.isNotBlank() -> "\"${voice.partialTranscript}\""
                            else -> strings.voiceTapToSpeak
                        }
                        HisabText(
                            text = detailLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                !voice.errorMessage.isNullOrBlank() -> extra.expense
                                voice.partialTranscript.isNotBlank() -> extra.primary
                                else -> extra.textSecondary
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier.testTag("ai_voice_mute_btn"),
                        ) {
                            Icon(
                                imageVector = if (voice.isMuted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                                contentDescription = if (voice.isMuted) strings.voiceUnmuteLabel else strings.voiceMuteLabel,
                                tint = if (voice.isMuted) extra.textSecondary else extra.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onEndVoice,
                            modifier = Modifier.testTag("ai_voice_end_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = strings.voiceEndSession,
                                tint = extra.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                if (!hasMicPermission) {
                    Button(
                        onClick = onRequestPermission,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = extra.brandPrimary,
                            contentColor = onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .align(Alignment.End)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_voice_permission_btn"),
                    ) {
                        HisabText(strings.voicePermissionGrant, style = MaterialTheme.typography.labelLarge, color = onPrimary)
                    }
                } else if (!voice.recognizerAvailable || voice.state == VoiceState.ERROR) {
                    OutlinedButton(
                        onClick = onLaunchSystemFallback,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, extra.border),
                        modifier = Modifier
                            .align(Alignment.End)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_voice_system_fallback_btn"),
                    ) {
                        HisabText(strings.voiceSystemFallback, style = MaterialTheme.typography.labelMedium, color = extra.primary)
                    }
                }
            }
        }
    }
}

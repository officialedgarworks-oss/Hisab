package com.zafa.hisab.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zafa.hisab.data.remote.GoogleSignInOutcome
import com.zafa.hisab.data.remote.HisabAuthManager
import com.zafa.hisab.data.remote.HisabUser
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.ui.theme.LocalHisabExtraColors
import kotlinx.coroutines.launch

/**
 * Shared Supabase authentication controls supporting:
 * 1) Native Google Sign-In via Credential Manager + Google ID Token + Supabase Auth SDK
 * 2) Email & Password Sign In / Sign Up
 */
@Composable
fun SupabaseAuthPanel(
    googleButtonText: String,
    language: AppLanguage,
    isBusy: Boolean,
    authMessage: String?,
    authMessageIsError: Boolean,
    onBusyChange: (Boolean) -> Unit,
    onAuthMessage: (message: String?, isError: Boolean) -> Unit,
    onSignedIn: (HisabUser) -> Unit,
    onBeforeGoogleOAuth: () -> Boolean = { true },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val extra = LocalHisabExtraColors.current
    val isBn = language == AppLanguage.BN

    var showEmailForm by rememberSaveable { mutableStateOf(false) }
    var isSignUpMode by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        authMessage?.let { msg ->
            HisabText(
                text = msg,
                color = if (authMessageIsError) extra.expense else extra.textSecondary,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auth_status_message"),
            )
        }

        val btnState = when {
            isBusy -> HisabButtonState.LOADING
            authMessageIsError -> HisabButtonState.ERROR
            else -> HisabButtonState.IDLE
        }

        HisabProgressButton(
            text = googleButtonText,
            state = btnState,
            errorText = if (isBn) "আবার চেষ্টা করুন" else "Try again",
            onClick = {
                if (isBusy) return@HisabProgressButton
                if (!onBeforeGoogleOAuth()) return@HisabProgressButton
                onBusyChange(true)
                onAuthMessage(null, false)
                scope.launch {
                    when (val outcome = HisabAuthManager.signInWithGoogle(context)) {
                        is GoogleSignInOutcome.Success -> {
                            onBusyChange(false)
                            onSignedIn(outcome.user)
                        }
                        is GoogleSignInOutcome.Cancelled -> {
                            onBusyChange(false)
                            onAuthMessage(outcome.message, false)
                        }
                        is GoogleSignInOutcome.Failure -> {
                            onBusyChange(false)
                            onAuthMessage(outcome.message, true)
                        }
                    }
                }
            },
            testTag = "google_sign_in_button",
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), color = extra.border.copy(alpha = 0.6f))
            TextButton(
                onClick = { showEmailForm = !showEmailForm },
                modifier = Modifier.testTag("toggle_email_auth_button"),
            ) {
                HisabText(
                    text = if (showEmailForm) {
                        if (isBn) "ইমেইল ফর্ম লুকান" else "Hide email sign-in"
                    } else {
                        if (isBn) "ইমেইল দিয়ে চালিয়ে যান" else "Use email & password"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = extra.primary,
                )
            }
            HorizontalDivider(modifier = Modifier.weight(1f), color = extra.border.copy(alpha = 0.6f))
        }

        AnimatedVisibility(visible = showEmailForm) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSignUpMode) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { HisabText(if (isBn) "নাম (ঐচ্ছিক)" else "Name (optional)", style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = { Icon(Icons.Outlined.PersonOutline, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_name_input"),
                    )
                }
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { HisabText(if (isBn) "ইমেইল" else "Email", style = MaterialTheme.typography.bodySmall) },
                    leadingIcon = { Icon(Icons.Outlined.Email, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_email_input"),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { HisabText(if (isBn) "পাসওয়ার্ড" else "Password", style = MaterialTheme.typography.bodySmall) },
                    leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_password_input"),
                )
                Spacer(Modifier.height(2.dp))
                HisabPrimaryButton(
                    text = if (isSignUpMode) {
                        if (isBn) "অ্যাকাউন্ট তৈরি করুন" else "Create Account"
                    } else {
                        if (isBn) "সাইন ইন করুন" else "Sign In"
                    },
                    loading = isBusy,
                    onClick = {
                        if (isBusy) return@HisabPrimaryButton
                        if (!onBeforeGoogleOAuth()) return@HisabPrimaryButton
                        onBusyChange(true)
                        onAuthMessage(null, false)
                        scope.launch {
                            if (isSignUpMode) {
                                HisabAuthManager.signUpWithEmail(context, email, password, displayName)
                                    .onSuccess { outcome ->
                                        onBusyChange(false)
                                        when (outcome) {
                                            is HisabAuthManager.SignUpOutcome.SignedIn -> onSignedIn(outcome.user)
                                            is HisabAuthManager.SignUpOutcome.ConfirmationRequired -> {
                                                onAuthMessage(
                                                    if (isBn) {
                                                        "নিশ্চিতকরণ লিংক ${outcome.email}-এ পাঠানো হয়েছে। ইমেইল যাচাই করে সাইন ইন করুন।"
                                                    } else {
                                                        "Confirmation link sent to ${outcome.email}. Verify your email and sign in."
                                                    },
                                                    false,
                                                )
                                                isSignUpMode = false
                                            }
                                        }
                                    }
                                    .onFailure { err ->
                                        onBusyChange(false)
                                        onAuthMessage(HisabAuthManager.classifySignInError(err), true)
                                    }
                            } else {
                                HisabAuthManager.signInWithEmail(context, email, password)
                                    .onSuccess { user ->
                                        onBusyChange(false)
                                        onSignedIn(user)
                                    }
                                    .onFailure { err ->
                                        onBusyChange(false)
                                        onAuthMessage(HisabAuthManager.classifySignInError(err), true)
                                    }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_email_submit_button"),
                )
                TextButton(
                    onClick = {
                        isSignUpMode = !isSignUpMode
                        onAuthMessage(null, false)
                    },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 2.dp)
                        .testTag("auth_switch_mode_button"),
                ) {
                    HisabText(
                        text = if (isSignUpMode) {
                            if (isBn) "আগে থেকে অ্যাকাউন্ট আছে? সাইন ইন করুন" else "Already have an account? Sign in"
                        } else {
                            if (isBn) "নতুন? অ্যাকাউন্ট তৈরি করুন" else "New here? Create an account"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = extra.textSecondary,
                    )
                }
            }
        }
    }
}

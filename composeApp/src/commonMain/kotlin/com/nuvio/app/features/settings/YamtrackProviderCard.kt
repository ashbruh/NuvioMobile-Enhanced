package com.nuvio.app.features.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatLocalDateTime
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.yamtrack.YamtrackAuthError
import com.nuvio.app.features.yamtrack.YamtrackConfig
import com.nuvio.app.features.yamtrack.YamtrackTracker
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Settings card for Yamtrack. It lives in its own file (rather than in the shared
 * TrackingProviderCard brand tables) so the fork merges cleanly with each Nuvio release.
 */
@Composable
internal fun YamtrackProviderCard(modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    val auth by remember { YamtrackTracker.ensureLoaded(); YamtrackTracker.authState }.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    var expanded by rememberSaveable(ProfileRepository.activeProfileId) { mutableStateOf(false) }
    var showSignIn by rememberSaveable { mutableStateOf(false) }
    var showDisconnect by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(tokens.motion.normalMillis, easing = tokens.motion.standard),
        label = "yamtrackCardChevron",
    )
    val host = auth.serverUrl?.substringAfter("://")?.trimEnd('/')
    val headerError = yamtrackErrorMessage(auth.error).takeUnless { showSignIn }
    val status = when {
        !auth.isAuthenticated -> stringResource(Res.string.settings_tracking_not_connected)
        auth.username != null && host != null -> stringResource(Res.string.settings_yamtrack_connected_as_user, auth.username!!, host)
        else -> stringResource(Res.string.settings_yamtrack_connected_as, host.orEmpty())
    }

    Box(
        modifier = modifier
            .clip(tokens.shapes.card)
            .background(YamtrackCardBrush, tokens.shapes.card)
            .border(width = tokens.borders.hairline, color = Color.White.copy(alpha = 0.2f), shape = tokens.shapes.card),
    ) {
        Box(modifier = Modifier.matchParentSize()) {
            Image(
                painter = painterResource(Res.drawable.yamtrack_logo),
                contentDescription = null,
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).size(150.dp).alpha(0.08f),
                contentScale = ContentScale.Fit,
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = { expanded = !expanded })
                    .padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(Res.drawable.yamtrack_logo),
                            contentDescription = null,
                            modifier = Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)),
                        )
                        Text("Yamtrack", style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = headerError ?: status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (headerError != null) YamtrackErrorColor else Color.White.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (auth.isBusy) NuvioLoadingIndicator(color = Color.White, modifier = Modifier.size(18.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.84f),
                    modifier = Modifier.size(24.dp).rotate(chevronRotation),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(tokens.motion.normalMillis, easing = tokens.motion.standard), expandFrom = Alignment.Top) +
                    fadeIn(tween(tokens.motion.fastMillis)),
                exit = shrinkVertically(tween(tokens.motion.normalMillis, easing = tokens.motion.standard), shrinkTowards = Alignment.Top) +
                    fadeOut(tween(tokens.motion.fastMillis)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (auth.isAuthenticated) {
                        Text(
                            text = stringResource(Res.string.settings_yamtrack_connected_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.76f),
                        )
                        auth.lastScrobble?.let { activity ->
                            val text = if (activity.ok) {
                                stringResource(Res.string.settings_yamtrack_last_sent, "${activity.title} · ${formatLocalDateTime(activity.atEpochMs)}")
                            } else {
                                stringResource(Res.string.settings_yamtrack_last_failed, activity.title, activity.message.orEmpty())
                            }
                            YamtrackMessage(text, isError = !activity.ok)
                        }
                        yamtrackErrorMessage(auth.error)?.let { YamtrackMessage(it, isError = true) }
                        OutlinedButton(
                            onClick = { showDisconnect = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.44f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        ) { Text(stringResource(Res.string.settings_yamtrack_disconnect)) }
                    } else {
                        Text(
                            text = stringResource(Res.string.settings_yamtrack_sign_in_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.82f),
                        )
                        Button(
                            onClick = {
                                YamtrackTracker.clearError()
                                showSignIn = true
                            },
                            enabled = !auth.isBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF171717)),
                        ) { Text(stringResource(Res.string.settings_yamtrack_connect)) }
                        yamtrackErrorMessage(auth.error)?.let { YamtrackMessage(it, isError = true) }
                    }
                    TextButton(
                        onClick = { runCatching { uriHandler.openUri(YamtrackConfig.PROJECT_URL) } },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    ) { Text(stringResource(Res.string.settings_yamtrack_visit)) }
                }
            }
        }
    }

    if (showSignIn && !auth.isAuthenticated) {
        YamtrackSignInDialog(
            isBusy = auth.isBusy,
            initialAddress = YamtrackTracker.lastServerUrl()?.substringAfter("://").orEmpty(),
            errorMessage = yamtrackErrorMessage(auth.error),
            onDismiss = {
                showSignIn = false
                YamtrackTracker.clearError()
            },
            onConnected = { showSignIn = false },
        )
    }

    if (showDisconnect) {
        DialogSurface(
            onDismissRequest = { showDisconnect = false },
            title = stringResource(Res.string.settings_yamtrack_disconnect_title),
            message = stringResource(Res.string.settings_yamtrack_disconnect_description),
        ) {
            DialogButtons {
                DialogButton(text = stringResource(Res.string.action_cancel), onClick = { showDisconnect = false })
                DialogButton(
                    text = stringResource(Res.string.settings_yamtrack_disconnect),
                    onClick = {
                        showDisconnect = false
                        YamtrackTracker.disconnect()
                    },
                    style = DialogButtonStyle.Destructive,
                )
            }
        }
    }
}

@Composable
private fun YamtrackSignInDialog(
    isBusy: Boolean,
    initialAddress: String,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConnected: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf(initialAddress) }
    var useToken by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var secret by rememberSaveable { mutableStateOf("") }
    val ready = address.isNotBlank() && secret.isNotBlank() && (useToken || username.isNotBlank())
    val connect: () -> Unit = {
        if (ready && !isBusy) {
            scope.launch {
                if (YamtrackTracker.connect(address, if (useToken) "" else username, secret)) onConnected()
            }
        }
    }

    DialogSurface(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = stringResource(Res.string.settings_yamtrack_dialog_title),
        message = stringResource(Res.string.settings_yamtrack_dialog_message),
    ) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isBusy,
            singleLine = true,
            label = { Text(stringResource(Res.string.settings_yamtrack_address)) },
            placeholder = { Text(stringResource(Res.string.settings_yamtrack_address_hint)) },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !useToken,
                onClick = { useToken = false; secret = "" },
                label = { Text(stringResource(Res.string.settings_yamtrack_mode_password)) },
                enabled = !isBusy,
            )
            FilterChip(
                selected = useToken,
                onClick = { useToken = true; secret = "" },
                label = { Text(stringResource(Res.string.settings_yamtrack_mode_token)) },
                enabled = !isBusy,
            )
        }
        if (!useToken) {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy,
                singleLine = true,
                label = { Text(stringResource(Res.string.settings_yamtrack_username)) },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
            )
        }
        SettingsSecretTextField(
            value = secret,
            onValueChange = { secret = it },
            label = stringResource(if (useToken) Res.string.settings_yamtrack_token else Res.string.settings_yamtrack_password),
            modifier = Modifier.fillMaxWidth(),
            isError = errorMessage != null,
            enabled = !isBusy,
            imeAction = ImeAction.Done,
            keyboardActions = KeyboardActions(onDone = { connect() }),
        )
        if (useToken) {
            Text(
                text = stringResource(Res.string.settings_yamtrack_token_hint),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        errorMessage?.let { message ->
            Text(text = message, style = MaterialTheme.typography.bodySmall, color = tokens.colors.danger)
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss, enabled = !isBusy)
            DialogButton(
                text = stringResource(Res.string.settings_yamtrack_connect_action),
                onClick = connect,
                style = DialogButtonStyle.Primary,
                enabled = ready,
                loading = isBusy,
            )
        }
    }
}

@Composable
private fun YamtrackMessage(text: String, isError: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (isError) YamtrackErrorColor.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.1f),
        shape = RoundedCornerShape(NuvioTokens.Radius.md),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) YamtrackErrorColor else Color.White.copy(alpha = 0.82f),
        )
    }
}

@Composable
private fun yamtrackErrorMessage(error: YamtrackAuthError?): String? = when (error) {
    null -> null
    YamtrackAuthError.MISSING_FIELDS -> stringResource(Res.string.settings_yamtrack_error_missing)
    YamtrackAuthError.INVALID_ADDRESS -> stringResource(Res.string.settings_yamtrack_error_address)
    YamtrackAuthError.NOT_YAMTRACK -> stringResource(Res.string.settings_yamtrack_error_not_yamtrack)
    YamtrackAuthError.API_DISABLED -> stringResource(Res.string.settings_yamtrack_error_api_disabled)
    YamtrackAuthError.BLOCKED_BY_PROXY -> stringResource(Res.string.settings_yamtrack_error_proxy)
    YamtrackAuthError.INTEGRATIONS_BLOCKED -> stringResource(Res.string.settings_yamtrack_error_integrations)
    YamtrackAuthError.INVALID_CREDENTIALS -> stringResource(Res.string.settings_yamtrack_error_credentials)
    YamtrackAuthError.INVALID_TOKEN -> stringResource(Res.string.settings_yamtrack_error_token)
    YamtrackAuthError.RATE_LIMITED -> stringResource(Res.string.settings_yamtrack_error_rate_limited)
    YamtrackAuthError.REQUEST_FAILED -> stringResource(Res.string.settings_yamtrack_error_request)
    YamtrackAuthError.AUTHORIZATION_REVOKED -> stringResource(Res.string.settings_yamtrack_error_revoked)
}

private val YamtrackCardBrush = Brush.linearGradient(
    colors = listOf(Color(0xFF16181C), Color(0xFF2A2D33), Color(0xFF16181C)),
)
private val YamtrackErrorColor = Color(0xFFFFDAD6)

package com.barberflow.app.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.BuildConfig
import com.barberflow.app.instalacao.GuiaButtonShape
import com.barberflow.app.instalacao.GuiaCardShape
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun UpdatePanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuration = remember {
        runCatching {
            UpdateConfiguration(BuildConfig.UPDATE_MANIFEST_URL, BuildConfig.UPDATE_PUBLIC_KEY)
        }.getOrNull()
    }
    var state by remember(configuration) {
        mutableStateOf<UpdateCheckState>(
            if (configuration == null) UpdateCheckState.NotConfigured else UpdateCheckState.Idle,
        )
    }

    val presentation = remember(state) {
        presentUpdateState(state = state, installedVersionName = BuildConfig.VERSION_NAME)
    }

    val checkForUpdates: () -> Unit = {
        val activeConfig = configuration
        if (activeConfig != null && state !is UpdateCheckState.Checking) {
            scope.launch {
                state = UpdateCheckState.Checking
                try {
                    val candidate = withContext(Dispatchers.IO) {
                        UpdateClient(activeConfig).check(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE)
                    }
                    state = if (candidate == null) {
                        UpdateCheckState.UpToDate
                    } else {
                        UpdateCheckState.Available(candidate)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    state = UpdateCheckState.Failed(classifyUpdateError(error))
                }
            }
        }
    }

    val openDownload: (VerifiedUpdate) -> Unit = { candidate ->
        if (isUpdateExpired(candidate, System.currentTimeMillis())) {
            state = UpdateCheckState.Failed(UpdateErrorKind.EXPIRED)
        } else {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(candidate.downloadUrl)))
            } catch (_: ActivityNotFoundException) {
                state = UpdateCheckState.Available(candidate, browserMissing = true)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        UpdateVersionCard(presentation = presentation)

        val availableState = state as? UpdateCheckState.Available
        val installAction = presentation.installAction
        if (availableState != null && installAction != null) {
            UpdateInstallCard(
                action = installAction,
                errorMessage = presentation.inlineError,
                onDownloadClick = { openDownload(availableState.update) },
            )
        }

        if (presentation.showCheckButton) {
            OutlinedButton(
                onClick = checkForUpdates,
                enabled = presentation.checkButtonEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = GuiaButtonShape,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (presentation.checkButtonEnabled) {
                        MaterialTheme.colorScheme.outline
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(
                    text = presentation.checkButtonLabel,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (presentation.showPrivacyNote) {
            Text(
                text = UPDATE_PRIVACY_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UpdateVersionCard(presentation: UpdatePresentation) {
    val dotColor = statusDotColor(presentation.statusTone)
    val textColor = statusTextColor(presentation.statusTone)
    val textWeight = when (presentation.statusTone) {
        UpdateStatusTone.ORANGE -> FontWeight.SemiBold
        UpdateStatusTone.GREEN, UpdateStatusTone.RED -> FontWeight.Medium
        UpdateStatusTone.GRAY -> FontWeight.Normal
    }

    InstalacaoCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Versão do app",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = presentation.versionLabel,
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.surfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 5.dp)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = presentation.statusMessage,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = textWeight),
                    color = textColor,
                    modifier = Modifier.weight(1f),
                )
            }

            if (presentation.isChecking) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun UpdateInstallCard(
    action: UpdateInstallAction,
    errorMessage: String?,
    onDownloadClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GuiaCardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = action.title,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = action.hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            GuiaPrimaryStepButton(
                label = action.buttonLabel,
                onClick = onDownloadClick,
            )
        }
    }
}

@Composable
private fun statusDotColor(tone: UpdateStatusTone): Color = when (tone) {
    UpdateStatusTone.GRAY -> MaterialTheme.colorScheme.outline
    UpdateStatusTone.GREEN -> BarberColors.Ok
    UpdateStatusTone.ORANGE -> MaterialTheme.colorScheme.primary
    UpdateStatusTone.RED -> MaterialTheme.colorScheme.error
}

@Composable
private fun statusTextColor(tone: UpdateStatusTone): Color = when (tone) {
    UpdateStatusTone.GRAY -> MaterialTheme.colorScheme.onSurfaceVariant
    UpdateStatusTone.GREEN -> BarberColors.OkText
    UpdateStatusTone.ORANGE -> MaterialTheme.colorScheme.onPrimaryContainer
    UpdateStatusTone.RED -> MaterialTheme.colorScheme.error
}

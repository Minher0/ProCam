package com.procam.ui.components

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.update.Release
import com.procam.update.UpdateState
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType

/**
 * A new version: what it brings (its release notes), how big it is, and one clear action. The
 * same sheet follows the update through download, permission and install, and says why it
 * stopped if it did.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(
    release: Release,
    currentVersion: String,
    state: UpdateState,
    onInstall: () -> Unit,
    onLater: () -> Unit,
    onAllow: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onLater,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ProColors.Sheet,
        shape = ProShapes.Sheet,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.update_available_title, release.version), style = ProType.Title, color = ProColors.Label)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.update_available_sub, currentVersion, Formatter.formatShortFileSize(context, release.apkSize)),
                style = ProType.Subhead, color = ProColors.Label2,
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .clip(ProShapes.Card)
                    .background(ProColors.SheetCell)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(release.notes, style = ProType.Footnote.copy(fontWeight = FontWeight.Normal), color = ProColors.Label)
            }
            Spacer(Modifier.height(16.dp))
            when (state) {
                is UpdateState.Downloading -> Progress(stringResource(R.string.update_downloading, (state.progress * 100).toInt()), state.progress)
                is UpdateState.Installing -> Progress(stringResource(R.string.update_installing), null)
                is UpdateState.NeedsPermission -> {
                    Text(stringResource(R.string.update_permission), style = ProType.Subhead, color = ProColors.Label)
                    Spacer(Modifier.height(12.dp))
                    Buttons(primary = stringResource(R.string.update_allow), onPrimary = onAllow, onLater = onLater)
                }
                is UpdateState.Failed -> {
                    Text(stringResource(state.message), style = ProType.Subhead, color = ProColors.Signal)
                    state.detail?.let { Text(it, style = ProType.Caption, color = ProColors.Label2) }
                    Spacer(Modifier.height(12.dp))
                    Buttons(primary = stringResource(R.string.update_retry), onPrimary = onInstall, onLater = onLater)
                }
                else -> {
                    Text(stringResource(R.string.update_verified), style = ProType.Caption, color = ProColors.Label2)
                    Spacer(Modifier.height(12.dp))
                    Buttons(primary = stringResource(R.string.update_install), onPrimary = onInstall, onLater = onLater)
                }
            }
        }
    }
}

@Composable
private fun Progress(label: String, progress: Float?) {
    Text(label, style = ProType.Subhead, color = ProColors.Label)
    Spacer(Modifier.height(8.dp))
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress }, modifier = Modifier.fillMaxWidth(),
            color = ProColors.Safelight, trackColor = ProColors.Fill,
        )
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = ProColors.Safelight, trackColor = ProColors.Fill)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Buttons(primary: String, onPrimary: () -> Unit, onLater: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SheetButton(stringResource(R.string.update_later), Modifier.weight(1f), primary = false, onClick = onLater)
        SheetButton(primary, Modifier.weight(1f), primary = true, onClick = onPrimary)
    }
}

@Composable
private fun SheetButton(label: String, modifier: Modifier, primary: Boolean, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = 52.dp)
            .clip(ProShapes.Pill)
            .background(if (primary) ProColors.Safelight else ProColors.Fill)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ProType.Headline, color = if (primary) ProColors.Black else ProColors.Label)
    }
}

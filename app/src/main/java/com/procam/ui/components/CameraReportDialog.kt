package com.procam.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.procam.R
import com.procam.camera.StockCameraExport
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import kotlinx.coroutines.launch

/**
 * Full-screen report of what the phone declares about its cameras and what it really applies,
 * selectable, with Copy and Share so it can be sent as text.
 */
@Composable
fun CameraReportDialog(report: String, onDismiss: () -> Unit, onFullResTest: (suspend () -> String)? = null) {
    val context = LocalContext.current
    val shareTitle = stringResource(R.string.action_share)
    val scope = rememberCoroutineScope()
    val canExport = remember { StockCameraExport.isPresent(context) }
    var exportResult by remember { mutableStateOf<Result<List<String>>?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var text by remember(report) { mutableStateOf(report) }
    var testing by remember { mutableStateOf(false) }
    val vertical = rememberScrollState()

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(ProColors.Black)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.settings_report), style = ProType.Title, color = ProColors.Label, modifier = Modifier.weight(1f))
                Box(
                    Modifier.size(48.dp).clip(ProShapes.Pill).clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cd_close), tint = ProColors.Label)
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(ProShapes.Card)
                    .background(ProColors.Sheet)
                    .verticalScroll(vertical)
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                SelectionContainer {
                    Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = ProColors.Label)
                }
            }
            if (onFullResTest != null) {
                ReportButton(
                    stringResource(if (testing) R.string.report_fullres_running else R.string.report_fullres_test),
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    enabled = !testing,
                ) {
                    testing = true
                    scope.launch {
                        val result = runCatching { onFullResTest() }.getOrElse { "Test interrompu : ${it.message}" }
                        text = text.trimEnd() + "\n\n" + result
                        testing = false
                        vertical.animateScrollTo(vertical.maxValue)
                    }
                }
            }
            if (canExport) {
                // Temporary: copies the phone's camera app for analysis (Download/ProCam).
                val label = when {
                    exporting -> stringResource(R.string.report_export_running)
                    else -> exportResult?.fold(
                        onSuccess = { stringResource(R.string.report_export_done, it.joinToString(", ")) },
                        onFailure = { stringResource(R.string.report_export_failed, it.message ?: it.javaClass.simpleName) },
                    ) ?: stringResource(R.string.report_export_camera)
                }
                ReportButton(
                    label,
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    enabled = !exporting,
                ) {
                    exporting = true
                    scope.launch {
                        exportResult = runCatching { StockCameraExport.export(context) }
                        exporting = false
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ReportButton(stringResource(R.string.action_copy), Modifier.weight(1f)) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("ProCam", text))
                    Toast.makeText(context, R.string.msg_copied, Toast.LENGTH_SHORT).show()
                }
                ReportButton(stringResource(R.string.action_share), Modifier.weight(1f), primary = true) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, shareTitle))
                }
            }
        }
    }
}

@Composable
private fun ReportButton(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .heightIn(min = 52.dp)
            .clip(ProShapes.Pill)
            .background(if (primary) ProColors.Safelight else ProColors.Fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = ProType.Headline,
            color = when {
                primary -> ProColors.Black
                enabled -> ProColors.Label
                else -> ProColors.Label2
            },
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

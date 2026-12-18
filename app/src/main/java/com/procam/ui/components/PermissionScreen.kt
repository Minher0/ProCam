package com.procam.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType

/** Shown when camera access is missing. Says why, and offers the one action that fixes it. */
@Composable
fun PermissionScreen(permanentlyDenied: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(ProColors.Black).safeDrawingPadding().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.CameraAlt, contentDescription = null, tint = ProColors.Safelight, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.perm_title), style = ProType.Title, color = ProColors.Label, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(if (permanentlyDenied) R.string.perm_denied_body else R.string.perm_body),
                style = ProType.Body,
                color = ProColors.Label2,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(ProShapes.Card)
                    .background(ProColors.Safelight)
                    .clickable(role = Role.Button, onClick = if (permanentlyDenied) onOpenSettings else onAllow)
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (permanentlyDenied) R.string.perm_open_settings else R.string.perm_allow),
                    style = ProType.Headline,
                    color = ProColors.Black,
                )
            }
        }
    }
}

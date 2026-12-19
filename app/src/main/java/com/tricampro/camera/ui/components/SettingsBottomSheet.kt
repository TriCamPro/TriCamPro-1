package com.tricampro.camera.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.FrontFlashColor
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.model.SaveFolderPreset
import com.tricampro.camera.ui.theme.TriCamColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    state: CameraUiState,
    onDismiss: () -> Unit,
    onToggleWatermark: (Boolean) -> Unit,
    onCustomWatermarkTextChange: (String) -> Unit,
    onSelectGridMode: (GridMode) -> Unit,
    onToggleShutterSound: (Boolean) -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onToggleFrontScreenFlash: (Boolean) -> Unit,
    onSelectFrontFlashColor: (FrontFlashColor) -> Unit,
    onSelectPresetFolder: (SaveFolderPreset) -> Unit,
    onSelectCustomFolder: (treeUriString: String, displayLabel: String) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(state.brandMode.accentHex)

    // Storage Access Framework custom folder picker (Internal storage or SD card)
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            val label = formatSafFolderLabel(treeUri)
            onSelectCustomFolder(treeUri.toString(), label)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TriCamColors.SurfaceCard,
        contentColor = TriCamColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Camera Settings",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = TriCamColors.TextPrimary
            )

            // Camera Watermark Toggle (Persisted via DataStore)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Camera Watermark",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TriCamColors.TextPrimary
                    )
                    Text(
                        text = "Burn authentic ${state.brandMode.displayTitle} bottom frame & lens telemetry onto saved photos.",
                        fontSize = 12.sp,
                        color = TriCamColors.TextMuted
                    )
                }
                Switch(
                    checked = state.watermarkEnabled,
                    onCheckedChange = onToggleWatermark,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = accent
                    )
                )
            }

            // Custom Watermark Signature / Text (Persisted via DataStore)
            OutlinedTextField(
                value = state.customWatermarkText,
                onValueChange = { next ->
                    if (next.length <= 48) {
                        onCustomWatermarkTextChange(next)
                    }
                },
                label = {
                    Text(
                        text = "Custom Watermark Signature / Text",
                        fontSize = 12.sp
                    )
                },
                placeholder = {
                    Text(
                        text = "Shot by [Name] (blank = default)",
                        fontSize = 12.sp,
                        color = TriCamColors.TextMuted
                    )
                },
                supportingText = {
                    Text(
                        text = if (state.watermarkEnabled) {
                            "${state.customWatermarkText.length}/48 · Appears on saved photo watermark frames"
                        } else {
                            "Enable Camera Watermark above to stamp saved photos"
                        },
                        fontSize = 10.sp,
                        color = TriCamColors.TextMuted
                    )
                },
                singleLine = true,
                enabled = true,
                trailingIcon = {
                    if (state.customWatermarkText.isNotEmpty()) {
                        IconButton(onClick = { onCustomWatermarkTextChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear custom watermark text",
                                tint = TriCamColors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent,
                    unfocusedBorderColor = TriCamColors.BorderHairline,
                    focusedLabelColor = accent,
                    unfocusedLabelColor = TriCamColors.TextMuted,
                    cursorColor = accent,
                    focusedTextColor = TriCamColors.TextPrimary,
                    unfocusedTextColor = TriCamColors.TextPrimary
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(color = TriCamColors.BorderHairline)

            // Save Location / Folder Selector (Presets + SAF Custom Folder)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Save Location / Folder",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TriCamColors.TextPrimary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SaveFolderPreset.entries.forEach { preset ->
                        val selected = state.customTreeUri == null && state.saveFolderPath == preset.relativePath
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) accent else TriCamColors.SurfaceElevated)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) accent else TriCamColors.BorderHairline,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectPresetFolder(preset) }
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.label.replace("TriCamPro", "TriCam"),
                                color = if (selected) Color.Black else TriCamColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (state.customTreeUri != null) accent else TriCamColors.TextPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "  Pick Custom Folder (Internal / SD Card)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Clearly show the currently active save folder path below the selector
                Text(
                    text = "Active folder: ${state.activeSaveFolderDisplay}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(TriCamColors.SurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }

            HorizontalDivider(color = TriCamColors.BorderHairline)

            // Composition Grid Selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Composition Grid",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TriCamColors.TextPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GridMode.entries.forEach { grid ->
                        val selected = state.gridMode == grid
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) accent else TriCamColors.SurfaceElevated)
                                .clickable { onSelectGridMode(grid) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = grid.label,
                                color = if (selected) Color.Black else TriCamColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = TriCamColors.BorderHairline)

            // Camera Sound (Shutter & Timer Beeps) Toggle — persisted via DataStore, default ON
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Camera Sound (Shutter & Timer Beeps)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TriCamColors.TextPrimary
                    )
                    Text(
                        text = "Shutter clicks, video start/stop tones, and self-timer countdown beeps",
                        fontSize = 12.sp,
                        color = TriCamColors.TextMuted
                    )
                }
                Switch(
                    checked = state.shutterSoundEnabled,
                    onCheckedChange = onToggleShutterSound,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = accent
                    )
                )
            }

            HorizontalDivider(color = TriCamColors.BorderHairline)

            // Keep Screen Awake Toggle — persisted via DataStore, default ON
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Keep Screen Awake",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TriCamColors.TextPrimary
                    )
                    Text(
                        text = "Prevent display from dimming or locking while framing shots",
                        fontSize = 12.sp,
                        color = TriCamColors.TextMuted
                    )
                }
                Switch(
                    checked = state.keepScreenOn,
                    onCheckedChange = onToggleKeepScreenOn,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = accent
                    )
                )
            }

            HorizontalDivider(color = TriCamColors.BorderHairline)

            // Front Screen Flash Toggle — persisted via DataStore, default ON
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Front Screen Flash",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TriCamColors.TextPrimary
                        )
                        Text(
                            text = "Warning: Boosts screen to maximum brightness for selfies in the dark. Turn OFF if too bright.",
                            fontSize = 12.sp,
                            color = TriCamColors.TextMuted
                        )
                    }
                    Switch(
                        checked = state.frontScreenFlashEnabled,
                        onCheckedChange = onToggleFrontScreenFlash,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = accent
                        )
                    )
                }

                if (state.frontScreenFlashEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FrontFlashColor.entries.forEach { option ->
                            val selected = state.frontFlashColor == option
                            val swatchColor = Color(option.argbHex)
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) accent.copy(alpha = 0.16f) else TriCamColors.SurfaceElevated
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) accent else TriCamColors.BorderHairline,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { onSelectFrontFlashColor(option) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(swatchColor)
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) accent else Color.Black.copy(alpha = 0.35f),
                                            shape = CircleShape
                                        )
                                )
                                Column {
                                    Text(
                                        text = option.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) accent else TriCamColors.TextPrimary,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = option.hexLabel,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TriCamColors.TextMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Hardware Profile Summary (Galaxy A30 Exynos 7904 Camera2 diagnostics)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TriCamColors.SurfaceElevated)
                    .border(1.dp, TriCamColors.BorderHairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Hardware Profile · ${state.activeSaveFolderDisplay}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
                Text(
                    text = "Camera2 Level: ${state.hardwareInfo.hardwareLevelLabel} · Manual Sensor: ${if (state.hardwareInfo.supportsManualSensor) "Full" else "AE-Assisted"}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TriCamColors.TextMuted
                )
                val ultraStatus = when {
                    state.isUsingDirectCamera2Ultrawide ->
                        "Direct Cam2 ID ${state.directUltrawideCameraId ?: "?"} (FF)"
                    state.hardwareInfo.hasPhysicalUltrawide -> {
                        val focusTag = if (state.hardwareInfo.ultrawideIsFixedFocus) "FF" else "AF"
                        "ID ${state.hardwareInfo.ultrawideCameraId ?: "?"} ($focusTag)"
                    }
                    else -> "Not exposed"
                }
                val rearList = state.hardwareInfo.rearCameraSummary.ifBlank {
                    "ID${state.hardwareInfo.mainCameraId}"
                }
                Text(
                    text = "Main 1x: ID ${state.hardwareInfo.mainCameraId} (${state.hardwareInfo.mainPixelSize ?: "?"}) · 0.5x: $ultraStatus",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TriCamColors.TextMuted
                )
                Text(
                    text = "Rear: $rearList",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TriCamColors.TextMuted
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

private fun formatSafFolderLabel(treeUri: Uri): String {
    return runCatching {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val parts = docId.split(":", limit = 2)
        val volume = parts.getOrNull(0).orEmpty()
        val relPath = parts.getOrNull(1).orEmpty().trim('/')
        val rootLabel = if (volume.equals("primary", ignoreCase = true)) {
            "Internal"
        } else {
            "SD Card ($volume)"
        }
        if (relPath.isNotEmpty()) "$rootLabel/$relPath" else rootLabel
    }.getOrElse {
        treeUri.lastPathSegment ?: "Custom Folder"
    }
}

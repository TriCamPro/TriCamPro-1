package com.tricampro.camera.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.ui.theme.TriCamColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    state: CameraUiState,
    onDismiss: () -> Unit,
    onToggleWatermark: (Boolean) -> Unit,
    onSelectGridMode: (GridMode) -> Unit,
    onToggleShutterSound: (Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(state.brandMode.accentHex)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TriCamColors.SurfaceCard,
        contentColor = TriCamColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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

            // Shutter Sound Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Shutter Sound",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TriCamColors.TextPrimary
                    )
                    Text(
                        text = "Audible click on photo capture",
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
                    text = "Hardware Profile · DCIM/TriCamPro",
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
                val ultraStatus = if (state.hardwareInfo.hasPhysicalUltrawide) {
                    "Physical ID ${state.hardwareInfo.ultrawideCameraId ?: "?"}"
                } else {
                    "Not exposed by HAL"
                }
                val rearList = if (state.hardwareInfo.detectedRearCameraIds.isNotEmpty()) {
                    state.hardwareInfo.detectedRearCameraIds.joinToString(",")
                } else {
                    state.hardwareInfo.mainCameraId
                }
                Text(
                    text = "Rear IDs: [$rearList] · 0.5x: $ultraStatus · Video: 1080p 30fps",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TriCamColors.TextMuted
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

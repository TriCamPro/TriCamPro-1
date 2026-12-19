package com.tricampro.camera.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.FlashState
import com.tricampro.camera.ui.theme.TriCamColors
import java.util.Locale

@Composable
fun TopModeSwitcherBar(
    activeMode: BrandMode,
    flashState: FlashState,
    isRecording: Boolean,
    recordingElapsedSec: Int,
    watermarkEnabled: Boolean,
    onSelectMode: (BrandMode) -> Unit,
    onCycleFlash: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(10f)
            // Solid dark fill extends behind status bar & display cutout for clean edge-to-edge visuals
            .background(Color(0xF507080B))
            // Keep all interactive controls strictly below the status bar and waterdrop notch (Galaxy A30)
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Row 1: Flash, Recording Timer / Brand Header, Settings Gear
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onCycleFlash,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = when (flashState) {
                        FlashState.OFF -> Icons.Rounded.FlashOff
                        FlashState.AUTO -> Icons.Rounded.FlashAuto
                        FlashState.ON -> Icons.Rounded.FlashOn
                    },
                    contentDescription = "Flash mode",
                    tint = if (flashState == FlashState.ON) TriCamColors.IphoneYellow else TriCamColors.TextPrimary
                )
            }

            if (isRecording) {
                val mins = recordingElapsedSec / 60
                val secs = recordingElapsedSec % 60
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(TriCamColors.RecordRed.copy(alpha = 0.22f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(TriCamColors.RecordRed)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = String.format(Locale.US, "%02d:%02d", mins, secs),
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp)
                ) {
                    Text(
                        text = activeMode.displayTitle,
                        color = TriCamColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (watermarkEnabled) "${activeMode.subtitle} · Stamp ON" else activeMode.subtitle,
                        color = TriCamColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Camera settings",
                    tint = TriCamColors.TextPrimary
                )
            }
        }

        // Row 2: Prominent 3-Way Flagship Mode Switcher Bar (Always visible & clickable above viewfinder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF14171F))
                .border(1.dp, Color(0xFF2D3342), RoundedCornerShape(14.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BrandMode.entries.forEach { mode ->
                val selected = mode == activeMode
                val accent = Color(mode.accentHex)
                val bgColor by animateColorAsState(
                    targetValue = if (selected) accent else Color.Transparent,
                    label = "modeBg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (selected) Color.Black else TriCamColors.TextPrimary.copy(alpha = 0.78f),
                    label = "modeText"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bgColor)
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (mode) {
                            BrandMode.IPHONE -> "iPhone 18 Pro"
                            BrandMode.GALAXY -> "S26 Ultra"
                            BrandMode.OPPO -> "Find X10 Pro"
                        },
                        color = textColor,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

package com.tricampro.camera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.data.FilterPresets
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.model.FastShutterOption
import com.tricampro.camera.model.FilterPreset
import com.tricampro.camera.model.OppoShutterOption
import com.tricampro.camera.ui.theme.TriCamColors
import java.util.Locale

@Composable
fun ModeControlsOverlay(
    state: CameraUiState,
    onSelectIphoneStyle: (String) -> Unit,
    onIphoneApertureChange: (Float) -> Unit,
    onToggleIphoneVideoStab: () -> Unit,
    onSelectGalaxyFilter: (String) -> Unit,
    onToggleFastShutter: () -> Unit,
    onSelectFastShutterOption: (FastShutterOption) -> Unit,
    onToggleHorizonLock: () -> Unit,
    onSelectOppoFilter: (String) -> Unit,
    onSelectOppoIso: (Int) -> Unit,
    onSelectOppoShutter: (OppoShutterOption) -> Unit,
    onSelectOppoEvBias: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.58f))
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (state.brandMode) {
            BrandMode.IPHONE -> IphoneControlDeck(
                state = state,
                onSelectStyle = onSelectIphoneStyle,
                onApertureChange = onIphoneApertureChange,
                onToggleVideoStab = onToggleIphoneVideoStab
            )
            BrandMode.GALAXY -> GalaxyControlDeck(
                state = state,
                onSelectFilter = onSelectGalaxyFilter,
                onToggleFastShutter = onToggleFastShutter,
                onSelectFastShutterOption = onSelectFastShutterOption,
                onToggleHorizonLock = onToggleHorizonLock
            )
            BrandMode.OPPO -> OppoHasselbladDeck(
                state = state,
                onSelectFilter = onSelectOppoFilter,
                onSelectIso = onSelectOppoIso,
                onSelectShutter = onSelectOppoShutter,
                onSelectEvBias = onSelectOppoEvBias
            )
        }
    }
}

@Composable
private fun IphoneControlDeck(
    state: CameraUiState,
    onSelectStyle: (String) -> Unit,
    onApertureChange: (Float) -> Unit,
    onToggleVideoStab: () -> Unit
) {
    val styles = FilterPresets.iphonePresets
    FilterSwatchCarousel(
        presets = styles,
        selectedId = state.iphoneStyleId,
        accentColor = TriCamColors.IphoneYellow,
        onSelect = onSelectStyle
    )

    if (state.captureMode == CaptureMode.VIDEO) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Action Stabilization",
                color = TriCamColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            ModeChipToggle(
                label = if (state.iphoneVideoStabilization) "SMOOTH ON" else "OFF",
                active = state.iphoneVideoStabilization,
                accent = TriCamColors.IphoneYellow,
                onClick = onToggleVideoStab
            )
        }
    } else if (state.captureMode == CaptureMode.PORTRAIT) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = String.format(Locale.US, "f/%.2f", state.iphoneApertureFStop),
                color = TriCamColors.IphoneYellow,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.width(52.dp)
            )
            Slider(
                value = state.iphoneApertureFStop,
                onValueChange = onApertureChange,
                valueRange = 1.48f..4.0f,
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp),
                colors = SliderDefaults.colors(
                    thumbColor = TriCamColors.IphoneYellow,
                    activeTrackColor = TriCamColors.IphoneYellow,
                    inactiveTrackColor = Color(0xFF3A3A3C)
                )
            )
            Text(
                text = "BOKEH",
                color = TriCamColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun GalaxyControlDeck(
    state: CameraUiState,
    onSelectFilter: (String) -> Unit,
    onToggleFastShutter: () -> Unit,
    onSelectFastShutterOption: (FastShutterOption) -> Unit,
    onToggleHorizonLock: () -> Unit
) {
    FilterSwatchCarousel(
        presets = FilterPresets.galaxyPresets,
        selectedId = state.galaxyFilterId,
        accentColor = TriCamColors.GalaxyCyan,
        onSelect = onSelectFilter
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state.captureMode == CaptureMode.VIDEO) {
            Text(
                text = "Horizon Lock (${String.format(Locale.US, "%+.1f°", state.rollAngleDegrees)})",
                color = TriCamColors.TextPrimary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            ModeChipToggle(
                label = if (state.horizonLockEnabled) "LOCKED" else "OFF",
                active = state.horizonLockEnabled,
                accent = TriCamColors.GalaxyCyan,
                onClick = onToggleHorizonLock
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ModeChipToggle(
                    label = if (state.fastShutterLockEnabled) "FAST SHUTTER" else "AUTO SHUTTER",
                    active = state.fastShutterLockEnabled,
                    accent = TriCamColors.GalaxyCyan,
                    onClick = onToggleFastShutter
                )
                FastShutterOption.entries.forEach { opt ->
                    val selected = state.fastShutterLockEnabled && state.fastShutterOption == opt
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) TriCamColors.GalaxyCyan else Color(0xFF1F2430))
                            .clickable { onSelectFastShutterOption(opt) }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = opt.label,
                            color = if (selected) Color.Black else TriCamColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OppoHasselbladDeck(
    state: CameraUiState,
    onSelectFilter: (String) -> Unit,
    onSelectIso: (Int) -> Unit,
    onSelectShutter: (OppoShutterOption) -> Unit,
    onSelectEvBias: (Int) -> Unit
) {
    // 18 Hasselblad Film Simulations & LUTs
    FilterSwatchCarousel(
        presets = FilterPresets.oppoPresets,
        selectedId = state.oppoFilterId,
        accentColor = TriCamColors.OppoOrange,
        onSelect = onSelectFilter
    )

    // Manual ISO, Shutter Speed, and EV Compensation Strip
    val isoValues = listOf(0, 100, 200, 400, 800, 1600, 3200)
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        item {
            Text(
                text = "ISO",
                color = TriCamColors.OppoOrange,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        items(isoValues) { iso ->
            val selected = state.oppoIso == iso
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) TriCamColors.OppoOrange else Color(0xFF1A1D24))
                    .clickable { onSelectIso(iso) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (iso == 0) "AUTO" else iso.toString(),
                    color = if (selected) Color.Black else TriCamColors.TextPrimary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        item {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "S",
                color = TriCamColors.OppoOrange,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        items(OppoShutterOption.entries) { shutter ->
            val selected = state.oppoShutter == shutter
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) TriCamColors.OppoOrange else Color(0xFF1A1D24))
                    .clickable { onSelectShutter(shutter) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = shutter.label,
                    color = if (selected) Color.Black else TriCamColors.TextPrimary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        item {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "EV",
                color = TriCamColors.OppoOrange,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        items(listOf(-4, -2, -1, 0, 1, 2, 4)) { ev ->
            val selected = state.oppoEvBiasSteps == ev
            val evFloat = ev * state.hardwareInfo.exposureCompStep
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) TriCamColors.OppoOrange else Color(0xFF1A1D24))
                    .clickable { onSelectEvBias(ev) }
                    .padding(horizontal = 7.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (ev == 0) "0.0" else String.format(Locale.US, "%+.1f", evFloat),
                    color = if (selected) Color.Black else TriCamColors.TextPrimary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun FilterSwatchCarousel(
    presets: List<FilterPreset>,
    selectedId: String,
    accentColor: Color,
    onSelect: (String) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(presets, key = { it.id }) { preset ->
            val selected = preset.id == selectedId
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(preset.id) }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(listOf(preset.swatchPrimary, preset.swatchSecondary))
                        )
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) accentColor else Color.White.copy(alpha = 0.25f),
                            shape = CircleShape
                        )
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = preset.shortName,
                    color = if (selected) accentColor else TriCamColors.TextMuted,
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun ModeChipToggle(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) accent else Color(0xFF1F2430))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else TriCamColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

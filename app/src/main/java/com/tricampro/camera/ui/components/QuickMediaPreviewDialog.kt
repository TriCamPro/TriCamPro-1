package com.tricampro.camera.ui.components

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.exifinterface.media.ExifInterface
import com.tricampro.camera.model.GalleryMediaItem
import com.tricampro.camera.ui.theme.TriCamColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class MediaExifDetails(
    val modelLabel: String,
    val capturedDate: String,
    val resolutionLabel: String,
    val sizeLabel: String,
    val exposureLabel: String?,
    val gpsLabel: String?,
    val folderLabel: String
)

/**
 * Full-screen In-App Gallery & Swipe Viewer for TriCam Pro.
 * - Displays all photos and videos in the active save folder sorted newest-first.
 * - Grid view uses a bounded 16MB LRU thumbnail cache tuned for Samsung Galaxy A30 (3GB RAM).
 * - Tapping any item opens a full-screen HorizontalPager swipe viewer with Delete,
 *   Open in System Gallery/Google Photos, and EXIF/camera-mode details.
 */
@Composable
fun QuickMediaPreviewDialog(
    items: List<GalleryMediaItem>,
    isLoading: Boolean,
    activeFolderDisplay: String,
    accentColor: Color,
    onDeleteItem: (GalleryMediaItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedPagerIndex by remember { mutableStateOf<Int?>(null) }
    var itemPendingDelete by remember { mutableStateOf<GalleryMediaItem?>(null) }
    var showExifPanel by remember { mutableStateOf(false) }

    // Safe 16MB thumbnail cache so scrolling rapid burst shots stays silky smooth on Galaxy A30
    val thumbCache = remember {
        object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    // Clamp selected index cleanly after deletion
    LaunchedEffect(items.size) {
        val current = selectedPagerIndex
        if (current != null) {
            if (items.isEmpty()) {
                selectedPagerIndex = null
                showExifPanel = false
            } else if (current >= items.size) {
                selectedPagerIndex = items.lastIndex
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF050608))
        ) {
            val activeIdx = selectedPagerIndex
            if (activeIdx != null && items.isNotEmpty()) {
                val safeInitial = activeIdx.coerceIn(0, items.lastIndex)
                val pagerState = rememberPagerState(
                    initialPage = safeInitial,
                    pageCount = { items.size }
                )

                // Keep parent index synced with swipes
                LaunchedEffect(pagerState.currentPage) {
                    selectedPagerIndex = pagerState.currentPage
                }

                val currentItem = items.getOrNull(pagerState.currentPage)

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    // Top Viewer Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xCC0A0C12))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            showExifPanel = false
                            selectedPagerIndex = null
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.GridView,
                                contentDescription = "Back to gallery grid",
                                tint = Color.White
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${pagerState.currentPage + 1} / ${items.size}",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = currentItem?.displayName.orEmpty(),
                                color = TriCamColors.TextMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close gallery",
                                tint = Color.White
                            )
                        }
                    }

                    // Full-screen Horizontal Pager
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize()
                        ) { pageIndex ->
                            val item = items[pageIndex]
                            PagerMediaPage(
                                item = item,
                                accentColor = accentColor,
                                onOpenExternal = {
                                    openInSystemGallery(context, item)
                                }
                            )
                        }

                        // Toggleable EXIF / Mode Info Overlay
                        androidx.compose.animation.AnimatedVisibility(
                            visible = showExifPanel && currentItem != null,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(12.dp)
                        ) {
                            currentItem?.let { item ->
                                ExifInfoCard(
                                    item = item,
                                    activeFolderDisplay = activeFolderDisplay,
                                    accentColor = accentColor
                                )
                            }
                        }
                    }

                    // Bottom Action Bar: Open in System Gallery | EXIF Info | Delete
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xEE0A0C12))
                            .border(1.dp, TriCamColors.BorderHairline, RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GalleryActionButton(
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            label = "Gallery",
                            tint = accentColor,
                            onClick = { currentItem?.let { openInSystemGallery(context, it) } }
                        )
                        GalleryActionButton(
                            icon = Icons.Rounded.Info,
                            label = "Info",
                            tint = if (showExifPanel) accentColor else Color.White,
                            onClick = { showExifPanel = !showExifPanel }
                        )
                        GalleryActionButton(
                            icon = Icons.Rounded.DeleteOutline,
                            label = "Delete",
                            tint = Color(0xFFFF5C5C),
                            onClick = { itemPendingDelete = currentItem }
                        )
                    }
                }
            } else {
                // Multi-photo Thumbnail Grid View
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xF00B0D12))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Captured Gallery",
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$activeFolderDisplay · ${items.size} items",
                                color = accentColor,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { openSystemGalleryHome(context, items.firstOrNull()) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Open system gallery",
                                tint = accentColor
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close gallery",
                                tint = Color.White
                            )
                        }
                    }

                    HorizontalDivider(color = TriCamColors.BorderHairline)

                    when {
                        isLoading && items.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = accentColor)
                            }
                        }

                        items.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoLibrary,
                                        contentDescription = null,
                                        tint = TriCamColors.TextMuted,
                                        modifier = Modifier.size(48.dp)
                                    )
                                    Text(
                                        text = "No photos or videos in this folder yet",
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = activeFolderDisplay,
                                        color = TriCamColors.TextMuted,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }

                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 104.dp),
                                contentPadding = PaddingValues(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                itemsIndexed(
                                    items = items,
                                    key = { _, item -> item.uri.toString() }
                                ) { index, item ->
                                    GalleryGridTile(
                                        item = item,
                                        thumbCache = thumbCache,
                                        onClick = { selectedPagerIndex = index }
                                    )
                                }
                            }
                        }
                    }

                    // Bottom bar to launch system Gallery / Google Photos directly
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xF00B0D12))
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Button(
                            onClick = { openSystemGalleryHome(context, items.firstOrNull()) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accentColor,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  Open in System Gallery", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }

    // Delete Confirmation Dialog
    val deleteTarget = itemPendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { itemPendingDelete = null },
            containerColor = TriCamColors.SurfaceCard,
            titleContentColor = Color.White,
            textContentColor = TriCamColors.TextMuted,
            title = {
                Text(
                    text = if (deleteTarget.isVideo) "Delete Video?" else "Delete Photo?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text("Permanently remove \"${deleteTarget.displayName}\" from $activeFolderDisplay?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        itemPendingDelete = null
                        onDeleteItem(deleteTarget)
                    }
                ) {
                    Text("Delete", color = Color(0xFFFF5C5C), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { itemPendingDelete = null }) {
                    Text("Cancel", color = Color.White)
                }
            }
        )
    }
}

@Composable
private fun GalleryGridTile(
    item: GalleryMediaItem,
    thumbCache: LruCache<String, Bitmap>,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val cacheKey = item.uri.toString()
    var thumb by remember(cacheKey) { mutableStateOf(thumbCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (thumb == null) {
            val loaded = withContext(Dispatchers.IO) {
                loadGridThumbnail(context.contentResolver, item.uri, item.isVideo)
            }
            if (loaded != null) {
                thumbCache.put(cacheKey, loaded)
                thumb = loaded
            }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF161922))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (item.isVideo) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Video",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PagerMediaPage(
    item: GalleryMediaItem,
    accentColor: Color,
    onOpenExternal: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.uri, item.isVideo) {
        bitmap = withContext(Dispatchers.IO) {
            if (item.isVideo) {
                loadGridThumbnail(context.contentResolver, item.uri, true, targetSize = 720)
            } else {
                loadOrientedPreviewBitmap(context.contentResolver, item.uri, maxDim = 1600)
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator(color = accentColor, modifier = Modifier.size(32.dp))
        }

        if (item.isVideo) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .clickable(onClick = onOpenExternal),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayCircleOutline,
                    contentDescription = "Play video",
                    tint = accentColor,
                    modifier = Modifier.size(44.dp)
                )
            }
        }
    }
}

@Composable
private fun ExifInfoCard(
    item: GalleryMediaItem,
    activeFolderDisplay: String,
    accentColor: Color
) {
    val context = LocalContext.current
    var details by remember(item.uri) { mutableStateOf<MediaExifDetails?>(null) }

    LaunchedEffect(item.uri) {
        details = withContext(Dispatchers.IO) {
            readExifDetails(context.contentResolver, item, activeFolderDisplay)
        }
    }

    val info = details
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xEE11141C))
            .border(1.dp, Color(0xFF2B3140), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = info?.modelLabel ?: if (item.isVideo) "1080p MP4 Video" else "Reading EXIF...",
            color = accentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        if (info != null) {
            InfoRow("Captured", info.capturedDate)
            InfoRow("Dimensions", info.resolutionLabel)
            InfoRow("File Size", info.sizeLabel)
            info.exposureLabel?.let { InfoRow("Exposure", it) }
            info.gpsLabel?.let { InfoRow("GPS", it) }
            InfoRow("Folder", info.folderLabel)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = TriCamColors.TextMuted,
            fontSize = 11.sp
        )
        Spacer(modifier = Modifier.size(12.dp))
        Text(
            text = value,
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GalleryActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Text(text = label, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

private fun openInSystemGallery(context: android.content.Context, item: GalleryMediaItem) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(item.uri, item.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}

private fun openSystemGalleryHome(context: android.content.Context, latestItem: GalleryMediaItem?) {
    if (latestItem != null) {
        openInSystemGallery(context, latestItem)
        return
    }
    val galleryIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_APP_GALLERY)
    }
    runCatching { context.startActivity(galleryIntent) }
}

private fun loadGridThumbnail(
    resolver: ContentResolver,
    uri: Uri,
    isVideo: Boolean,
    targetSize: Int = 256
): Bitmap? {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.loadThumbnail(uri, Size(targetSize, targetSize), null)
        } else if (!isVideo) {
            loadOrientedPreviewBitmap(resolver, uri, maxDim = targetSize)
        } else {
            null
        }
    }.getOrNull()
}

private fun loadOrientedPreviewBitmap(
    resolver: ContentResolver,
    uri: Uri,
    maxDim: Int
): Bitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return@runCatching null

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val rotationDeg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

        if (rotationDeg == 0f) {
            decoded
        } else {
            val matrix = Matrix().apply { postRotate(rotationDeg) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
    }.getOrNull()
}

private fun readExifDetails(
    resolver: ContentResolver,
    item: GalleryMediaItem,
    activeFolderDisplay: String
): MediaExifDetails {
    val fallbackDate = if (item.dateAddedSec > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(item.dateAddedSec * 1000L))
    } else {
        "Unknown"
    }
    val sizeStr = when {
        item.sizeBytes >= 1_048_576L -> String.format(Locale.US, "%.2f MB", item.sizeBytes / 1_048_576.0)
        item.sizeBytes >= 1024L -> String.format(Locale.US, "%.0f KB", item.sizeBytes / 1024.0)
        else -> "—"
    }

    if (item.isVideo) {
        return MediaExifDetails(
            modelLabel = "TriCam Pro Video · MP4",
            capturedDate = fallbackDate,
            resolutionLabel = if (item.width > 0 && item.height > 0) "${item.width} × ${item.height}" else "1080p FHD",
            sizeLabel = sizeStr,
            exposureLabel = null,
            gpsLabel = null,
            folderLabel = item.relativePath.ifBlank { activeFolderDisplay }
        )
    }

    val exif = runCatching {
        resolver.openInputStream(item.uri)?.use { ExifInterface(it) }
    }.getOrNull()

    val make = exif?.getAttribute(ExifInterface.TAG_MAKE)
    val model = exif?.getAttribute(ExifInterface.TAG_MODEL)
    val modeTitle = listOfNotNull(make, model).joinToString(" ").ifBlank { "TriCam Pro Photo" }
    val dateStr = exif?.getAttribute(ExifInterface.TAG_DATETIME)?.ifBlank { null } ?: fallbackDate

    val fNum = exif?.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" }
    val iso = exif?.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }
    val exp = exif?.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "${it}s" }
    val focal = exif?.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { "${it}mm" }
    val exposureParts = listOfNotNull(fNum, exp, iso, focal)

    val latLong = runCatching { exif?.latLong }.getOrNull()
    val gpsStr = latLong?.let {
        String.format(Locale.US, "%.5f, %.5f", it[0], it[1])
    }

    val dims = if (item.width > 0 && item.height > 0) {
        "${item.width} × ${item.height}"
    } else {
        val w = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0) ?: 0
        val h = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0) ?: 0
        if (w > 0 && h > 0) "$w × $h" else "JPEG"
    }

    return MediaExifDetails(
        modelLabel = modeTitle,
        capturedDate = dateStr,
        resolutionLabel = dims,
        sizeLabel = sizeStr,
        exposureLabel = exposureParts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
        gpsLabel = gpsStr,
        folderLabel = item.relativePath.ifBlank { activeFolderDisplay }
    )
}

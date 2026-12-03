package com.hefimer.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hefimer.app.data.model.formatBytes
import com.hefimer.app.data.network.DirectDownloadMode
import com.hefimer.app.data.network.DownloadHelper
import com.hefimer.app.data.network.HefimerApiConfig
import com.hefimer.app.ui.theme.AppleAnimatedDialog
import com.hefimer.app.ui.theme.AppleGlassVariant
import com.hefimer.app.ui.theme.HefimerColors
import com.hefimer.app.ui.theme.JetBrainsMonoFamily
import com.hefimer.app.ui.theme.appleGlassSurface
import com.hefimer.app.ui.theme.applePressable
import com.hefimer.app.ui.theme.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

data class ZipPreviewEntry(
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
)

private fun resolvePreviewFetchUrl(rawUrl: String, fileName: String): String {
    return when (DownloadHelper.getDirectDownloadMode(rawUrl)) {
        DirectDownloadMode.PROXY -> DownloadHelper.buildProxyUrl(rawUrl, fileName, inline = false)
        DirectDownloadMode.FETCH -> rawUrl
        DirectDownloadMode.TAB -> throw IOException(
            tr("This host requires opening in browser before previewing", "Máy chủ này cần mở qua trình duyệt để tải"),
        )
    }
}

private suspend fun fetchUrlToTempFile(context: Context, rawUrl: String, fileName: String, suffix: String): File =
    withContext(Dispatchers.IO) {
        val targetUrl = resolvePreviewFetchUrl(rawUrl, fileName)
        val tmp = File(context.cacheDir, "doc_preview_${System.nanoTime()}.$suffix")
        val req = Request.Builder().url(targetUrl).get().build()
        HefimerApiConfig.apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                tmp.delete()
                throw IOException("HTTP ${resp.code}")
            }
            val ct = resp.header("Content-Type")?.lowercase().orEmpty()
            if (ct.contains("text/html") || ct.contains("application/xhtml")) {
                tmp.delete()
                throw IOException(tr("Provider returned a web page instead of raw file", "Máy chủ trả về trang web thay vì tệp gốc"))
            }
            val body = resp.body ?: run {
                tmp.delete()
                throw IOException("Empty body")
            }
            val len = body.contentLength()
            if (len > 45L * 1024L * 1024L) {
                tmp.delete()
                throw IOException(tr("File exceeds 45 MB preview limit — please Download instead", "Tệp lớn hơn 45 MB — vui lòng tải xuống trực tiếp"))
            }
            body.byteStream().use { input ->
                FileOutputStream(tmp).use { out -> input.copyTo(out) }
            }
        }
        tmp
    }

@Composable
fun HefimerPdfPreviewDialog(
    url: String,
    fileName: String,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember(url) { mutableStateOf(true) }
    var errorMsg by remember(url) { mutableStateOf<String?>(null) }
    var cachedPdf by remember(url) { mutableStateOf<File?>(null) }
    var pageIndex by remember(url) { mutableIntStateOf(0) }
    var pageCount by remember(url) { mutableIntStateOf(0) }
    var pageBitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(url) {
        loading = true
        errorMsg = null
        runCatching {
            fetchUrlToTempFile(context, url, fileName, "pdf")
        }.onSuccess { file ->
            cachedPdf = file
        }.onFailure { err ->
            errorMsg = err.message ?: tr("Unable to load PDF preview", "Không thể tải xem trước PDF")
            loading = false
        }
    }

    LaunchedEffect(cachedPdf, pageIndex) {
        val file = cachedPdf ?: return@LaunchedEffect
        loading = true
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val total = renderer.pageCount
                        val safeIdx = pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
                        renderer.openPage(safeIdx).use { page ->
                            val targetW = 1440
                            val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height).toInt().coerceIn(200, 2600)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            Canvas(bmp).drawColor(AndroidColor.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            total to bmp
                        }
                    }
                }
            }
        }
        rendered.onSuccess { (total, bmp) ->
            pageBitmap?.recycle()
            pageBitmap = bmp
            pageCount = total
            loading = false
        }.onFailure { err ->
            errorMsg = err.message ?: tr("Invalid PDF file", "Tệp PDF không hợp lệ")
            loading = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pageBitmap?.recycle()
            pageBitmap = null
            cachedPdf?.delete()
        }
    }

    AppleAnimatedDialog(onDismissRequest = onDismiss) { close ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
                .appleGlassSurface(RoundedCornerShape(30.dp), AppleGlassVariant.Elevated, elevation = 24.dp)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "PDF",
                    color = HefimerColors.White,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .appleGlassSurface(CircleShape, AppleGlassVariant.Clear, elevation = 0.dp)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
                Text(
                    text = fileName,
                    color = HefimerColors.White90,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .appleGlassSurface(CircleShape, AppleGlassVariant.Clear, elevation = 0.dp)
                        .applePressable(pressedScale = 0.88f) { close() },
                ) {
                    Icon(Icons.Rounded.Close, tr("Close", "Đóng"), tint = HefimerColors.White, modifier = Modifier.size(16.dp))
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 480.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clipToBounds()
                    .background(Color(0xFF161619))
                    .pointerInput(pageIndex) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoom > 1.2f) {
                                    zoom = 1f
                                    pan = Offset.Zero
                                } else zoom = 2.2f
                            },
                        )
                    }
                    .pointerInput(pageIndex) {
                        detectTransformGestures { _, panDelta, zoomDelta, _ ->
                            val next = (zoom * zoomDelta).coerceIn(1f, 4f)
                            zoom = next
                            pan = if (next <= 1.02f) Offset.Zero else Offset(
                                (pan.x + panDelta.x).coerceIn(-700f, 700f),
                                (pan.y + panDelta.y).coerceIn(-900f, 900f),
                            )
                        }
                    },
            ) {
                when {
                    loading -> CircularProgressIndicator(color = HefimerColors.White, strokeWidth = 2.dp)
                    errorMsg != null -> Text(errorMsg.orEmpty(), color = HefimerColors.Red400, fontSize = 12.sp, modifier = Modifier.padding(20.dp))
                    pageBitmap != null -> Image(
                        bitmap = pageBitmap!!.asImageBitmap(),
                        contentDescription = fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = pan.x
                                translationY = pan.y
                            },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .appleGlassSurface(CircleShape, AppleGlassVariant.Clear, elevation = 0.dp)
                            .applePressable(enabled = pageIndex > 0, pressedScale = 0.9f) {
                                zoom = 1f; pan = Offset.Zero
                                pageIndex -= 1
                            },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            null,
                            tint = if (pageIndex > 0) HefimerColors.White else HefimerColors.White30,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = if (pageCount > 0) "${pageIndex + 1} / $pageCount" else "—",
                        color = HefimerColors.White80,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .appleGlassSurface(CircleShape, AppleGlassVariant.Clear, elevation = 0.dp)
                            .applePressable(enabled = pageIndex < pageCount - 1, pressedScale = 0.9f) {
                                zoom = 1f; pan = Offset.Zero
                                pageIndex += 1
                            },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            null,
                            tint = if (pageIndex < pageCount - 1) HefimerColors.White else HefimerColors.White30,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(HefimerColors.White)
                        .applePressable(pressedScale = 0.94f) {
                            close()
                            onDownload()
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Download, null, tint = HefimerColors.Black, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(tr("Download", "Tải xuống"), color = HefimerColors.Black, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun HefimerZipInspectorDialog(
    url: String,
    fileName: String,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember(url) { mutableStateOf(true) }
    var errorMsg by remember(url) { mutableStateOf<String?>(null) }
    var entries by remember(url) { mutableStateOf<List<ZipPreviewEntry>>(emptyList()) }

    LaunchedEffect(url) {
        loading = true
        errorMsg = null
        var tmp: File? = null
        try {
            tmp = fetchUrlToTempFile(context, url, fileName, "zip")
            val parsed = withContext(Dispatchers.IO) {
                val list = mutableListOf<ZipPreviewEntry>()
                ZipInputStream(tmp.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null && list.size < 500) {
                        list.add(
                            ZipPreviewEntry(
                                name = entry.name,
                                sizeBytes = entry.size.coerceAtLeast(0L),
                                isDirectory = entry.isDirectory,
                            ),
                        )
                        entry = zis.nextEntry
                    }
                }
                list
            }
            entries = parsed
            loading = false
        } catch (e: Throwable) {
            errorMsg = e.message ?: tr("Unable to inspect ZIP archive", "Không thể đọc nội dung tệp ZIP")
            loading = false
        } finally {
            tmp?.delete()
        }
    }

    AppleAnimatedDialog(onDismissRequest = onDismiss) { close ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .appleGlassSurface(RoundedCornerShape(30.dp), AppleGlassVariant.Elevated, elevation = 24.dp)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.FolderZip, null, tint = HefimerColors.White, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(fileName, color = HefimerColors.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!loading && errorMsg == null) {
                        Text(
                            text = tr("${entries.size} item${if (entries.size == 1) "" else "s"} inside archive", "Bên trong có ${entries.size} mục"),
                            color = HefimerColors.White45,
                            fontSize = 11.sp,
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .appleGlassSurface(CircleShape, AppleGlassVariant.Clear, elevation = 0.dp)
                        .applePressable(pressedScale = 0.88f) { close() },
                ) {
                    Icon(Icons.Rounded.Close, tr("Close", "Đóng"), tint = HefimerColors.White, modifier = Modifier.size(16.dp))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 380.dp)
                    .appleGlassSurface(RoundedCornerShape(20.dp), AppleGlassVariant.Clear, elevation = 0.dp)
                    .padding(12.dp),
            ) {
                when {
                    loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = HefimerColors.White, strokeWidth = 2.dp)
                    }
                    errorMsg != null -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        Text(errorMsg.orEmpty(), color = HefimerColors.Red400, fontSize = 12.sp)
                    }
                    entries.isEmpty() -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        Text(tr("Empty archive", "Tệp nén trống"), color = HefimerColors.White45, fontSize = 12.sp)
                    }
                    else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries) { ent ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.5.dp, HefimerColors.White08, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Icon(Icons.Rounded.Description, null, tint = HefimerColors.White55, modifier = Modifier.size(14.dp))
                                Text(
                                    text = ent.name,
                                    color = HefimerColors.White90,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!ent.isDirectory && ent.sizeBytes > 0L) {
                                    Text(
                                        text = formatBytes(ent.sizeBytes),
                                        color = HefimerColors.White45,
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 10.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(HefimerColors.White)
                        .applePressable(pressedScale = 0.94f) {
                            close()
                            onDownload()
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Icon(Icons.Rounded.Download, null, tint = HefimerColors.Black, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Download ZIP", "Tải tệp ZIP"), color = HefimerColors.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

package com.rogan.cloudmail.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 附件大类：附件库分栏、列表图标、预览分支共用同一套判断，避免“图片被当文件、m4a 被当视频”。 */
enum class AttKind(val label: String) {
    IMAGE("图片"), VIDEO("视频"), AUDIO("音频"), PDF("PDF"), WORD("Word"),
    SHEET("表格"), SLIDE("演示"), TEXT("文本"), ARCHIVE("压缩包"), APK("安装包"), OTHER("文件")
}

private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg", "ico", "tif", "tiff")
private val VIDEO_EXT = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "3g2", "avi", "flv", "ts", "m2ts", "wmv", "mpg", "mpeg", "ogv")
private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr", "mid", "midi", "wma", "ape", "aiff", "aif", "mka")
private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso", "cab", "lz4", "zst")

fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.US)

fun isImageAttachment(name: String, mime: String): Boolean =
    mime.startsWith("image/", true) || extOf(name) in IMAGE_EXT

fun isAudioAttachment(name: String, mime: String): Boolean =
    mime.startsWith("audio/", true) || extOf(name) in AUDIO_EXT

fun isVideoAttachment(name: String, mime: String): Boolean =
    !isAudioAttachment(name, mime) &&
        (mime.startsWith("video/", true) || extOf(name) in VIDEO_EXT)

fun attKind(name: String, mime: String): AttKind {
    val m = mime.lowercase(Locale.US)
    val e = extOf(name)
    return when {
        isImageAttachment(name, mime) -> AttKind.IMAGE
        isAudioAttachment(name, mime) -> AttKind.AUDIO
        isVideoAttachment(name, mime) -> AttKind.VIDEO
        m == "application/pdf" || e == "pdf" -> AttKind.PDF
        e in setOf("doc", "docx", "rtf", "odt", "pages") || m.contains("word") -> AttKind.WORD
        e in setOf("xls", "xlsx", "csv", "ods", "numbers") || m.contains("sheet") -> AttKind.SHEET
        e in setOf("ppt", "pptx", "odp", "key") || m.contains("presentation") -> AttKind.SLIDE
        e in setOf("txt", "md", "log", "ini", "json", "xml", "html", "htm", "yaml", "yml", "conf", "properties", "srt", "vtt") ||
            m.startsWith("text/") -> AttKind.TEXT
        e in ARCHIVE_EXT || m.contains("zip") || m.contains("compressed") -> AttKind.ARCHIVE
        e == "apk" || e == "xapk" || e == "apks" || e == "aab" -> AttKind.APK
        else -> AttKind.OTHER
    }
}

fun attIcon(kind: AttKind): ImageVector = when (kind) {
    AttKind.IMAGE -> Icons.Default.Image
    AttKind.VIDEO -> Icons.Default.Movie
    AttKind.AUDIO -> Icons.Default.Audiotrack
    AttKind.PDF -> Icons.Default.PictureAsPdf
    AttKind.WORD -> Icons.Default.Description
    AttKind.SHEET -> Icons.Default.TableChart
    AttKind.SLIDE -> Icons.Default.Slideshow
    AttKind.TEXT -> Icons.Default.Article
    AttKind.ARCHIVE -> Icons.Default.FolderZip
    AttKind.APK -> Icons.Default.Android
    AttKind.OTHER -> Icons.Default.InsertDriveFile
}

fun attTint(kind: AttKind): Color = when (kind) {
    AttKind.PDF -> Danger
    AttKind.WORD -> Color(0xFF6C9BD8)
    AttKind.SHEET -> Sage
    AttKind.SLIDE -> Color(0xFFD98BA6)
    AttKind.ARCHIVE -> Color(0xFFD6A45E)
    AttKind.APK -> Color(0xFF8FB3A3)
    AttKind.TEXT -> CreamDim
    else -> Amber
}

/** 视频封面：优先系统缩略图，取不到再用 MediaMetadataRetriever 抓第一帧；都没有则显示播放图标。 */
@Composable
fun VideoThumb(path: String, modifier: Modifier = Modifier) {
    var bmp by remember(path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    android.media.ThumbnailUtils.createVideoThumbnail(File(path), Size(320, 320), null)
                } else {
                    @Suppress("DEPRECATION")
                    android.media.ThumbnailUtils.createVideoThumbnail(path, MediaStore.Video.Thumbnails.MINI_KIND)
                }
            }.getOrNull() ?: runCatching {
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(path)
                    mmr.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally { runCatching { mmr.release() } }
            }.getOrNull()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(bitmap = bmp!!.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f)))
            Icon(Icons.Default.PlayCircle, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(26.dp))
        } else {
            Icon(Icons.Default.PlayCircle, null, tint = Amber, modifier = Modifier.size(26.dp))
        }
    }
}

/** 内嵌视频播放器：Media3 ExoPlayer，覆盖 mp4/mov/mkv/webm/3gp/ts 等常见容器。 */
@Composable
fun InlineVideoPlayer(path: String, modifier: Modifier = Modifier, onError: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val latestError by rememberUpdatedState(onError)
    val exo = remember(path) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                latestError("这个视频解不了码，可以点「打开」用其他应用播放")
            }
        }
        exo.addListener(listener)
        onDispose {
            runCatching { exo.removeListener(listener) }
            runCatching { exo.stop() }
            runCatching { exo.release() }
        }
    }
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                player = exo
                useController = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setKeepContentOnPlayerReset(true)
            }
        },
        modifier = modifier
    )
}

/** 音频预览的统一视觉：深色渐变 + 音轨图标 + 文件名，避免只剩一块黑被误认成视频。 */
@Composable
fun AudioArtwork(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(16.dp))
            .background(androidx.compose.ui.graphics.Brush.linearGradient(
                listOf(Color(0xFF1B2230), Color(0xFF2A2018), Color(0xFF141821))
            )),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.GraphicEq, null, tint = Amber, modifier = Modifier.size(42.dp))
            Text(name, color = Cream, fontSize = 12.sp, maxLines = 2,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
            Text("音频 · 可直接播放", color = CreamDim, fontSize = 10.5.sp)
        }
    }
}

/** 不引第三方库，直接解 Office 的 zip/xml 取纯文本：docx/xlsx/pptx 先做“能读个大概”的预览。 */
object OfficeText {
    fun extract(f: File): String? = runCatching {
        when (extOf(f.name)) {
            "docx" -> zipText(f, "word/document.xml", "(?s)<w:t[^>]*>(.*?)</w:t>")
            "xlsx" -> zipText(f, "xl/sharedStrings.xml", "(?s)<t[^>]*>(.*?)</t>")
            "pptx" -> {
                java.util.zip.ZipFile(f).use { z ->
                    val pages = z.entries().toList().filter { it.name.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                        .sortedBy { it.name }
                    pages.mapNotNull { e ->
                        z.getInputStream(e).bufferedReader().use { it.readText() }
                            .let { xml -> Regex("(?s)<a:t[^>]*>(.*?)</a:t>").findAll(xml).joinToString(" ") { it.groupValues[1] } }
                    }.joinToString("\n\n").unescapeXml().take(200_000)
                }
            }
            "odt", "ods", "odp" -> zipText(f, "content.xml", "(?s)<text:p[^>]*>(.*?)</text:p>")
            else -> null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun zipText(f: File, entry: String, pattern: String): String? =
        java.util.zip.ZipFile(f).use { z ->
            val e = z.getEntry(entry) ?: return@use null
            val xml = z.getInputStream(e).bufferedReader().use { it.readText() }
            Regex(pattern).findAll(xml).joinToString("\n") { it.groupValues[1] }
                .replace(Regex("<[^>]+>"), "").unescapeXml().take(200_000)
        }

    private fun String.unescapeXml(): String = replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}

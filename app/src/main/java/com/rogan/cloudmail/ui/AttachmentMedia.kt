package com.rogan.cloudmail.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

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

/** 按文件名/MIME 先判；名字和 MIME 都认不出来时，再读文件头（无后缀的图片/视频/文档/安装包就靠这一步）。 */
fun attKind(name: String, mime: String, path: String? = null): AttKind {
    val m = mime.lowercase(Locale.US)
    val e = extOf(name)
    val byName = when {
        isImageAttachment(name, mime) -> AttKind.IMAGE
        isAudioAttachment(name, mime) -> AttKind.AUDIO
        isVideoAttachment(name, mime) -> AttKind.VIDEO
        m == "application/pdf" || m.contains("pdf") || e == "pdf" -> AttKind.PDF
        e in setOf("doc", "docx", "rtf", "odt", "pages") || m.contains("word") -> AttKind.WORD
        e in setOf("xls", "xlsx", "csv", "ods", "numbers") || m.contains("sheet") -> AttKind.SHEET
        e in setOf("ppt", "pptx", "odp", "key") || m.contains("presentation") -> AttKind.SLIDE
        e in setOf("txt", "md", "log", "ini", "json", "xml", "html", "htm", "yaml", "yml", "conf", "properties", "srt", "vtt") ||
            m.startsWith("text/") -> AttKind.TEXT
        e == "apk" || e == "xapk" || e == "apks" || e == "aab" || m.contains("package-archive") -> AttKind.APK
        e in ARCHIVE_EXT || m.contains("zip") || m.contains("compressed") -> AttKind.ARCHIVE
        else -> AttKind.OTHER
    }
    // 没有后缀时优先信文件头：系统/邮件给的 MIME 经常是 text/plain、octet-stream，
    // 实际却可能是图片、APK、PDF；文件头认不出来再退回 MIME/名字的判断。
    if (e.isBlank() && !path.isNullOrBlank()) {
        sniffAttKind(path)?.let { return it }
    }
    if (byName != AttKind.OTHER || path.isNullOrBlank()) return byName
    return sniffAttKind(path) ?: AttKind.OTHER
}

private val sniffCache = ConcurrentHashMap<String, AttKind>()

/**
 * 读文件头判断真实类型。ZIP 家族再看目录：有 AndroidManifest.xml + classes.dex 是 APK，
 * 有 word/、xl/、ppt/ 分别是 Word/Excel/PPT；其余 ZIP 才是普通压缩包。
 * 无后缀的图片、视频、音频、PDF 也能直接认出来，不再一律塞进「其他」。
 */
fun sniffAttKind(path: String): AttKind? {
    val f = runCatching { File(path) }.getOrNull() ?: return null
    if (!f.isFile || f.length() <= 0L) return null
    val key = "${f.absolutePath}:${f.length()}:${f.lastModified()}"
    sniffCache[key]?.let { return it }
    val kind = runCatching outer@ {
        val head = ByteArray(32)
        val n = RandomAccessFile(f, "r").use { it.read(head) }
        if (n < 4) return@outer null
        fun u(i: Int) = head[i].toInt() and 0xFF
        // 图片
        if (u(0) == 0xFF && u(1) == 0xD8 && u(2) == 0xFF) return@outer AttKind.IMAGE
        if (u(0) == 0x89 && u(1) == 0x50 && u(2) == 0x4E && u(3) == 0x47) return@outer AttKind.IMAGE
        if (u(0) == 0x47 && u(1) == 0x49 && u(2) == 0x46) return@outer AttKind.IMAGE
        if (u(0) == 0x42 && u(1) == 0x4D) return@outer AttKind.IMAGE
        if (u(0) == 0x52 && u(1) == 0x49 && u(2) == 0x46 && u(3) == 0x46 &&
            n >= 12 && u(8) == 0x57 && u(9) == 0x45 && u(10) == 0x42 && u(11) == 0x50) return@outer AttKind.IMAGE
        if ((u(0) == 0x49 && u(1) == 0x49 && u(2) == 0x2A && u(3) == 0x00) ||
            (u(0) == 0x4D && u(1) == 0x4D && u(2) == 0x00 && u(3) == 0x2A)) return@outer AttKind.IMAGE
        // PDF
        if (u(0) == 0x25 && u(1) == 0x50 && u(2) == 0x44 && u(3) == 0x46) return@outer AttKind.PDF
        // ZIP 家族
        if (u(0) == 0x50 && u(1) == 0x4B && (u(2) == 0x03 || u(2) == 0x05 || u(2) == 0x07)) {
            return@outer runCatching {
                ZipFile(f).use { z ->
                    // 只取前 400 个条目：ZIP 中央目录可能有几万个文件，全量 list() + map
                    // 在主线程做会直接卡住；APK/docx 的关键目录都在最前面
                    val names = z.entries().asSequence().take(400).map { it.name.lowercase(Locale.US) }.toList()
                    when {
                        names.any { it == "androidmanifest.xml" } && names.any { it == "classes.dex" } -> AttKind.APK
                        names.any { it.startsWith("word/") } -> AttKind.WORD
                        names.any { it.startsWith("xl/") } -> AttKind.SHEET
                        names.any { it.startsWith("ppt/") } -> AttKind.SLIDE
                        else -> AttKind.ARCHIVE
                    }
                }
            }.getOrDefault(AttKind.ARCHIVE)
        }
        // 其他压缩包
        if (u(0) == 0x52 && u(1) == 0x61 && u(2) == 0x72 && u(3) == 0x21) return@outer AttKind.ARCHIVE
        if (u(0) == 0x37 && u(1) == 0x7A && u(2) == 0xBC && u(3) == 0xAF) return@outer AttKind.ARCHIVE
        if (u(0) == 0x1F && u(1) == 0x8B) return@outer AttKind.ARCHIVE
        if (u(0) == 0x42 && u(1) == 0x5A && u(2) == 0x68) return@outer AttKind.ARCHIVE
        if (u(0) == 0xFD && u(1) == 0x37 && u(2) == 0x7A && u(3) == 0x58) return@outer AttKind.ARCHIVE
        // 音频
        if (u(0) == 0x49 && u(1) == 0x44 && u(2) == 0x33) return@outer AttKind.AUDIO
        if (u(0) == 0x4F && u(1) == 0x67 && u(2) == 0x67 && u(3) == 0x53) return@outer AttKind.AUDIO
        if (u(0) == 0x66 && u(1) == 0x4C && u(2) == 0x61 && u(3) == 0x43) return@outer AttKind.AUDIO
        if (u(0) == 0x52 && u(1) == 0x49 && u(2) == 0x46 && u(3) == 0x46 &&
            n >= 12 && u(8) == 0x57 && u(9) == 0x41 && u(10) == 0x56 && u(11) == 0x45) return@outer AttKind.AUDIO
        if (u(0) == 0xFF && (u(1) == 0xFB || u(1) == 0xF3 || u(1) == 0xF2)) return@outer AttKind.AUDIO
        // ISO BMFF(ftyp)：m4a/m4b/f4a 是音频，其余按视频；带 heic/heif 的当图片
        if (n >= 12 && u(4) == 0x66 && u(5) == 0x74 && u(6) == 0x79 && u(7) == 0x70) {
            val brand = String(head, 8, 4, Charsets.US_ASCII).lowercase(Locale.US)
            return@outer when {
                brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif") -> AttKind.IMAGE
                brand in setOf("m4a ", "m4b ", "f4a ", "mp4a") -> AttKind.AUDIO
                brand in setOf("qt  ", "isom", "mp42", "mp41", "3gp4", "3gp5", "3g2a", "m4v ") -> AttKind.VIDEO
                else -> AttKind.VIDEO
            }
        }
        null
    }.getOrNull()
    if (kind != null) sniffCache[key] = kind
    // 缓存别无限长：附件库翻很多页时清掉旧键，避免常驻内存
    if (sniffCache.size > 600) sniffCache.clear()
    return kind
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

/** 已下载 APK 的真实应用图标；读不到就回退系统默认安卓图标。 */
@Composable
fun ApkIcon(path: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var bmp by remember(path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path) {
        bmp = if (path.isBlank()) null else withContext(Dispatchers.IO) { loadApkIcon(ctx, path) }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bmp != null) Image(
            bitmap = bmp!!.asImageBitmap(), contentDescription = "应用图标",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit
        ) else Icon(Icons.Default.Android, null, tint = AttKind.APK.let { attTint(it) }, modifier = Modifier.fillMaxSize(0.62f))
    }
}

private fun loadApkIcon(ctx: Context, path: String): Bitmap? = runCatching {
    val pm = ctx.packageManager
    @Suppress("DEPRECATION")
    val info = pm.getPackageArchiveInfo(path, PackageManager.GET_ACTIVITIES) ?: return@runCatching null
    val app = info.applicationInfo ?: return@runCatching null
    app.sourceDir = path
    app.publicSourceDir = path
    drawableToBitmap(pm.getApplicationIcon(app))
}.getOrNull()

private fun drawableToBitmap(d: Drawable): Bitmap {
    if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
    val w = d.intrinsicWidth.takeIf { it > 0 } ?: 96
    val h = d.intrinsicHeight.takeIf { it > 0 } ?: 96
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    d.setBounds(0, 0, w, h)
    d.draw(canvas)
    return bmp
}

/** 音频内嵌封面（ID3 APIC / MP4 covr / FLAC picture）；没有封面时显示默认音轨图标。 */
@Composable
fun AudioCover(path: String, modifier: Modifier = Modifier) {
    var bmp by remember(path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path) {
        bmp = if (path.isBlank()) null else withContext(Dispatchers.IO) { loadAudioCover(path) }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bmp != null) Image(
            bitmap = bmp!!.asImageBitmap(), contentDescription = "音频封面",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
        ) else Icon(Icons.Default.GraphicEq, null, tint = Amber, modifier = Modifier.fillMaxSize(0.55f))
    }
}

private fun loadAudioCover(path: String): Bitmap? = runCatching {
    val mmr = android.media.MediaMetadataRetriever()
    try {
        mmr.setDataSource(path)
        val bytes = mmr.embeddedPicture ?: return@runCatching null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } finally { runCatching { mmr.release() } }
}.getOrNull()

/** 音频预览的统一视觉：优先显示内嵌封面；没有封面再用深色渐变 + 音轨图标 + 文件名。 */
@Composable
fun AudioArtwork(path: String, name: String, modifier: Modifier = Modifier) {
    var bmp by remember(path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path) {
        bmp = if (path.isBlank()) null else withContext(Dispatchers.IO) { loadAudioCover(path) }
    }
    Box(
        modifier.clip(RoundedCornerShape(16.dp))
            .background(androidx.compose.ui.graphics.Brush.linearGradient(
                listOf(Color(0xFF1B2230), Color(0xFF2A2018), Color(0xFF141821))
            )),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(bitmap = bmp!!.asImageBitmap(), contentDescription = "音频封面",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f))
            )))
            Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                Text(name, color = Color.White, fontSize = 13.sp, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("音频 · 可直接播放", color = Color.White.copy(alpha = 0.75f), fontSize = 10.5.sp)
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.GraphicEq, null, tint = Amber, modifier = Modifier.size(42.dp))
                Text(name, color = Cream, fontSize = 12.sp, maxLines = 2,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
                Text("音频 · 可直接播放", color = CreamDim, fontSize = 10.5.sp)
            }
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
                    val pages = java.util.Collections.list(z.entries()).filter { it.name.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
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

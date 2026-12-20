package com.rogan.cloudmail.mail

import android.content.Context
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.AttInfo
import java.io.File

/**
 * 清理「写邮件」留下的孤儿附件副本。
 *
 * 正常路径由 ComposeScreen 的“本页新建副本清单”处理；但进程在自动保存前被杀、
 * 分享目标页还没打开就被系统回收时，内存清单会一起消失，文件就永久留在 filesDir。
 * 这里在每次进程启动后做一次兜底：
 *  - 只碰 filesDir 下 share_/img_/file_/cam_/vid_/rec_ 前缀的临时副本；
 *  - 只删 7 天以上、且没有被任何邮件/草稿 attachmentsJson 引用的文件；
 *  - canonicalPath 校验必须在私有目录内，绝不碰用户外部文件。
 */
object TempAttachmentCleaner {
    private val PREFIXES = listOf("share_", "img_", "file_", "cam_", "vid_", "rec_")
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    suspend fun clean(ctx: Context) {
        val db = AppDatabase.get(ctx)
        val referenced = HashSet<String>()
        runCatching { db.messages().attachmentJsonAll() }.getOrDefault(emptyList()).forEach { json ->
            runCatching { AttInfo.fromJson(json) }.getOrDefault(emptyList()).forEach { a ->
                if (a.path.isNotBlank()) runCatching { referenced.add(File(a.path).canonicalPath) }
            }
        }
        runCatching { db.outbox().attachmentJsonAll() }.getOrDefault(emptyList()).forEach { json ->
            runCatching { AttInfo.fromJson(json) }.getOrDefault(emptyList()).forEach { a ->
                if (a.path.isNotBlank()) runCatching { referenced.add(File(a.path).canonicalPath) }
            }
        }
        val root = runCatching { ctx.filesDir.canonicalFile }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        runCatching {
            root.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                if (PREFIXES.none { f.name.startsWith(it) }) return@forEach
                if (now - f.lastModified() < MAX_AGE_MS) return@forEach
                val p = runCatching { f.canonicalPath }.getOrNull() ?: return@forEach
                if (!p.startsWith(root.path + File.separator)) return@forEach
                if (!referenced.contains(p)) runCatching { f.delete() }
            }
        }
    }
}

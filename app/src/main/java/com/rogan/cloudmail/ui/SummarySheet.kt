package com.rogan.cloudmail.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogan.cloudmail.data.MailMessage
import com.rogan.cloudmail.data.Prefs
import com.rogan.cloudmail.mail.SummaryEngine
import java.util.Locale

private data class VoicePreset(val name: String, val pitch: Float, val rate: Float)

/**
 * 一键总结：底部抽屉，不挤压正文。
 * 朗读用系统 TTS，默认自动读；提供低沉/自然/明亮/温柔四种音色参数，可随时停止/重读。
 * 摘要完全本地抽取，不把邮件内容上传到任何服务器。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummarySheet(m: MailMessage, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var regen by remember { mutableIntStateOf(0) }
    var style by remember { mutableStateOf("标准") }
    var chat by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    var autoRead by remember { mutableStateOf(Prefs.getBool("summary_tts", true)) }
    var voiceIdx by remember { mutableIntStateOf(Prefs.getInt("summary_voice", 1).coerceIn(0, 3)) }
    val voices = remember {
        listOf(
            VoicePreset("低沉男声", 0.78f, 0.95f),
            VoicePreset("自然", 1.0f, 1.0f),
            VoicePreset("明亮女声", 1.22f, 1.02f),
            VoicePreset("温柔", 1.1f, 0.88f)
        )
    }
    // 全文摘要里有多趟正则 + 分句打分，大邮件在主线程同步跑会冻结 UI 几百毫秒到秒级；
    // 改成后台计算，计算期间先显示占位（BUG-14）
    val resultState = androidx.compose.runtime.produceState(
        initialValue = SummaryEngine.Result("正在总结…", emptyList()),
        m.id, m.bodyHtml, m.subject, style, regen
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        // 已读回执的正文是一堆 RFC 822 头（Reporting-UA/Final-Recipient/Original-Message-ID），
        // 抽取式摘要会把这些英文头当正文。先识别 MDN，直接给中文结论。
        if (isMdnMail(m)) {
            val who = mdnRecipient(m).ifBlank { "对方" }
            SummaryEngine.Result(
                "这是一封已读回执：\n• $who 已阅读你发送的邮件\n• 具体阅读时间见邮件详情里的回执卡。",
                emptyList()
            )
        } else SummaryEngine.summarize(m.subject, m.bodyHtml, style, regen)
        }
    }
    val result = resultState.value
    var ttsReady by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    val audioManager = remember {
        ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    }
    val tts = remember {
        TextToSpeech(ctx) { ok -> ttsReady = ok == TextToSpeech.SUCCESS }
    }
    val focusListener = remember {
        android.media.AudioManager.OnAudioFocusChangeListener { change ->
            if (change == android.media.AudioManager.AUDIOFOCUS_LOSS ||
                change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                runCatching { tts.stop() }
                speaking = false
            }
        }
    }
    fun releaseFocus() { runCatching { audioManager?.abandonAudioFocus(focusListener) } }
    DisposableEffect(tts) {
        onDispose { runCatching { tts.stop() }; runCatching { tts.shutdown() } }
    }
    LaunchedEffect(ttsReady) {
        if (ttsReady) {
            runCatching { tts.language = Locale.CHINA }
            runCatching { tts.setSpeechRate(voices[voiceIdx].rate); tts.setPitch(voices[voiceIdx].pitch) }
            tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { speaking = true }
                override fun onDone(utteranceId: String?) { speaking = false; releaseFocus() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { speaking = false; releaseFocus() }
                override fun onError(utteranceId: String?, errorCode: Int) { speaking = false; releaseFocus() }
            })
        }
    }
    fun speak() {
        if (!ttsReady) { hint = "系统语音还没准备好，请稍后再试"; return }
        if (runCatching { tts.isLanguageAvailable(Locale.CHINA) }.getOrDefault(-2) < 0) {
            hint = "手机没有安装中文语音包，可在系统「文字转语音」里安装后再试"; return
        }
        val v = voices[voiceIdx]
        runCatching {
            tts.setSpeechRate(v.rate); tts.setPitch(v.pitch)
            tts.stop()
            // 和音乐共存要申请焦点；不申请就会外放盖住正在放的音乐（BUG-21）
            runCatching {
                audioManager?.requestAudioFocus(focusListener,
                    android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
            // speak 返回值必须看：引擎拒绝时按钮显示「停止」却一点声音都没有
            val r = tts.speak(result.text, TextToSpeech.QUEUE_FLUSH, null, "summary")
            if (r == TextToSpeech.SUCCESS) speaking = true
            else { speaking = false; releaseFocus(); hint = "朗读失败：系统语音引擎没有接受这段文本" }
        }.onFailure { hint = "朗读失败：${it.message}"; releaseFocus() }
    }
    // 默认朗读：每次摘要变化自动读一遍；用户关了只对本次生效，下次仍按默认设置
    LaunchedEffect(result.text, ttsReady, autoRead) {
        if (result.text == "正在总结…") return@LaunchedEffect
        if (ttsReady && autoRead) speak()
    }

    // 切后台/锁屏就停：抽屉不会因离开页面销毁，TTS 会一直念下去（BUG-21）
    val sheetLife = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(sheetLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                runCatching { tts.stop() }; speaking = false; releaseFocus()
            }
        }
        sheetLife.lifecycle.addObserver(obs)
        onDispose { sheetLife.lifecycle.removeObserver(obs) }
    }
    ModalBottomSheet(onDismissRequest = { runCatching { tts.stop() }; speaking = false; releaseFocus(); onDismiss() }, containerColor = InkRaised,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, tint = Amber, modifier = Modifier.size(20.dp))
                Text("一键总结", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Cream,
                    modifier = Modifier.padding(start = 8.dp))
                Spacer(Modifier.weight(1f))
                Text("本地生成 · 不上传", fontSize = 10.5.sp, color = CreamDim)
            }
            Text(m.subject.ifBlank { "(无主题)" }, fontSize = 12.sp, color = CreamDim,
                maxLines = 1, modifier = Modifier.padding(top = 4.dp))
            Column(Modifier.fillMaxWidth().heightIn(max = 330.dp).verticalScroll(rememberScrollState())
                .padding(vertical = 12.dp)
                .clip(RoundedCornerShape(14.dp)).background(InkSurface)
                .padding(14.dp)) {
                SelectionContainer {
                    Text(result.text, color = Cream, fontSize = 14.sp, lineHeight = 23.sp)
                }
            }
            // 风格快捷调整：不弹键盘也能“再短一点/详细点/换个语气”
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("简短", "标准", "详细", "正式", "幽默").forEach { s ->
                    val sel = (s == "简短" && style.contains("短")) || style == s
                    Text(s, fontSize = 11.5.sp, color = if (sel) Ink else CreamDim,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp))
                            .background(if (sel) Amber else Color(0xFF2B303C))
                            .clickable { style = s; hint = null }
                            .padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
            // 对话式调整：识别关键词改风格；不是联网大模型，但常用要求都能立刻生效
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                OutlinedTextField(value = chat, onValueChange = { chat = it },
                    placeholder = { Text("跟它说：再短一点 / 幽默点 / 详细点", fontSize = 12.sp) },
                    singleLine = true, modifier = Modifier.weight(1f), textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp))
                IconButton(onClick = {
                    val t = chat.trim()
                    if (t.isBlank()) return@IconButton
                    style = when {
                        t.contains("短") || t.contains("简") -> "简短"
                        t.contains("详细") || t.contains("完整") || t.contains("长") -> "详细"
                        t.contains("幽默") || t.contains("轻松") || t.contains("搞笑") -> "幽默"
                        t.contains("正式") || t.contains("严肃") -> "正式"
                        else -> "标准"
                    }
                    hint = "已按「$t」重新生成"
                    chat = ""
                }) { Icon(Icons.Default.Send, "发送要求", tint = Amber) }
            }
            hint?.let { Text(it, color = Amber, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)) }

            // 声音选择与朗读控制
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                Icon(Icons.Default.RecordVoiceOver, null, tint = CreamDim, modifier = Modifier.size(17.dp))
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    voices.forEachIndexed { i, v ->
                        Text(v.name, fontSize = 10.5.sp, color = if (i == voiceIdx) Ink else CreamDim,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
                            modifier = Modifier.clip(RoundedCornerShape(16.dp))
                                .background(if (i == voiceIdx) Amber else Color(0xFF2B303C))
                                .clickable { voiceIdx = i; Prefs.setInt("summary_voice", i); hint = "音色：${v.name}" }
                                .padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Text("默认朗读", fontSize = 11.5.sp, color = CreamDim)
                Switch(checked = autoRead, onCheckedChange = {
                    autoRead = it; Prefs.setBool("summary_tts", it)
                    if (!it) { runCatching { tts.stop() }; speaking = false }
                }, modifier = Modifier.padding(start = 4.dp).height(28.dp))
                Spacer(Modifier.weight(1f))
                Text(if (speaking) "停止" else "朗读", fontSize = 12.sp, color = Amber,
                    modifier = Modifier.clickable {
                        if (speaking) { runCatching { tts.stop() }; speaking = false } else speak()
                    }.padding(horizontal = 8.dp, vertical = 4.dp))
                Text("重新生成", fontSize = 12.sp, color = Amber,
                    modifier = Modifier.clickable { regen++ }.padding(horizontal = 8.dp, vertical = 4.dp))
                Text("复制", fontSize = 12.sp, color = Amber,
                    modifier = Modifier.clickable {
                        runCatching {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("邮件摘要", result.text))
                            hint = "摘要已复制"
                        }
                    }.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
    }
}

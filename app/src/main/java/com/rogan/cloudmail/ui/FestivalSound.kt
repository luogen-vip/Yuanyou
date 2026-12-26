package com.rogan.cloudmail.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 节日彩蛋音效：不打包音频文件，按节日现场合成一小段（钟、鼓、铃、烟花），
 * 这样 APK 不会因为几段音效变大，也不会有版权素材问题。
 */
object FestivalSound {
    private const val RATE = 22050
    @Volatile private var track: AudioTrack? = null
    @Volatile private var generation = 0

    /** 返回本次播放的编号：关弹窗时只停“自己这一次”，避免连开两个节日把新声音掐掉 */
    fun play(tag: String): Int {
        val gen = ++generation
        stop()
        val pcm = runCatching { render(tag) }.getOrNull() ?: return gen
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
        }.getOrNull() ?: return gen
        // 重试出来的 t2 以前既没记进 track、失败时也不会释放：声音放完/user 退出后
        // AudioTrack 一直占着音频硬件，连响几次后新音效就出不来了（BUG-55）
        var active: AudioTrack? = t
        val ok = runCatching {
            active?.write(pcm, 0, pcm.size)
            active?.setVolume(1.0f)
            active?.play()
            if (active?.playState == AudioTrack.PLAYSTATE_PLAYING) return@runCatching true
            // 某些机型首次创建 AudioTrack 会失败，释放后重试一次
            runCatching { active?.release() }
            active = null
            val t2 = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2).build()
            active = t2
            t2.write(pcm, 0, pcm.size); t2.setVolume(1.0f); t2.play()
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { active?.release() }
            return gen
        }
        track = active
        return gen
    }

    fun stopIf(gen: Int) {
        if (gen == generation) stop()
    }

    fun stop() {
        val t = track ?: return
        track = null
        runCatching { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop() }
        runCatching { t.release() }
    }

    // 音高用 MIDI 编号，A4=69
    private fun hz(midi: Int) = 440.0 * Math.pow(2.0, (midi - 69) / 12.0)

    private class Note(val midi: Int, val start: Double, val dur: Double, val vol: Double, val bell: Double)

    private fun notesFor(tag: String): List<Note> {
        return when (tag) {
            // 春节：锣 + 上行五声 + 零星鞭炮
            "spring" -> listOf(
                Note(48, 0.00, 1.6, 0.9, 0.1),
                Note(60, 0.05, 0.5, 0.5, 0.7), Note(62, 0.22, 0.5, 0.5, 0.7),
                Note(64, 0.39, 0.5, 0.5, 0.7), Note(67, 0.56, 0.6, 0.55, 0.7),
                Note(72, 0.78, 1.4, 0.6, 0.8),
                Note(55, 1.7, 0.9, 0.55, 0.2), Note(60, 2.1, 1.8, 0.5, 0.8)
            )
            // 元旦：明亮的号角式上行
            "newyear" -> listOf(
                Note(60, 0.0, 0.35, 0.55, 0.5), Note(64, 0.22, 0.35, 0.55, 0.5),
                Note(67, 0.44, 0.35, 0.6, 0.5), Note(72, 0.66, 0.9, 0.65, 0.6),
                Note(67, 1.4, 0.3, 0.5, 0.4), Note(72, 1.62, 1.6, 0.6, 0.7),
                Note(48, 0.0, 1.2, 0.5, 0.05)
            )
            // 中秋：低音锣 + 钟琴下行，安静但保证手机外放能听见
            "midautumn" -> listOf(
                Note(48, 0.0, 2.6, 0.7, 0.05),
                Note(76, 0.0, 1.0, 0.8, 0.9), Note(72, 0.5, 1.0, 0.75, 0.9),
                Note(69, 1.0, 1.4, 0.75, 0.9), Note(64, 1.9, 2.0, 0.7, 0.95),
                Note(60, 2.6, 1.2, 0.5, 0.9)
            )
            // 元宵：灯笼市的轻快小调
            "lantern" -> listOf(
                Note(67, 0.0, 0.5, 0.65, 0.7), Note(69, 0.3, 0.5, 0.65, 0.7),
                Note(72, 0.6, 1.2, 0.7, 0.8), Note(69, 1.5, 0.4, 0.6, 0.7),
                Note(67, 1.9, 1.4, 0.65, 0.8), Note(60, 0.0, 1.4, 0.4, 0.1)
            )
            // 情人节：柔和的琶音（七夕走下面自己的竖琴分支）
            "valentine" -> listOf(
                Note(72, 0.0, 0.9, 0.65, 0.95), Note(76, 0.2, 0.9, 0.65, 0.95),
                Note(79, 0.4, 1.1, 0.65, 0.95), Note(84, 0.6, 1.8, 0.7, 0.95),
                Note(79, 1.7, 1.0, 0.55, 0.95), Note(76, 2.3, 1.4, 0.55, 0.95)
            )
            // 妇女节 / 教师节：温暖明亮的上行
            "women", "teacher" -> listOf(
                Note(64, 0.0, 0.6, 0.6, 0.8), Note(67, 0.35, 0.6, 0.6, 0.8),
                Note(72, 0.7, 1.4, 0.65, 0.85), Note(71, 1.6, 0.5, 0.55, 0.8),
                Note(72, 2.0, 1.6, 0.6, 0.9)
            )
            // 清明 / 重阳：低沉安静
            "qingming", "chongyang" -> listOf(
                Note(48, 0.0, 2.4, 0.55, 0.05),
                Note(64, 0.0, 1.4, 0.6, 0.85), Note(62, 0.8, 1.4, 0.6, 0.85),
                Note(60, 1.6, 2.2, 0.55, 0.9), Note(55, 2.8, 1.2, 0.4, 0.1)
            )
            // 劳动节 / 国庆：鼓号进行曲
            "labor", "national" -> listOf(
                Note(40, 0.0, 0.35, 0.8, 0.02), Note(40, 0.45, 0.35, 0.75, 0.02),
                Note(64, 0.0, 0.5, 0.7, 0.5), Note(67, 0.5, 0.5, 0.7, 0.5),
                Note(72, 1.0, 0.8, 0.75, 0.55), Note(67, 1.9, 0.5, 0.65, 0.5),
                Note(72, 2.4, 1.4, 0.7, 0.6), Note(40, 2.4, 0.5, 0.8, 0.02)
            )
            // 儿童节：跳跃的高音
            "children" -> listOf(
                Note(76, 0.0, 0.3, 0.6, 0.9), Note(79, 0.2, 0.3, 0.6, 0.9),
                Note(84, 0.4, 0.5, 0.65, 0.9), Note(79, 0.9, 0.3, 0.6, 0.9),
                Note(84, 1.2, 0.8, 0.65, 0.9), Note(72, 0.0, 0.8, 0.4, 0.8)
            )
            // 端午：鼓点 + 低音号子
            "dragon" -> listOf(
                Note(40, 0.0, 0.35, 0.9, 0.02), Note(40, 0.42, 0.25, 0.8, 0.02),
                Note(40, 0.72, 0.5, 0.85, 0.02), Note(43, 1.3, 0.4, 0.7, 0.05),
                Note(45, 1.8, 0.9, 0.7, 0.1), Note(40, 2.6, 0.6, 0.8, 0.02)
            )
            // 七夕：竖琴琶音
            "qixi" -> listOf(
                Note(72, 0.0, 0.8, 0.4, 0.95), Note(76, 0.18, 0.8, 0.4, 0.95),
                Note(79, 0.36, 1.0, 0.4, 0.95), Note(84, 0.54, 1.6, 0.45, 0.95),
                Note(79, 1.5, 0.9, 0.35, 0.95), Note(76, 2.1, 1.4, 0.35, 0.95)
            )
            // 圣诞：雪橇铃 + 轻快旋律
            "christmas" -> listOf(
                Note(72, 0.0, 0.35, 0.55, 0.85), Note(72, 0.35, 0.35, 0.5, 0.85),
                Note(72, 0.7, 0.6, 0.55, 0.85), Note(72, 1.3, 0.35, 0.5, 0.85),
                Note(72, 1.65, 0.35, 0.5, 0.85), Note(72, 2.0, 0.7, 0.55, 0.85),
                Note(67, 2.7, 1.4, 0.55, 0.7)
            )
            else -> listOf(
                Note(64, 0.0, 0.5, 0.45, 0.8), Note(67, 0.25, 0.5, 0.45, 0.8),
                Note(72, 0.5, 1.4, 0.5, 0.9)
            )
        }
    }

    private fun render(tag: String): ShortArray {
        val total = (when (tag) {
            "spring", "midautumn", "christmas", "qingming", "chongyang" -> 4.2
            "newyear" -> 3.6
            "dragon" -> 3.4
            else -> 3.8
        } * RATE).toInt()
        val buf = DoubleArray(total)
        val rnd = Random(tag.hashCode())
        notesFor(tag).forEach { n ->
            val f = hz(n.midi)
            val start = (n.start * RATE).toInt().coerceIn(0, total - 1)
            val len = (n.dur * RATE).toInt().coerceAtMost(total - start)
            for (i in 0 until len) {
                val tt = i.toDouble() / RATE
                val env = exp(-tt * (2.2 + (1 - n.bell) * 2.5))
                val base = sin(2 * PI * f * tt)
                // bell 越大越像钟/铃（高次泛音多、衰减快），越小越像鼓/号（低次泛音）
                val harm = base +
                    0.45 * n.bell * sin(2 * PI * f * 2 * tt) +
                    0.28 * n.bell * sin(2 * PI * f * 3.01 * tt) +
                    0.18 * (1 - n.bell) * sin(2 * PI * f * 0.5 * tt)
                val attack = if (i < 220) i / 220.0 else 1.0
                buf[start + i] += harm * env * n.vol * attack
            }
        }
        // 爆竹：只在春节/元旦撒几簇噪声，短促、靠后，不刺耳
        if (tag == "spring" || tag == "newyear") {
            repeat(7) { k ->
                val at = ((1.2 + rnd.nextDouble() * 2.6) * RATE).toInt().coerceIn(0, total - 1)
                val len = (0.09 * RATE).toInt().coerceAtMost(total - at)
                for (i in 0 until len) {
                    val env = exp(-i.toDouble() / RATE * 45.0)
                    buf[at + i] += (rnd.nextDouble() * 2 - 1) * env * 0.22
                }
            }
        }
        var peak = 0.0
        for (v in buf) { val a = kotlin.math.abs(v); if (a > peak) peak = a }
        val gain = if (peak > 0.85) 0.85 / peak else 1.0
        val out = ShortArray(total)
        for (i in 0 until total) out[i] = (buf[i] * gain * 30000).coerceIn(-30000.0, 30000.0).toInt().toShort()
        return out
    }
}

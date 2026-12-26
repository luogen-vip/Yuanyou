package com.rogan.cloudmail

import androidx.activity.ComponentActivity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.rogan.cloudmail.ui.ComposeSeedBridge
import com.rogan.cloudmail.ui.SharedIntake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 系统入口的“门厅”，本身没有界面（透明、闪一下就进主界面）。
 *
 * 单独做一个 Activity 的唯一原因：分享面板和选中文字菜单里显示的是 Activity 的 label，
 * 以前挂在 MainActivity 上只能显示「缘由」，别人看不出这是干什么的。现在 label 写成
 * 「用缘由写邮件」，微信、浏览器、系统笔记里长按分享/选字，一眼就知道点它是来写信的。
 *
 * 收到内容 → 解析成写邮件页的初始内容 → 起主界面 → 自己结束。
 */
class ShareEntryActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent?.let { Intent(it) }
        // 不能用 lifecycleScope：复制几十 MB 附件时用户一按返回/旋屏，Activity 一销毁协程就被取消，
        // 分享内容既不进写邮件页也没有任何提示，用户以为分享成功（BUG-43）。
        // 这里改成进程级协程，复制完一定把结果交给主界面；只是 toast/跳转回主线程。
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            val seed = runCatching { SharedIntake.parse(applicationContext, incoming) }.getOrNull()
            if (seed == null) {
                // 解析失败不能继续带 EXTRA_OPEN_COMPOSE：否则用户看到的是空白写信页，
                // 以为分享内容丢了，也不知道原因。直接提示后退出。
                // 但要区分「真没读懂」和「文件太大被跳过」：后者原因必须如实讲（BUG-09）
                val skipNote = com.rogan.cloudmail.ui.SharedIntake.copySkipNote
                com.rogan.cloudmail.ui.SharedIntake.copySkipNote = null
                withContext(Dispatchers.Main) {
                    runCatching {
                        Toast.makeText(applicationContext,
                            skipNote ?: "没读懂要分享的内容，请回到原应用重新选择文字或文件",
                            Toast.LENGTH_LONG).show()
                    }
                    runCatching { finish(); overridePendingTransition(0, 0) }
                }
                return@launch
            }
            ComposeSeedBridge.push(seed)
            withContext(Dispatchers.Main) {
                val next = Intent(applicationContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(MainActivity.EXTRA_OPEN_COMPOSE, true)
                }
                runCatching { startActivity(next) }
                runCatching { finish(); overridePendingTransition(0, 0) }
            }
        }
    }
}

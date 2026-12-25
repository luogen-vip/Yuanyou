package com.rogan.cloudmail

import androidx.activity.ComponentActivity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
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
        lifecycleScope.launch {
            val seed = withContext(Dispatchers.IO) {
                runCatching { SharedIntake.parse(this@ShareEntryActivity, incoming) }.getOrNull()
            }
            if (seed == null) {
                // 解析失败不能继续带 EXTRA_OPEN_COMPOSE：否则用户看到的是空白写信页，
                // 以为分享内容丢了，也不知道原因。直接提示后退出。
                // 但要区分「真没读懂」和「文件太大被跳过」：后者原因必须如实讲（BUG-09）
                val skipNote = com.rogan.cloudmail.ui.SharedIntake.copySkipNote
                com.rogan.cloudmail.ui.SharedIntake.copySkipNote = null
                Toast.makeText(this@ShareEntryActivity,
                    skipNote ?: "没读懂要分享的内容，请回到原应用重新选择文字或文件",
                    Toast.LENGTH_LONG).show()
                finish()
                overridePendingTransition(0, 0)
                return@launch
            }
            ComposeSeedBridge.push(seed)
            val next = Intent(this@ShareEntryActivity, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(MainActivity.EXTRA_OPEN_COMPOSE, true)
            }
            runCatching { startActivity(next) }
            finish()
            overridePendingTransition(0, 0)
        }
    }
}

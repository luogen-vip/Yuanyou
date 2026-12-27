package com.rogan.cloudmail.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 对外入口：其它 App 通过自定义 signature 权限调用缘由完成一件事，缘由弹窗让用户确认。
 *
 * 调用方式（对方 App 需与缘由同签名，或由用户手动确认）：
 *   adb / 代码：
 *   Intent("com.rogan.yuanyou.action.SEND_SMS")
 *       .setClassName("com.rogan.yuanyou", "com.rogan.cloudmail.ui.ApiEntryActivity")
 *       .putExtra("address", "10086").putExtra("body", "你好")
 *
 * 支持 action：
 *   SEND_SMS  —— address / body
 *   DIAL      —— number
 *   REMINDER  —— title / minutes（多少分钟后提醒）
 *   COMPOSE_MAIL —— to / subject / body（跳到缘由写信页）
 */
class ApiEntryActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action.orEmpty()
        val address = intent?.getStringExtra("address").orEmpty()
        val body = intent?.getStringExtra("body").orEmpty()
        val number = intent?.getStringExtra("number").orEmpty()
        val title = intent?.getStringExtra("title").orEmpty()
        val minutes = intent?.getIntExtra("minutes", 10) ?: 10
        val to = intent?.getStringExtra("to").orEmpty()
        val subject = intent?.getStringExtra("subject").orEmpty()

        setContent {
            var done by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { finish() },
                containerColor = InkSurface,
                title = {
                    Text(
                        when {
                            action.endsWith("SEND_SMS") -> "其它应用请求代发短信"
                            action.endsWith("DIAL") -> "其它应用请求拨号"
                            action.endsWith("REMINDER") -> "其它应用请求新建提醒"
                            action.endsWith("COMPOSE_MAIL") -> "其它应用请求写邮件"
                            else -> "其它应用调用缘由"
                        },
                        color = Cream, fontSize = 15.sp
                    )
                },
                text = {
                    Column {
                        val detail = when {
                            action.endsWith("SEND_SMS") -> "发给：$address\n内容：$body"
                            action.endsWith("DIAL") -> "号码：$number"
                            action.endsWith("REMINDER") -> "标题：$title\n$minutes 分钟后"
                            action.endsWith("COMPOSE_MAIL") -> "收件人：$to\n主题：$subject"
                            else -> "未知请求：$action"
                        }
                        Text(detail, color = CreamDim, fontSize = 12.sp)
                        Spacer(androidx.compose.ui.Modifier.height(8.dp))
                        Text("确认后由缘由执行，取消则什么也不会发生。", color = CreamDim, fontSize = 11.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (done) return@TextButton
                        done = true
                        runCatching {
                            when {
                                action.endsWith("SEND_SMS") -> {
                                    if (sendSms(this@ApiEntryActivity, address, body))
                                        Toast.makeText(this@ApiEntryActivity, "短信已发出", Toast.LENGTH_SHORT).show()
                                    else Toast.makeText(this@ApiEntryActivity, "发送失败（权限或信号）", Toast.LENGTH_SHORT).show()
                                }
                                action.endsWith("DIAL") -> callNumber(this@ApiEntryActivity, number)
                                action.endsWith("REMINDER") -> {
                                    val start = System.currentTimeMillis() + minutes * 60_000L
                                    val err = createCalendarEvent(
                                        this@ApiEntryActivity, title.ifBlank { "提醒" }, "",
                                        start, 30, 0, 0, 0, false
                                    )
                                    if (err.isNotBlank()) Toast.makeText(this@ApiEntryActivity, err, Toast.LENGTH_LONG).show()
                                }
                                action.endsWith("COMPOSE_MAIL") -> {
                                    val i = Intent(this@ApiEntryActivity, Class.forName("com.rogan.cloudmail.MainActivity"))
                                    i.putExtra("composeTo", to)
                                    i.putExtra("composeSubject", subject)
                                    i.putExtra("composeBody", body)
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(i)
                                }
                            }
                        }.onFailure { Toast.makeText(this@ApiEntryActivity, it.message ?: "执行失败", Toast.LENGTH_SHORT).show() }
                        finish()
                    }) { Text("确认执行", color = Amber) }
                },
                dismissButton = { TextButton(onClick = { finish() }) { Text("取消", color = CreamDim) } }
            )
        }
    }
}

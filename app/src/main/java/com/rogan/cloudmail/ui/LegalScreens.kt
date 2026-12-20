package com.rogan.cloudmail.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController

/**
 * 用户协议 / 隐私政策 / 权限说明。
 * 内容按「缘由」真实行为写：邮件直连你自己的邮箱服务器、本地保存、没有第三方统计 SDK。
 */
@Composable
fun LegalScreen(nav: NavHostController, kind: String) {
    val (title, updated) = when (kind) {
        "privacy" -> "隐私政策" to "2026 年 12 月 18 日"
        "permissions" -> "权限使用说明" to "2026 年 12 月 18 日"
        else -> "用户协议" to "2026 年 12 月 18 日"
    }
    Scaffold(topBar = { YyTopBar(title, subtitle = "更新日期：$updated", onBack = { nav.safeBack() }) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            YyCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("缘由（Yuanyou）", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Cream)
                    Text(
                        "一个直接连接你自己邮箱的客户端，不经过缘由的服务器中转。", fontSize = 12.sp,
                        color = CreamDim, lineHeight = 19.sp
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            val blocks: List<Pair<String, String>> = when (kind) {
                "privacy" -> privacyBlocks()
                "permissions" -> permissionBlocks()
                else -> termsBlocks()
            }
            blocks.forEach { (h, b) ->
                Text(
                    h, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = Amber,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
                )
                Text(b, fontSize = 12.5.sp, color = Cream.copy(alpha = 0.86f), lineHeight = 21.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "如对本协议或隐私政策有疑问，可在「设置 → 关于」查看版本信息，或通过项目主页反馈。",
                fontSize = 11.sp, color = CreamDim, lineHeight = 18.sp
            )
            Spacer(Modifier.height(30.dp))
        }
    }
}

private fun termsBlocks(): List<Pair<String, String>> = listOf(
    "一、服务内容" to "缘由是一款本地邮件客户端。你使用自己的邮箱账号（QQ、163、139、Outlook、Gmail 或自定义 IMAP/SMTP 服务器）登录，缘由通过标准 IMAP/SMTP 协议直接与你的邮件服务商通信，完成收信、发信、草稿、附件、标签等操作。缘由不提供邮箱托管服务，也不代你保存邮件副本到自有服务器。",
    "二、账号与安全" to "你的邮箱密码/授权码仅保存在本机应用私有目录，用于登录邮件服务器；开启应用锁后，进入缘由需要验证你设置的数字或图案密码。请妥善保管设备与密码。忘记应用锁密码只能清除应用数据后重新登录邮箱，本地未同步的草稿会丢失，建议定期导出备份。",
    "三、使用规范" to "你不得利用本应用发送垃圾邮件、诈骗、侵权、违法或骚扰内容，不得冒用他人身份。因违反邮箱服务商规则导致的封号、限流，由你自行承担。撤回、已读回执等功能受邮件协议限制，跨服务商无法保证生效。",
    "四、数据与备份" to "邮件、联系人、标签、草稿保存在本机数据库；删除账号会清理该账号在本机的邮件、附件、草稿与标签关联，但不会删除服务器上的邮件。你可以随时在「设置 → 数据备份」导出或导入备份文件。换机、卸载、清除数据前请自行备份。",
    "五、免责声明" to "邮件内容来自第三方，缘由不对其真实性、合法性负责。定时发送、后台收信依赖系统调度与网络，手机长期关机、强制停止应用、卸载应用或系统限制后台时不保证按时执行。因不可抗力、服务商策略变化或网络故障造成的损失，缘由不承担赔偿责任。",
    "六、智能功能与验证码" to "验证码/授权码识别、退订、日程/物流识别、优先邮件、附件库与一键总结都是本地辅助功能，可能存在识别偏差。验证码识别只在你点击通知按钮时复制，并会把对应邮件标记为已读；涉及登录、支付、账号安全时，请以邮件原文和官方页面为准，不要仅凭通知摘要操作。",
    "七、协议变更" to "功能调整时本协议可能更新，更新后随版本发布。继续使用即视为接受更新后的条款。"
)

private fun privacyBlocks(): List<Pair<String, String>> = listOf(
    "一、我们收集什么" to "缘由不收集、不上传你的邮件内容、联系人、密码到任何自有服务器，也没有接入广告或第三方统计 SDK。所有数据都在你的手机本地处理。为了在列表和通知里显示发件人头像，应用会把发件人邮箱地址的 MD5（QQ 邮箱则为 QQ 号）发送到 Gravatar、Cravatar、QQ 头像服务查询；只发送发件人地址的哈希/号码，不发送邮件正文、你的密码或联系人列表。",
    "二、邮件数据如何流转" to "收信/发信时，缘由使用你填写的服务器地址与账号凭据，直接连接你的邮件服务商（IMAP/SMTP，优先 SSL/TLS）。邮件正文、附件只在本机解析和缓存；下载附件时同样直连服务商。正文里的远程图片默认不自动加载，避免营销邮件的追踪像素获取你的 IP 与打开时间；需要看图时在正文顶部点「显示图片」，或到「设置 → 自动加载邮件图片」打开自动加载。",
    "三、本地保存哪些数据" to "· 邮箱账号配置：邮箱地址、服务器地址/端口、密码或授权码、OAuth 令牌（Outlook）\n· 邮件：主题、发件人、收件人、正文 HTML、附件文件（应用私有目录）\n· 联系人备注、标签、草稿/待发送、置顶与已读状态\n· 应用设置：收信开关、应用锁密码哈希（PBKDF2 加盐，不存明文）、节日彩蛋是否已展示\n上述数据存放在应用私有目录，卸载应用会被系统删除。",
    "四、权限与你的选择" to "相机/麦克风仅在你主动拍照、录像、录语音时使用；通知仅用于新邮件、短信验证码、发送结果与节日提醒；本应用默认不读取通讯录，只有你开启短信验证码通知并单独同意时，才会读取通讯录用于匹配短信发件人的头像，且只在本地使用。你可以随时在系统设置里撤销权限，或在应用内关闭后台实时收信、应用锁。",
    "五、数据共享与出境" to "缘由不向任何第三方出售、共享你的数据。邮件数据只在你与你的邮件服务商之间传输，是否出境取决于你选择的邮箱服务商。例外是上面说明的发件人头像查询：只把发件人地址的哈希（QQ 邮箱为 QQ 号）发给 Gravatar、Cravatar、QQ 头像服务，用于取回公开头像；这些服务可能位于境外。应用不接入广告或统计 SDK，也不会把你的邮件内容发给它们。",
    "六、你的权利" to "你可以随时查看、修改、删除本地邮件与联系人；可以删除账号并清理该账号本地数据；可以在「设置 → 数据备份」导出自己的数据。删除后不可恢复。",
    "七、儿童保护" to "本应用面向普通邮件用户，不主动收集未成年人信息。未成年人应在监护人指导下使用。",
    "八、智能识别与验证码复制（3.9.12 新增，3.9.19 扩展短信）" to "· 新邮件到达时，缘由会在本机读取主题与正文，识别验证码/授权码/动态口令等一次性代码；只有你点通知上的「复制验证码」，代码才会写入系统剪贴板，并把该邮件标记为已读。\n· 退订链接、日程时间、物流单号、可疑链接提示、优先邮件、附件库、一键总结均在手机本地用规则/轻量算法完成，不上传邮件内容，也不调用第三方大模型。\n· 一键总结是抽取式摘要，可能遗漏细节；涉及金额、账号、法律或医疗内容，请以邮件原文为准。朗读使用手机系统 TTS，不把文字发给语音服务商。\n· 短信验证码通知是可选项：开启后监听新到短信；若机型拦截了短信广播，可再授权「读取短信」做收件箱兜底，只读开启后的新短信行，不读取历史、不保存正文、不上传。锁屏默认隐藏验证码。可在「设置 → 短信验证码通知」随时关闭。\n· 你不想要这些能力时，可在系统设置关闭缘由通知，或直接不点相关按钮；关闭通知不会影响正常收发邮件。",
    "九、安全措施" to "账号密码保存在应用私有目录；应用锁使用 PBKDF2-HMAC-SHA256（12 万次迭代 + 随机盐）保存密码哈希；连续输错 5 次进入冷却；退到后台超过 60 秒需重新解锁，通知与快捷方式也不能绕过。请注意：任何本地应用都无法抵御已 Root/越狱或被植入木马的设备。"
)

private fun permissionBlocks(): List<Pair<String, String>> = listOf(
    "网络（INTERNET / ACCESS_NETWORK_STATE）" to "连接你的 IMAP/SMTP 服务器收发邮件、加载正文图片与附件，判断网络是否可用；正文远程图片默认拦截，需你点「显示图片」或打开自动加载。",
    "通知（POST_NOTIFICATIONS）" to "新邮件提醒、发送成功/失败结果、节日彩蛋提醒。为了在通知上显示验证码复制按钮，新邮件到达时会在本机读取该封邮件的主题与正文；不点复制不会写入剪贴板。可在系统设置关闭。",
    "短信（RECEIVE_SMS，可选）" to "仅在你主动开启「短信验证码通知」并授权后，监听新到短信的 SMS_RECEIVED 广播，用与邮件相同的本地规则识别验证码/授权码；识别到才提醒，不读取短信历史、不保存短信正文、不上传。通知默认在锁屏隐藏验证码，点「复制验证码」才写入剪贴板。可随时在设置页关闭，关闭后广播直接忽略。",
    "读取短信（READ_SMS，可选）" to "部分机型不把 SMS_RECEIVED 广播发给非默认短信应用，打开「短信收件箱兜底」并授权后，缘由只读取开启功能之后的新短信行（_id 大于基线），用本地规则识别验证码；不读取历史短信、不保存短信正文、不上传，可随时在设置页关闭。",
    "通讯录（READ_CONTACTS，可选）" to "只在短信验证码通知开启后，用于把短信发件号码匹配成联系人姓名/头像；不读取、不上传其他联系人，也不写数据库。你可以拒绝，拒绝后短信通知仍正常工作，只显示默认头像。",
    "相机（CAMERA）" to "写邮件时拍照插入正文、录像作为附件；只在点击拍照/录像时申请。",
    "麦克风（RECORD_AUDIO / MODIFY_AUDIO_SETTINGS）" to "写邮件时录制语音附件；只在点击录音时申请。",
    "前台服务（FOREGROUND_SERVICE / DATA_SYNC）" to "保持 IMAP IDLE 长连接，实现后台秒收新邮件；开启时状态栏有一条常驻通知。",
    "开机自启（RECEIVE_BOOT_COMPLETED）" to "重启手机后恢复实时收信服务（仅在你开启后台实时收信时）。",
    "精确闹钟（SCHEDULE_EXACT_ALARM）" to "定时发送、写给未来的一封信、稍后提醒按时触发。",
    "忽略电池优化（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）" to "避免系统休眠时掐断长连接；由你在设置页主动开启。",
    "存储（WRITE_EXTERNAL_STORAGE，仅 Android 9 及以下）" to "把附件、导出长图保存到手机下载目录；Android 10 及以上使用系统媒体库，不需要该权限。",
    "位置（ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION）" to "仅当你在内置浏览器中访问的网页主动请求定位时才会询问，用于网页定位功能；缘由本身不采集、不上传你的位置。",
    "桌面角标（各厂商 launcher 权限）" to "在支持的桌面上显示未读数量；不支持的桌面会自动忽略。",
    "振动（VIBRATE）" to "新邮件/操作反馈的轻微振动。"
)

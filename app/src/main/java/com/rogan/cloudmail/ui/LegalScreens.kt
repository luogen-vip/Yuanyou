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
        "privacy" -> "隐私政策" to "2026 年 12 月 30 日 · 3.9.68"
        "permissions" -> "权限使用说明" to "2026 年 12 月 30 日 · 3.9.68"
        else -> "用户协议" to "2026 年 12 月 30 日 · 3.9.68"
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
    "一、服务内容" to "缘由是一款本地邮件客户端。你使用自己的邮箱账号（QQ、163、139、Outlook、Gmail 或自定义 IMAP/SMTP 服务器）登录，缘由通过标准 IMAP/SMTP 协议直接与你的邮件服务商通信，完成收信、发信、草稿、附件、标签等操作。缘由不提供邮箱托管服务，也不代你保存邮件副本到自有服务器。\n新版本由项目的 GitHub 仓库发布，应用内可检查并下载安装；你也可以到仓库页面手动下载。",
    "二、账号与安全" to "你的邮箱密码/授权码仅保存在本机应用私有目录，用于登录邮件服务器；开启应用锁后，进入缘由需要验证你设置的数字或图案密码。请妥善保管设备与密码。忘记应用锁密码只能清除应用数据后重新登录邮箱，本地未同步的草稿会丢失，建议定期导出备份。",
    "三、使用规范" to "你不得利用本应用发送垃圾邮件、诈骗、侵权、违法或骚扰内容，不得冒用他人身份。因违反邮箱服务商规则导致的封号、限流，由你自行承担。撤回、已读回执等功能受邮件协议限制，跨服务商无法保证生效。",
    "四、数据与备份" to "邮件、联系人、标签、草稿保存在本机数据库；删除账号会清理该账号在本机的邮件、附件、草稿与标签关联，但不会删除服务器上的邮件。你可以随时在「设置 → 数据备份」导出或导入备份文件。换机、卸载、清除数据前请自行备份。已下载的更新安装包保存在应用私有目录，可在「检查更新」里删除。",
    "五、更新与安装" to "更新包从项目仓库下载，下载链路可能经过第三方加速地址；安装前应用会核对包名与文件长度。安装新版本需要你允许「安装未知应用」。是否安装由你决定，应用不会在后台自行安装。",
    "六、免责声明" to "邮件内容来自第三方，缘由不对其真实性、合法性负责。定时发送、后台收信依赖系统调度与网络，手机长期关机、强制停止应用、卸载应用或系统限制后台时不保证按时执行。因不可抗力、服务商策略变化或网络故障造成的损失，缘由不承担赔偿责任。",
    "七、智能功能与验证码" to "验证码/授权码识别、退订、日程与物流识别、优先邮件、附件库、一键总结、邮件转日历提醒，都在本机用规则或轻量算法完成，不上传邮件内容、不调用第三方大模型。翻译需要联网，会把待译文字发给你所选的翻译引擎（见隐私政策第五节）。以上能力都可能出现识别偏差，涉及登录、支付、账号安全、金额、法律或医疗内容时，请以原文和官方页面为准。",
    "八、协议变更" to "功能调整时本协议会随之更新，更新后随版本发布，页头标注当次更新日期与对应版本。继续使用即视为接受更新后的条款。"
)

private fun privacyBlocks(): List<Pair<String, String>> = listOf(
    "一、我们收集什么" to "缘由不收集、不上传你的邮件内容、联系人、密码到任何自有服务器，也没有接入广告或第三方统计 SDK。应用没有自有服务端，所有数据都在你的手机本地处理。\n有几处会连第三方，且只在你使用对应功能时发生：发件人头像（把发件人地址的 MD5，QQ 邮箱为 QQ 号，发给 Gravatar、Cravatar、QQ 头像服务）、翻译（把待译文字发给你选的引擎）、检查更新（向 GitHub 请求版本信息并下载安装包）。",
    "二、邮件数据如何流转" to "收信/发信时，缘由使用你填写的服务器地址与账号凭据，直接连接你的邮件服务商（IMAP/SMTP，优先 SSL/TLS）。邮件正文、附件只在本机解析和缓存；下载附件时同样直连服务商。正文里的远程图片默认不自动加载，避免营销邮件的追踪像素获取你的 IP 与打开时间；需要看图时在正文顶部点「显示图片」，或到「设置 → 自动加载邮件图片」打开自动加载。",
    "三、本地保存哪些数据" to "· 邮箱账号配置：邮箱地址、服务器地址/端口、密码或授权码、OAuth 令牌（Outlook）\n· 邮件：主题、发件人、收件人、正文 HTML、附件文件（应用私有目录）\n· 联系人备注、标签、草稿/待发送、置顶与已读状态\n· 应用设置：收信开关、应用锁密码哈希（PBKDF2 加盐，不存明文）、侧栏显示项、邮件字号\n· 已下载的更新安装包（应用私有目录 update/）\n上述数据存放在应用私有目录，卸载应用会被系统删除。短信会话与验证码只在内存中读取用于显示与识别，不写入应用数据库，退出应用即消失。",
    "四、权限与你的选择" to "应用申请的每一项权限、用途和可选性都写在「权限使用说明」里，应用内「设置 → 权限总览」能看到每一项当前是开启还是关闭，点一下即可去开启或去系统设置关闭。你可以随时在系统设置里撤销任何权限；撤销后对应功能不可用，其余功能不受影响。",
    "五、数据共享与出境" to "缘由不向任何第三方出售、共享你的数据。邮件数据只在你与你的邮件服务商之间传输，是否出境取决于你选择的邮箱服务商。\n除邮件服务商外，以下功能会把数据发给第三方，是否出境取决于该服务的所在地：\n· 发件人头像：只把发件人地址的哈希（QQ 邮箱为 QQ 号）发给 Gravatar、Cravatar、QQ 头像服务，用于取回公开头像。\n· 翻译：只发待译文字（不含账号、密码），引擎可选金山词霸、Google、MyMemory、百度、DeepL 或你自建的 LibreTranslate；Google 与 DeepL 位于境外。不点翻译就不发送。\n· 检查更新：向 GitHub 请求版本信息（对方可见你的 IP 与请求时间），下载安装包可能经过第三方加速地址；不检查更新就不发送。\n· 内置浏览器访问的网站，按该网站自身规则处理你的访问。\n应用不接入广告或统计 SDK，也不会把你的邮件内容发给上述服务。",
    "六、更新下载" to "更新安装包从项目 GitHub 仓库获取，可在「设置 → 检查更新」中检查、下载与安装。下载完成后应用会核对总字节数，并读取安装包信息确认包名是 com.rogan.yuanyou，不通过则不使用该文件。安装包保存在应用私有目录，装完或不装都可以在应用内删除。手机网络访问 GitHub 不稳定时，会改用第三方加速地址下载同一个文件，这些地址只看到你请求的那个文件。",
    "七、你的权利" to "你可以随时查看、修改、删除本地邮件与联系人；可以删除账号并清理该账号本地数据；可以在「设置 → 数据备份」导出自己的数据；可以在「检查更新」里删除已下载的安装包。删除后不可恢复。",
    "八、儿童保护" to "本应用面向普通邮件用户，不主动收集未成年人信息。未成年人应在监护人指导下使用。",
    "九、智能识别与验证码复制" to "· 新邮件到达时，缘由会在本机读取主题与正文，识别验证码/授权码/动态口令等一次性代码；只有你点通知上的「复制验证码」，代码才会写入系统剪贴板，并把该邮件标记为已读。\n· 退订链接、日程时间、物流单号、可疑链接提示、优先邮件、附件库、一键总结、邮件转日历提醒，均在手机本地完成，不上传邮件内容，也不调用第三方大模型。\n· 一键总结是抽取式摘要，可能遗漏细节；涉及金额、账号、法律或医疗内容，请以邮件原文为准。朗读使用手机系统 TTS，不把文字发给语音服务商。\n· 短信验证码通知是可选项：开启后监听新到短信；若机型拦截了短信广播，可再授权「读取短信」做收件箱兜底，只读开启后的新短信行，不读取历史、不保存正文、不上传。锁屏默认隐藏验证码。可在「设置 → 短信验证码通知」随时关闭。\n· 你不想要这些能力时，可在系统设置关闭缘由通知，或直接不点相关按钮；关闭通知不会影响正常收发邮件。",
    "十、安全措施" to "账号密码保存在应用私有目录；应用锁使用 PBKDF2-HMAC-SHA256（12 万次迭代 + 随机盐）保存密码哈希；连续输错 5 次进入冷却；退到后台超过 60 秒需重新解锁，通知与快捷方式也不能绕过。请注意：任何本地应用都无法抵御已 Root/越狱或被植入木马的设备。"
)

private fun permissionBlocks(): List<Pair<String, String>> = listOf(
    "网络（INTERNET / ACCESS_NETWORK_STATE）" to "连接你的 IMAP/SMTP 服务器收发邮件、加载正文图片与附件，判断网络是否可用；检查更新、翻译、发件人头像查询也走网络。正文远程图片默认拦截，需你点「显示图片」或打开自动加载。",
    "通知（POST_NOTIFICATIONS）" to "新邮件提醒、发送成功/失败结果、短信验证码、日历提醒、更新下载进度与完成、节日彩蛋提醒。为了在通知上显示验证码复制按钮，新邮件到达时会在本机读取该封邮件的主题与正文；不点复制不会写入剪贴板。可在系统设置关闭。",
    "通知使用权（BIND_NOTIFICATION_LISTENER_SERVICE，可选）" to "部分国产系统的短信不写入短信库，只有当你开启「从通知读取验证码」并勾选缘由后，才会读取其它应用通知里的验证码文字；只取验证码，不保存通知内容、不上传。可在系统设置里取消勾选。",
    "接收短信（RECEIVE_SMS，可选）" to "仅在你主动开启「短信验证码通知」并授权后，监听新到短信的 SMS_RECEIVED 广播，用与邮件相同的本地规则识别验证码/授权码；识别到才提醒，不读取短信历史、不保存短信正文、不上传。通知默认在锁屏隐藏验证码，点「复制验证码」才写入剪贴板。可随时在设置页关闭。",
    "读取短信（READ_SMS，可选）" to "短信页要读系统短信库才能显示会话与验证码；收件箱兜底只读开启功能之后的新短信行（_id 大于基线）。读取结果只在本机显示，不保存正文、不上传。非默认短信应用时系统不允许回写已读或删除，界面会明确提示。",
    "发送短信（SEND_SMS，可选）" to "在短信页回复、转发或新建短信时提交给系统短信服务发送；不授权则短信页只能查看。",
    "读取通讯录（READ_CONTACTS，可选）" to "把短信发件号码与邮件联系人匹配成姓名与头像，写邮件时选联系人。你可以拒绝，拒绝后只显示号码与默认头像。",
    "修改通讯录（WRITE_CONTACTS，可选）" to "为陌生号码新建联系人，或给短信联系人设置/清除头像。只有你在联系人页主动操作时才会写入。",
    "拨打电话（CALL_PHONE，可选）" to "短信页点电话图标直接拨号；不授权时会跳到系统拨号盘，由你手动拨出，不读取通话记录。",
    "日历读写（READ_CALENDAR / WRITE_CALENDAR）" to "「日历提醒」页读取系统日历里的日程（包括其它应用建的），新建、修改、删除提醒时写入系统日历；邮件详情里「设为日历提醒」同样写入系统日历。不读取与提醒无关的内容，也不上传。",
    "安装应用（REQUEST_INSTALL_PACKAGES）" to "检查更新下载完成后拉起系统安装器安装新版本；不授权时只能下载，安装包留在手机里，等你允许后再装。应用不会在后台自行安装。",
    "相机（CAMERA）" to "写邮件时拍照插入正文、录像作为附件；网页里拍照上传、扫码等场景按需询问；只在点击时申请。",
    "麦克风（RECORD_AUDIO / MODIFY_AUDIO_SETTINGS）" to "写邮件时录制语音附件、网页语音输入；只在点击录音或语音时申请。",
    "前台服务（FOREGROUND_SERVICE / DATA_SYNC）" to "保持 IMAP IDLE 长连接以在后台收新邮件，下载更新安装包时也用它保证切到后台不中断；运行期间状态栏有一条常驻通知。",
    "开机自启（RECEIVE_BOOT_COMPLETED）" to "重启手机后恢复实时收信与短信提醒（仅在你开启后台实时收信时）。",
    "精确闹钟（SCHEDULE_EXACT_ALARM）" to "定时发送、写给未来的一封信、稍后提醒、日历提醒按时触发。",
    "忽略电池优化（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）" to "避免系统休眠时掐断长连接；由你在设置页主动开启。",
    "唤醒锁（WAKE_LOCK）" to "定时发送与后台收信在关键时刻保持唤醒，避免任务被系统休眠打断；任务结束即释放。",
    "系统账户（AUTHENTICATE_ACCOUNTS / GET_ACCOUNTS / READ_SYNC_SETTINGS / WRITE_SYNC_SETTINGS）" to "把邮箱以「缘由」名义注册到系统账户列表，你可以在系统设置里看到它、手动触发一次同步或删除；不读取系统里的其它账户。",
    "存储（WRITE_EXTERNAL_STORAGE，仅 Android 9 及以下）" to "把附件、导出长图保存到手机下载目录；Android 10 及以上使用系统媒体库，不需要该权限。",
    "位置（ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION）" to "仅当你在内置浏览器中访问的网页主动请求定位时才会询问；缘由本身不采集、不上传你的位置。",
    "桌面角标（各厂商 launcher 权限）" to "在支持的桌面上显示未读数量；不支持的桌面会自动忽略。",
    "振动（VIBRATE）" to "新邮件与操作反馈的轻微振动。"
)

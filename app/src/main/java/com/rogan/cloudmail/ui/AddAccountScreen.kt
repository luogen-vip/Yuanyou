package com.rogan.cloudmail.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.*
import com.rogan.cloudmail.mail.MailService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(TextFieldValue("")) }
    var password by remember { mutableStateOf(TextFieldValue("")) }
    var nickname by remember { mutableStateOf(TextFieldValue("")) }
    var preset by remember { mutableStateOf<ProviderPreset?>(null) }
    var imapHost by remember { mutableStateOf("") }
    var imapPort by remember { mutableStateOf("993") }
    var smtpHost by remember { mutableStateOf("") }
    var smtpPort by remember { mutableStateOf("465") }
    var smtpSsl by remember { mutableStateOf(true) }
    var testing by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var avatarPath by remember { mutableStateOf<String?>(null) }
    var showOAuth by remember { mutableStateOf(false) }

    val imgPick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { u ->
            scope.launch(Dispatchers.IO) {
                val f = copyUriToFile(ctx, u, "avatar_${System.currentTimeMillis()}")
                withContext(Dispatchers.Main) { avatarPath = f.absolutePath }
            }
        }
    }

    // 输入邮箱时自动带出预设
    fun applyPresetFor(addr: String) {
        val p = presetForEmail(addr)
        if (p.name != "自定义") {
            preset = p
            imapHost = p.imapHost; imapPort = p.imapPort.toString()
            smtpHost = p.smtpHost; smtpPort = p.smtpPort.toString(); smtpSsl = p.smtpSsl
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("添加邮箱账号", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("支持 QQ / 163 / 139 / Outlook / Gmail 及任意自定义邮箱；QQ、163 等需填授权码",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PRESETS.forEach { p ->
                FilterChip(
                    selected = preset?.name == p.name,
                    onClick = {
                        preset = p
                        imapHost = p.imapHost; imapPort = p.imapPort.toString()
                        smtpHost = p.smtpHost; smtpPort = p.smtpPort.toString(); smtpSsl = p.smtpSsl
                    },
                    label = { Text(p.name, fontSize = 12.sp) }
                )
            }
        }
        preset?.let { Text("提示：${it.hint}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 4.dp)) }

        // Outlook 专属：网页授权登录(微软已关闭普通密码收发信，OAuth 是唯一可靠方式)
        if (preset?.name == "Outlook/Hotmail" || email.text.substringAfter('@', "").lowercase()
                .let { it == "outlook.com" || it == "hotmail.com" || it == "live.com" }) {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("微软邮箱(Outook/Hotmail/Live)请使用网页授权登录", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text("微软已关闭「邮箱密码直接登录」；点下方按钮会在本 APP 内打开微软官方登录页，授权成功后自动添加账号，无需授权码。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
                    Button(
                        enabled = !testing && !showOAuth,
                        onClick = { testing = true; showOAuth = true }
                    ) { Icon(Icons.Default.OpenInBrowser, null, Modifier.size(16.dp)); Text(" 微软账号授权登录") }
                }
            }
        }

        TextField(value = email, onValueChange = {
            email = it
        }, label = { Text("邮箱地址") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = { applyPresetFor(email.text) }) { Text("识别", fontSize = 12.sp) }
            })
        TextField(value = password, onValueChange = { password = it },
            label = { Text("密码 / 授权码") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        TextField(value = nickname, onValueChange = { nickname = it },
            label = { Text("自定义昵称(可选)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        // 头像
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            AvatarOf(nickname.text.ifBlank { email.text }, avatarPath, 48.dp)
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { imgPick.launch("image/*") }) { Text("自定义头像(可选)") }
        }

        Text("服务器设置", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(value = imapHost, onValueChange = { imapHost = it }, label = { Text("IMAP 服务器") },
                singleLine = true, modifier = Modifier.weight(2f))
            TextField(value = imapPort, onValueChange = { imapPort = it }, label = { Text("端口") },
                singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(value = smtpHost, onValueChange = { smtpHost = it }, label = { Text("SMTP 服务器") },
                singleLine = true, modifier = Modifier.weight(2f))
            TextField(value = smtpPort, onValueChange = { smtpPort = it }, label = { Text("端口") },
                singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = smtpSsl, onCheckedChange = { smtpSsl = it })
            Text("SMTP 使用 SSL", fontSize = 13.sp)
        }

        msg?.let { Text(it, fontSize = 13.sp, color = Amber, modifier = Modifier.padding(vertical = 6.dp)) }

        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = !testing, onClick = {
                if (testing) return@OutlinedButton
                if (!emailRegex.matches(email.text.trim())) {
                    msg = "邮箱地址格式不正确：请输入完整地址，如 someone@qq.com（不能只填数字或文字）"
                    return@OutlinedButton
                }
                if (password.text.isBlank()) {
                    msg = "请填写密码或授权码"
                    return@OutlinedButton
                }
                testing = true; msg = "正在验证登录…"
                scope.launch {
                    // 防重复：同一邮箱已添加过则直接提示，不再插入
                    val existed = withContext(Dispatchers.IO) { db.accounts().byEmail(email.text.trim()) }
                    if (existed != null) {
                        testing = false
                        msg = "该邮箱（${existed.email}）已添加过了，不能重复添加；如需修改密码请在「设置→我的邮箱」中编辑。"
                        return@launch
                    }
                    val acc = buildAccount(email.text.trim(), password.text, nickname.text,
                        imapHost, imapPort, smtpHost, smtpPort, smtpSsl, avatarPath,
                        preset?.name ?: presetForEmail(email.text).name, isDefault = false)
                    val checked = withContext(Dispatchers.IO) {
                        runCatching { MailService.verify(acc) }
                    }
                    // 判据必须是「有没有抛异常」，不能看异常 message 是否为空串：
                    // message 为 null 的 Throwable（NPE/SSL/IO）会让 err=="" 被当成登录成功，
                    // 账号入库、开始同步，用户面对一个永远收不到信的假账号（BUG-16）
                    val err = checked.exceptionOrNull()?.let {
                        it.message?.takeIf { m -> m.isNotBlank() }
                            ?: (it::class.java.simpleName.ifBlank { "未知错误" })
                    }
                    if (checked.isSuccess) {
                        val final = if (withContext(Dispatchers.IO) { db.accounts().all().isEmpty() }) acc.copy(isDefault = true) else acc
                        withContext(Dispatchers.IO) {
                            db.accounts().insert(final)
                            // 后台立即同步：登录不等待，马上可用
                            com.rogan.cloudmail.mail.SyncWorker.syncAllNow(ctx)
                            // 3.9.31：没有账号时看门狗会主动撤掉；新增首个账号后要重新排上，
                            // 否则要等下一次冷启动才恢复后台实时收信
                            if (com.rogan.cloudmail.mail.MailPushService.isEnabled(ctx)) {
                                com.rogan.cloudmail.mail.MailPushService.startIfNeeded(ctx)
                                com.rogan.cloudmail.mail.KeepAlive.scheduleRestart(
                                    ctx, com.rogan.cloudmail.mail.KeepAlive.WATCHDOG_MS
                                )
                            }
                        }
                        msg = null
                        testing = false
                        nav.safeBack()
                    } else {
                        testing = false
                        msg = "登录失败：$err\n请检查地址、密码/授权码及服务器设置"
                    }
                }
            }) { Text(if (testing) "验证中…" else "验证并登录") }
        }
        Spacer(Modifier.height(30.dp))
    }

    // Outlook OAuth 网页授权
    if (showOAuth) {
        OAuthDialog(onResult = { ok, email_, token, refresh, expire, err ->
            showOAuth = false
            scope.launch {
                if (!ok) {
                    testing = false
                    msg = "授权未完成${err?.let { "：$it" } ?: ""}"
                } else {
                    // 若授权结果里仍拿不到邮箱，回退使用页面已填写的 Outlook 地址
                    val em = email_ ?: email.text.trim().takeIf {
                        emailRegex.matches(it) && it.substringAfter('@').lowercase()
                            .let { d -> d == "outlook.com" || d == "hotmail.com" || d == "live.com" }
                    } ?: ""
                    val existed = withContext(Dispatchers.IO) { db.accounts().byEmail(em) }
                    if (existed != null || em.isBlank()) {
                        testing = false
                        msg = if (em.isBlank()) "授权成功但未读取到邮箱地址，请重试" else "该邮箱（$em）已添加过了，不能重复添加。"
                    } else {
                        val acc = buildAccount(em, "", nickname.text,
                            "outlook.office365.com", "993", "smtp-mail.outlook.com", "587", false,
                            avatarPath, "Outlook/Hotmail", isDefault = false)
                            .copy(oauthToken = token ?: "", oauthRefresh = refresh ?: "", oauthExpire = expire ?: 0L)
                        val final = if (withContext(Dispatchers.IO) { db.accounts().all().isEmpty() }) acc.copy(isDefault = true) else acc
                        withContext(Dispatchers.IO) {
                            db.accounts().insert(final)
                            com.rogan.cloudmail.mail.SyncWorker.syncAllNow(ctx)
                            if (com.rogan.cloudmail.mail.MailPushService.isEnabled(ctx)) {
                                com.rogan.cloudmail.mail.MailPushService.startIfNeeded(ctx)
                                com.rogan.cloudmail.mail.KeepAlive.scheduleRestart(
                                    ctx, com.rogan.cloudmail.mail.KeepAlive.WATCHDOG_MS
                                )
                            }
                        }
                        testing = false
                        msg = null
                        nav.safeBack()
                    }
                }
            }
        })
    }
}

/** Microsoft OAuth2 网页授权：APP 内 WebView 完成登录，拦截跳转拿到授权码(带 PKCE) */
@Composable
fun OAuthDialog(onResult: (ok: Boolean, email: String?, token: String?, refresh: String?, expire: Long?, err: String?) -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }

    // PKCE：verifier 随机串，challenge = BASE64URL(SHA256(verifier))
    val verifier = remember {
        val bytes = ByteArray(48)
        java.security.SecureRandom().nextBytes(bytes)
        android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            .replace("=", "")
    }
    val challenge = remember(verifier) {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        android.util.Base64.encodeToString(md.digest(verifier.toByteArray()),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            .replace("=", "")
    }

    // 用户点了「取消/关闭」后就再也不接受后台线程的成功回调(否则取消完账号还是被加了进来)
    val cancelled = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    AlertDialog(onDismissRequest = {
        if (!done) { cancelled.set(true); onResult(false, null, null, null, null, "用户取消") }
    },
        title = { Text("微软账号授权登录") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { vctx ->
                        android.webkit.WebView(vctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : android.webkit.WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: android.webkit.WebView, url: String): Boolean {
                                    // 授权完成会重定向到 https://localhost/?code=...
                                    if (url.startsWith("https://localhost")) {
                                        if (done) return true
                                        done = true
                                        val code = java.net.URI(url).let { u ->
                                            val q = u.rawQuery ?: ""
                                            q.split("&").firstOrNull { it.startsWith("code=") }
                                                ?.substring(5)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                                        }
                                        val e2 = url.contains("error=")
                                        Thread {
                                            runCatching {
                                                if (code.isNullOrBlank()) throw Exception(if (e2) "微软返回了错误，请重新授权" else "未获取到授权码，请重试")
                                                val t = MailService.msExchangeToken(code, verifier)
                                                // 优先从 access_token(JWT) 解析邮箱；失败时回退到 id_token(微软在 id_token 里更可靠地返回 email/preferred_username)
                                                val em = jwtEmail(t.access) ?: jwtEmail(t.idToken) ?: throw Exception("无法从授权结果读取邮箱地址；请在下方邮箱地址栏手动填写后重试")
                                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                    if (!cancelled.get())
                                                        onResult(true, em, t.access, t.refresh, t.expire, null)
                                                }
                                            }.onFailure {
                                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                    if (!cancelled.get())
                                                        onResult(false, null, null, null, null, it.message)
                                                }
                                            }
                                        }.start()
                                        return true
                                    }
                                    return false
                                }
                                override fun onPageFinished(view: android.webkit.WebView, u: String) { loading = false }
                            }
                            loadUrl(MailService.msAuthorizeUrl(challenge))
                        }
                    },
                    onRelease = { wv ->
                        // 微软 OAuth 弹窗关掉后必须销毁授权 WebView：里面带着登录态和整页脚本
                        runCatching {
                            wv.stopLoading()
                            wv.loadUrl("about:blank")
                            wv.removeAllViews()
                            wv.destroy()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(420.dp))
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                err?.let { Text(it, color = Amber, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (!done) onResult(false, null, null, null, null, "用户取消") }) { Text("取消") }
        })
}

/** 从 access_token(JWT) 中解析 email / preferred_username */
fun jwtEmail(token: String): String? = runCatching {
    val payload = token.split(".")[1]
        .replace('-', '+').replace('_', '/')
    val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
    val json = String(android.util.Base64.decode(padded, android.util.Base64.DEFAULT))
    val o = org.json.JSONObject(json)
    o.optString("preferred_username", o.optString("email", o.optString("unique_name", ""))).ifBlank { null }
}.getOrNull()

private fun buildAccount(
    email: String, password: String, nickname: String,
    ih: String, ip: String, sh: String, sp: String, ssl: Boolean,
    avatar: String?, provider: String, isDefault: Boolean
): Account = Account(
    email = email, password = password,
    imapHost = ih.ifBlank { presetForEmail(email).imapHost },
    imapPort = ip.toIntOrNull() ?: 993,
    smtpHost = sh.ifBlank { presetForEmail(email).smtpHost },
    smtpPort = sp.toIntOrNull() ?: 465,
    smtpSsl = ssl,
    provider = provider,
    nickname = nickname,
    avatarPath = avatar,
    isDefault = isDefault,
    vcard = VCard(name = nickname.ifBlank { email.substringBefore("@") }).toJson(),
    cardDefault = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditAccountScreen(nav: NavHostController, id: Long) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var acc by remember { mutableStateOf<Account?>(null) }
    var nickname by remember { mutableStateOf(TextFieldValue("")) }
    var password by remember { mutableStateOf(TextFieldValue("")) }
    var avatarPath by remember { mutableStateOf<String?>(null) }
    var cardDefault by remember { mutableStateOf(false) }
    var isDefault by remember { mutableStateOf(false) }
    var vcard by remember { mutableStateOf(VCard()) }
    var toast by remember { mutableStateOf<String?>(null) }
    var confirmDelAccount by remember { mutableStateOf(false) }

    val imgPick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { u -> scope.launch(Dispatchers.IO) {
            val f = copyUriToFile(ctx, u, "avatar_${System.currentTimeMillis()}")
            withContext(Dispatchers.Main) { avatarPath = f.absolutePath }
        } }
    }

    LaunchedEffect(id) {
        acc = db.accounts().byId(id)
        acc?.let { a ->
            nickname = TextFieldValue(a.nickname); password = TextFieldValue(a.password)
            avatarPath = a.avatarPath; cardDefault = a.cardDefault; isDefault = a.isDefault
            vcard = VCard.fromJson(a.vcard)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("编辑邮箱", fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = { nav.safeBack() }) { Icon(Icons.Default.ArrowBack, "返回") } },
                actions = {
                    TextButton(onClick = {
                        acc?.let { a ->
                            scope.launch(Dispatchers.IO) {
                                val nv = vcard.copy(name = vcard.name.ifBlank { nickname.text })
                                db.accounts().update(a.copy(
                                    nickname = nickname.text, password = password.text,
                                    avatarPath = avatarPath, cardDefault = cardDefault,
                                    isDefault = isDefault, vcard = nv.toJson()))
                                // 主邮箱是「全局唯一」：以前开关拨开时立刻把别人清掉了，
                                // 但关掉自己或直接返回不保存，就变成「所有账号都不是主邮箱」的半保存状态。
                                // 现在只在保存时统一处理：要当主邮箱就清别人，取消就顺手补一个主邮箱。
                                if (isDefault) {
                                    db.accounts().all().forEach { o ->
                                        if (o.id != id) db.accounts().setDefault(o.id, false)
                                    }
                                } else if (db.accounts().all().none { it.isDefault }) {
                                    db.accounts().setDefault(id, true)
                                }
                                withContext(Dispatchers.Main) { nav.safeBack() }
                            }
                        }
                    }) { Text("保存") }
                }
            )
        }
    ) { pad ->
        val a0 = acc ?: return@Scaffold
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 头像预览实时跟随已选图片：选完立即生效显示(保存后所有列表同步使用)
                AvatarOf(nickname.text.ifBlank { a0.email }, avatarPath, 56.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(a0.email, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text("服务商：${a0.provider}${if (a0.oauthRefresh.isNotBlank()) " · 网页授权登录" else ""}",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { imgPick.launch("image/*") }) { Text("更换头像") }
                if (avatarPath != null) {
                    OutlinedButton(onClick = { avatarPath = null }) { Text("恢复默认头像") }
                }
            }
            // 发信自检：真的走一遍完整投递，逐条通道列出结果。
            // 发不出去时不再只有一句"登录失败"，而是"哪台服务器、哪个端口、什么原因"。
            var testing by remember { mutableStateOf(false) }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                enabled = !testing,
                onClick = {
                    testing = true
                    toast = "正在自检发信通道…"
                    scope.launch(Dispatchers.IO) {
                        val cur = db.accounts().byId(id)
                        val r = if (cur == null) "账号不存在"
                        else com.rogan.cloudmail.mail.MailService.diagnoseSend(cur)
                        withContext(Dispatchers.Main) { testing = false; toast = r }
                    }
                }
            ) { Text(if (testing) "自检中…" else "测试发信（寄给我自己）") }
            Spacer(Modifier.height(8.dp))
            // 显示名称：只是显示用的名字(列表/侧边栏/发件人名)，不影响邮箱地址本身
            TextField(value = nickname, onValueChange = { nickname = it },
                label = { Text("显示名称(邮箱地址不变，仅显示用)") }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("想在列表里显示的名字；留空则显示邮箱地址", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (nickname.text.isNotBlank()) {
                    TextButton(onClick = { nickname = TextFieldValue("") }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("恢复默认", fontSize = 12.sp)
                    }
                }
            }
            if (a0.oauthRefresh.isBlank()) {
                TextField(value = password, onValueChange = { password = it }, label = { Text("密码/授权码(可更新)") },
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            } else {
                // 微软账号：令牌会过期(尤其是很久没打开、或改过密码)，过期后发信会被拒。
                // 给一个明确的「重新授权」按钮，不用删账号重加，收件箱和历史都保住。
                var reauth by remember { mutableStateOf(false) }
                Column {
                    Text("此账号使用微软网页授权登录，无需密码。若发信提示登录失败，点下方按钮重新授权即可。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { reauth = true }) { Text("重新授权登录") }
                }
                if (reauth) OAuthDialog { ok, email, token, refresh, expire, err ->
                    reauth = false
                    if (ok && !token.isNullOrBlank()) {
                        scope.launch(Dispatchers.IO) {
                            val a = db.accounts().byId(id)
                            if (a != null) db.accounts().update(
                                a.copy(oauthToken = token, oauthRefresh = refresh ?: a.oauthRefresh,
                                    oauthExpire = expire ?: 0L)
                            )
                            withContext(Dispatchers.Main) {
                                com.rogan.cloudmail.mail.MailService.invalidateToken(a0.email)
                                acc = db.accounts().byId(id)
                                toast = "授权已更新，可以正常发信了"
                            }
                        }
                    } else if (!err.isNullOrBlank()) toast = err
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 只改界面状态，真正落库在「保存」时（避免退出后留下半保存）
                Switch(checked = isDefault, onCheckedChange = { isDefault = it })
                Text("设为主邮箱(默认发信账号)", fontSize = 14.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = cardDefault, onCheckedChange = { cardDefault = it })
                Text("该账号发信默认附带名片", fontSize = 14.sp)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text("名片(资料卡)信息", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("开启名片后发送邮件会显示这些信息；头像使用上方「更换头像」的图片", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Labeled("名片姓名", vcard.name) { vcard = vcard.copy(name = it) }
            Labeled("电话", vcard.phone) { vcard = vcard.copy(phone = it) }
            Labeled("单位", vcard.org) { vcard = vcard.copy(org = it) }
            Labeled("职务", vcard.title) { vcard = vcard.copy(title = it) }
            Labeled("地址", vcard.address) { vcard = vcard.copy(address = it) }
            Labeled("备注", vcard.note) { vcard = vcard.copy(note = it) }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            TextButton(onClick = { confirmDelAccount = true }) { Text("删除此邮箱账号(同时清理本地邮件)", color = Amber) }
            if (confirmDelAccount) AlertDialog(
                onDismissRequest = { confirmDelAccount = false },
                title = { Text("删除邮箱账号？") },
                text = {
                    Text("将从本机移除 ${a0.email}，并清理它在缘由里的全部数据：\n" +
                        "· 收件箱/已发送/回收站里的邮件与本地附件\n" +
                        "· 草稿、待发送、定时发送任务\n" +
                        "· 邮件标签关联、本地搜索索引\n\n" +
                        "服务器上的邮件不会被删除，重新登录还能再同步回来。此操作不可撤销。")
                },
                confirmButton = { TextButton(onClick = {
                    confirmDelAccount = false
                    scope.launch(Dispatchers.IO) {
                    val acc = db.accounts().byId(id)
                    runCatching {
                        com.rogan.cloudmail.mail.MailService.purgeLocal(ctx, db, db.messages().idsOfAccount(id))
                    }
                    db.messages().deleteByAccount(id)
                    // 删号要把这个账号的草稿/定时任务一起清掉：以前 outbox 里的死条目还留着，
                    // 到点触发只会弹一条"发件账号不存在"，用户在待发送页也还能看到它们
                    runCatching {
                        // 草稿里的附件文件也要删：只删数据库条目会在应用私有目录留下无主文件
                        db.outbox().all().filter { it.accountId == id }.forEach { o ->
                            com.rogan.cloudmail.data.AttInfo.fromJson(o.attachmentsJson).forEach { at ->
                                val f = File(at.path)
                                val p = runCatching { f.canonicalPath }.getOrDefault("")
                                if (p.startsWith(ctx.filesDir.canonicalPath) || p.startsWith(ctx.cacheDir.canonicalPath)) f.delete()
                            }
                        }
                    }
                    runCatching { db.outbox().deleteByAccount(id) }
                    db.accounts().delete(id)
                    // 内存里的 IDLE 线程、IMAP 长连接、UID 基线、令牌缓存同样要清：
                    // 否则线程还会以 0.4→5 秒退避无限重连已删除的账号，持续耗电并可能触发服务商风控
                    acc?.let { runCatching { MailService.forgetAccount(it.email) } }
                    // 账号头像文件也一并删掉，避免删号后本地还留着图片
                    runCatching { acc?.avatarPath?.takeIf { it.isNotBlank() }?.let { File(it).delete() } }
                    runCatching { com.rogan.cloudmail.mail.Badge.refresh(ctx) }
                    // 删掉的正好是「设置 → 账户」里挂的那个邮箱时，系统账户必须跟着换/清，
                    // 否则系统设置里留下一个点开就报「账号不存在」的死账户（BUG-47）
                    runCatching {
                        val sys = com.rogan.cloudmail.mail.YyAccount
                        if (acc != null && sys.accounts(ctx).any { it.name.equals(acc.email, true) }) {
                            val remain = db.accounts().all()
                                .sortedByDescending { it.isDefault }
                                .firstOrNull { it.email.contains("@") }?.email
                            sys.removeAll(ctx)
                            if (!remain.isNullOrBlank()) sys.ensure(ctx, remain)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        // 回到首页后自动切到「全部邮件」：否则背景还停在删除前的
                        // 草稿箱/分类页，看起来像残留旧数据
                        FolderBridge.pendingFolder = "all"
                        nav.safeBack()
                    }
                    }
                }) { Text("确定删除", color = Amber) } },
                dismissButton = { TextButton(onClick = { confirmDelAccount = false }) { Text("取消") } }
            )
            toast?.let { Text(it, color = Amber, fontSize = 13.sp) }
            Spacer(Modifier.height(30.dp))
        }
    }
}

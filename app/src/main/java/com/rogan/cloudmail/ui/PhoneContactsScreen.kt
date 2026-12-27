package com.rogan.cloudmail.ui

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private fun hasContactsRead(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

private fun hasContactsWrite(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

/** 新建联系人（本地账户，写进系统 ContactsProvider，自带通讯录/其它 App 立刻能看到） */
fun createPhoneContact(ctx: Context, name: String, number: String): String {
    if (name.isBlank() && number.isBlank()) return "姓名和号码至少填一个"
    val resolver = ctx.contentResolver
    val raw = runCatching {
        resolver.insert(
            ContactsContract.RawContacts.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?)
                put(ContactsContract.RawContacts.ACCOUNT_NAME, null as String?)
            }
        )
    }.getOrNull() ?: return "写联系人失败（权限被拒？）"
    val rawId = runCatching { ContentUris.parseId(raw) }.getOrDefault(-1L)
    if (rawId <= 0) return "写联系人失败"
    if (name.isNotBlank()) {
        runCatching {
            resolver.insert(
                ContactsContract.Data.CONTENT_URI,
                ContentValues().apply {
                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                }
            )
        }
    }
    if (number.isNotBlank()) {
        runCatching {
            resolver.insert(
                ContactsContract.Data.CONTENT_URI,
                ContentValues().apply {
                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    put(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                    put(
                        ContactsContract.CommonDataKinds.Phone.TYPE,
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    )
                }
            )
        }
    }
    return ""
}

/** 更新联系人姓名/号码：直接改它现有的 Data 行 */
fun updatePhoneContact(ctx: Context, contactId: Long, name: String, number: String): String {
    val resolver = ctx.contentResolver
    val rawIds = mutableListOf<Long>()
    runCatching {
        resolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?", arrayOf(contactId.toString()), null
        )?.use { c -> while (c.moveToNext()) rawIds.add(c.getLong(0)) }
    }
    if (rawIds.isEmpty()) return "找不到这条联系人"
    var nameRow = -1L
    var phoneRow = -1L
    runCatching {
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data._ID,
                ContactsContract.Data.RAW_CONTACT_ID,
                ContactsContract.Data.MIMETYPE
            ),
            "${ContactsContract.Data.CONTACT_ID}=?", arrayOf(contactId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                when (c.getString(2)) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> nameRow = c.getLong(0)
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> phoneRow = c.getLong(0)
                }
            }
        }
    }
    if (nameRow > 0 && name.isNotBlank()) {
        runCatching {
            resolver.update(
                ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, nameRow),
                ContentValues().apply {
                    put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                }, null, null
            )
        }
    }
    if (phoneRow > 0 && number.isNotBlank()) {
        runCatching {
            resolver.update(
                ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, phoneRow),
                ContentValues().apply { put(ContactsContract.CommonDataKinds.Phone.NUMBER, number) }, null, null
            )
        }
    }
    return ""
}

/** 上传/替换联系人头像：压到 256px 的 JPEG 再写 Photo 行 */
fun setContactPhoto(ctx: Context, contactId: Long, bytes: ByteArray): String {
    val small = runCatching {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val w = bmp.width
        val h = bmp.height
        val scale = 256f / maxOf(w, h)
        val out = if (scale < 1f) Bitmap.createScaledBitmap(
            bmp, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true
        ) else bmp
        val baos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        baos.toByteArray()
    }.getOrNull() ?: return "图片解码失败"
    val resolver = ctx.contentResolver
    var rawId = -1L
    runCatching {
        resolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?", arrayOf(contactId.toString()), null
        )?.use { c -> if (c.moveToFirst()) rawId = c.getLong(0) }
    }
    if (rawId <= 0) return "找不到这条联系人"
    // 已有头像行就更新，没有就插入
    var photoRow = -1L
    runCatching {
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(rawId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE), null
        )?.use { c -> if (c.moveToFirst()) photoRow = c.getLong(0) }
    }
    val values = ContentValues().apply {
        put(ContactsContract.CommonDataKinds.Photo.PHOTO, small)
        put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
        put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE)
    }
    val ok = if (photoRow > 0) {
        runCatching {
            resolver.update(
                ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, photoRow), values, null, null
            )
        }.isSuccess
    } else {
        runCatching { resolver.insert(ContactsContract.Data.CONTENT_URI, values) }.isSuccess
    }
    return if (ok) "" else "写头像失败"
}

/** 删除联系人头像：只删 Photo 那一行，联系人本身与姓名/号码都不动 */
fun deleteContactPhoto(ctx: Context, contactId: Long): String {
    val n = runCatching {
        ctx.contentResolver.delete(
            ContactsContract.Data.CONTENT_URI,
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(contactId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE)
        )
    }.getOrDefault(0)
    return if (n > 0) "" else "这条联系人本来就没有头像"
}

/** 通讯录指纹：条数 + 最新 _ID；在外面新建/删除联系人后，这里 1.5 秒内就能看到变化 */
private fun contactsFingerprint(ctx: Context): String {
    var count = 0
    var maxId = 0L
    runCatching {
        ctx.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID),
            null, null, "${ContactsContract.Contacts._ID} DESC"
        )?.use { c -> count = c.count; if (c.moveToFirst()) maxId = c.getLong(0) }
    }
    return "$count:$maxId"
}

@Composable
fun PhoneContactsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasContactsRead(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasContactsRead(ctx) }
    var contacts by remember { mutableStateOf<List<PhoneContact>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<PhoneContact?>(null) }
    var creating by remember { mutableStateOf(false) }
    var actionOn by remember { mutableStateOf<PhoneContact?>(null) }
    var dialNumber by remember { mutableStateOf("") }
    val callPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val scope = rememberCoroutineScope()

    LaunchedEffect(granted, reload) {
        contacts = if (granted) withContext(Dispatchers.IO) { readPhoneContacts(ctx) } else emptyList()
    }

    // 常驻轮询：系统通讯录（或别的 App）建了/删了联系人，这里马上跟着变
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        var last = withContext(Dispatchers.IO) { contactsFingerprint(ctx) }
        while (true) {
            kotlinx.coroutines.delay(1500)
            val cur = withContext(Dispatchers.IO) { contactsFingerprint(ctx) }
            if (cur != last) { last = cur; reload++ }
        }
    }

    val shown = remember(contacts, query) {
        if (query.isBlank()) contacts
        else contacts.filter { it.name.contains(query, true) || normalizePhone(it.number).contains(normalizePhone(query)) }
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "手机联系人", subtitle = "与系统通讯录同一份", onBack = { nav.popBackStack() },
                actions = {
                    YyIconBtn(Icons.Default.Call, "拨号") {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                            callPerm.launch(Manifest.permission.CALL_PHONE)
                        }
                        dialNumber = ""
                        actionOn = PhoneContact(0, "手动拨号", "", null)
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (!granted) {
                Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("需要通讯录权限", color = Cream, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("授权后可读取、编辑、新建、删除联系人，并上传头像。", color = CreamDim, fontSize = 12.sp)
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = {
                        permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                    }) { Text("去授权", color = Amber) }
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                YySearchField(
                    value = query, onValueChange = { query = it },
                    placeholder = "搜姓名或号码",
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                YyIconBtn(Icons.Default.Add, "新建联系人") {
                    if (!hasContactsWrite(ctx)) {
                        permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                    } else creating = true
                }
            }
            if (shown.isEmpty()) {
                YyEmpty(Icons.Default.Call, "还没有联系人", "点 + 新建一个，或授权后从系统通讯录同步过来")
            } else {
                LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    items(shown, key = { "${it.id}-${it.number}" }) { c ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                .background(InkRaised, RoundedCornerShape(12.dp))
                                .clickable { actionOn = c }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AvatarCircle(c.name, Modifier.size(40.dp), c.photoUri)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(c.name, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(c.number, color = CreamDim, fontSize = 12.sp, maxLines = 1)
                            }
                            YyIconBtn(Icons.Default.Message, "发短信") {
                                nav.navigate("smsThread/${Uri.encode(normalizePhone(c.number))}")
                            }
                        }
                    }
                }
            }
        }
    }

    // 联系人操作
    val target = actionOn
    if (target != null) {
        AlertDialog(
            onDismissRequest = { actionOn = null },
            containerColor = InkSurface,
            title = { Text(target.name, color = Cream) },
            text = {
                Column {
                    if (target.id > 0) {
                        Text(target.number, color = CreamDim, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        if (target.id == 0L) {
                            OutlinedTextField(
                                value = dialNumber, onValueChange = { dialNumber = it },
                                label = { Text("输入号码") },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Phone),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = dialNumber, onValueChange = { dialNumber = it },
                            label = { Text("输入号码") }, modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                if (target.id == 0L) {
                    TextButton(onClick = {
                        actionOn = null
                        callNumber(ctx, dialNumber)
                    }) { Text("拨打", color = Amber) }
                } else {
                    Row {
                        TextButton(onClick = {
                            actionOn = null
                            callNumber(ctx, target.number)
                        }) { Text("拨打", color = Amber) }
                        TextButton(onClick = {
                            actionOn = null
                            nav.navigate("smsThread/${Uri.encode(normalizePhone(target.number))}")
                        }) { Text("短信", color = Amber) }
                        TextButton(onClick = {
                            if (!hasContactsWrite(ctx)) {
                                permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                            } else {
                                actionOn = null
                                editing = target
                            }
                        }) { Text("编辑", color = Amber) }
                    }
                }
            },
            dismissButton = {
                if (target.id > 0) {
                    TextButton(onClick = {
                        if (!hasContactsWrite(ctx)) {
                            permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                        } else {
                            runCatching {
                                ctx.contentResolver.delete(
                                    ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, target.id),
                                    null, null
                                )
                            }
                            actionOn = null
                            reload++
                            Toast.makeText(ctx, "已删除联系人", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("删除", color = Color(0xFFFF6B6B)) }
                } else {
                    TextButton(onClick = { actionOn = null }) { Text("取消", color = CreamDim) }
                }
            }
        )
    }

    // 编辑 / 新建
    val editTarget = editing
    if (editTarget != null || creating) {
        var name by remember { mutableStateOf(editTarget?.name ?: "") }
        var number by remember { mutableStateOf(editTarget?.number ?: "") }
        var photoBytes by remember { mutableStateOf<ByteArray?>(null) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                scope.launch {
                    photoBytes = withContext(Dispatchers.IO) {
                        runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                    }
                }
            }
        }
        AlertDialog(
            onDismissRequest = { editing = null; creating = false },
            containerColor = InkSurface,
            title = { Text(if (editTarget != null) "编辑联系人" else "新建联系人", color = Cream) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        label = { Text("姓名") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = number, onValueChange = { number = it },
                        label = { Text("手机号码") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Phone)
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 刚选的图立刻显示出来（以前这里只显示首字，看不出选成功了没有）
                        AvatarCircle(name, Modifier.size(44.dp), editTarget?.photoUri, photoBytes)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            TextButton(onClick = { picker.launch("image/*") }) {
                                Text(
                                    if (photoBytes != null) "已选新头像（保存后生效）" else "上传头像",
                                    color = Amber, fontSize = 12.sp
                                )
                            }
                            if (photoBytes != null || !editTarget?.photoUri.isNullOrBlank()) {
                                TextButton(onClick = {
                                    photoBytes = null
                                    if (editTarget != null && editTarget.id > 0) {
                                        val err = deleteContactPhoto(ctx, editTarget.id)
                                        if (err.isNotBlank()) Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                                        else {
                                            Toast.makeText(ctx, "已删除头像，恢复默认", Toast.LENGTH_SHORT).show()
                                            editing = null
                                            reload++
                                        }
                                    }
                                }) { Text("删除头像（恢复默认）", color = CreamDim, fontSize = 12.sp) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val err = if (editTarget != null) {
                        updatePhoneContact(ctx, editTarget.id, name.trim(), number.trim())
                    } else {
                        createPhoneContact(ctx, name.trim(), number.trim())
                    }
                    if (err.isNotBlank()) {
                        Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                    } else {
                        val cid = if (editTarget != null) editTarget.id else runCatching {
                            // 新建后回查 id：按号码查最新一条
                            var id = -1L
                            ctx.contentResolver.query(
                                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID),
                                "${ContactsContract.CommonDataKinds.Phone.NUMBER}=?", arrayOf(number.trim()), null
                            )?.use { c -> if (c.moveToFirst()) id = c.getLong(0) }
                            id
                        }.getOrDefault(-1L)
                        val bytes = photoBytes
                        if (cid > 0 && bytes != null) {
                            val pe = setContactPhoto(ctx, cid, bytes)
                            if (pe.isNotBlank()) Toast.makeText(ctx, pe, Toast.LENGTH_SHORT).show()
                        }
                        Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
                        editing = null; creating = false; reload++
                    }
                }) { Text("保存", color = Amber) }
            },
            dismissButton = { TextButton(onClick = { editing = null; creating = false }) { Text("取消", color = CreamDim) } }
        )
    }
}

package com.rogan.cloudmail.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.rogan.cloudmail.R
import com.rogan.cloudmail.MainActivity
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 网页通知权限请求，交给 Compose 弹窗决定 */
data class WebNotifyAskData(
    val jsId: String,
    val origin: String,
    val url: String,
    val needsSystem: Boolean
)

/**
 * 网页通知的真实落地点。
 *
 * WebView 内核本身不提供 Web Notification / Web Push，这里用页面注入的
 * Notification 兼容层把「网页要发通知」转到 Android 通知栏。
 * 这不是服务端推送：页面关闭后不会再收到网站的新消息，只能处理页面当前
 * 已经发起的本地通知。
 */
object WebNotify {
    const val CHANNEL_ID = "rogan_web_notify"
    const val CHANNEL_NAME = "网页通知"

    private const val MAX_TITLE = 120
    private const val MAX_BODY = 600
    private const val MAX_SOURCE = 80

    fun systemAllowed(ctx: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    ctx, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) return false
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = nm.getNotificationChannel(CHANNEL_ID)
                if (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE) return false
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "网页通过缘由发出的通知"
                    enableVibration(true)
                    setShowBadge(true)
                }
                nm.createNotificationChannel(ch)
            }
        } catch (_: Throwable) {}
    }

    fun clean(text: String?, max: Int): String {
        if (text.isNullOrBlank()) return ""
        return text.replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(max)
    }

    /** 返回 Android 通知 id；失败返回 null */
    fun post(
        ctx: Context,
        origin: String,
        pageUrl: String,
        titleRaw: String?,
        bodyRaw: String?,
        silent: Boolean,
        ongoing: Boolean,
        id: Int
    ): Boolean {
        if (!systemAllowed(ctx)) return false
        ensureChannel(ctx)
        val title = clean(titleRaw, MAX_TITLE).ifBlank { "网页通知" }
        val body = clean(bodyRaw, MAX_BODY)
        val source = sourceLabel(origin)
        val url = pageUrl.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        }
        return try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
            val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
            b.setSmallIcon(R.drawable.ic_stat_brand)
                .setContentTitle(title)
                .setContentText(body.ifBlank { source })
                .setSubText(source.take(MAX_SOURCE))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body.ifBlank { source }))
                .setAutoCancel(true)
                .setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setGroup("rogan_web")
            if (url != null) {
                val it = Intent(ctx, MainActivity::class.java).apply {
                    action = "com.rogan.cloudmail.OPEN_WEB_NOTIFY"
                    putExtra("open_web", url)
                    // 一次性令牌：MainActivity 是 exported 的，不加校验任何人都能伪造 intent
                    // 让浏览器打开任意页面形成钓鱼面（BUG-12）
                    putExtra("open_web_token", OPEN_TOKEN)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                try {
                    b.setContentIntent(PendingIntent.getActivity(ctx, id, it, flags))
                } catch (_: Throwable) {}
            }
            b.setSilent(silent)
            // 不把网页通知设成 ongoing：网页可能永远不 close，ongoing 会变成无法滑走的常驻通知。
            b.setOngoing(false)
            nm.notify(id, b.build())
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 仅本进程内可算出的点击令牌（通知 PendingIntent 与 MainActivity 共用） */
    val OPEN_TOKEN: String = java.util.UUID.randomUUID().toString()

    fun cancel(ctx: Context, id: Int) {
        try {
            ctx.getSystemService(NotificationManager::class.java)?.cancel(id)
        } catch (_: Throwable) {}
    }

    private fun sourceLabel(origin: String): String {
        if (origin.isBlank()) return "网页"
        return try {
            val u = Uri.parse(origin)
            if (origin == "local://file") return "本地网页"
            val host = u.host.orEmpty()
            if (host.isBlank()) "网页" else host
        } catch (_: Throwable) {
            "网页"
        }
    }
}

/**
 * 注入到网页里的 LuogenNotify 桥。
 * token 只注入主页面，跨域 iframe 读不到；桥内再核对页面来源和 token，
 * 防止 iframe 借同一个 WebView 偷发通知。
 */
class WebNotifyBridge(
    context: Context,
    private val webViewProvider: () -> WebView?,
    private val onAsk: (WebNotifyAskData) -> Unit
) {
    private val appCtx = context.applicationContext
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val main = Handler(Looper.getMainLooper())
    private val ids = ConcurrentHashMap<String, Int>()
    /** 通知 id → 发它的站点 origin，close 校验归属用 */
    private val owners = ConcurrentHashMap<Int, String>()
    private val seq = AtomicInteger(0)
    private val sessionAllow = ConcurrentHashMap.newKeySet<String>()
    private val pendingId = AtomicReference<String?>(null)

    @Volatile
    private var origin: String = ""

    @Volatile
    private var pageUrl: String = ""

    fun bind(newOrigin: String, newUrl: String) {
        origin = newOrigin
        pageUrl = newUrl
        // 「仅这次」只对当前页面有效；换页后必须重新问
        sessionAllow.clear()
        pendingId.set(null)
    }

    /** 每次页面开始都重新装一次；脚本自己会防止重复安装 */
    fun pageScript(): String = NOTIFY_JS.replace("__TOKEN__", JSONObject.quote(token))

    fun inject(webView: WebView?) {
        val w = webView ?: return
        try {
            w.evaluateJavascript(pageScript(), null)
        } catch (_: Throwable) {}
    }

    private fun valid(t: String?): Boolean = t == token && origin.isNotBlank()

    private fun permissionNow(o: String = origin): String {
        if (o.isBlank()) return "denied"
        if (sessionAllow.contains(o) && WebNotify.systemAllowed(appCtx)) return "granted"
        return when (WebPermissionStore.get(appCtx, o, WebPermissionStore.NOTIFY)) {
            WebPermissionStore.ALLOW ->
                if (WebNotify.systemAllowed(appCtx)) "granted" else "default"
            WebPermissionStore.DENY -> "denied"
            else -> "default"
        }
    }

    @JavascriptInterface
    fun permission(t: String?): String {
        return try {
            if (!valid(t)) "denied" else permissionNow(origin)
        } catch (_: Throwable) {
            "denied"
        }
    }

    @JavascriptInterface
    fun request(t: String?, id: String?) {
        if (!valid(t) || id.isNullOrBlank() || !ID_RE.matches(id)) return
        val o = origin
        val u = pageUrl
        main.post {
            try {
                // 页面可能在桥线程到主线程之间已经换了，旧页面的请求不能拿新页面的权限
                if (o.isBlank() || o != origin) {
                    complete(id, "denied")
                    return@post
                }
                WebPermissionStore.markSeen(appCtx, o, listOf(WebPermissionStore.NOTIFY))
                val mode = WebPermissionStore.get(appCtx, o, WebPermissionStore.NOTIFY)
                val sys = WebNotify.systemAllowed(appCtx)
                when {
                    sessionAllow.contains(o) && sys -> complete(id, "granted")
                    mode == WebPermissionStore.DENY -> complete(id, "denied")
                    mode == WebPermissionStore.ALLOW && sys -> complete(id, "granted")
                    mode == WebPermissionStore.ALLOW && !sys ->
                        ask(WebNotifyAskData(id, o, u, true))
                    else -> ask(WebNotifyAskData(id, o, u, false))
                }
            } catch (_: Throwable) {
                complete(id, "denied")
            }
        }
    }

    private fun ask(a: WebNotifyAskData) {
        if (pendingId.compareAndSet(null, a.jsId)) {
            onAsk(a)
        } else {
            complete(a.jsId, "denied")
        }
    }

    fun complete(jsId: String, result: String) {
        pendingId.compareAndSet(jsId, null)
        if (!ID_RE.matches(jsId)) return
        val w = webViewProvider() ?: return
        val js = "window.__roganNotifyResult(" +
            JSONObject.quote(jsId) + "," + JSONObject.quote(result) + ");"
        try {
            w.post {
                try { w.evaluateJavascript(js, null) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    /** 用户在当前页面选择允许后，这一页的后续通知不再反复弹权限 */
    fun allowOnce(o: String) {
        if (o.isNotBlank() && o == origin) sessionAllow.add(o)
    }

    @JavascriptInterface
    fun notify(
        t: String?,
        title: String?,
        body: String?,
        tag: String?,
        silent: Boolean,
        ongoing: Boolean
    ): String {
        return try {
            val o = origin
            val u = pageUrl
            if (!valid(t) || o.isBlank()) return "bad-token"
            val granted = permissionNow(o) == "granted"
            if (!granted) return "denied"
            if (!WebNotify.systemAllowed(appCtx)) return "no-system"
            val cleanTag = WebNotify.clean(tag, 80)
            // 标签映射不能无限增长：超量时丢掉最旧的一半，通知本身仍可关闭
            // 淘汰时只删 ids、不删 owners，会让那条旧通知变成「没人有权限关」的孤儿：
            // 网页 close 校验归属失败，只能用户手动划掉。这里连通知一起撤掉（BUG-48）
            if (ids.size > 512) ids.entries.take(ids.size - 256).forEach { e ->
                if (ids.remove(e.key) != null) {
                    owners.remove(e.value)
                    WebNotify.cancel(appCtx, e.value)
                }
            }
            val key = if (cleanTag.isBlank()) "" else "$o|$cleanTag"
            val id = if (key.isBlank()) {
                5_000_000 + (seq.incrementAndGet() % 200_000)
            } else {
                ids.getOrPut(key) { 5_000_000 + (seq.incrementAndGet() % 200_000) }
            }
            // 记下这条通知是谁发的：close 时校验归属，防止一个页面批量关掉别站点的通知（BUG-47）
            owners[id] = o
            val ok = WebNotify.post(
                appCtx, o, u,
                WebNotify.clean(title, 120),
                WebNotify.clean(body, 600),
                silent, ongoing, id
            )
            if (ok) "ok:$id" else "blocked"
        } catch (_: Throwable) {
            "blocked"
        }
    }

    @JavascriptInterface
    fun close(t: String?, id: String?): String {
        return try {
            if (!valid(t)) return "bad-token"
            val o = origin
            val n = id?.toIntOrNull() ?: return "bad-id"
            if (n < 5_000_000 || n > 5_200_000) return "bad-id"
            // token 对整个浏览器会话一致，不可作为站点身份；按 id 归属校验
            // 必须是「自己发的」才能关：旧写法在 owners 为空时放行，任何站点都能按 id 关掉
            // 别人的通知（包括已驱逐的），跨站骚扰（BUG-49）
            if (owners[n] != o) return "bad-id"
            WebNotify.cancel(appCtx, n)
            owners.remove(n)
            val dead = ids.entries.filter { it.value == n }.map { it.key }
            dead.forEach { ids.remove(it) }
            "ok"
        } catch (_: Throwable) {
            "blocked"
        }
    }

    private companion object {
        val ID_RE = Regex("[A-Za-z0-9_.:-]{1,80}")
        val NOTIFY_JS = """
(function(){
  try {
    if (window.__roganNotifyInstalled) return;
    var T = __TOKEN__;
    var B = window.LuogenNotify;
    // 桥还没注入成功时不要标记已安装，onPageFinished 还会再补一次
    if (!B) return;
    window.__roganNotifyInstalled = true;
    var seq = 0;
    var cbs = {};
    window.__roganNotifyResult = function(id, result) {
      var cb = cbs[id];
      if (!cb) return;
      delete cbs[id];
      try { cb(result === 'granted' ? 'granted' : 'denied'); } catch(e) {}
    };
    function perm() {
      try { return B.permission(T) || 'denied'; } catch(e) { return 'denied'; }
    }
    // 很多站点先查 Permissions API，WebView 默认会把 notifications 当成不支持
    try {
      if (window.navigator && navigator.permissions && navigator.permissions.query) {
        var oldQuery = navigator.permissions.query.bind(navigator.permissions);
        navigator.permissions.query = function(desc) {
          try {
            if (desc && desc.name === 'notifications') {
              return Promise.resolve({
                state: perm(),
                onchange: null,
                addEventListener: function() {},
                removeEventListener: function() {}
              });
            }
          } catch(e) {}
          return oldQuery(desc);
        };
      }
    } catch(e) {}
    function req(cb) {
      var p = perm();
      if (p === 'granted' || p === 'denied') {
        if (cb) setTimeout(function(){ try { cb(p); } catch(e) {} }, 0);
        if (window.Promise) return Promise.resolve(p);
        return;
      }
      var id = 'n' + (++seq) + '_' + Date.now();
      if (!window.Promise) {
        cbs[id] = function(r){ if (cb) try { cb(r); } catch(e) {} };
        try { B.request(T, id); } catch(e) { delete cbs[id]; if (cb) cb('denied'); }
        return;
      }
      return new Promise(function(resolve) {
        cbs[id] = function(r) {
          if (cb) try { cb(r); } catch(e) {}
          resolve(r);
        };
        try { B.request(T, id); } catch(e) {
          delete cbs[id];
          if (cb) try { cb('denied'); } catch(_e) {}
          resolve('denied');
        }
      });
    }
    function N(title, opts) {
      if (!(this instanceof N)) throw new TypeError('Failed to construct Notification');
      opts = opts || {};
      if (perm() !== 'granted') throw new TypeError('Notification permission not granted');
      this.title = String(title == null ? '' : title);
      this.body = String(opts.body == null ? '' : opts.body);
      this.tag = String(opts.tag == null ? '' : opts.tag);
      this.data = opts.data;
      this.onclick = null;
      this.onshow = null;
      this.onclose = null;
      this.onerror = null;
      this.__id = '';
      var r;
      try {
        r = B.notify(T, this.title, this.body, this.tag, !!opts.silent, !!opts.requireInteraction);
      } catch(e) { throw new TypeError('Notification blocked'); }
      if (typeof r !== 'string' || r.indexOf('ok:') !== 0) {
        throw new TypeError('Notification blocked');
      }
      this.__id = r.substring(3);
      var self = this;
      setTimeout(function() {
        if (self.onshow) try { self.onshow({type:'show', target:self}); } catch(e) {}
      }, 0);
    }
    N.prototype.close = function() {
      try { B.close(T, this.__id || ''); } catch(e) {}
      if (this.onclose) try { this.onclose({type:'close', target:this}); } catch(e) {}
    };
    try {
      Object.defineProperty(N, 'permission', {
        get: function(){ return perm(); },
        configurable: false
      });
    } catch(e) {}
    N.requestPermission = req;
    N.maxActions = 2;
    window.Notification = N;
    try {
      if (window.ServiceWorkerRegistration && ServiceWorkerRegistration.prototype) {
        ServiceWorkerRegistration.prototype.showNotification = function(title, opts) {
          opts = opts || {};
          if (perm() !== 'granted') return Promise.reject(new TypeError('Notification permission not granted'));
          var r;
          try {
            r = B.notify(T, String(title == null ? '' : title), String(opts.body == null ? '' : opts.body),
              String(opts.tag == null ? '' : opts.tag), !!opts.silent, !!opts.requireInteraction);
          } catch(e) { return Promise.reject(new TypeError('Notification blocked')); }
          if (typeof r === 'string' && r.indexOf('ok:') === 0) return Promise.resolve();
          return Promise.reject(new TypeError('Notification blocked'));
        };
      }
    } catch(e) {}
  } catch(e) {}
})();
"""
    }
}

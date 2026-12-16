<div align="center">

<img src="docs/banner.png" width="100%" alt="缘由 Yuanyou"/>

# 缘由 · Yuanyou

**每一封，都有缘由。**

一个只连你自己邮箱的安卓邮件客户端 —— 直连 IMAP / SMTP，不经过任何中转服务器。

[![Release](https://img.shields.io/github/v/release/luogen-vip/Yuanyou?color=E9A76D&label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC)](https://github.com/luogen-vip/Yuanyou/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/luogen-vip/Yuanyou/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#技术栈)
[![License](https://img.shields.io/badge/%E8%BD%AF%E4%BB%B6%E6%8E%88%E6%9D%83-%E4%BB%85%E4%BE%9B%E4%B8%AA%E4%BA%BA%E4%BD%BF%E7%94%A8-C8A24B)](#授权)

</div>

---

## 这是什么

缘由是一个**你说了算**的邮箱客户端：账号密码只存在手机本地，凭据只发往邮箱服务商的服务器，中间没有任何第三方。

它不是"又一个套壳网页邮箱"，而是真的把 IMAP / SMTP 协议跑在手机上：收件走 IMAP IDLE 长连接，发件走多通道 SMTP 自动回落，断网、被系统杀后台都能自己爬起来继续收信。

| | |
|---|---|
| **包名** | `com.rogan.yuanyou` |
| **版本** | 3.6.0（versionCode 47） |
| **支持** | Android 8.0 及以上（minSdk 26 / targetSdk 34） |
| **体积** | 约 14 MB |
| **作者** | 罗根 |

---

## 界面

<table>
<tr>
<td align="center"><img src="docs/screenshots/01-mail-list.png" width="200"/><br/><sub>邮件列表 · 卡片流 + 发件人真实头像</sub></td>
<td align="center"><img src="docs/screenshots/02-sidebar.png" width="200"/><br/><sub>侧边栏 · 多账号，主邮箱置顶</sub></td>
<td align="center"><img src="docs/screenshots/05-chat.png" width="200"/><br/><sub>聊天模式 · 邮件叠成对话</sub></td>
<td align="center"><img src="docs/screenshots/08-detail.png" width="200"/><br/><sub>读信 · 信笺纸排版，不串样式</sub></td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/04-compose.png" width="200"/><br/><sub>写信 · 主题色 / 名片 / 定时发送</sub></td>
<td align="center"><img src="docs/screenshots/03-settings.png" width="200"/><br/><sub>设置 · 后台保活一眼看清状态</sub></td>
<td align="center"><img src="docs/screenshots/06-contact-brand-logo.png" width="200"/><br/><sub>机构发件人 · 自动取官方 logo</sub></td>
<td align="center"><img src="docs/screenshots/07-trash.png" width="200"/><br/><sub>回收站 · 可还原，摘要清爽</sub></td>
</tr>
</table>

---

## 功能

**收信**
- 支持 QQ / Foxmail / 163 / 126 / 139 / 189 / Gmail / Outlook / Hotmail / iCloud 以及任意自定义 IMAP 服务商
- 后台实时收信：前台服务 + IMAP IDLE 长连接，新信秒到，状态栏常驻一条静音通知
- 被系统清后台也能自愈：开机自启、崩溃重启看门狗、任务被划掉后自动复活
- 断网/切网自动重连，网络恢复立刻补收
- 点通知直达那封邮件；发送类通知分别跳到已发送 / 草稿·待发送

**发信**
- 多通道自动回落：已配置端口 → 465 SSL → 587 STARTTLS，逐条通道 + 逐条凭据尝试
- 微软账号走 OAuth2 授权（微软已停用密码登录），令牌过期自动刷新
- 发信自检：账号页一键"测试发信"，逐通道给出真实服务器回执
- 定时发送、草稿自动保存、已读回执、名片（vCard）、正文主题色

**读信**
- 信笺纸渲染：白底深字，图片自适应，表格/引用/pre 都不串版
- 裸 CSS 自动清洗，任何 HTML 邮件都不会显示成乱码
- 附件、内嵌图片、原文查看、分享、稍后提醒

**联系人**
- 发件人真实头像：QQ 号取 QQ 头像、其它邮箱取 Gravatar，机构域名自动抓官方 logo（含 `.ico` 自解析）
- 实在没有头像才用首字母，绝不张冠李戴
- 备注、名片、往来邮件、按人聚合的聊天模式

**其它**
- 桌面图标数字角标：未读几条就显示几条，读一封立刻减一（华为/荣耀/小米/三星/vivo/OPPO/索尼等厂商适配）
- 置顶邮件带琥珀图钉与「置顶」标签，一眼分辨是手动钉上去的
- 标签、星标、未读筛选、全局搜索、多选批量操作
- 排序：最新 / 最早 / 未读优先 / 发件人 A→Z
- 通知栏用应用专属小图标，发信进度提示收件人
- 全新设计语言「墨夜 · 信笺灯」：深墨底 + 暖光琥珀，卡片流替代分割线

---

## 下载与安装（请先看这一段）

到 [Releases](https://github.com/luogen-vip/Yuanyou/releases) 下载最新的 `Yuanyou-x.y.z.apk`。

官方包由作者私钥签名，**签名决定了能不能覆盖安装**，请对照自己手机上现在装的是哪一版：

| 你现在装的 | 能不能直接升级到 3.5.0 | 说明 |
|---|---|---|
| **3.1.0 ~ 3.4.0** | ✅ 可以，直接覆盖安装 | 3.1 起一直用同一把密钥，升级后账号、邮件、草稿全部保留 |
| **3.0.0**（最早的测试版） | ❌ 不行，必须先卸载 | 3.0.0 是早期临时密钥签的，和现在这把不是同一把。直接装会提示「应用未安装 / 签名不一致」 |
| 旧版 **云邮 / 罗根邮**（包名不同） | ➖ 不是升级关系 | 包名不同，可以和新版并存，装新版不会动旧版 |

### 如果是 3.0.0，卸载重装会丢什么

- **会丢**：手机上本地的缓存与设置（账号登录状态、草稿、标签、联系人备注、已下载的附件缓存）
- **不会丢**：服务器上的邮件一封都不会少——IMAP 里本来就是你邮箱里的原件，重新登录账号即可全部重新同步下来
- 判断依据：安装时系统提示「应用未安装」「与已安装应用签名不一致」，就是这一条

> 从 3.1.0 开始所有版本都用 `luogen-release.p12` 这把私钥签名，之后不会再出现这个问题。

## 和旧版「云邮」的关系

这个仓库原来是 **云邮（CloudMail）**，从 3.0 起整套重做为 **缘由**：

- 仓库改名 `CloudMail → Yuanyou`，历史提交、Star、Issue 全部保留
- 应用名、图标、UI、包名全部换新：`com.rogan.cloudmail → com.rogan.yuanyou`
- **新旧版可以共存**，装新版不会覆盖旧版，也不会动旧版的数据
- 旧「云邮 / 罗根邮」包名不同，可与新版共存，不构成升级关系
- 旧的 1.3.x 版本仍在 [Releases](https://github.com/luogen-vip/Yuanyou/releases) 里，随时可回退

---

## 从源码构建

```bash
git clone https://github.com/luogen-vip/Yuanyou.git
cd Yuanyou

# 需要 JDK 17 + Android SDK 34
./gradlew :app:assembleDebug     # 调试包
./gradlew :app:assembleRelease   # 正式包（需自备签名）
```

正式版签名读取根目录 `keystore.properties`（不进仓库）：

```properties
storeFile=../your-release.p12
storePassword=******
keyAlias=your-alias
keyPassword=******
storeType=PKCS12
```

没有这个文件时只出未签名包，`assembleDebug` 不受影响。CI 里通过仓库 Secrets 注入。

### 技术栈

Kotlin · Jetpack Compose（Material 3）· Room · WorkManager · Coroutines · Coil · OkHttp · JavaMail

---

## 版本历史

完整更新日志见 [CHANGELOG.md](CHANGELOG.md)。

<details>
<summary><b>3.5.0</b> — 连点返回黑屏、多选操作条、机构头像</summary>

- 修复连点返回把回退栈弹空导致整屏变黑、再按返回直接退出 APP
- 修复长按多选时操作条动作被挤出屏幕、"写邮件"悬浮球压住删除按钮
- 机构头像重写抓取策略：已知大厂直连、失败只记 3 分钟并自动重试，微软四色方块真正显示
- 后台时暂停列表/聊天轮询，降低耗电与被系统回收概率
- 新增崩溃留档（设置 → 关于缘由 可查看/复制）
</details>

<details>
<summary><b>3.4.0</b> — 机构头像解析、摘要清洗</summary>

- 自研 ICO 解析：微软这类只提供 `.ico` 的站点图标终于能显示（取最大尺寸，128×128）
- 列表摘要不再显示 CSS 代码，历史邮件无需清库即刻正常
- 发件人名去重，"罗根 罗根"合并为一个
</details>

<details>
<summary><b>3.3.0</b> — 通知栏与头像</summary>

- 通知小图标换成应用专属剪影，发信通知带收件人，来信通知带发件人头像
- 新增真实头像加载（QQ / Gravatar / 机构域名），取不到才回首字母
</details>

<details>
<summary><b>3.2.0</b> — 发信与排序</summary>

- 微软账号补全官方 SMTP 主机，连接超时收紧到 10 秒
- 新增发信自检，逐通道报告真实结果
- 排序改为「未读优先 / 发件人 A→Z」，修复按体积排序无效
- 正文改为信笺纸渲染，图片表格不再溢出

</details>

<details>
<summary><b>3.1.0</b> — 保活与主邮箱</summary>

- 重写发信投递：多通道回落 + OAuth 令牌刷新，一封信用同一个 Message-ID 不再发成两封
- 后台保活：开机自启、任务划掉复活、12 分钟看门狗
- 主邮箱在侧边栏与设置页置顶

</details>

<details>
<summary><b>3.0.0</b> — 全新「缘由」</summary>

- 整套 UI 重做：墨夜 · 信笺灯设计语言、卡片流、自绘顶栏、设置分区
- 修复自己给自己发信出现两封（Message-ID 规范化去重）

</details>

---

## 授权

源码公开仅供学习与个人使用；**请勿直接二次分发修改版，或以本应用名义发布**。应用图标、名称「缘由」及作者署名保留所有权利。

---

<div align="center">
<sub>缘由 · 每一封，都有缘由　|　作者：罗根</sub>
</div>

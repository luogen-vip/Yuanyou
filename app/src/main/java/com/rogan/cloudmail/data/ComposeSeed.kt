package com.rogan.cloudmail.data

/** 分享文件：真名(展示用) + 应用私有目录里的本地副本 */
data class SharedFile(
    val name: String,
    val path: String,
    val mime: String,
    val shownName: String = name
)

/**
 * 从外部带进写邮件页的初始内容：mailto:、系统分享、选中文字菜单都用这一份结构。
 */
data class ComposeSeed(
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    /** 密送：mailto 里的 bcc 以前被并进抄送，收件人之间互相看得到「应该是密送的人」 */
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
    val files: List<SharedFile> = emptyList(),
    /** 空=新写、reply=回复、forward=转发：只影响发信通知的措辞 */
    val kind: String = ""
)

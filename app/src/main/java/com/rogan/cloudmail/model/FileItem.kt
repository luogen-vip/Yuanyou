package com.rogan.cloudmail.model

/** 浏览器/下载模块共享的最小文件描述（文件管家移植时只用到这三个字段） */
data class FileItem(
    val path: String,
    val name: String = path.substringAfterLast('/'),
    val mime: String = "application/octet-stream"
)

fun extOf(path: String): String = path.substringAfterLast('.', "").lowercase()

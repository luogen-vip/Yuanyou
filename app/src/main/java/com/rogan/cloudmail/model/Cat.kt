package com.rogan.cloudmail.model

/** 下载保存分类：与文件管家同名，供下载面板按类型归档展示 */
enum class Cat(val title: String) {
    FILE("我的文件"),
    IMAGE("图片"),
    VIDEO("视频"),
    AUDIO("音频"),
    DOC("文档"),
    APP("应用"),
    ARCHIVE("压缩包"),
    DOWNLOAD("下载")
}

package com.rogan.cloudmail.data

/**
 * LIKE 查询的关键字转义。
 *
 * 搜索框里输入 % 、_ 或反斜杠时，SQLite 会把它们当通配符/转义符处理：
 * 搜 "100%" 会变成「100 开头的全部」，搜 "\" 直接语法错误闪退。
 * DAO 里已经写了 ESCAPE '\\'，这里把关键字里的特殊字符补上反斜杠即可。
 */
fun likeEscape(raw: String): String = raw
    .replace("\\", "\\\\")
    .replace("%", "\\%")
    .replace("_", "\\_")

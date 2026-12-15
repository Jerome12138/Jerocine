package com.jerocine.shell.data

fun addSearchHistory(
    history: List<String>,
    keyword: String,
    limit: Int = 10,
): List<String> {
    val trimmed = keyword.trim()
    if (trimmed.isBlank()) return history
    val lower = trimmed.lowercase()
    val filtered = history.filterNot { it.lowercase() == lower }
    return (listOf(trimmed) + filtered).take(limit.coerceAtLeast(0))
}

fun removeSearchHistory(history: List<String>, keyword: String): List<String> {
    val lower = keyword.trim().lowercase()
    return history.filterNot { it.lowercase() == lower }
}

fun hotSearchKeywords(categories: List<NavCategory>, limit: Int = 10): List<String> =
    categories
        .map { it.name.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .take(limit.coerceAtLeast(0))

fun applySearchKeyboardKey(value: String, key: String): String = when (key) {
    "BACKSPACE" -> value.dropLast(1)
    "CLEAR" -> ""
    "SPACE" -> value + " "
    else -> value + key
}

/**
 * 清掉「本词的前缀」条目（2026-12-14）。
 *
 * 端侧是「输入即搜」，如果按输入停顿记历史，就会落下 `X` / `XZ` / `XZJ` 三条 ——
 * 既不是用户想搜的词，也把历史列表撑满。web 是「提交时记一条」，天然没这个问题。
 * 规则：若旧条目是新词的**严格前缀**，则丢弃旧条目（等价于「这次真正要搜的是更长的那个」）。
 */
fun removePrefixesOf(history: List<String>, keyword: String): List<String> {
    val lower = keyword.trim().lowercase()
    if (lower.isEmpty()) return history
    return history.filterNot { item ->
        val h = item.trim().lowercase()
        h.isNotEmpty() && h != lower && lower.startsWith(h)
    }
}

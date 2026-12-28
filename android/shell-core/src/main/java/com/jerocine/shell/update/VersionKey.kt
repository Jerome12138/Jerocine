package com.jerocine.shell.update

/**
 * 版本大小比较的**唯一口径**（2026-12-28 用户：把版本号每一位补齐成定宽数字，再把构建号接在后面统一判断）。
 *
 * 做法：把 (版本号, 构建号) 拼成**一个定宽零填充的数字串**，比较就是直接比串（等长时字典序 == 数值序）：
 *
 *   版本号前三段各补 3 位（000–999），构建号补 4 位（0000–9999），合计 13 位：
 *   ("1.2.0", 1234) → "0010020001234"
 *   ("1.2.1", 1000) → "0010020011000"   // 版本号更大 → 更新（构建号小也一样）
 *   ("1.2.0", 1235) → "0010020001235"   // 版本号相同 → 由最后 4 位（构建号）分大小
 *
 * 版本号不是纯点分数字（空串 / 带后缀 / 老包没填）→ 前三段按 000，只剩最后 4 位的构建号参与比较。
 * 版本号超过 3 段只取前 3 段（本项目的版本号就是 x.y.z）。
 *
 * 某段超出位宽（构建号 ≥ 10000 之类）时定宽串会变长、直接比串不再正确 —— 那种情况 [compareVersion]
 * 自动退回逐段数字比较，结论仍然正确。
 *
 * 与服务端 `server/internal/versionkey`、管理端 `appVersionName.ts` 的 versionKey/compareVersions 等价。
 */
object VersionKey {

    /** 版本号取几段 */
    const val NAME_SEGMENTS = 3

    /** 版本号每段补齐到几位（000–999） */
    const val NAME_WIDTH = 3

    /** 构建号补齐到几位（0000–9999） */
    const val CODE_WIDTH = 4

    /** 定宽 key 总长（3*3 + 4 = 13）；长度不等于它就是有段溢出了位宽 */
    const val KEY_LEN = NAME_SEGMENTS * NAME_WIDTH + CODE_WIDTH

    /**
     * (版本号, 构建号) → 定宽零填充数字串（前 3 段各 3 位 + 构建号 4 位）。
     *
     *   of("1.2.0", 1234) → "0010020001234"
     *   of("1.2", 1234)   → "0010020001234"（缺位补 0）
     *   of("", 1234)      → "0000000001234"（版本号解析不了，只剩构建号）
     */
    fun of(versionName: String?, versionCode: Long): String {
        val parts = parseName(versionName)
        val sb = StringBuilder(KEY_LEN)
        for (i in 0 until NAME_SEGMENTS) {
            val v = parts?.getOrNull(i) ?: 0L
            sb.append(v.toString().padStart(NAME_WIDTH, '0'))
        }
        sb.append(versionCode.toString().padStart(CODE_WIDTH, '0'))
        return sb.toString()
    }

    /** 直接比两个定宽 key（等长 → 字典序就是数值序），返回 -1 / 0 / 1。 */
    fun compare(a: String, b: String): Int = when {
        a == b -> 0
        a < b -> -1
        else -> 1
    }

    /**
     * 直接拿 (版本号, 构建号) 比大小，返回 -1 / 0 / 1。
     *
     * 正常情况下就是比 [of] 拼出来的定宽数字串；某段溢出位宽（串长不等于 [KEY_LEN]，
     * 如构建号 ≥ 10000）时退回逐段数字比较，保证结论仍然正确。
     */
    fun compareVersion(aName: String?, aCode: Long, bName: String?, bCode: Long): Int {
        val ka = of(aName, aCode)
        val kb = of(bName, bCode)
        if (ka.length == KEY_LEN && kb.length == KEY_LEN) return compare(ka, kb)
        return compareParts(parseName(aName), aCode, parseName(bName), bCode)
    }

    /** 溢出兜底：版本号段（缺位按 0）+ 构建号逐段比数字。 */
    private fun compareParts(aParts: List<Long>?, aCode: Long, bParts: List<Long>?, bCode: Long): Int {
        val a = ArrayList<Long>(NAME_SEGMENTS + 1)
        val b = ArrayList<Long>(NAME_SEGMENTS + 1)
        for (i in 0 until NAME_SEGMENTS) {
            a.add(aParts?.getOrNull(i) ?: 0L)
            b.add(bParts?.getOrNull(i) ?: 0L)
        }
        a.add(aCode)
        b.add(bCode)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0L }
            val y = b.getOrElse(i) { 0L }
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    /** "v1.2.0" → [1, 2, 0]；不是纯点分数字（空串 / 带后缀 / 负数段）返回 null。允许前缀 v/V 与首尾空白。 */
    fun parseName(v: String?): List<Long>? {
        val t = v?.trim().orEmpty().removePrefix("v").removePrefix("V")
        if (t.isEmpty()) return null
        val out = ArrayList<Long>()
        for (seg in t.split(".")) {
            if (seg.isEmpty() || seg.any { !it.isDigit() }) return null
            out.add(seg.toLongOrNull() ?: return null)
        }
        return out
    }
}

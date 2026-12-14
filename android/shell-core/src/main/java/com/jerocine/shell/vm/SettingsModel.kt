package com.jerocine.shell.vm

// 服务器地址归一化已下沉 core: com.jerocine.player.data.ServerUrl.normalize
// (原 normalizeServerUrl 与 web 壳 ServerNavigationPolicy.hostOf 语义相邻、各写一份 → 合并;
//  单测见 player-core 的 ServerUrlTest)

fun reduceMotionLabel(mode: String): String = when (mode) {
    "on" -> "减少"
    "off" -> "完整"
    else -> "自动"
}

/**
 * 设置抽屉里「减少动效」这一行显示的文案（2026-12-14 用户：自动档看不出实际用的是哪种）。
 *
 * 自动档按设备能力解析成 LITE/FULL 两档之一，但抽屉原来只写「自动」——
 * 用户在低配设备上看不出实际生效的是哪个视觉规格。这里把解析结果一并显示：
 * 「自动 · 精简」/「自动 · 完整」，手动档保持单值。
 */
fun reduceMotionLabelWithTier(mode: String, liteTier: Boolean): String = when (mode) {
    "on" -> "减少"
    "off" -> "完整"
    else -> if (liteTier) "自动 · 精简（LITE）" else "自动 · 完整（FULL）"
}

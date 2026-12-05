package com.jerocine.shell.motion

/**
 * 视觉档位（M3 Task 17）。两档已定（D1）：
 * - [LITE]：低配 —— 关闭「膜与帧」（模糊、大图、预取、转场），尺寸/网格/行高/焦点顺序不变
 * - [FULL]：其余设备 —— 完整效果
 *
 * 判定规则只在 [VisualTierResolver] 一处定义。
 */
enum class VisualTier { LITE, FULL }
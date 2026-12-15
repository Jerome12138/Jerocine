/**
 * 缓冲档位预设 —— 播放页设置面板的**唯一事实源**。
 *
 * 为什么单独成文件（2026-12-15）：`desc` 里的「N路预取」必须等于
 * `usePlayer` 的 `PREFETCH_INFLIGHT_BY_TIER[i]`。这段文案长期写着
 * 「流畅·并发2 / 极致·并发4」，而预取器一直没接收 `maxInflight`（实跑恒 2），
 * 也就是说面板对用户撒了 20 天的谎。
 *
 * 抽出来是为了让测试能直接断言「文案 ⇄ 实际值」一致 —— `<script setup>`
 * 里不能 `export`，留在组件内测不到。
 */

/** preload 语义同 HTML <video>：省流不预载、标准只拉元数据、流畅/极致自动。 */
export type BufferPreload = 'none' | 'metadata' | 'auto'

export interface BufferPreset {
  key: string
  label: string
  /** 面板展示文案。若含「N路预取」，N 必须等于 PREFETCH_LANES_BY_TIER[档位]。 */
  desc: string
  preload: BufferPreload
}

/**
 * 索引即档位：0 省流 / 1 标准（默认）/ 2 流畅 / 3 极致。
 *
 * `as const` 保留**元组**形状（调用方 `BUFFER_PRESETS[1]` 不会变成 `T | undefined`）；
 * `satisfies` 再校验每个元素的字段/字面量符合 `BufferPreset`。
 */
export const BUFFER_PRESETS = [
  { key: 'saver', label: '省流', desc: '缓冲15s', preload: 'none' },
  { key: 'normal', label: '标准', desc: '缓冲40s · 1路预取', preload: 'metadata' },
  { key: 'smooth', label: '流畅', desc: '缓冲60s · 2路预取', preload: 'auto' },
  { key: 'ultra', label: '极致', desc: '缓冲120s · 4路预取', preload: 'auto' }
] as const satisfies readonly BufferPreset[]

/** 下一集预取提前量（秒）—— 不随缓冲档位变化，固定用默认值（用户 2026-11-25 要求）。 */
export const NEXT_EP_PREFETCH_LEAD_S = 60
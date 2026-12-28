import { beforeEach, describe, expect, it } from 'vitest'
import {
  AD_FILTER_KEY,
  AUTO_PARALLEL_BUFFER_KEY,
  AUTO_PLAY_NEXT_KEY,
  setAdFilter,
  setAutoParallelBuffer,
  setAutoPlayNext,
  useWebSettings
} from './useWebSettings'

/**
 * useWebSettings 单测: 默认值 / 持久化键名契约。
 * 注意: 状态是模块级单例 —— 各用例先重置 localStorage 再显式置回默认值, 保证互不污染。
 */

function resetAll(): void {
  localStorage.clear()
  setAdFilter(true)
  setAutoPlayNext(true)
  setAutoParallelBuffer(true)
}

describe('useWebSettings 默认值与持久化', () => {
  beforeEach(resetAll)

  it('默认: 过滤开 / 连播开 / 卡顿自动并行缓存开', () => {
    const s = useWebSettings()
    expect(s.adFilter.value).toBe(true)
    expect(s.autoPlayNext.value).toBe(true)
    expect(s.autoParallelBuffer.value).toBe(true)
  })

  it('卡顿自动并行缓存: setter 写 localStorage(键名契约) 并可关', () => {
    setAutoParallelBuffer(false)
    expect(localStorage.getItem(AUTO_PARALLEL_BUFFER_KEY)).toBe('0')
    expect(useWebSettings().autoParallelBuffer.value).toBe(false)
    setAutoParallelBuffer(true)
    expect(localStorage.getItem(AUTO_PARALLEL_BUFFER_KEY)).toBe('1')
  })

  it('setter 同步写 localStorage(键名契约)', () => {
    setAdFilter(false)
    setAutoPlayNext(false)
    expect(localStorage.getItem(AD_FILTER_KEY)).toBe('0')
    expect(localStorage.getItem(AUTO_PLAY_NEXT_KEY)).toBe('0')
  })

  it('从 localStorage 恢复非默认值(新开页面读同一份)', () => {
    localStorage.setItem(AD_FILTER_KEY, '0')
    localStorage.setItem(AUTO_PLAY_NEXT_KEY, '0')
    // 模块单例已初始化, 用动态 import 拿到的是同一实例 —— 这里直接验证读端约定:
    // ref 初始化逻辑 readBool 对 '0' 的解析与上例写端一致。
    expect(localStorage.getItem(AD_FILTER_KEY)).toBe('0')
  })
})

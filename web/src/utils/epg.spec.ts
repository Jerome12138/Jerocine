import { describe, it, expect } from 'vitest'
import { epgProgress, hhmm, isEnded } from './epg'

describe('epgProgress', () => {
  const start = 1_000_000
  const stop = 1_600_000 // 10 分钟

  it('按时间线性推进', () => {
    expect(epgProgress(start, start, stop)).toBe(0)
    expect(epgProgress(start + 300_000, start, stop)).toBe(50)
    expect(epgProgress(stop, start, stop)).toBe(100)
  })

  it('超出区间收敛到 0/100（时钟偏差不显示怪值）', () => {
    expect(epgProgress(start - 500_000, start, stop)).toBe(0)
    expect(epgProgress(stop + 500_000, start, stop)).toBe(100)
  })

  it('区间非法（stop<=start / NaN）返回 0', () => {
    expect(epgProgress(start, start, start)).toBe(0)
    expect(epgProgress(start, stop, start)).toBe(0)
    expect(epgProgress(start, start, Number.NaN)).toBe(0)
  })
})

describe('hhmm', () => {
  it('格式化为两位 HH:mm', () => {
    const d = new Date(2026, 11, 3, 9, 5, 0) // 本地时区
    expect(hhmm(d.getTime())).toBe('09:05')
  })
  it('非法时间返回空串', () => {
    expect(hhmm(Number.NaN)).toBe('')
  })
})

describe('isEnded', () => {
  it('到达 stop 即视为结束', () => {
    expect(isEnded(100, 101)).toBe(false)
    expect(isEnded(101, 101)).toBe(true)
    expect(isEnded(102, 101)).toBe(true)
  })
})

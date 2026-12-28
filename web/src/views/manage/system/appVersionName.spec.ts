import { describe, expect, it } from 'vitest'
import { bumpLastNumber, compareVersionNames, parseVersionName } from './appVersionName'

/**
 * APK 版本页 · 版本号 / 构建号 口径（2026-12-28）。
 *
 * 用户要求：版本号（原 versionName）不能小于当前渠道版本；构建号（原 versionCode）必须大于当前渠道版本；
 * 新增版本时版本号自动按当前最新的版本号 +1（最后一段数字 +1）。
 */
describe('版本号比较（不能小于当前渠道版本）', () => {
  it('点分数字逐段比', () => {
    expect(compareVersionNames('1.2.0', '1.2.0')).toBe(0)
    expect(compareVersionNames('1.2.0', '1.1.9')).toBe(1)
    expect(compareVersionNames('1.1.9', '1.2.0')).toBe(-1)
    expect(compareVersionNames('1.10.0', '1.9.9')).toBe(1)
  })

  it('缺位按 0：1.2 == 1.2.0', () => {
    expect(compareVersionNames('1.2', '1.2.0')).toBe(0)
    expect(compareVersionNames('1.2', '1.2.1')).toBe(-1)
  })

  it('容忍 v 前缀与首尾空白', () => {
    expect(compareVersionNames(' v1.2.0 ', '1.2.0')).toBe(0)
  })

  it('解析不了就返回 null（不瞎判）', () => {
    expect(parseVersionName('1.2.0-beta')).toBeNull()
    expect(compareVersionNames('abc', '1.2.0')).toBeNull()
  })
})

describe('版本号自动 +1（最后一段数字 +1）', () => {
  it('1.2.0 → 1.2.1；1.2.9 → 1.2.10（按数字进位，不是字符串拼接）', () => {
    expect(bumpLastNumber('1.2.0')).toBe('1.2.1')
    expect(bumpLastNumber('1.2.9')).toBe('1.2.10')
  })
  it('单段 / 两段都适用；无数字返回空串', () => {
    expect(bumpLastNumber('3')).toBe('4')
    expect(bumpLastNumber('v1.2')).toBe('v1.3')
    expect(bumpLastNumber('')).toBe('')
    expect(bumpLastNumber('abc')).toBe('')
  })
})
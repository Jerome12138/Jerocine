import { describe, expect, it } from 'vitest'
import {
  bumpLastNumber,
  compareVersionNames,
  compareVersions,
  parseVersionName,
  versionKey,
  VERSION_KEY_LEN
} from './appVersionName'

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
/**
 * 统一口径（2026-12-28 用户：把版本号每一位补齐成定宽数字，再把构建号接在后面统一判断）：
 * 前三段各补 3 位 + 构建号补 4 位 → 13 位定宽数字串，直接比串。与后端 versionkey、安卓 VersionKey 同口径。
 */
describe('versionKey（定宽补齐：版本号 3×3 位 + 构建号 4 位）', () => {
  it('1.2.0 + 1234 → 0010020001234', () => {
    expect(versionKey('1.2.0', 1234)).toBe('0010020001234')
    expect(versionKey('1.2.0', 1234).length).toBe(VERSION_KEY_LEN)
  })

  it('缺位补 0：1.2 与 1.2.0 等价；只填一段也补成 3 段', () => {
    expect(versionKey('1.2', 1234)).toBe('0010020001234')
    expect(versionKey('1', 7)).toBe('0010000000007')
  })

  it('容忍 v 前缀 / 首尾空白；版本号解析不了 → 前三段 000', () => {
    expect(versionKey(' v1.2.1 ', 9)).toBe('0010020010009')
    expect(versionKey('', 1234)).toBe('0000000001234')
    expect(versionKey('1.2.0-beta', 5)).toBe('0000000000005')
  })

  it('超过 3 段只取前 3 段', () => {
    expect(versionKey('1.2.0.5', 9)).toBe('0010020000009')
  })
})

describe('compareVersions（版本号 + 构建号一起判）', () => {
  const v = (versionName: string, versionCode: number) => ({ versionName, versionCode })

  it('版本号不同 → 以版本号为准（构建号再大也不算新）', () => {
    expect(compareVersions(v('1.2.9', 9999), v('1.3.0', 1000))).toBe(-1)
    expect(compareVersions(v('1.3.0', 1000), v('1.2.9', 9999))).toBe(1)
  })

  it('版本号相同 → 比构建号（定宽串最后 4 位）', () => {
    expect(compareVersions(v('1.3.0', 1300), v('1.3.0', 1300))).toBe(0)
    expect(compareVersions(v('1.3.0', 1301), v('1.3.0', 1300))).toBe(1)
    expect(compareVersions(v('1.3.0', 1299), v('1.3.0', 1300))).toBe(-1)
  })

  it('版本号逐段比数字（不是字符串比）：1.10.0 > 1.9.9', () => {
    expect(compareVersions(v('1.10.0', 1), v('1.9.9', 9999))).toBe(1)
  })

  it('版本号解析不了 → 前三段 000，比不过有版本号的；两边都没版本号时只比构建号', () => {
    expect(compareVersions(v('', 1300), v('1.3.0', 1300))).toBe(-1)
    expect(compareVersions(v('', 1300), v('', 1300))).toBe(0)
    expect(compareVersions(v('', 1301), v('', 1300))).toBe(1)
  })

  it('溢出位宽（构建号 ≥ 10000）→ 退回逐段数字比，结论仍正确', () => {
    expect(compareVersions(v('1.2.0', 12345), v('1.2.0', 9999))).toBe(1)
    expect(compareVersions(v('1.2.0', 9999), v('1.2.0', 12345))).toBe(-1)
    expect(compareVersions(v('1.2.0', 12345), v('1.3.0', 1))).toBe(-1)
  })
})

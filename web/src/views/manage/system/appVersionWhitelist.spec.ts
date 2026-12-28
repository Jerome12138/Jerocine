import { describe, expect, it } from 'vitest'
import { whitelistIds, whitelistNames } from './appVersionWhitelist'

/**
 * 管理端 APK 版本页 · 灰度白名单展示（2026-12-28）。
 *
 * 用户口径：白名单要在表格里显示**用户名**（不是 ID），选人用选择器直接选系统已有用户。
 * 白名单在库里是用户 ID 的字符串数组（服务端 versionVisibleTo 就是按这个比），
 * 所以这里锁「ID → 用户名」的映射与兜底（删掉的用户不能静默消失）。
 */
describe('灰度白名单展示', () => {
  const names = { '10000': 'jerome', '10001': 'claudebot', '10002': 'yajing' }

  it('ID 数组 → 用户名数组', () => {
    expect(whitelistNames(['10001', '10002'], names)).toEqual(['claudebot', 'yajing'])
  })

  it('空/null/缺失 = 全量（返回空数组）', () => {
    expect(whitelistNames([], names)).toEqual([])
    expect(whitelistNames(null, names)).toEqual([])
    expect(whitelistNames(undefined, names)).toEqual([])
  })

  it('查无此用户（已被删）退回 #id，不能静默消失', () => {
    expect(whitelistNames(['99999'], names)).toEqual(['#99999'])
  })

  it('数字型 id 与字符串型 id 同口径；空串/重复去掉', () => {
    expect(whitelistIds([10001, '10001', '', '  ', '10002'])).toEqual(['10001', '10002'])
    expect(whitelistNames([10001], names)).toEqual(['claudebot'])
  })

})

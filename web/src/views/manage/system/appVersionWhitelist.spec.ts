import { describe, expect, it } from 'vitest'
import { whitelistIds, whitelistNames, versionGroupKey } from './appVersionWhitelist'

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

/**
 * 分组键（2026-12-28 晚间）：channel + 发布范围（白名单按集合比）。
 * 与服务端 whitelistGroupKey 同口径 —— 组内已有生效版本时不能再让别的生效。
 */
describe('versionGroupKey（渠道 + 发布范围）', () => {
  it('同渠道 + 名单顺序/空白/重复无关 → 同组', () => {
    expect(versionGroupKey({ channel: 1, whitelist: ['10002', '10001'] })).toBe(
      versionGroupKey({ channel: 1, whitelist: [' 10001 ', '10002', '10001'] })
    )
  })

  it('空名单与缺失同组；非空名单与空名单不同组', () => {
    expect(versionGroupKey({ channel: 0 })).toBe(versionGroupKey({ channel: 0, whitelist: [] }))
    expect(versionGroupKey({ channel: 0, whitelist: [] })).not.toBe(
      versionGroupKey({ channel: 0, whitelist: ['10001'] })
    )
  })

  it('同名单不同渠道不是同组', () => {
    expect(versionGroupKey({ channel: 0, whitelist: ['10001'] })).not.toBe(
      versionGroupKey({ channel: 1, whitelist: ['10001'] })
    )
  })
})

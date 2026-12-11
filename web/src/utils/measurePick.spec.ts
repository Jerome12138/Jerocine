import { describe, expect, it } from 'vitest'
import { pickEpisodeForMeasure } from './measurePick'

/**
 * 测速选集：必须按 epid 挑「同一集」，而不是按下标。
 *
 * 线上动机（2026-12-11）：各源集数/起始不同 —— 下标 2 在 A 源是第 3 集、在 B 源是第 1 集，
 * 按下标测出来的「最快线路」测的不是同一集，排名失真。
 */
const ep = (epid: string, link: string): { epid?: string; link: string } => ({ epid, link })

describe('pickEpisodeForMeasure', () => {
  it('按 epid 命中：即使下标不同也取同一集', () => {
    const a = [ep('e1', 'a1'), ep('e2', 'a2'), ep('e3', 'a3')]
    // B 源少了前两集 ⇒ 同一集在下标 0
    const b = [ep('e3', 'b3'), ep('e4', 'b4')]
    expect(pickEpisodeForMeasure(a, 2, 'e3')!.link).toBe('a3')
    expect(pickEpisodeForMeasure(b, 2, 'e3')!.link).toBe('b3')
  })

  it('该源没有 epid ⇒ 退回同下标（仍要测得到东西）', () => {
    const b = [{ link: 'b0' }, { link: 'b1' }, { link: 'b2' }]
    expect(pickEpisodeForMeasure(b, 1, 'e3')!.link).toBe('b1')
  })

  it('epid 匹配不上 ⇒ 退回同下标，越界退首集', () => {
    const a = [ep('e1', 'a1'), ep('e2', 'a2')]
    expect(pickEpisodeForMeasure(a, 1, 'e9')!.link).toBe('a2')
    expect(pickEpisodeForMeasure(a, 9, 'e9')!.link).toBe('a1')
  })

  it('空列表 ⇒ undefined（调用方按测失败处理）', () => {
    expect(pickEpisodeForMeasure([], 0, 'e1')).toBeUndefined()
  })

  it('epid 为空串 ⇒ 直接按下标（不看 epid 字段）', () => {
    const a = [ep('e1', 'a1'), ep('', 'a2')]
    expect(pickEpisodeForMeasure(a, 1, '')!.link).toBe('a2')
  })
})
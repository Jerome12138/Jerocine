import { describe, it, expect, vi } from 'vitest'
import { useRowTabs } from './useRowTabs'
import type { Card } from '@/types/film'

/**
 * 首页行内子分类 tab 状态机（2026-12-28 用户：点击后才加载 + loading）。
 */
const card = (mid: number) => ({ mid, name: `片${mid}` }) as unknown as Card

describe('useRowTabs', () => {
  it('tab 0（全部）→ 不发请求、items 置 null（用行默认数据）', async () => {
    const { stateOf, select } = useRowTabs()
    const load = vi.fn()
    await select('c1', 0, load)
    expect(load).not.toHaveBeenCalled()
    expect(stateOf('c1').active).toBe(0)
    expect(stateOf('c1').items).toBeNull()
    expect(stateOf('c1').loading).toBe(false)
  })

  it('选子分类 → 调 load、期间 loading=true、完成后 items 为结果', async () => {
    const { stateOf, select } = useRowTabs()
    let resolve!: (v: Card[]) => void
    const load = vi.fn(() => new Promise<Card[]>((r) => (resolve = r)))
    const p = select('c1', 11, load)
    expect(stateOf('c1').active).toBe(11)
    expect(stateOf('c1').loading).toBe(true)
    expect(stateOf('c1').items).toBeNull()
    resolve([card(1), card(2)])
    await p
    expect(stateOf('c1').loading).toBe(false)
    expect(stateOf('c1').items?.map((c) => c.mid)).toEqual([1, 2])
    expect(load).toHaveBeenCalledTimes(1)
  })

  it('同一 tab 结果缓存：切走再切回不重复拉', async () => {
    const { select } = useRowTabs()
    const load = vi.fn(async () => [card(1)])
    await select('c1', 11, load)
    await select('c1', 0, load)
    await select('c1', 11, load)
    expect(load).toHaveBeenCalledTimes(1)
  })

  it('连点不同 tab：后发先至时丢弃过期响应（不覆盖当前 tab）', async () => {
    const { stateOf, select } = useRowTabs()
    let r1!: (v: Card[]) => void
    let r2!: (v: Card[]) => void
    const p1 = select('c1', 11, () => new Promise<Card[]>((r) => (r1 = r)))
    const p2 = select('c1', 12, () => new Promise<Card[]>((r) => (r2 = r)))
    r2([card(20)])
    await p2
    r1([card(10)]) // 过期响应晚到
    await p1
    expect(stateOf('c1').active).toBe(12)
    expect(stateOf('c1').items?.map((c) => c.mid)).toEqual([20])
    expect(stateOf('c1').loading).toBe(false)
  })

  it('加载失败 → 回退到「全部」并抛错（调用方 toast）', async () => {
    const { stateOf, select } = useRowTabs()
    await expect(select('c1', 11, async () => Promise.reject(new Error('boom')))).rejects.toThrow('boom')
    expect(stateOf('c1').active).toBe(0)
    expect(stateOf('c1').items).toBeNull()
    expect(stateOf('c1').loading).toBe(false)
  })
})

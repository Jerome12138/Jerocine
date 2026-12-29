import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import EpidDeriveCard from './EpidDeriveCard.vue'
import type { EpidFunnelReport, EpidOverrideListResp, EpidReport } from '@/api/manage/epid'

const h = vi.hoisted(() => ({
  report: vi.fn(),
  alignmentFunnel: vi.fn(),
  alignmentFunnelRefresh: vi.fn(),
  overridesList: vi.fn(),
  deriveAll: vi.fn(),
  toast: vi.fn(),
  confirm: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    epid: {
      report: h.report,
      alignmentFunnel: h.alignmentFunnel,
      alignmentFunnelRefresh: h.alignmentFunnelRefresh,
      overridesList: h.overridesList,
      deriveAll: h.deriveAll
    }
  }
}))
vi.mock('@/api/http', () => ({ toast: h.toast }))
vi.mock('@/composables/useConfirm', () => ({ confirm: h.confirm }))

function report(over: Partial<EpidReport> = {}): EpidReport {
  return {
    status: {
      running: false,
      mode: 'fill',
      startedAt: 0,
      cursor: 0,
      hotPhase: false,
      scanned: 0,
      rebuilt: 0,
      batches: 0,
      elapsedSec: 0,
      scanRate: 0,
      rebuildRate: 0
    },
    derivedRows: 0,
    emptyEpidRows: 0,
    alignedGroups: 0,
    totalGroups: 0,
    alignmentPct: 0,
    byFromSrc: {},
    deriving: false,
    onlyProgress: false,
    metricsAt: 0,
    metricsStale: false,
    classAlignment: [],
    classAlignmentAll: {
      pid: 0,
      category: '全部',
      totalSlots: 0,
      alignedSlots: 0,
      slotPct: 0,
      totalMks: 0,
      alignedMks: 0,
      mkPct: 0
    },
    emptyByShape: [],
    progress: {
      countingAvailable: true,
      derivedRows: 1000,
      derivedSrcRows: 900,
      srcRows: 1000,
      remainSrcRows: 100,
      scanned: 0,
      rebuilt: 0,
      batches: 0,
      elapsedSec: 0,
      scanRate: 0,
      rebuildRate: 0,
      etaSec: 0,
      movieComplete: 80,
      movieTotal: 100,
      missingSrcRows: 100,
      movieStatAt: Date.now(),
      movieStatStale: false
    },
    ...over
  }
}

function funnel(over: Partial<EpidFunnelReport> = {}): EpidFunnelReport {
  return {
    byCategory: [],
    all: {
      pid: 0,
      category: '全部',
      slotsTotal: 1000,
      l0Single: 0,
      l1Slot: 0,
      l2Tolerant: 0,
      l3Date: 0,
      l4Num: 0,
      l5Subset: 0,
      l6Tol: 0,
      l6Num: 0,
      l6Date: 0,
      l6Slot: 0,
      dSlotsTotal: 0,
      dSlotsCross: 0,
      l7PackRows: 0,
      l7Slots: 0,
      l6d4: 0,
      l6n5: 0,
      mixedDiag: 0,
      leftover: 100,
      mksTotal: 200,
      mksAligned: 180,
      alignedSlots: 900,
      slotPct: 90.5,
      mkPct: 88.2
    },
    computedAt: new Date().toISOString(),
    policyVersion: 'L0-L6.3@2026-11-18',
    ...over
  }
}

function overrides(): EpidOverrideListResp {
  return {
    enabled: false,
    list: [],
    stats: {
      byVerdict: [{ name: 'corrected', n: 3 }],
      byProvenance: [],
      byStatus: []
    }
  }
}

async function mountCard() {
  const w = mount(EpidDeriveCard)
  await flushPromises()
  return w
}

describe('EpidDeriveCard 集名归一', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.report.mockResolvedValue(report())
    h.alignmentFunnel.mockResolvedValue(funnel())
    h.overridesList.mockResolvedValue(overrides())
    h.alignmentFunnelRefresh.mockResolvedValue({ started: true, running: false })
    h.confirm.mockResolvedValue(true)
  })

  it('进入即自动拉指标（不用点按钮），四张结果卡直接给数', async () => {
    const w = await mountCard()
    expect(h.report).toHaveBeenCalledTimes(1)
    expect(h.alignmentFunnel).toHaveBeenCalledTimes(1)
    expect(h.overridesList).toHaveBeenCalledTimes(1)
    const text = w.text()
    expect(text).toContain('集级对齐率')
    expect(text).toContain('90.5%')
    expect(text).toContain('片级对齐率')
    expect(text).toContain('88.2%')
    expect(text).toContain('影片完整度')
    expect(text).toContain('80.0%')
    expect(text).toContain('源行已归一')
    expect(text).toContain('90.0%')
    w.unmount()
  })

  it('四张卡带数值比：对齐槽/槽、片/片、部/部、行/行', async () => {
    const w = await mountCard()
    const text = w.text()
    expect(text).toContain('900 / 1,000 槽')
    expect(text).toContain('180 / 200 片')
    expect(text).toContain('80 / 100 部')
    expect(text).toContain('900 / 1,000 行')
    w.unmount()
  })

  it('剔除的仍是调规则时才看的细节：游标/参数输入/严格口径/按分类/空 epid 形态/d 覆盖率', async () => {
    const w = await mountCard()
    const text = w.text()
    for (const gone of ['游标', '每批源行数', '单次时长上限', '严格口径', '按分类', '空 epid 的集名形态', 'd 覆盖率']) {
      expect(text).not.toContain(gone)
    }
    // 也没有参数输入框
    expect(w.findAll('input').length).toBe(0)
    w.unmount()
  })

  it('最终数据保留：派生行数 / 空 epid / 集覆盖率 / 身份来源分布', async () => {
    h.report.mockResolvedValue(
      report({
        derivedRows: 1234,
        emptyEpidRows: 56,
        coverage: { derivedRows: 1234, sourceEpisodes: 1400, pct: 88.1 },
        byFromSrc: { self: 900, bridge: 200, anchor: 100, none: 34 }
      })
    )
    const w = await mountCard()
    const text = w.text()
    expect(text).toContain('1,234')
    expect(text).toContain('56')
    expect(text).toContain('88.1%')
    expect(text).toContain('自带期号')
    expect(text).toContain('他源桥接')
    expect(text).toContain('锚点推算')
    expect(text).toContain('推不出')
    w.unmount()
  })

  it('过程数据（本轮扫过/重建/速率/预计还需）只在派生中显示；空闲时不渲染陈旧 0', async () => {
    const w = await mountCard()
    expect(w.text()).not.toContain('本轮扫过')
    w.unmount()

    h.report.mockResolvedValue(
      report({
        deriving: true,
        onlyProgress: true,
        status: {
          ...report().status,
          running: true,
          mode: 'rebuild',
          hotPhase: true,
          scanned: 5000,
          rebuilt: 4800,
          batches: 10,
          elapsedSec: 125,
          scanRate: 12.5,
          rebuildRate: 9.8
        }
      })
    )
    const w2 = await mountCard()
    const t = w2.text()
    expect(t).toContain('正在清空重建')
    expect(t).toContain('热门趟')
    expect(t).toContain('本轮扫过')
    expect(t).toContain('5,000')
    expect(t).toContain('4,800')
    expect(t).toContain('10 批')
    expect(t).toContain('已跑')
    expect(t).toContain('预计还需')
    w2.unmount()
  })

  it('有说明卡：讲作用 + 四个指标怎么算', async () => {
    const w = await mountCard()
    const text = w.text()
    expect(text).toContain('集名归一是什么')
    expect(text).toContain('统一身份')
    expect(text).toContain('集槽')
    expect(text).toContain('源行')
    w.unmount()
  })

  it('源头校正恢复三维统计：按裁定 / 按状态 / 按来源', async () => {
    h.overridesList.mockResolvedValue({
      enabled: true,
      list: [],
      stats: {
        byVerdict: [{ name: 'corrected', n: 3 }],
        byStatus: [{ name: 'active', n: 2 }],
        byProvenance: [{ name: 'human', n: 3 }]
      }
    })
    const w = await mountCard()
    const text = w.text()
    expect(text).toContain('按裁定：')
    expect(text).toContain('按状态：')
    expect(text).toContain('按来源：')
    expect(text).toContain('human=3')
    w.unmount()
  })

  it('对齐率快照缺失（pending）: 指标显示 — 并给「后台重算」入口', async () => {
    h.alignmentFunnel.mockResolvedValue({ byCategory: [], all: funnel().all, pending: true })
    const w = await mountCard()
    expect(w.text()).toContain('还没有对齐率快照')
    const btn = w.findAll('button').find((b) => b.text().includes('后台重算'))!
    await btn.trigger('click')
    expect(h.alignmentFunnelRefresh).toHaveBeenCalledTimes(1)
    w.unmount()
  })

  it('补缺: 用默认参数（batch 500 / 上限 60 分钟）调 deriveAll，确认后刷新指标', async () => {
    h.deriveAll.mockResolvedValue({ started: true, mode: 'fill', batch: 500, maxBatches: 0, timeoutMin: 60 })
    const w = await mountCard()
    const btn = w.findAll('button').find((b) => b.text().trim() === '补缺')!
    await btn.trigger('click')
    await flushPromises()
    expect(h.deriveAll).toHaveBeenCalledWith('fill', { batch: 500, timeoutMin: 60 })
    // 成功后自动再拉一次指标
    expect(h.report).toHaveBeenCalledTimes(2)
    w.unmount()
  })

  it('两个操作确认弹窗都带正文 desc（不是只剩标题的空壳弹窗）', async () => {
    const w = await mountCard()
    const fillBtn = w.findAll('button').find((b) => b.text().trim() === '补缺')!
    await fillBtn.trigger('click')
    await flushPromises()
    expect(h.confirm).toHaveBeenLastCalledWith(
      expect.objectContaining({ title: '开始补缺 / 更新？', desc: expect.stringContaining('源行') })
    )
    const rebuildBtn = w.findAll('button').find((b) => b.text().trim() === '清空重建')!
    await rebuildBtn.trigger('click')
    await flushPromises()
    expect(h.confirm).toHaveBeenLastCalledWith(
      expect.objectContaining({ title: '清空重建集名归一？', desc: expect.stringContaining('先清空派生表'), danger: true })
    )
    w.unmount()
  })

  it('派生中: 状态显示「正在补缺」', async () => {
    h.report.mockResolvedValue(
      report({ deriving: true, onlyProgress: true, status: { ...report().status, running: true, mode: 'fill' } })
    )
    const w = await mountCard()
    expect(w.text()).toContain('正在补缺')
    w.unmount()
  })

  // 2026-12-29 审查：校正失败提示写的是「点「刷新」重试」，但「刷新」只拉指标不拉校正 → 错误永远不消
  it('「刷新」同时重拉指标与源头校正（校正失败后可恢复）', async () => {
    h.overridesList.mockRejectedValueOnce(new Error('boom'))
    const w = await mountCard()
    expect(w.text()).toContain('校正状态拉取失败')

    const btn = w.findAll('button').find((b) => b.text().trim() === '刷新')!
    await btn.trigger('click')
    await flushPromises()
    expect(h.overridesList).toHaveBeenCalledTimes(2)
    expect(w.text()).not.toContain('校正状态拉取失败')
    expect(w.text()).toContain('按裁定：')
    w.unmount()
  })
})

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

  it('剔除过程/口径细节: 不再出现游标/批次/时长上限/来源分布/空 epid 形态/严格口径', async () => {
    const w = await mountCard()
    const text = w.text()
    for (const gone of ['游标', '每批源行数', '单次时长上限', '期号来源', '空 epid 的集名形态', '严格口径', '按分类']) {
      expect(text).not.toContain(gone)
    }
    // 也没有两个参数输入框
    expect(w.findAll('input').length).toBe(0)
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

  it('派生中: 状态显示「正在补缺」', async () => {
    h.report.mockResolvedValue(
      report({ deriving: true, onlyProgress: true, status: { ...report().status, running: true, mode: 'fill' } })
    )
    const w = await mountCard()
    expect(w.text()).toContain('正在补缺')
    w.unmount()
  })
})

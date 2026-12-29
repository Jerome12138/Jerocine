import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import CollectListView from './CollectListView.vue'
import type { CollectSource } from '@/types/manage'
import type { SourceHealthRow } from '@/api/manage/collect'

const h = vi.hoisted(() => ({
  list: vi.fn(),
  find: vi.fn(),
  add: vi.fn(),
  update: vi.fn(),
  change: vi.fn(),
  remove: vi.fn(),
  test: vi.fn(),
  testAll: vi.fn(),
  health: vi.fn(),
  sampleM3u8: vi.fn(),
  recordPlayLatency: vi.fn(),
  startSpider: vi.fn(),
  resetSpider: vi.fn(),
  toast: vi.fn(),
  confirm: vi.fn(),
  measureLine: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    collect: {
      list: h.list,
      find: h.find,
      add: h.add,
      update: h.update,
      change: h.change,
      remove: h.remove,
      test: h.test,
      testAll: h.testAll,
      health: h.health,
      sampleM3u8: h.sampleM3u8,
      recordPlayLatency: h.recordPlayLatency,
      startSpider: h.startSpider,
      resetSpider: h.resetSpider
    }
  }
}))

vi.mock('@/api/http', () => ({ toast: h.toast }))
vi.mock('@/composables/useConfirm', () => ({ confirm: h.confirm }))
vi.mock('@/composables/usePlaySpeedTest', async (importOriginal) => {
  // 只桩掉触网函数 measureLine；speedLabel 等纯函数用真实实现（展示口径与线上一致）
  const actual = await importOriginal<typeof import('@/composables/usePlaySpeedTest')>()
  return { ...actual, measureLine: h.measureLine }
})

function row(over: Partial<CollectSource> = {}): CollectSource {
  return {
    id: 'src_a',
    name: '源A',
    uri: 'https://a.example.com/api',
    siteUrl: '',
    resultModel: 0,
    grade: 1,
    syncPictures: false,
    collectType: 0,
    state: true,
    interval: 3000,
    updatedAt: 1700000000000,
    ...over
  }
}

function healthRow(over: Partial<SourceHealthRow> = {}): SourceHealthRow {
  return {
    id: 'src_a',
    name: '源A',
    state: true,
    grade: 1,
    isMaster: false,
    status: 'healthy',
    suppressed: false,
    latencyMs: 120,
    films: 10,
    pageCount: 5,
    collected: 8,
    total: 100,
    playLatencyMs: 0,
    okCount: 3,
    probes: 3,
    consecutiveFails: 0,
    message: '',
    checkedAt: Date.now(),
    apiCheckedAt: Date.now(),
    playLatencyWeb: 0,
    playCheckedAt: 0,
    sampleM3u8: '',
    p90Ms: 0,
    p90Samples: 0,
    dominantResolution: '',
    tier: 'unknown',
    ...over
  }
}

async function mountView() {
  const w = mount(CollectListView, {
    // ManageSheet 内容 Teleport 到 body, stub 掉让弹窗内联渲染可查
    global: { stubs: { teleport: true } }
  })
  await flushPromises()
  await flushPromises()
  return w
}

function btn(w: ReturnType<typeof mount>, text: string | RegExp) {
  return w.findAll('button').find((b) =>
    typeof text === 'string' ? b.text().trim() === text : text.test(b.text())
  )
}

describe('CollectListView 采集源列表', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    h.list.mockResolvedValue([row()])
    h.health.mockResolvedValue([healthRow()])
    h.confirm.mockResolvedValue(true)
  })

  it('挂载即拉列表与健康面板, 渲染行与健康汇总', async () => {
    const w = await mountView()
    expect(h.list).toHaveBeenCalledTimes(1)
    expect(h.health).toHaveBeenCalledTimes(1)
    expect(w.text()).toContain('源A')
    expect(w.text()).toContain('https://a.example.com/api')
    // 健康汇总已挪进表格工具栏（chips）：1 行 1 健康 → 健康 1，无降级/停采/未测
    expect(w.text()).toMatch(/健康\s*1/)
    expect(w.text()).not.toContain('未测')
    w.unmount()
  })

  it('健康汇总改为工具栏筛选 chip：点「降级」只显示降级源，点「全部」还原', async () => {
    h.list.mockResolvedValue([row({ id: 'src_a', name: '源A' }), row({ id: 'src_b', name: '源B' })])
    h.health.mockResolvedValue([
      healthRow(),
      healthRow({ id: 'src_b', name: '源B', status: 'degraded', consecutiveFails: 2 })
    ])
    const w = await mountView()
    expect(w.text()).toMatch(/健康\s*1/)
    expect(w.text()).toMatch(/降级\s*1/)
    await btn(w, /降级/)!.trigger('click')
    await flushPromises()
    const trs = w.findAll('tbody tr').map((tr) => tr.text())
    expect(trs.length).toBe(1)
    expect(trs[0]).toContain('源B')
    expect(trs[0]).not.toContain('源A')
    await btn(w, /全部/)!.trigger('click')
    await flushPromises()
    expect(w.findAll('tbody tr').length).toBe(2)
    w.unmount()
  })

  it('筛选 chip 加「停用」: 手动停用(state=1) 的源能在该档找到（健康检查已测通、掉出「已停采」后）', async () => {
    // 淘片式场景: 手动停用 + 健康 healthy（巡检把它测通了, suppressed 已清零）
    h.list.mockResolvedValue([
      row({ id: 'src_a', name: '源A' }),
      row({ id: 'src_tp', name: '淘片', state: false })
    ])
    h.health.mockResolvedValue([
      healthRow(),
      healthRow({ id: 'src_tp', name: '淘片', state: false, status: 'healthy', suppressed: false })
    ])
    const w = await mountView()
    // 各档互斥: 停用优先 —— 淘片算「停用」, 不再同时算进「健康」
    expect(w.text()).toMatch(/停用\s*1/)
    expect(w.text()).toMatch(/健康\s*1/)
    await btn(w, /停用\s*1/)!.trigger('click')
    await flushPromises()
    const trs = w.findAll('tbody tr').map((tr) => tr.text())
    expect(trs.length).toBe(1)
    expect(trs[0]).toContain('淘片')
    // 「健康」档里只有启用中的源A, 不含停用的淘片
    await btn(w, /健康\s*1/)!.trigger('click')
    await flushPromises()
    const healthyRows = w.findAll('tbody tr').map((tr) => tr.text())
    expect(healthyRows.length).toBe(1)
    expect(healthyRows[0]).toContain('源A')
    await btn(w, /全部/)!.trigger('click')
    await flushPromises()
    expect(w.findAll('tbody tr').length).toBe(2)
    w.unmount()
  })

  it('表格默认 fit 高度自适应模式(jc-table--fit) + 派生列经 render 渲染', async () => {
    const w = await mountView()
    // fit 模式: 根 section 挂 jc-table--fit
    expect(w.find('section').classes()).toContain('jc-table--fit')
    // 采集片数派生列(collected) / 采集延时列(health) 数据照常渲染
    expect(w.text()).toContain('8/100')
    expect(w.text()).toContain('120ms')
    w.unmount()
  })

  it('工具栏与表单下拉均为 ManageSelect: aria-label + data-focusable(行为口径)', async () => {
    const w = await mountView()
    // 打开新增弹窗后: 工具栏采集时长 + 弹窗内返回类型/站点等级/资源类型 共 4 个触发钮
    await btn(w, '新增')!.trigger('click')
    await flushPromises()
    const triggers = w.findAll('button[aria-haspopup="listbox"]')
    expect(triggers.length).toBeGreaterThanOrEqual(4)
    for (const t of triggers) {
      expect(t.attributes('data-focusable')).toBe('true')
      expect(t.attributes('aria-label')).toBeTruthy()
    }
    // DOM 序第一个 = 工具栏采集时长
    expect(triggers[0]!.attributes('aria-label')).toBe('采集时长')
    w.unmount()
  })

  it('加载失败展示错误态与重试, 不落"暂无采集源"空态', async () => {
    h.list.mockRejectedValue(new Error('网络错误'))
    const w = await mountView()
    expect(w.text()).toContain('加载失败: 网络错误')
    expect(w.text()).toContain('点击重试')
    expect(w.text()).not.toContain('暂无采集源')
    // 点重试成功后错误条消失
    h.list.mockResolvedValue([row()])
    await btn(w, '点击重试')!.trigger('click')
    await flushPromises()
    expect(w.text()).not.toContain('加载失败')
    w.unmount()
  })

  it('健康汇总只算现存行: 已删源的幽灵条目不把未测挤成负数', async () => {
    // 1 行 + 2 条健康(其中 src_ghost 已删) → 未测 = 1 - 1 = 0, 不出现负数
    h.health.mockResolvedValue([
      healthRow(),
      healthRow({ id: 'src_ghost', name: '幽灵', collected: 0 })
    ])
    const w = await mountView()
    expect(w.text()).not.toContain('未测')
    expect(w.text()).not.toContain('幽灵')
    w.unmount()
  })

  it('排序循环: 按采集延时把快源排前, 未测的排末尾', async () => {
    h.list.mockResolvedValue([
      row({ id: 'src_slow', name: '慢源' }),
      row({ id: 'src_a', name: '源A' }),
      row({ id: 'src_new', name: '新源' })
    ])
    h.health.mockResolvedValue([
      healthRow({ id: 'src_slow', latencyMs: 900 }),
      healthRow({ id: 'src_a', latencyMs: 120 })
      // src_new 无健康数据 → 未测, 排末尾
    ])
    const w = await mountView()
    await btn(w, '默认排序')!.trigger('click')
    const order = w.findAll('tbody tr').map((tr) => tr.text())
    expect(order[0]).toContain('源A')
    expect(order[1]).toContain('慢源')
    expect(order[2]).toContain('新源')
    w.unmount()
  })

  it('测采集成功: 静默调接口(silent 不叠通用 toast), 展示具体测速文案', async () => {
    h.test.mockResolvedValue({ ok: true, probes: 3, okCount: 3, latencyMs: 88, bestMs: 80, films: 5, message: '可用' })
    const w = await mountView()
    await btn(w, '测采集')!.trigger('click')
    await flushPromises()
    expect(h.test).toHaveBeenCalledWith('src_a', { silent: true })
    expect(h.toast).toHaveBeenCalledWith('success', expect.stringContaining('采集 88ms'))
    w.unmount()
  })

  it('启停: 拉全量后翻转 state 提交(silent), 完成后重拉列表与健康', async () => {
    h.find.mockResolvedValue(row())
    const w = await mountView()
    await btn(w, '停用')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.find).toHaveBeenCalledWith('src_a')
    expect(h.change).toHaveBeenCalledWith(
      expect.objectContaining({ id: 'src_a', state: false }),
      { silent: true }
    )
    expect(h.list).toHaveBeenCalledTimes(2)
    w.unmount()
  })

  it('采集按钮: 停用源置灰禁点, 启用源点击带 silent 触发任务', async () => {
    h.list.mockResolvedValue([row({ id: 'src_off', name: '停用源', state: false }), row()])
    const w = await mountView()
    const rows = w.findAll('tbody tr')
    const offBtn = rows[0].findAll('button').find((b) => b.text().trim() === '采集')!
    expect(offBtn.attributes('disabled')).toBeDefined()
    await rows[1].findAll('button').find((b) => b.text().trim() === '采集')!.trigger('click')
    await flushPromises()
    expect(h.startSpider).toHaveBeenCalledWith(
      expect.objectContaining({ id: 'src_a', time: 24 }),
      expect.objectContaining({ silent: true })
    )
    expect(h.toast).toHaveBeenCalledWith('success', expect.stringContaining('已触发「源A」'))
    w.unmount()
  })

  it('删除: 确认(danger)后调 remove(silent) 并清掉该源健康条目', async () => {
    const w = await mountView()
    await btn(w, '删除')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.confirm).toHaveBeenCalledWith(expect.objectContaining({ danger: true, okText: '删除' }))
    expect(h.remove).toHaveBeenCalledWith('src_a', { silent: true })
    // health 重建不含已删源
    expect(w.text()).toMatch(/健康\s*1/)
    w.unmount()
  })

  it('删除失败: 单一错误提示来源(useAsyncAction), 无页面手写 catch toast 叠加', async () => {
    h.remove.mockRejectedValue(new Error('删除失败原因'))
    const w = await mountView()
    await btn(w, '删除')!.trigger('click')
    await flushPromises()
    await flushPromises()
    const errorToasts = h.toast.mock.calls.filter((c) => c[0] === 'error')
    expect(errorToasts).toHaveLength(1)
    expect(errorToasts[0]![1]).toBe('删除失败原因')
    w.unmount()
  })
})

describe('CollectListView 表单校验', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    h.list.mockResolvedValue([row()])
    h.health.mockResolvedValue([])
    h.confirm.mockResolvedValue(true)
  })

  async function openAddAndFill(
    w: ReturnType<typeof mount>,
    over: Partial<Record<'id' | 'name' | 'uri' | 'siteUrl', string>> = {}
  ): Promise<void> {
    await btn(w, '新增')!.trigger('click')
    const inputs = w.findAll('input')
    // 顺序: 资源站标识 / 名称 / 采集 URI / 站点网址 / 重置密钥(另一个弹窗, 不可见)
    const visible = inputs.filter((i) => i.isVisible())
    await visible[0].setValue(over.id ?? '')
    await visible[1].setValue(over.name ?? '')
    await visible[2].setValue(over.uri ?? '')
    if (over.siteUrl !== undefined) await visible[3].setValue(over.siteUrl)
  }

  it('空 id / 非法 id 不提交', async () => {
    const w = await mountView()
    await openAddAndFill(w, { id: '', name: 'n', uri: 'https://x.com/a' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('资源站标识不合法')
    expect(h.add).not.toHaveBeenCalled()

    await openAddAndFill(w, { id: 'BadId', name: 'n', uri: 'https://x.com/a' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('资源站标识不合法')
    expect(h.add).not.toHaveBeenCalled()
    w.unmount()
  })

  it('空名称 / 空 URI / 非 http(s) URI 不提交', async () => {
    const w = await mountView()
    await openAddAndFill(w, { id: 'src_x', name: '', uri: 'https://x.com/a' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('请填写名称')
    expect(h.add).not.toHaveBeenCalled()

    await openAddAndFill(w, { id: 'src_x', name: 'n', uri: '' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('采集 URI 需为 http(s):// 开头的完整链接')

    await openAddAndFill(w, { id: 'src_x', name: 'n', uri: 'ftp://x.com/a' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('采集 URI 需为 http(s):// 开头的完整链接')
    expect(h.add).not.toHaveBeenCalled()
    w.unmount()
  })

  it('非法站点网址不提交, 合法则调 add 并关弹窗', async () => {
    const w = await mountView()
    await openAddAndFill(w, { id: 'src_x', name: 'n', uri: 'https://x.com/a', siteUrl: 'notaurl' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('站点网址需为 http(s):// 开头的完整链接')
    expect(h.add).not.toHaveBeenCalled()

    await openAddAndFill(w, { id: 'src_x', name: 'n', uri: 'https://x.com/a', siteUrl: 'https://x.com' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.add).toHaveBeenCalled()
    expect(h.toast).not.toHaveBeenCalledWith('error', expect.anything())
    w.unmount()
  })

  it('服务端冲突错误在弹窗内联展示(如 URI 重复)', async () => {
    h.add.mockRejectedValue(new Error('该采集 URI 已被其他源使用'))
    const w = await mountView()
    await openAddAndFill(w, { id: 'src_x', name: 'n', uri: 'https://x.com/a' })
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('该采集 URI 已被其他源使用')
    w.unmount()
  })

  it('已有主站时再设主站需确认; 取消则不提交', async () => {
    // 两行: src_m 是主站, 编辑附属源 src_a 并把等级切到主站 → 应弹确认
    h.list.mockResolvedValue([row({ id: 'src_m', name: '老主站', grade: 0 }), row()])
    const w = await mountView()
    const slaveRow = w.findAll('tbody tr').find((tr) => tr.text().includes('源A'))!
    await slaveRow.findAll('button').find((b) => b.text().trim() === '编辑')!.trigger('click')
    // ManageSelect v2 交互: 站点等级切「主站」(value 0, 原类型)
    const gradeTrigger = w.findAll('button[aria-haspopup="listbox"]').find(
      (b) => b.attributes('aria-label') === '站点等级'
    )
    expect(gradeTrigger, '站点等级下拉应存在').toBeTruthy()
    await gradeTrigger!.trigger('click')
    await w.findAll('[role="option"]').find((o) => o.text().includes('主站'))!.trigger('click')
    h.confirm.mockResolvedValue(false)
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(h.confirm).toHaveBeenCalledWith(expect.objectContaining({ title: '确认再设一个主站？' }))
    expect(h.update).not.toHaveBeenCalled()
    // 确认后放行
    h.confirm.mockResolvedValue(true)
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.update).toHaveBeenCalled()
    w.unmount()
  })

  it('重置库存: 空密钥内联报错, 有密钥静默提交', async () => {
    const w = await mountView()
    await btn(w, '重置库存')!.trigger('click')
    await btn(w, '确认重置')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('请输入重置密钥')
    expect(h.resetSpider).not.toHaveBeenCalled()

    const pwd = w.findAll('input[type="password"]')[0]
    await pwd.setValue('key-1')
    await btn(w, '确认重置')!.trigger('click')
    await flushPromises()
    expect(h.resetSpider).toHaveBeenCalledWith('key-1', { silent: true })
    expect(h.toast).toHaveBeenCalledWith('success', expect.stringContaining('已重置'))
    w.unmount()
  })

  it('播放测速列里的 P90: 有样本才渲染, 无样本只有「—」', async () => {
    h.health.mockResolvedValue([
      healthRow({ p90Ms: 980, p90Samples: 12 }),
      healthRow({ id: 'src_b', name: '源B', p90Ms: 0, p90Samples: 0 })
    ])
    h.list.mockResolvedValue([row(), row({ id: 'src_b', name: '源B' })])
    const w = await mountView()
    const trA = w.findAll('tbody tr').find((tr) => tr.text().includes('源A'))!
    const trB = w.findAll('tbody tr').find((tr) => tr.text().includes('源B'))!
    expect(trA.text()).toContain('P90 196ms') // 980ms / 5 = 196ms
    expect(trB.text()).not.toContain('P90')
    w.unmount()
  })

  it('列拆分: 名称/标签/采集片数/采集延时/播放测速/档位/状态/更新时间 各自一列（P90 与播放测速同列）', async () => {
    h.health.mockResolvedValue([
      healthRow({ latencyMs: 120, playLatencyWeb: 900, p90Ms: 980, p90Samples: 12, tier: 'preferred', dominantResolution: '1920x1080' })
    ])
    h.list.mockResolvedValue([row({ label: '高清' })])
    const w = await mountView()
    const headers = w.findAll('thead th').map((th) => th.text().trim())
    expect(headers).toEqual(['名称', '标签', '采集片数', '采集延时', '播放测速', '档位', '状态', '更新时间', '操作'])
    const tr = w.find('tbody tr')
    // 采集 120ms 落「采集延时」列; 播放 180ms(900/5) 与 P90 196ms(980/5) 同在「播放测速」列
    expect(tr.text()).toContain('120ms')
    expect(tr.text()).toContain('180ms')
    expect(tr.text()).toContain('P90 196ms')
    expect(tr.text()).toContain('优选')
    expect(tr.text()).toContain('1920x1080')
    // 两枚标签在同一个 td 里
    const tds = tr.findAll('td')
    const playCell = tds.find((td) => td.text().includes('180ms'))!
    expect(playCell.text()).toContain('P90 196ms')
    w.unmount()
  })

  it('测速列标记质量档位: 优选/较差渲染标签, 无 tier 不占位', async () => {
    h.health.mockResolvedValue([
      healthRow({ tier: 'preferred', p90Ms: 900, p90Samples: 12, dominantResolution: '1920x1080' }),
      healthRow({ id: 'src_b', name: '源B', tier: 'poor', p90Ms: 7000, p90Samples: 6 }),
      healthRow({ id: 'src_c', name: '源C', tier: '' })
    ])
    h.list.mockResolvedValue([
      row(),
      row({ id: 'src_b', name: '源B' }),
      row({ id: 'src_c', name: '源C' })
    ])
    const w = await mountView()
    const trA = w.findAll('tbody tr').find((tr) => tr.text().includes('源A'))!
    expect(w.text()).toContain('优选')
    expect(w.text()).toContain('较差')
    const trC = w.findAll('tbody tr').find((tr) => tr.text().includes('源C'))!
    expect(trC.text()).not.toContain('优选')
    expect(trC.text()).not.toContain('较差')
    expect(trA.text()).toContain('优选')
    w.unmount()
  })

  it('标签: 列表渲染标签（有才渲染, 空不占位）', async () => {
    h.list.mockResolvedValue([
      row({ id: 'src_a', name: '源A', label: '高清' }),
      row({ id: 'src_b', name: '源B' })
    ])
    h.health.mockResolvedValue([healthRow(), healthRow({ id: 'src_b', name: '源B' })])
    const w = await mountView()
    const trA = w.findAll('tbody tr').find((tr) => tr.text().includes('源A'))!
    const trB = w.findAll('tbody tr').find((tr) => tr.text().includes('源B'))!
    expect(trA.text()).toContain('高清')
    expect(trB.text()).not.toContain('高清')
    w.unmount()
  })

  it('测速列显示主分辨率标签（有才渲染, 空不占位）', async () => {
    h.health.mockResolvedValue([
      healthRow({ dominantResolution: '1920x1080', tier: 'preferred' }),
      healthRow({ id: 'src_b', name: '源B', dominantResolution: '', tier: 'unknown' })
    ])
    h.list.mockResolvedValue([row(), row({ id: 'src_b', name: '源B' })])
    const w = await mountView()
    const trA = w.findAll('tbody tr').find((tr) => tr.text().includes('源A'))!
    const trB = w.findAll('tbody tr').find((tr) => tr.text().includes('源B'))!
    expect(trA.text()).toContain('1920x1080')
    expect(trB.text()).not.toContain('1920x1080')
    w.unmount()
  })
})

describe('CollectListView 标签编辑', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    h.list.mockResolvedValue([row({ label: '标清' })])
    h.health.mockResolvedValue([])
    h.confirm.mockResolvedValue(true)
  })

  it('编辑弹窗回填标签并随 update 提交（首尾空白裁掉）', async () => {
    const w = await mountView()
    await btn(w, '编辑')!.trigger('click')
    await flushPromises()
    const inputs = w.findAll('input').filter((i) => i.isVisible())
    // 顺序: 名称 / 采集 URI / 站点网址 / 标签
    const labelInput = inputs.find((i) => (i.element as HTMLInputElement).placeholder === '例如：高清')!
    expect((labelInput.element as HTMLInputElement).value).toBe('标清')
    await labelInput.setValue(' 播放快/高清 ')
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.update).toHaveBeenCalledWith(
      expect.objectContaining({ id: 'src_a', label: '播放快/高清' })
    )
    w.unmount()
  })

  it('标签超 32 字内联报错不提交', async () => {
    const w = await mountView()
    await btn(w, '编辑')!.trigger('click')
    await flushPromises()
    const inputs = w.findAll('input').filter((i) => i.isVisible())
    const labelInput = inputs.find((i) => (i.element as HTMLInputElement).placeholder === '例如：高清')!
    await labelInput.setValue('蓝'.repeat(33))
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('标签最长 32 字')
    expect(h.update).not.toHaveBeenCalled()
    w.unmount()
  })
})

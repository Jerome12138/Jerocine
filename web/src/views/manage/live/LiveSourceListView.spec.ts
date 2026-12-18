import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import LiveSourceListView from './LiveSourceListView.vue'
import LiveSourceFormDialog from './LiveSourceFormDialog.vue'
import ManageDialogHost from '@/components/manage/ManageDialogHost.vue'
import {
  answerManageDialog,
  manageDialogState,
  manageDialogHostMounted
} from '@/composables/useManageDialog'
import { useViewMode } from '@/composables/useViewMode'
import type { LiveChannelManage, LiveSourceManage } from '@/types/live'

const h = vi.hoisted(() => ({
  getLiveNav: vi.fn(),
  updateLiveNav: vi.fn(),
  listLiveSources: vi.fn(),
  previewChannels: vi.fn(),
  createLiveSource: vi.fn(),
  updateLiveSource: vi.fn(),
  deleteLiveSource: vi.fn(),
  listLiveChannels: vi.fn(),
  upsertLiveChannel: vi.fn(),
  hideLiveChannelsBatch: vi.fn(() => Promise.resolve({ affected: 1 })),
  reportLiveChannelHealth: vi.fn(() => Promise.resolve({ updated: 0 })),
  refreshLiveChannels: vi.fn(() => Promise.resolve({ total: 2, restored: 0 })),
  deleteLiveChannel: vi.fn(),
  toast: vi.fn(),
  confirm: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    live: {
      getLiveNav: h.getLiveNav,
      updateLiveNav: h.updateLiveNav,
      listLiveSources: h.listLiveSources,
      previewChannels: h.previewChannels,
      createLiveSource: h.createLiveSource,
      updateLiveSource: h.updateLiveSource,
      deleteLiveSource: h.deleteLiveSource,
      listLiveChannels: h.listLiveChannels,
      upsertLiveChannel: h.upsertLiveChannel,
      hideLiveChannelsBatch: h.hideLiveChannelsBatch,
      reportLiveChannelHealth: h.reportLiveChannelHealth,
      refreshLiveChannels: h.refreshLiveChannels,
      deleteLiveChannel: h.deleteLiveChannel
    }
  }
}))
vi.mock('@/api/http', () => ({ toast: h.toast }))
vi.mock('@/composables/useConfirm', () => ({ confirm: h.confirm }))

function source(over: Partial<LiveSourceManage> = {}): LiveSourceManage {
  return {
    id: 1,
    name: '主源',
    url: 'https://example.com/a.m3u',
    remark: '',
    sort: 0,
    state: 0,
    createdAt: 0,
    updatedAt: 0,
    failStreak: 0,
    disabledUntil: 0,
    lastFailAt: 0,
    epgUrl: '',
    epgSource: 'global',
    kind: 0,
    ...over
  }
}

function channel(over: Partial<LiveChannelManage> = {}): LiveChannelManage {
  return {
    name: 'CCTV-1',
    group: '央视',
    url: 'http://stream.example.com/1.m3u8',
    hidden: false,
    isCustom: false,
    displayName: '',
    ...over
  }
}

let host: VueWrapper | null = null

async function mountView() {
  const w = mount(LiveSourceListView, {
    // ManageSheet/Teleport 到 body, stub 掉让弹窗内容内联渲染可查
    global: { stubs: { teleport: true } }
  })
  // 新增/编辑源表单经 openManageDialog 发起: 需挂 Host(共享模块单例)
  host = mount(ManageDialogHost, {
    attachTo: document.body,
    global: { stubs: { teleport: true } }
  })
  await flushPromises()
  await flushPromises()
  return w
}

afterEach(async () => {
  host?.unmount()
  host = null
  document.body.innerHTML = ''
  manageDialogHostMounted.value = false
  if (manageDialogState.resolve) answerManageDialog({ type: 'close' })
  manageDialogState.visible = false
  manageDialogState.title = ''
  manageDialogState.component = null
  manageDialogState.props = {}
  manageDialogState.mobileMode = 'sheet'
  manageDialogState.width = undefined
  await flushPromises()
})

const SILENT = { silent: true }

function btn(w: VueWrapper | null, text: string) {
  return w!.findAll('button').find((b) => b.text().trim() === text)
}

function inputByPlaceholder(w: VueWrapper | null, ph: string) {
  return w!.findAll('input').find((i) => i.attributes('placeholder') === ph)
}

/** 源卡片（桌面左栏 .jc-srccard / 移动端一级 .jc-mobsrc）: 按名称定位 */
function sourceCard(w: VueWrapper | null, name = '主源') {
  const card = w!
    .findAll('.jc-srccard, .jc-mobsrc')
    .find((c) => c.text().includes(name))
  if (!card) throw new Error(`找不到源卡片: ${name}`)
  return card
}

/**
 * 进入频道区: 点击源卡片（改造前是点「频道管理」按钮 —— 按钮已删, 频道区常驻）。
 * 已选中的源再点一下不会重新请求（请求次数可保持可预测）。
 */
async function enterChannels(w: VueWrapper | null, name = '主源') {
  await sourceCard(w, name).trigger('click')
  await flushPromises()
}

/** 分组 chip（单选, 文案 = 名称 + 计数） */
function chip(w: VueWrapper | null, label: string) {
  return w!
    .findAll('.jc-chip')
    .find((c) => c.text().replace(/\s/g, '').startsWith(label))
}

/** 状态筛选下拉（ManageSelect 自绘浮层: 先点触发钮, 再点选项） */
async function pickStatus(w: VueWrapper | null, label: string) {
  await w!.find('[role="combobox"]').trigger('click')
  await flushPromises()
  const opt = w!.findAll('[role="option"]').find((o) => o.text().trim() === label)
  if (!opt) throw new Error(`找不到状态下拉项: ${label}`)
  await opt.trigger('click')
  await flushPromises()
}

describe('LiveSourceListView 直播源管理', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.getLiveNav.mockResolvedValue({ liveNavEnabled: true })
    h.listLiveSources.mockResolvedValue({ sources: [source()] })
    // 频道表常驻（打开页面默认选中首源即拉频道, AC1）—— 给所有用例一个默认成功值,
    // 需要特定频道内容的用例在用例内自行覆盖
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel()],
      fetchFailed: false
    })
    h.previewChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel(), channel({ name: 'CCTV-2', url: 'http://stream.example.com/2.m3u8' })]
    })
    h.confirm.mockResolvedValue(true)
    // clearAllMocks 只清调用记录不清实现, F9 用例的 pending mockImplementation 会泄漏到
    // 后续用例 —— 这里统一给写操作默认成功实现, 需要挂起/失败的场景在用例内自行覆盖
    h.upsertLiveChannel.mockResolvedValue(undefined)
    h.deleteLiveChannel.mockResolvedValue(undefined)
    h.updateLiveSource.mockResolvedValue(undefined)
    h.deleteLiveSource.mockResolvedValue(undefined)
  })

  it('挂载即拉源列表 + 顶栏开关, 渲染名称/地址/启停徽标/频道数', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [source(), source({ id: 2, name: '备用源', state: 1 })]
    })
    // 选中源（id=1）的频道数由 loadChannels 维护（口径：未隐藏数）
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel(),
        channel({ name: 'CCTV-2', url: 'http://stream.example.com/2.m3u8' })
      ]
    })
    const w = await mountView()
    expect(h.listLiveSources).toHaveBeenCalledTimes(1)
    expect(h.getLiveNav).toHaveBeenCalledTimes(1)
    expect(w.text()).toContain('主源')
    expect(w.text()).toContain('https://example.com/a.m3u')
    expect(w.text()).toContain('启用中')
    expect(w.text()).toContain('备用源')
    expect(w.text()).toContain('已停用')
    // 频道数预览: 启用源显示数量, 停用源显示 — (不预取)
    expect(w.text()).toContain('2 个频道')
    expect(w.text()).toMatch(/—/)
    const switchBtn = w.find('[role="switch"]')
    expect(switchBtn.exists()).toBe(true)
    expect(switchBtn.attributes('aria-checked')).toBe('true')
    expect(w.text()).toContain('顶栏显示')
  })

  it('停用源不请求频道数预览(F8: 省一次请求, 且卡片本就不显示数)', async () => {
    // 频道数改走**管理端**接口（有 30min 解析缓存、不占公开 30req/30s 限流桶）
    h.listLiveSources.mockResolvedValue({
      sources: [source({ id: 1, state: 0 }), source({ id: 2, state: 1 })]
    })
    h.listLiveChannels.mockImplementation((id: number) =>
      Promise.resolve({ id, name: 'x', channels: id === 1 ? [channel()] : [channel()] })
    )
    await mountView()
    // 只对启用源发请求（选中源 id=1 也经这条路径拉）
    const ids = h.listLiveChannels.mock.calls.map((c) => c[0])
    expect(ids).toContain(1)
    expect(ids).not.toContain(2)
    // 不再占公开限流配额
    expect(h.previewChannels).not.toHaveBeenCalled()
  })

  it('点击顶栏开关调 updateLiveNav 并翻转状态', async () => {
    const w = await mountView()
    await w.find('[role="switch"]').trigger('click')
    expect(h.updateLiveNav).toHaveBeenCalledWith(false, SILENT)
    await flushPromises()
    expect(w.find('[role="switch"]').attributes('aria-checked')).toBe('false')
    expect(w.text()).toContain('顶栏隐藏')
  })

  it('getLiveNav 失败时开关兜底为开(与迁移前行为一致)', async () => {
    h.getLiveNav.mockRejectedValue(new Error('boom'))
    const w = await mountView()
    expect(w.find('[role="switch"]').attributes('aria-checked')).toBe('true')
  })

  it('加载失败显示错误态 + 重试, 不显示空态文案(F5)', async () => {
    // Once: 首载失败, 重试走 beforeEach 里的成功 mock
    h.listLiveSources.mockRejectedValueOnce(new Error('网络炸了'))
    const w = await mountView()
    expect(w.text()).toContain('直播源加载失败')
    expect(w.text()).toContain('网络炸了')
    expect(w.text()).not.toContain('还没有直播源')
    // 重试成功后恢复正常渲染
    const retry = btn(w, '重试')
    expect(retry).toBeTruthy()
    await retry!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.listLiveSources).toHaveBeenCalledTimes(2)
    expect(w.text()).toContain('主源')
  })

  it('列表为空且请求成功时才显示空态', async () => {
    h.listLiveSources.mockResolvedValue({ sources: [] })
    const w = await mountView()
    expect(w.text()).toContain('还没有直播源')
  })

  it('删除源前弹站内确认; 取消不动手, 确认后删除并刷新(F3)', async () => {
    const w = await mountView()
    h.confirm.mockResolvedValue(false)
    await btn(w, '删除')!.trigger('click')
    expect(h.confirm).toHaveBeenCalledWith(
      expect.objectContaining({ title: '确认删除直播源？', danger: true })
    )
    expect(h.deleteLiveSource).not.toHaveBeenCalled()

    h.confirm.mockResolvedValue(true)
    await btn(w, '删除')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.deleteLiveSource).toHaveBeenCalledWith(1, SILENT)
    expect(h.listLiveSources).toHaveBeenCalledTimes(2) // 初载 + 删除后 load
  })

  it('停用源: 整体覆盖 payload(state 翻转, 其余字段保留)', async () => {
    const w = await mountView()
    await btn(w, '停用')!.trigger('click')
    await flushPromises()
    // kind/epgUrl 必须一起回传：接口是整体覆盖，漏了 kind 会把咪咕源当 m3u 校验地址
    // （启用咪咕报「仅支持 http(s)」的真因），漏了 epgUrl 会静默抹掉节目单地址。
    expect(h.updateLiveSource).toHaveBeenCalledWith(
      1,
      {
        name: '主源',
        url: 'https://example.com/a.m3u',
        remark: '',
        sort: 0,
        state: 1,
        kind: 0,
        epgUrl: ''
      },
      SILENT
    )
  })

  it('新增源(函数化弹窗): 校验通过后 createLiveSource, 清空的排序按 0 兜底送出(F10)', async () => {
    const w = await mountView()
    await btn(w, '新增直播源')!.trigger('click')
    await flushPromises()
    // 表单经 ManageDialogHost 渲染, 断言与操作走 Host wrapper
    const dlg = host!.findComponent(LiveSourceFormDialog)
    expect(dlg.exists(), '新增直播源应经 openManageDialog 发起').toBe(true)
    await inputByPlaceholder(host, '如： IPTV 主源')!.setValue('新源')
    await inputByPlaceholder(host, 'http(s):// 开头的 .m3u / .m3u8 地址')!.setValue('https://x.example.com/b.m3u')
    // 排序输入框(type=number)清空 → ManageInput 发出 undefined → save 时应按 0 送出而非 ''
    const sortInput = host!.findAll('input').find((i) => i.attributes('type') === 'number')
    expect(sortInput).toBeTruthy()
    await sortInput!.setValue('')
    await btn(host, '保存')!.trigger('click')
    await flushPromises()
    expect(h.createLiveSource).toHaveBeenCalledTimes(1)
    const payload = h.createLiveSource.mock.calls[0][0]
    expect(payload.sort).toBe(0)
    expect(payload.name).toBe('新源')
    expect(payload.url).toBe('https://x.example.com/b.m3u')
    expect(h.createLiveSource).toHaveBeenLastCalledWith(expect.anything(), SILENT)
    expect(h.toast).toHaveBeenCalledWith('warning', '排序需为整数，已按 0 处理')
  })

  it('编辑源(函数化弹窗回填): 正常整数排序原样送出', async () => {
    h.listLiveSources.mockResolvedValue({ sources: [source({ sort: 7 })] })
    const w = await mountView()
    await btn(w, '编辑')!.trigger('click')
    await flushPromises()
    const dlg = host!.findComponent(LiveSourceFormDialog)
    expect(dlg.exists()).toBe(true)
    expect(dlg.props('initial')).toMatchObject({ id: 1, name: '主源', sort: 7 })
    await btn(host, '保存')!.trigger('click')
    await flushPromises()
    expect(h.updateLiveSource).toHaveBeenCalledWith(
      1,
      expect.objectContaining({ sort: 7, name: '主源' }),
      SILENT
    )
    expect(h.toast).not.toHaveBeenCalledWith('warning', expect.stringContaining('排序'))
  })

  it('频道面板: 渲染分页(每页 100), 翻页/搜索先过滤再分页(F6)', async () => {
    const many = Array.from({ length: 120 }, (_, i) =>
      channel({ name: `CH-${i + 1}`, url: `http://stream.example.com/${i + 1}.m3u8` })
    )
    h.listLiveChannels.mockResolvedValue({ id: 1, name: '主源', channels: many })
    const w = await mountView()
    await enterChannels(w)
    expect(h.listLiveChannels).toHaveBeenCalledWith(1)
    // 第一页只渲染 100 条, 共数 hint 显示全量
    expect(w.findAll('.jc-chmgr__nm')).toHaveLength(100)
    expect(w.text()).toContain('共 120 个频道')
    expect(w.text()).not.toContain('CH-101')
    // 翻到第 2 页看到剩余 20 条
    const page2 = w.findAll('button').find((b) => b.text().trim() === '2')
    expect(page2, '应渲染分页器第 2 页按钮').toBeTruthy()
    await page2!.trigger('click')
    await flushPromises()
    expect(w.findAll('.jc-chmgr__nm')).toHaveLength(20)
    expect(w.text()).toContain('CH-101')
    // 搜索命中 1 条且自动回第 1 页(否则停留在第 2 页会渲染 0 条)
    await inputByPlaceholder(w, '搜索频道名/分组/地址')!.setValue('CH-105')
    await flushPromises()
    expect(w.findAll('.jc-chmgr__nm')).toHaveLength(1)
    expect(w.text()).toContain('CH-105')
    // 搜索无结果 → 空态文案
    await inputByPlaceholder(w, '搜索频道名/分组/地址')!.setValue('不存在的频道')
    await flushPromises()
    expect(w.text()).toContain('无匹配频道')
  })

  it('隐藏解析频道: upsert payload 带 hidden 翻转, name/groupName 不送', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ displayName: '旧显示名' })]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '隐藏')!.trigger('click')
    await flushPromises()
    expect(h.upsertLiveChannel).toHaveBeenCalledTimes(1)
    const p = h.upsertLiveChannel.mock.calls[0][0]
    expect(p.sourceId).toBe(1)
    expect(p.url).toBe('http://stream.example.com/1.m3u8')
    expect(p.hidden).toBe(true)
    expect(p.displayName).toBe('旧显示名')
    expect(p.name).toBeUndefined()
    expect(p.groupName).toBeUndefined()
  })

  it('隐藏自定义频道: payload 保留 name/groupName, displayName 不送', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ isCustom: true, name: '我的频道', group: '我的分组' })]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '隐藏')!.trigger('click')
    await flushPromises()
    const p = h.upsertLiveChannel.mock.calls[0][0]
    expect(p.name).toBe('我的频道')
    expect(p.groupName).toBe('我的分组')
    expect(p.hidden).toBe(true)
    expect(p.displayName).toBeUndefined()
  })

  it('upsert 在途期间行按钮禁用, 防重复提交(F9)', async () => {
    let resolveUpsert!: (v: void) => void
    h.upsertLiveChannel.mockImplementation(() => new Promise<void>((r) => (resolveUpsert = r)))
    h.listLiveChannels.mockResolvedValue({ id: 1, name: '主源', channels: [channel()] })
    const w = await mountView()
    await enterChannels(w)
    const hideBtn = btn(w, '隐藏')!
    await hideBtn.trigger('click')
    await flushPromises()
    expect(h.upsertLiveChannel).toHaveBeenCalledTimes(1)
    expect(btn(w, '隐藏')!.attributes('disabled')).toBeDefined()
    expect(btn(w, '改名')!.attributes('disabled')).toBeDefined()
    expect(h.toast).not.toHaveBeenCalled() // 未完成, 不提示
    resolveUpsert()
    await flushPromises()
    // 完成后 hidden 翻转, 按钮文案变「显示」且恢复可点
    const showBtn = btn(w, '显示')
    expect(showBtn).toBeTruthy()
    expect(showBtn!.attributes('disabled')).toBeUndefined()
    expect(h.toast).toHaveBeenCalledWith('success', '已隐藏')
  })

  // ---- 频道名三分：隐藏开关不得把内置表默认名固化进库 ----
  //
  // 事故（2026-12-04 审查）：后台只下发 displayName 一个字段，隐藏开关整行回传它，
  // 于是「隐藏一次」就把内置映射表的默认名写成覆盖值 —— 之后改表对该频道不生效。
  // 拆成 defaultName / displayName / displayNameOverride 后，整行回传只传 override。

  it('隐藏解析频道(新服务端, 未覆盖): 回传 override 空串, 不送生效名', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ defaultName: 'CCTV-1 综合', displayName: 'CCTV-1 综合', displayNameOverride: '' })
      ]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '隐藏')!.trigger('click')
    await flushPromises()
    const p = h.upsertLiveChannel.mock.calls[0][0]
    expect(p.displayName).toBe('') // ← 核心：不得回传「CCTV-1 综合」，否则固化成覆盖值
    expect(p.hidden).toBe(true)
  })

  it('隐藏解析频道(新服务端, 已人工覆盖): 原样回传覆盖值', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ defaultName: 'CCTV-1 综合', displayName: '一台', displayNameOverride: '一台' })
      ]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '隐藏')!.trigger('click')
    await flushPromises()
    expect(h.upsertLiveChannel.mock.calls[0][0].displayName).toBe('一台')
  })

  it('改回内置表默认名: 传空清除覆盖（而不是把默认名固化成覆盖值）', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ defaultName: 'CCTV-1 综合', displayName: '一台', displayNameOverride: '一台' })
      ]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '改名')!.trigger('click')
    await flushPromises()
    const renameInput = w.findAll('input').find((i) => !i.attributes('placeholder'))
    // 预填的是「生效名」（用户看到的当前名字）
    expect((renameInput!.element as HTMLInputElement).value).toBe('一台')
    await renameInput!.setValue('CCTV-1 综合') // 改回默认名
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(h.upsertLiveChannel.mock.calls[0][0].displayName).toBe('')
  })

  it('解析频道改名: payload 带 displayName + 当前 hidden(改名不得重置隐藏状态, F2)', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ hidden: true })]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '改名')!.trigger('click')
    await flushPromises()
    // 弹窗打开后才渲染「显示名 · 频道名」标题
    expect(w.text()).toContain('显示名 · CCTV-1')
    // 改名弹窗输入框无 placeholder(面板搜索框有), 以此定位
    const renameInput = w.findAll('input').find((i) => !i.attributes('placeholder'))
    expect(renameInput).toBeTruthy()
    await renameInput!.setValue('新显示名')
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    const p = h.upsertLiveChannel.mock.calls[0][0]
    expect(p.displayName).toBe('新显示名')
    expect(p.hidden).toBe(true) // 已隐藏频道改名后必须仍隐藏
    expect(p.name).toBeUndefined()
  })

  it('自定义频道改名走 name 字段并带回 groupName/hidden(F4)', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ isCustom: true, name: '我的频道', group: '我的分组' })]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '改名')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('改名 · 我的频道')
    const renameInput = w.findAll('input').find((i) => !i.attributes('placeholder'))
    await renameInput!.setValue('新频道名')
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    const p = h.upsertLiveChannel.mock.calls[0][0]
    expect(p.name).toBe('新频道名')
    expect(p.groupName).toBe('我的分组')
    expect(p.hidden).toBe(false)
    expect(p.displayName).toBeUndefined()
    expect(h.toast).toHaveBeenCalledWith('success', '频道名已保存')
  })

  it('自定义频道改名为空名时拦截, 不发请求(F4)', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ isCustom: true, name: '我的频道' })]
    })
    const w = await mountView()
    await enterChannels(w)
    await btn(w, '改名')!.trigger('click')
    const renameInput = w.findAll('input').find((i) => !i.attributes('placeholder'))
    await renameInput!.setValue('')
    await btn(w, '保存')!.trigger('click')
    await flushPromises()
    expect(h.upsertLiveChannel).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('warning', '自定义频道名不能为空')
  })

  it('移除频道前弹站内确认; 确认后调 deleteLiveChannel 并重拉(F3)', async () => {
    h.listLiveChannels.mockResolvedValue({ id: 1, name: '主源', channels: [channel()] })
    const w = await mountView()
    await enterChannels(w)
    h.confirm.mockResolvedValue(false)
    await btn(w, '移除')!.trigger('click')
    expect(h.confirm).toHaveBeenCalledWith(
      expect.objectContaining({ danger: true, okText: '移除' })
    )
    expect(h.deleteLiveChannel).not.toHaveBeenCalled()

    h.confirm.mockResolvedValue(true)
    await btn(w, '移除')!.trigger('click')
    await flushPromises()
    await flushPromises()
    expect(h.deleteLiveChannel).toHaveBeenCalledWith(1, 'http://stream.example.com/1.m3u8', SILENT)
    expect(h.listLiveChannels).toHaveBeenCalledTimes(2) // 打开面板 + 删除后重拉
  })

  it('探测可访问性: 端侧逐个探测(限流), 角标按结果点亮「可用」', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'A', url: 'http://s/a.m3u8' }),
        channel({ name: 'B', url: 'http://s/b.m3u8' })
      ]
    })
    const fetchMock = vi.fn(() => Promise.resolve({ ok: true } as Response))
    vi.stubGlobal('fetch', fetchMock)
    const w = await mountView()
    await enterChannels(w)
    const probe = w.findAll('button').find((b) => b.text().includes('探测可访问性'))
    expect(probe, '应渲染「探测可访问性」按钮').toBeTruthy()
    await probe!.trigger('click')
    // 探测走限流(每个请求后 sleep 150ms), 等真实定时器跑完
    await new Promise((r) => setTimeout(r, 280))
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2) // 两个频道各探一次(cors 模式即成功)
    expect(w.text()).toContain('可用')
    vi.unstubAllGlobals()
  })

  it('探测结果上报到服务端（Redis 持久化，刷新后仍显示最新结果）', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'A', url: 'http://s/a.m3u8' }),
        channel({ name: 'B', url: 'http://s/b.m3u8' })
      ]
    })
    const fetchMock = vi.fn(() => Promise.resolve({ ok: true } as Response))
    vi.stubGlobal('fetch', fetchMock)
    const w = await mountView()
    await enterChannels(w)
    await w.findAll('button').find((b) => b.text().includes('探测可访问性'))!.trigger('click')
    await new Promise((r) => setTimeout(r, 280))
    await flushPromises()
    expect(h.reportLiveChannelHealth).toHaveBeenCalledTimes(1)
    const [sid, results, cfg] = h.reportLiveChannelHealth.mock.calls[0] as [
      number,
      { url: string; alive: boolean; cors: boolean }[],
      { silent?: boolean }
    ]
    expect(sid).toBe(1)
    expect(results).toHaveLength(2)
    expect(results.every((r) => r.alive === true && r.cors === true)).toBe(true)
    expect(cfg).toEqual({ silent: true })
    vi.unstubAllGlobals()
  })

  it('状态胶囊带「最近探测」title（healthAt 由服务端持久化下发）', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'A', url: 'http://s/a.m3u8', alive: true, cors: true, healthAt: 1700000000000 })
      ]
    })
    const w = await mountView()
    await enterChannels(w)
    const pill = w.find('.jc-chmgr__pill')
    expect(pill.attributes('title')).toContain('最近探测')
    expect(w.text()).toContain('可用')
  })

  it('一键隐藏不可用: 探测出的离线频道 → 确认后逐个 upsert(hidden) 隐藏', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'OK', url: 'http://s/ok.m3u8' }),
        channel({ name: 'DOWN', url: 'http://s/down.m3u8' })
      ]
    })
    // 探测: ok 可达, down 两段式都失败 → 离线
    const fetchMock = vi.fn((u: RequestInfo | URL) => {
      const s = String(u)
      return s.includes('down')
        ? Promise.reject(new TypeError('down'))
        : Promise.resolve({ ok: true } as Response)
    })
    vi.stubGlobal('fetch', fetchMock)
    const w = await mountView()
    await enterChannels(w)
    await w.findAll('button').find((b) => b.text().includes('探测可访问性'))!.trigger('click')
    await new Promise((r) => setTimeout(r, 280))
    await flushPromises()
    expect(w.text()).toContain('离线')

    const hideBtn = w.findAll('button').find((b) => b.text().includes('隐藏不可用'))
    expect(hideBtn, '应渲染「隐藏不可用」按钮').toBeTruthy()
    expect(hideBtn!.text()).toContain('1')

    h.confirm.mockResolvedValue(true)
    await hideBtn!.trigger('click')
    await flushPromises()
    expect(h.confirm).toHaveBeenCalledWith(
      expect.objectContaining({ title: expect.stringContaining('隐藏 1 个不可用频道') })
    )
    await new Promise((r) => setTimeout(r, 160))
    await flushPromises()
    // 批量隐藏走批量接口（一次提交 urls，不再逐条打接口）
    expect(h.hideLiveChannelsBatch).toHaveBeenCalledTimes(1)
    const [sid, urls, hidden] = h.hideLiveChannelsBatch.mock.calls[0] as [number, string[], boolean]
    expect(sid).toBe(1)
    expect(urls).toEqual(['http://s/down.m3u8'])
    expect(hidden).toBe(true)
    vi.unstubAllGlobals()
  })

  /* ---------- 新增: 验收标准（AC1/AC3/AC4/AC5/AC6/AC7/AC8/AC10） ---------- */

  it('AC1: 打开页面默认选中首源, 右侧直接显示该源频道(无需任何点击)', async () => {
    h.listLiveSources.mockResolvedValue({ sources: [source(), source({ id: 2, name: '备用源' })] })
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'CCTV-1' }),
        channel({ name: 'CCTV-2', url: 'http://stream.example.com/2.m3u8' })
      ]
    })
    const w = await mountView()
    // 未做任何点击: 已经拉过首源频道, 且表格已渲染
    expect(h.listLiveChannels).toHaveBeenCalledWith(1)
    expect(w.findAll('.jc-chmgr__nm').map((n) => n.text())).toEqual(['CCTV-1', 'CCTV-2'])
    // 首源卡片处于选中态, 详情头显示首源
    const sel = w.findAll('.jc-srccard.is-sel')
    expect(sel).toHaveLength(1)
    expect(sel[0]!.text()).toContain('主源')
    expect(w.find('.jc-livemgr__dhead-name').text()).toBe('主源')
    // 全程没有打开弹窗
    expect(manageDialogState.visible).toBe(false)
  })

  it('AC3: 连点两个源, 只有最后一次的结果生效(旧请求作废)', async () => {
    h.listLiveSources.mockResolvedValue({ sources: [source(), source({ id: 2, name: '备用源' })] })
    const pending: Array<(v: unknown) => void> = []
    h.listLiveChannels.mockImplementation((id: number) => {
      void id
      return new Promise((r) => pending.push((v) => r(v)))
    })
    const w = await mountView()
    expect(pending).toHaveLength(1) // 首源自动请求(挂载即发)
    await sourceCard(w, '备用源').trigger('click')
    await flushPromises()
    expect(pending).toHaveLength(2) // 切源又发一次
    // 先回新请求, 再回旧请求 —— 旧响应不得覆盖新源
    pending[1]!({ id: 2, name: '备用源', channels: [channel({ name: 'SRC2-CH' })] })
    await flushPromises()
    pending[0]!({ id: 1, name: '主源', channels: [channel({ name: 'SRC1-CH' })] })
    await flushPromises()
    expect(w.findAll('.jc-chmgr__nm').map((n) => n.text())).toEqual(['SRC2-CH'])
    expect(w.text()).not.toContain('SRC1-CH')
  })

  it('AC4: 源卡片不出现任何节目单/EPG 字样, 第二行含频道数与更新时间', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [
        source({ epgUrl: 'https://epg.example.com/a.xml' }),
        source({ id: 2, name: '咪咕直播', kind: 1, url: 'voms-abc' })
      ]
    })
    // 选中源的频道数由 loadChannels 填充（口径：未隐藏数）；另一路是咪咕源
    h.listLiveChannels.mockImplementation((id: number) =>
      Promise.resolve({
        id,
        name: id === 1 ? '主源' : '咪咕直播',
        channels:
          id === 1
            ? [channel(), channel({ name: 'CCTV-2', url: 'http://stream.example.com/2.m3u8' })]
            : [channel({ name: 'CCTV-5 体育', url: 'migu://608807421?f=flv' })]
      })
    )
    const w = await mountView()
    const cards = w.findAll('.jc-srccard')
    expect(cards).toHaveLength(2)
    for (const c of cards) {
      expect(c.text()).not.toMatch(/节目单|EPG|epg/)
    }
    expect(cards[0]!.find('.jc-srccard__line2').text()).toContain('2 个频道')
    expect(cards[0]!.find('.jc-srccard__line2').text()).toContain('更新')
  })

  it('AC5: 分组 chips 单选; 计数取全集, 不随状态筛选变化', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'A1', group: '央视', url: 'http://s/a1.m3u8', alive: true, cors: true }),
        channel({ name: 'A2', group: '央视', url: 'http://s/a2.m3u8', alive: false }),
        channel({ name: 'B1', group: '卫视', url: 'http://s/b1.m3u8', alive: true, cors: true })
      ]
    })
    const w = await mountView()
    const chips = () => w.findAll('.jc-chip').map((c) => c.text().replace(/\s/g, ''))
    const names = () => w.findAll('.jc-chmgr__nm').map((n) => n.text())
    expect(chips()).toEqual(['全部3', '央视2', '卫视1'])
    expect(names()).toEqual(['A1', 'A2', 'B1'])
    // 单选: 点「卫视」只剩该组(不是多选累加)
    await chip(w, '卫视')!.trigger('click')
    await flushPromises()
    expect(names()).toEqual(['B1'])
    await chip(w, '全部')!.trigger('click')
    await flushPromises()
    expect(names()).toEqual(['A1', 'A2', 'B1'])
    // 状态筛选生效, 但 chips 计数不动
    await pickStatus(w, '不可用')
    expect(names()).toEqual(['A2'])
    expect(chips()).toEqual(['全部3', '央视2', '卫视1'])
  })

  it('AC6: 同一源内多次切分组只发 1 次接口请求(纯前端过滤)', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ name: 'A1', group: '央视', url: 'http://s/a1.m3u8' }),
        channel({ name: 'B1', group: '卫视', url: 'http://s/b1.m3u8' })
      ]
    })
    const w = await mountView()
    expect(h.listLiveChannels).toHaveBeenCalledTimes(1)
    await chip(w, '央视')!.trigger('click')
    await flushPromises()
    await chip(w, '卫视')!.trigger('click')
    await flushPromises()
    await chip(w, '全部')!.trigger('click')
    await flushPromises()
    expect(h.listLiveChannels).toHaveBeenCalledTimes(1)
  })

  it('AC7: 咪咕源 → 无「探测」/无「重新拉取」, 地址位显示 vomsID', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [source({ id: 3, name: '咪咕直播', kind: 1, url: 'voms-abc' })]
    })
    h.listLiveChannels.mockResolvedValue({
      id: 3,
      name: '咪咕直播',
      channels: [channel({ name: '咪咕CCTV-1', url: 'migu://cctv1' })]
    })
    const w = await mountView()
    expect(h.listLiveChannels).toHaveBeenCalledWith(3)
    expect(w.findAll('.jc-chmgr__nm').map((n) => n.text())).toEqual(['咪咕CCTV-1'])
    // 地址位是 vomsID 而不是空地址
    expect(w.text()).toContain('vomsID')
    expect(w.text()).toContain('voms-abc')
    // 咪咕无「重新拉取」、行内无「探测」
    expect(btn(w, '重新拉取')).toBeUndefined()
    expect(btn(w, '探测')).toBeUndefined()
    // 其余行内操作仍在
    expect(btn(w, '隐藏')).toBeTruthy()
    expect(btn(w, '改名')).toBeTruthy()
  })

  it('AC8: 频道拉取失败 → 错误块(重试/查看缓存), 分页收起, 不出空态', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ name: '我的频道', isCustom: true })],
      fetchFailed: true
    })
    const w = await mountView()
    expect(w.text()).toContain('频道列表拉取失败')
    expect(btn(w, '重试')).toBeTruthy()
    expect(btn(w, '查看缓存数据')).toBeTruthy()
    // 表格区被错误块替换: 不出行、不出「无匹配频道」空态、分页收起
    expect(w.findAll('.jc-chmgr__nm')).toHaveLength(0)
    expect(w.text()).not.toContain('无匹配频道')
    expect(w.find('.jc-page-chip').exists()).toBe(false)
    // 重试: 再打一次接口(仍失败 → 错误块继续保留)
    await btn(w, '重试')!.trigger('click')
    await flushPromises()
    expect(h.listLiveChannels).toHaveBeenCalledTimes(2)
    expect(w.text()).toContain('频道列表拉取失败')
    // 查看缓存: 按已返回的数据（自定义频道）展示
    await btn(w, '查看缓存数据')!.trigger('click')
    await flushPromises()
    expect(w.findAll('.jc-chmgr__nm').map((n) => n.text())).toEqual(['我的频道'])
    expect(w.text()).not.toContain('频道列表拉取失败')
    expect(w.text()).toContain('本次拉取失败')
  })

  it('AC10: 移动端两级(源列表 → 频道页 → 返回), 频道卡片无「探测」', async () => {
    useViewMode().setMode('mobile')
    try {
      h.listLiveSources.mockResolvedValue({
        sources: [source(), source({ id: 2, name: '备用源' })]
      })
      h.listLiveChannels.mockResolvedValue({
        id: 1,
        name: '主源',
        channels: [channel({ name: 'M-CH' })]
      })
      const w = await mountView()
      // 一级: 只有源卡片, 没有频道卡片/频道工具栏
      expect(w.findAll('.jc-mobsrc')).toHaveLength(2)
      expect(w.findAll('.jc-srccard')).toHaveLength(0)
      expect(w.text()).not.toContain('M-CH')
      expect(btn(w, '返回')).toBeUndefined()
      // 点源卡片进入二级
      await enterChannels(w)
      expect(btn(w, '返回')).toBeTruthy()
      expect(w.findAll('.jc-chmgr__nm').map((n) => n.text())).toEqual(['M-CH'])
      // 卡片里没有逐个「探测」, 但工具栏的批量探测保留
      expect(btn(w, '探测')).toBeUndefined()
      expect(w.findAll('button').some((b) => b.text().includes('探测可访问性'))).toBe(true)
      // 返回一级
      await btn(w, '返回')!.trigger('click')
      await flushPromises()
      expect(w.findAll('.jc-mobsrc')).toHaveLength(2)
      expect(w.text()).not.toContain('M-CH')
    } finally {
      useViewMode().setMode(null)
    }
  })

  // ---- 评审修复回归（P1：咪咕源会被「一键隐藏全源」） ----

  it('咪咕源: 工具栏不出「探测可访问性」/「隐藏不可用」, 也不出「重新拉取」', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [source({ id: 5, name: '咪咕直播', kind: 1, url: 'a5f78af9' })]
    })
    h.listLiveChannels.mockResolvedValue({
      id: 5,
      name: '咪咕直播',
      channels: [channel({ name: 'CCTV-1 综合', url: 'migu://608807420?f=flv' })]
    })
    const w = await mountView()
    expect(sourceCard(w, '咪咕直播').exists()).toBe(true)
    // 咪咕频道是虚拟地址, 探了必得 alive=false → 一键隐藏会把整个源隐藏掉
    expect(w.findAll('button').some((b) => b.text().includes('探测可访问性'))).toBe(false)
    expect(w.findAll('button').some((b) => b.text().includes('隐藏不可用'))).toBe(false)
    expect(btn(w, '重新拉取')).toBeUndefined()
  })

  it('非咪咕源仍有探测/隐藏（未误伤正常源）', async () => {
    const w = await mountView()
    expect(w.findAll('button').some((b) => b.text().includes('探测可访问性'))).toBe(true)
    expect(w.findAll('button').some((b) => b.text().includes('隐藏不可用'))).toBe(true)
    expect(btn(w, '重新拉取')).toBeTruthy()
  })

  // ---- 详情头节目单来源三态（服务端下发, 不由前端从 epgUrl 推） ----

  it('详情头显示节目单三态: 源自有 / 跟随全局默认 / 已关闭回落', async () => {
    for (const [epgSource, want] of [
      ['own', '源自有地址'],
      ['global', '跟随全局默认'],
      ['off', '已关闭回落']
    ] as const) {
      h.listLiveSources.mockResolvedValue({ sources: [source({ epgSource })] })
      const w = await mountView()
      expect(w.text()).toContain('节目单')
      expect(w.text()).toContain(want)
      w.unmount()
    }
  })

  it('旧服务端无 epgSource 字段时显示占位符, 不崩', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [source({ epgSource: undefined })]
    })
    const w = await mountView()
    expect(w.text()).toContain('节目单')
    expect(w.text()).toContain('—')
  })

  // ---- 换源必须清掉旧源频道（否则删除源后自动切源失败时会串源） ----

  it('换选中源时先清空旧源频道: 新源拉取失败不残留上一个源的列表', async () => {
    h.listLiveSources.mockResolvedValue({
      sources: [source({ id: 1 }), source({ id: 2, name: '第二源' })]
    })
    h.listLiveChannels.mockImplementation((id: number) =>
      id === 1
        ? Promise.resolve({ id: 1, name: '主源', channels: [channel({ name: 'A-ONLY' })] })
        : Promise.reject(new Error('boom'))
    )
    const w = await mountView()
    expect(w.text()).toContain('A-ONLY')
    // 切到第二源（拉取失败）
    await enterChannels(w, '第二源')
    // 旧源频道不得残留 —— 否则隐藏/改名会把 A 的 URL 配上 B 的 sourceId 写成脏覆盖层
    expect(w.text()).not.toContain('A-ONLY')
    expect(w.findAll('.jc-chmgr__nm')).toHaveLength(0)
  })

  // ---- 移动端二级页头同为「详情头」: 也要有节目单 ---- ----

  it('AC10b: 移动端二级页头显示频道数 + 节目单来源', async () => {
    useViewMode().setMode('mobile')
    try {
      h.listLiveSources.mockResolvedValue({ sources: [source({ epgSource: 'own' })] })
      const w = await mountView()
      await enterChannels(w)
      const meta = w.find('.jc-livemgr__mhead-meta')
      expect(meta.exists()).toBe(true)
      expect(meta.text()).toContain('个频道')
      expect(meta.text()).toContain('节目单')
      expect(meta.text()).toContain('源自有地址')
    } finally {
      useViewMode().setMode(null)
    }
  })

  // ---- 右栏「共 N 个」与卡片「未隐藏数」口径差异必须写清 ----

  it('右栏文案注明已隐藏数, 解释与卡片数字的差额', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel(),
        channel({ name: 'CCTV-2', url: 'http://stream.example.com/2.m3u8', hidden: true })
      ]
    })
    const w = await mountView()
    // 卡片：未隐藏数 = 1
    expect(sourceCard(w).find('.jc-srccard__line2').text()).toContain('1 个频道')
    // 右栏：含隐藏的全集 2，并注明其中 1 个已隐藏
    expect(w.text()).toContain('共 2 个频道')
    expect(w.text()).toContain('含 1 个已隐藏')
  })

  // ---- 重新拉取: 失败不再说「共 0 个频道」 ----

  it('重新拉取失败(fetchFailed): 提示失败并说明保留数据, 不报「共 0 个频道」', async () => {
    h.refreshLiveChannels.mockResolvedValue({ total: 0, restored: 0, fetchFailed: true })
    const w = await mountView()
    await btn(w, '重新拉取')!.trigger('click')
    await flushPromises()
    await w.findAll('button').find((b) => b.text().trim() === '重新拉取' && b.attributes('disabled') === undefined)!.trigger('click')
    await flushPromises()
    expect(h.toast).toHaveBeenCalledWith('error', expect.stringContaining('重新拉取失败'))
    expect(h.toast).not.toHaveBeenCalledWith('success', expect.stringContaining('共 0 个频道'))
  })

  it('重新拉取解析到 0 频道(非失败): 明确是源没有频道, 不误报失败', async () => {
    h.refreshLiveChannels.mockResolvedValue({ total: 0, restored: 0, fetchFailed: false })
    const w = await mountView()
    await btn(w, '重新拉取')!.trigger('click')
    await flushPromises()
    await w.findAll('button').find((b) => b.text().trim() === '重新拉取' && b.attributes('disabled') === undefined)!.trigger('click')
    await flushPromises()
    expect(h.toast).toHaveBeenCalledWith('info', expect.stringContaining('0 个频道'))
    expect(h.toast).not.toHaveBeenCalledWith('error', expect.stringContaining('重新拉取失败'))
  })

  // ---- 未译名发现（mapped=false）----
  //
  // 没有这个提示，上游新增频道后只能靠人扫列表发现英文名，
  // 而「上游新增」与「表漏了」无法区分（2026-12-04 积了 66 条）。

  it('未译名: 工具栏显示计数, 点了只看 mapped=false 的频道', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({ url: 'http://a/1.m3u8', name: 'CCTV-1', displayName: 'CCTV-1 综合', mapped: true }),
        channel({
          url: 'http://a/2.m3u8',
          name: 'Some Unknown Channel',
          displayName: '',
          mapped: false,
          tvgId: 'SomeUnknownChannel.cn@SD'
        }),
        channel({ url: 'http://a/3.m3u8', name: 'Another One', displayName: '', mapped: false, tvgId: 'Another.cn@SD' })
      ]
    })
    const w = await mountView()
    await enterChannels(w)

    const tip = w.findAll('button').find((b) => b.text().includes('未译名'))
    expect(tip, '未译名计数必须可见').toBeTruthy()
    expect(tip!.text()).toContain('未译名 2')

    await tip!.trigger('click')
    await flushPromises()
    // 只剩两条未译名频道
    expect(w.text()).toContain('Some Unknown Channel')
    expect(w.text()).not.toContain('CCTV-1 综合')
  })

  it('未译名行: 显示 EN 徽标 + tvg-id 原文（供直接复制进映射表）', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [
        channel({
          name: 'Some Unknown Channel',
          displayName: '',
          mapped: false,
          tvgId: 'SomeUnknownChannel.cn@SD'
        })
      ]
    })
    const w = await mountView()
    await enterChannels(w)
    const en = w.find('.jc-chmgr__en')
    expect(en.exists(), '未映射行必须有 EN 标记').toBe(true)
    expect(w.find('.jc-chmgr__tvgid').text()).toBe('SomeUnknownChannel.cn@SD')
  })

  it('已译名行: 不出现 EN 徽标', async () => {
    h.listLiveChannels.mockResolvedValue({
      id: 1,
      name: '主源',
      channels: [channel({ name: 'CCTV-1', displayName: 'CCTV-1 综合', mapped: true, tvgId: 'CCTV1.cn@SD' })]
    })
    const w = await mountView()
    await enterChannels(w)
    expect(w.find('.jc-chmgr__en').exists()).toBe(false)
    expect(w.findAll('button').find((b) => b.text().includes('未译名'))).toBeFalsy()
  })
})
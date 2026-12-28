<script setup lang="ts">
/**
 * 管理端 · APK 自升级版本（2026-12-15，2026-12-28 改版）。
 *
 * 这是"自升级由后台配置"的那一环：客户端只读 `GET /app/version/latest?channel=`，
 * 本页负责维护 `app_version` —— **`force` 开关即「强制更新」**。
 *
 * 2026-12-28 用户要求后的形态：
 *   - 「新增版本」表单收进**弹窗**（`AppVersionFormDialog`，页面工具栏「新增版本」按钮触发）；
 *   - 灰度白名单用**下拉选择器**（`ManageUserPicker`，系统已有用户名多选，不开放手输 ID）；
 *     表格里这一列叫「发布范围」，显示**用户名**（不是 ID，ID 翻不过来时退回 #id）；
 *   - 表格去掉 ID 列；安装包列只有**点击直接下载**的链接（不放复制链接按钮）；
 *   - 已发布的版本**不能删除**：加了「状态」字段（生效/失效）。每个 (渠道 + 发布范围) 组
 *     同一时间只有 1 条生效 —— 发新版本时同组旧的自动失效；
 *     **手动让旧版生效要求该组当前没有生效版本**（先把当前生效的设为失效），否则按钮置灰 / 服务端 409；
 *     生效=绿、失效=红，且两键都要弹窗确认影响（2026-12-28 晚间，用户：两个按钮太像容易误点）；
 *   - 「更新说明」可编辑（`AppVersionChangelogDialog`）；
 *   - 页面骨架对齐用户管理页（flex-1 min-h-0 + ManageTable 占满高度 + 工具栏按钮）。
 *
 * 渠道（2026-12-28）：`stable` = 全量发布（不配名单，所有客户端可见）；`beta` = 灰度白名单发布
 * （**必须**选至少一个白名单用户，只有名单内的登录用户看得到）。客户端默认读 stable，
 * 所以**日常发版选 stable**；发 beta 灰度后，全量发布一个不低于它的版本就会把它自动顶失效
 * （按「版本号 + 构建号」一起判，同号时全量优先）。
 *
 * 下载链接（2026-12-27）：
 *   - 链接是服务端绝对化后的地址（与客户端 `/app/version/latest` 的 `apkUrl` 同一个函数），
 *     域名跟站点配置走，前端只在「刚上传还没发布」的预览里兜底补域。
 */
import { computed, h, onMounted, ref } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import type { AppVersionRow } from '@/api/manage/appVersion'
import { CHANNEL_BETA, CHANNEL_STABLE } from '@/api/manage/appVersion'
import { useSiteStore } from '@/stores/site'
import { apkFileName, apkFileBase, resolveApkLink } from './appVersionLink'
import { versionGroupKey, whitelistNames } from './appVersionWhitelist'
import { confirm } from '@/composables/useConfirm'
import { openManageDialog } from '@/composables/useManageDialog'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import StatusTag, { type StatusMap } from '@/components/manage/StatusTag.vue'
import type { UserPickItem } from '@/components/manage/ManageUserPicker.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import AppVersionFormDialog, { type AppVersionCreatePayload } from './AppVersionFormDialog.vue'
import AppVersionChangelogDialog, { type AppVersionChangelogPayload } from './AppVersionChangelogDialog.vue'

const siteStore = useSiteStore()

/** 站点域名优先（管理端布局已预热 siteStore）；没配置时退回当前页面 origin —— 不硬编码域名 */
function apkBase(): string {
  return apkFileBase(siteStore.basic?.domain, window.location.origin)
}

/** 某条版本记录的下载链接（服务端已绝对化；这里再兜一层只防旧数据/相对值） */
function apkLinkOf(row: AppVersionRow): string {
  return resolveApkLink(row.apkUrl, apkBase())
}

const loading = ref(true)
const error = ref('')
const rows = ref<AppVersionRow[]>([])
const current = ref(1)
const total = ref(0)
const PAGE_SIZE = 20

/** 系统已有用户（白名单选择器直接选用户名；表格里的「发布范围」列也用它把 ID 翻成名字） */
const users = ref<UserPickItem[]>([])
const nameById = computed<Record<string, string>>(() => {
  const map: Record<string, string> = {}
  for (const u of users.value) map[String(u.id)] = u.userName
  return map
})

/** 拉全量用户（/manage/users 单页上限 200，按 total 翻页兜底）——只为一件事：白名单照着用户名选 */
async function loadUsers(): Promise<void> {
  try {
    const all: UserPickItem[] = []
    let page = 1
    for (;;) {
      const res = await manageApi.user.list({ page, size: 200 })
      const list = (res.list ?? []) as Array<{ ID?: number; id?: number; userName?: string }>
      for (const u of list) {
        const id = Number(u.ID ?? u.id ?? 0)
        if (id > 0) all.push({ id, userName: u.userName || `#${id}` })
      }
      const totalCount = res.page?.total ?? all.length
      if (list.length === 0 || all.length >= totalCount || page >= 20) break
      page += 1
    }
    users.value = all
  } catch {
    // 拉不到用户列表：发布范围列退回 #id 显示；选择器会显示「暂无可选用户」，不阻断列表本身
    users.value = []
  }
}

const ACTIVE_TAG_MAP: StatusMap = {
  1: { label: '生效中', variant: 'success' },
  0: { label: '已失效', variant: 'default' }
}

const columns: Column<AppVersionRow>[] = [
  {
    key: 'versionName',
    label: '版本',
    render: (r) =>
      h('div', { class: 'flex items-center gap-2' }, [
        h('span', { class: 'font-medium' }, r.versionName || '(未填)'),
        h('span', { class: 'text-muted text-xs' }, `#${r.versionCode}`)
      ])
  },
  {
    key: 'channel',
    label: '渠道',
    width: '90px',
    render: (r) => (r.channel === CHANNEL_BETA ? 'beta' : 'stable')
  },
  {
    key: 'active',
    label: '状态',
    width: '100px',
    render: (r) => h(StatusTag, { value: r.active ? 1 : 0, map: ACTIVE_TAG_MAP, size: 'sm' })
  },
  {
    key: 'force',
    label: '更新方式',
    width: '100px',
    render: (r) =>
      r.force
        ? h('span', { class: 'text-danger font-medium' }, '强制')
        : h('span', { class: 'text-secondary' }, '可选')
  },
  {
    key: 'whitelist',
    label: '发布范围',
    render: (r) => {
      // 库里存的是用户 ID 字符串数组；表格要给操作者看**用户名**（删掉的用户退回 #id）
      const names = whitelistNames(r.whitelist, nameById.value)
      if (!names.length) return h('span', { class: 'text-xs text-secondary' }, '全量')
      return h('span', { class: 'text-xs break-all' }, names.join('、'))
    }
  },
  {
    key: 'apkUrl',
    label: '安装包',
    render: (r) => {
      const url = apkLinkOf(r)
      if (!url) return h('span', { class: 'text-danger text-xs' }, '缺失（客户端不会提示）')
      // 只放一个链接（用户要求：这一列不放复制链接按钮）；点一下直接下载
      return h(
        'a',
        {
          class: 'text-link hover:underline text-xs break-all',
          href: url,
          download: apkFileName(url),
          target: '_blank',
          rel: 'noopener noreferrer',
          title: `点击下载：${url}`
        },
        apkFileName(url)
      )
    }
  },
  {
    key: 'changelog',
    label: '更新说明',
    render: (r) => h('span', { class: 'text-xs text-secondary line-clamp-2' }, r.changelog || '—')
  },
  {
    key: 'createdAt',
    label: '创建时间',
    width: '150px',
    render: (r) => (r.createdAt ? new Date(r.createdAt).toLocaleString() : '—')
  }
]

/** 列表请求序号：只采纳最后一次 load/loadMore 的响应（旧响应后到不能覆盖新列表） */
let listSeq = 0

async function load(page = 1): Promise<void> {
  const seq = ++listSeq
  loading.value = true
  error.value = ''
  try {
    const res = await manageApi.appVersion.list({ page, size: PAGE_SIZE })
    if (seq !== listSeq) return
    rows.value = res.list ?? []
    total.value = res.page?.total ?? 0
    current.value = res.page?.current ?? page
  } catch (e: unknown) {
    if (seq !== listSeq) return
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

/** 移动端卡片态「加载更多」：追加下一页，不替换已加载行（与桌面翻页并存） */
const loadingMore = ref(false)
async function loadMore(): Promise<void> {
  if (loadingMore.value || rows.value.length >= total.value) return
  loadingMore.value = true
  const seq = listSeq
  try {
    const nextPage = current.value + 1
    const res = await manageApi.appVersion.list({ page: nextPage, size: PAGE_SIZE })
    if (seq !== listSeq) return // 期间翻页/刷新过 → 这次结果作废
    const list = (res.list ?? []) as AppVersionRow[]
    const seen = new Set(rows.value.map((r) => r.id))
    rows.value = [...rows.value, ...list.filter((r) => !seen.has(r.id))]
    total.value = res.page?.total ?? total.value
    current.value = res.page?.current ?? nextPage
  } catch (e: unknown) {
    if (seq === listSeq) toast('error', e instanceof Error ? e.message : '加载更多失败')
  } finally {
    loadingMore.value = false
  }
}

/** 生效 / 失效切换中（防连点；同一时间只处理一行） */
const switching = ref(0)

/**
 * 渠道 + 发布范围的一句话（弹窗确认文案用）。
 * 2026-12-28 用户：别拼那么多「全量」—— stable 自带全量语义，不再叠一遍「全量（所有客户端）」。
 */
function scopeText(row: AppVersionRow): string {
  if (row.channel === CHANNEL_STABLE) return 'stable（全量）'
  const names = whitelistNames(row.whitelist, nameById.value)
  return names.length ? `beta（灰度白名单）：${names.join('、')}` : 'beta（灰度白名单）'
}

/**
 * 每个「渠道 + 发布范围」组当前生效的那条。
 * 2026-12-28 用户：必须在当前没有生效的数据，才能让旧数据生效 ——
 * 组里已有生效版本时，旧版的「设为生效」直接置灰（服务端也会 409 拦）。
 */
const activeByGroup = computed(() => {
  const map = new Map<string, AppVersionRow>()
  for (const r of rows.value) {
    if (r.active) map.set(versionGroupKey(r), r)
  }
  return map
})

/** 同组当前生效的那条（不是自己）；没有则 undefined */
function blockingActive(row: AppVersionRow): AppVersionRow | undefined {
  if (row.active) return undefined
  const cur = activeByGroup.value.get(versionGroupKey(row))
  return cur && cur.id !== row.id ? cur : undefined
}

/**
 * 手动 生效 / 失效（已发布的版本不能删除，只能这样控制）。
 *
 * 2026-12-28 晚间（用户反馈）：
 * - 两个按钮太像容易误点 → 生效=绿、失效=红，且**先弹窗确认并写清影响**；
 * - 设为生效要求该组**当前没有生效版本**（先手动把当前生效的设为失效），否则置灰/409；
 * - 生效后不再默默把同组旧的顶失效；跨渠道的全量优先仍由服务端处理。
 */
async function toggleActive(row: AppVersionRow): Promise<void> {
  const next = !row.active
  const who = `v${row.versionName || '(未填)'}（构建号 ${row.versionCode}）`
  const scope = scopeText(row)
  const ok = await confirm(
    next
      ? {
          title: '设为生效？',
          desc:
            `${who} 成为 ${scope} 的当前版本，客户端 /app/version/latest 会下发它。` +
            (row.channel === CHANNEL_STABLE
              ? '\n全量版本生效后，比它更旧的 beta 灰度版本会自动失效。'
              : ''),
          okText: '设为生效'
        }
      : {
          title: '设为失效？',
          desc: `不再向客户端下发 ${who} · ${scope}。\n该发布范围会暂时没有生效版本，直到你把另一条设为生效。`,
          okText: '设为失效',
          danger: true
        }
  )
  if (!ok) return
  switching.value = row.id
  try {
    await manageApi.appVersion.setActive(row.id, next, { silent: true })
    toast('success', next ? '已设为生效' : '已设为失效')
    await load(current.value)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '操作失败')
  } finally {
    switching.value = 0
  }
}

/**
 * 「新增版本」：表单收进弹窗（openManageDialog 函数化弹窗，形态继承 ManageSheet）。
 * 白名单选择器用页面已拉好的系统用户列表（users）——它自己不去加载、也不能手输。
 */
async function openCreate(): Promise<void> {
  // 用户列表可能还没拉回来（页面刚打开）或上次拉失败 → 先把列表补上再开弹窗：
  // openManageDialog 的 props 是打开那一刻的快照，空快照会让弹窗里「暂无可选用户」。
  if (!users.value.length) await loadUsers()
  const payload = await openManageDialog<AppVersionCreatePayload>({
    title: '新增版本',
    component: AppVersionFormDialog,
    props: { users: users.value },
    mobileMode: 'fullsheet',
    // 2026-12-28 用户：弹窗宽度可以宽一些（表单里有 版本号+构建号 / 安装包链接 / 白名单 多行内容）
    width: '760px'
  })
  if (!payload) return
  await load(1)
}

/** 「编辑说明」：已发布的版本不能删/不能改号，只能改更新说明（用户 2026-12-28） */
async function openEditChangelog(row: AppVersionRow): Promise<void> {
  const payload = await openManageDialog<AppVersionChangelogPayload>({
    title: `编辑更新说明 — v${row.versionName}`,
    component: AppVersionChangelogDialog,
    props: { row },
    mobileMode: 'sheet'
  })
  if (!payload) return
  await load(current.value)
}

onMounted(() => {
  void load(1)
  void loadUsers()
})
</script>

<template>
  <div class="flex flex-1 min-h-0 flex-col gap-[var(--jc-space-4)]">
    <ManageErrorState
      v-if="error && !rows.length"
      title="版本列表加载失败"
      :description="error"
      @retry="load(current)"
    />

    <ManageTable
      v-else
      :columns="columns"
      :rows="rows"
      row-key="id"
      :loading="loading"
      empty="还没有发布过版本"
      :total="total"
      :current="current"
      :page-size="PAGE_SIZE"
      :loading-more="loadingMore"
      actions-width="190px"
      @update:current="load"
      @load-more="loadMore"
    >
      <template #toolbar>
        <div class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
          <ManageButton variant="gradient" @click="openCreate">
            <BaseIcon name="plus" size="16px" />
            新增版本
          </ManageButton>
        </div>
      </template>

      <template #actions="{ row }">
        <div class="flex gap-[var(--jc-space-1)] justify-end">
          <!-- 2026-12-28 用户：生效=绿 / 失效=红（原来两个都是 ghost，太像容易误点）；
               设为生效在同组已有生效版本时置灰（先手动把当前生效的设为失效） -->
          <ManageButton
            v-if="row.active"
            type="danger"
            plain
            size="sm"
            :disabled="switching === row.id"
            :title="`设为失效：不再向客户端下发 v${row.versionName}`"
            @click="toggleActive(row)"
          >设为失效</ManageButton>
          <ManageButton
            v-else
            type="success"
            plain
            size="sm"
            :disabled="switching === row.id || !!blockingActive(row)"
            :title="
              blockingActive(row)
                ? `该发布范围已有生效版本 v${blockingActive(row)!.versionName}，请先把它设为失效`
                : `设为生效：让 v${row.versionName} 成为该发布范围的当前版本`
            "
            @click="toggleActive(row)"
          >设为生效</ManageButton>
          <ManageButton variant="ghost" size="sm" @click="openEditChangelog(row)">编辑说明</ManageButton>
        </div>
      </template>
    </ManageTable>
  </div>
</template>
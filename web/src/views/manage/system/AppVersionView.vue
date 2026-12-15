<script setup lang="ts">
/**
 * 管理端 · APK 自升级版本（2026-12-15）。
 *
 * 这是"自升级由后台配置"的那一环：客户端只读 `GET /app/version/latest?channel=`，
 * 本页负责往 `app_version` 里写/删记录 —— **`force` 开关即「强制更新」**。
 *
 * 发布一条版本的正确顺序（页面按这个顺序组织）：
 *   ① 选安装包上传 → 拿到 `apkUrl`（服务端存裸 key，出参自动拼基址）
 *   ② 填 versionName / versionCode（必须**大于**当前线上最大 versionCode，否则客户端不会提示）
 *   ③ 填更新说明（可选）、决定是否强制
 *   ④ 提交
 *
 * 渠道：`stable` 是给所有客户端的全量通道；`beta` 只有显式请求 `channel=1` 的客户端才看得到。
 * 客户端默认读 stable，所以**日常发版选 stable**。
 */
import { computed, h, onMounted, reactive, ref } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import type { AppVersionRow } from '@/api/manage/appVersion'
import { CHANNEL_BETA, CHANNEL_STABLE } from '@/api/manage/appVersion'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageCard from '@/components/manage/ManageCard.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageFormActions from '@/components/manage/ManageFormActions.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import ManageIconButton from '@/components/manage/ManageIconButton.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import { confirm } from '@/composables/useConfirm'

const loading = ref(true)
const error = ref('')
const rows = ref<AppVersionRow[]>([])
const current = ref(1)
const total = ref(0)
const PAGE_SIZE = 20

const form = reactive({
  channel: CHANNEL_STABLE,
  versionCode: '' as string,
  versionName: '',
  apkUrl: '',
  changelog: '',
  force: false,
  /** 灰度白名单（用户 ID，逗号/空格分隔）；空 = 全量可见 */
  whitelist: ''
})
const uploading = ref(false)
const uploadProgress = ref(0)
const submitting = ref(false)
const pickedName = ref('')
const fileInput = ref<HTMLInputElement | null>(null)

const channelOptions = [
  { label: 'stable（全量）', value: CHANNEL_STABLE },
  { label: 'beta（灰度）', value: CHANNEL_BETA }
]

/** 当前列表里的最大 versionCode —— 用来给「新版本号」一个可直接采纳的建议值 */
const maxCode = computed(() =>
  rows.value.filter((r) => r.channel === form.channel).reduce((m, r) => Math.max(m, r.versionCode), 0)
)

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
    key: 'force',
    label: '更新方式',
    width: '110px',
    render: (r) =>
      r.force
        ? h('span', { class: 'text-danger font-medium' }, '强制')
        : h('span', { class: 'text-secondary' }, '可选')
  },
  {
    key: 'apkUrl',
    label: '安装包',
    render: (r) =>
      r.apkUrl
        ? h('span', { class: 'text-xs text-muted truncate', title: r.apkUrl }, r.apkUrl.split('/').pop() || r.apkUrl)
        : h('span', { class: 'text-danger text-xs' }, '缺失（客户端不会提示）')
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
  },
  {
    key: 'id',
    label: '操作',
    width: '90px',
    align: 'right',
    render: (r) =>
      h(ManageIconButton, {
        icon: 'trash',
        label: '删除这条版本记录',
        disabled: deleting.value === r.id,
        onClick: () => removeRow(r)
      })
  }
]

const deleting = ref(0)

async function load(page = 1): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const res = await manageApi.appVersion.list({ current: page, size: PAGE_SIZE })
    rows.value = res.list ?? []
    total.value = res.page?.total ?? 0
    current.value = res.page?.current ?? page
  } catch (e: unknown) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

function pickApk(): void {
  fileInput.value?.click()
}

async function onFilePicked(e: Event): Promise<void> {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = '' // 允许重复选同一个文件
  if (!file) return
  if (!/\.apk$/i.test(file.name)) {
    toast('error', '请选择 .apk 安装包')
    return
  }
  uploading.value = true
  uploadProgress.value = 0
  pickedName.value = file.name
  try {
    form.apkUrl = await manageApi.appVersion.uploadApk(file, (p) => (uploadProgress.value = p))
    toast('success', '安装包已上传')
  } catch (err: unknown) {
    pickedName.value = ''
    toast('error', err instanceof Error ? err.message : '上传失败')
  } finally {
    uploading.value = false
  }
}

function suggestCode(): void {
  const next = maxCode.value > 0 ? maxCode.value + 1 : 1001
  form.versionCode = String(next)
}

/** 「7,9 / 7 9 / 7、9」都按分隔符拆开，去空去重 —— 用户怎么敲都能得到同一份名单 */
function parseWhitelist(raw: string): string[] {
  return Array.from(
    new Set(
      raw
        .split(/[,，、\s]+/)
        .map((t) => t.trim())
        .filter(Boolean)
    )
  )
}

async function submit(): Promise<void> {
  const code = Number(form.versionCode)
  if (!form.apkUrl) {
    toast('error', '请先上传安装包')
    return
  }
  if (!Number.isInteger(code) || code <= 0) {
    toast('error', '版本号必须是正整数')
    return
  }
  if (!form.versionName.trim()) {
    toast('error', '请填写版本名（如 1.2.0）')
    return
  }
  if (maxCode.value > 0 && code <= maxCode.value) {
    // 客户端是按 versionCode 比大小的：不比现有最大号更大，就永远不会提示更新
    toast('error', `版本号必须大于该渠道当前最大值 ${maxCode.value}`)
    return
  }
  submitting.value = true
  try {
    await manageApi.appVersion.create({
      channel: form.channel,
      versionCode: code,
      versionName: form.versionName.trim(),
      apkUrl: form.apkUrl,
      changelog: form.changelog.trim(),
      force: form.force,
      whitelist: parseWhitelist(form.whitelist)
    })
    toast('success', '版本已发布')
    form.versionCode = ''
    form.versionName = ''
    form.apkUrl = ''
    form.changelog = ''
    form.force = false
    form.whitelist = ''
    pickedName.value = ''
    await load(1)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '发布失败')
  } finally {
    submitting.value = false
  }
}

async function removeRow(row: AppVersionRow): Promise<void> {
  const ok = await confirm({
    title: '删除版本记录',
    desc: `确定删除 v${row.versionName || row.versionCode}（#${row.versionCode}）？删除后客户端将不再看到这个版本。`,
    okText: '删除',
    danger: true
  })
  if (!ok) return
  deleting.value = row.id
  try {
    await manageApi.appVersion.remove(row.id)
    toast('success', '已删除')
    await load(current.value)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '删除失败')
  } finally {
    deleting.value = 0
  }
}

onMounted(() => void load(1))
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <ManageErrorState v-if="error" title="版本列表加载失败" :description="error" @retry="load(current)" />

    <!-- 发布表单 -->
    <ManageCard title="发布新版本">
      <div class="flex flex-col gap-[var(--jc-space-4)]">
        <p class="text-xs text-secondary leading-relaxed">
          客户端冷启动时查 <code class="text-primary">/app/version/latest</code>：发现比自己新的
          <strong>versionCode</strong> 就弹更新提示；<strong>强制更新</strong>不可跳过，
          可选更新可点「暂不更新」（同一版本不再打扰）。
        </p>

        <div class="grid gap-[var(--jc-space-4)] grid-cols-1 md:grid-cols-2">
          <ManageFormField label="渠道">
            <ManageSelect v-model="form.channel" :options="channelOptions" />
          </ManageFormField>
          <ManageFormField
            label="版本号（versionCode）"
            :hint="maxCode > 0 ? `该渠道当前最大 ${maxCode}，必须更大` : '必须是递增的正整数'"
          >
            <div class="flex items-center gap-2">
              <ManageInput v-model="form.versionCode" placeholder="例如 1208" />
              <ManageButton variant="ghost" size="sm" @click="suggestCode">填最大值+1</ManageButton>
            </div>
          </ManageFormField>
        </div>

        <ManageFormField label="版本名（versionName）" hint="弹窗标题里显示，例如 1.2.0">
          <ManageInput v-model="form.versionName" placeholder="例如 1.2.0" />
        </ManageFormField>

        <ManageFormField label="安装包（APK）" hint="上传后自动填入地址；也可直接粘贴完整 URL">
          <div class="flex flex-col gap-2">
            <div class="flex items-center gap-2">
              <ManageButton variant="outline" :loading="uploading" @click="pickApk">
                <BaseIcon name="upload" size="14px" />
                选择 APK
              </ManageButton>
              <span v-if="pickedName" class="text-xs text-secondary truncate">{{ pickedName }}</span>
              <span v-if="uploading" class="text-xs text-muted">
                {{ Math.round(uploadProgress * 100) }}%
              </span>
            </div>
            <ManageInput v-model="form.apkUrl" placeholder="https://.../Jerocine.apk" />
            <input ref="fileInput" type="file" accept=".apk" class="hidden" @change="onFilePicked" />
          </div>
        </ManageFormField>

        <ManageFormField label="更新说明" hint="弹窗正文；留空则显示默认提示语">
          <textarea
            v-model="form.changelog"
            rows="3"
            class="jc-field w-full bg-elevated text-primary border border-default rounded-[var(--jc-radius-md)] px-[var(--jc-space-3)] py-[var(--jc-space-2)] text-sm outline-none focus:border-ctrl-focus transition"
            placeholder="- 修复若干问题"
          />
        </ManageFormField>

        <ManageFormField label="强制更新" hint="开启后客户端弹窗不可跳过（返回键也不行）">
          <div class="flex items-center gap-3">
            <ManageSwitch v-model="form.force" />
            <span class="text-sm" :class="form.force ? 'text-danger' : 'text-secondary'">
              {{ form.force ? '强制更新' : '可选更新' }}
            </span>
          </div>
        </ManageFormField>

        <!-- FormActions 自带按钮，用 props 驱动（不接插槽）：本表单没有「取消」语义 → cancel-text='' -->
        <ManageFormField
          label="灰度白名单（可选）"
          hint="填用户 ID，逗号分隔。留空 = 所有客户端可见；填了则只有这些登录用户能看到本版本"
        >
          <ManageInput v-model="form.whitelist" placeholder="例如 7, 9（留空 = 全量）" />
        </ManageFormField>

        <ManageFormActions
          confirm-text="发布"
          cancel-text=""
          :busy="submitting"
          @confirm="submit"
        />
      </div>
    </ManageCard>

    <!-- 版本列表 -->
    <ManageCard title="已发布版本">
      <ManageTable
        :columns="columns"
        :rows="rows"
        row-key="id"
        :loading="loading"
        :total="total"
        :current="current"
        :page-size="PAGE_SIZE"
        @update:current="load"
      />
      <BaseEmpty v-if="!loading && !rows.length" text="还没有发布过版本" />
    </ManageCard>
  </div>
</template>
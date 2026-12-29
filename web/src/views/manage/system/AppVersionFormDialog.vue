<script setup lang="ts">
/**
 * 管理端 · APK 版本页的「新增版本」弹窗内容组件（2026-12-28）。
 *
 * 原先新增版本是一张常驻的整页表单卡片（占一大块版面）；用户要求收进弹窗、
 * 由页面上的「新增版本」按钮触发（走 openManageDialog 函数化弹窗，形态继承 ManageSheet）。
 *
 * 2026-12-28 用户改版口径：
 *   - 叫法：原 versionName（1.2.0）→「版本号」；原 versionCode（1235）→「构建号」；
 *   - 布局：渠道 + 强制更新 一行（强制更新在渠道右侧）；版本号 + 构建号 一行（版本号在左）；
 *   - 版本号**自动 = 当前渠道最新版本号 +1（最后一段数字 +1）**，可改；不能小于当前渠道版本；
 *   - 构建号不再有「+1 按钮」，手工填；必须大于当前渠道最大构建号；
 *   - 灰度白名单用下拉选择器（ManageUserPicker，系统已有用户名多选，不开放手输）；
 *   - 提交 → 成功 emit('confirm') 由页面重拉列表。
 *
 * 2026-12-28 追加：
 *   - **灰度白名单只在 beta（灰度）渠道出现**：全量渠道（stable）不配名单（选 stable 时选择器隐藏且清空）；
 *   - **beta 必须有白名单**（灰度白名单发布）：空名单提交时拦下，服务端同样 422；
 *   - 渠道说明改成「stable 全量发布；beta 灰度白名单发布」；
 *   - 说明文案改成「版本号 + 构建号一起判」；
 *   - 底部按钮用 `ManageFormActions dock`（吸在滚动容器底部，不被内容区遮住）。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import type { AppVersionRow } from '@/api/manage/appVersion'
import { CHANNEL_BETA, CHANNEL_STABLE } from '@/api/manage/appVersion'
import { useSiteStore } from '@/stores/site'
import { apkFileBase, apkFileName, resolveApkLink } from './appVersionLink'
import { bumpLastNumber, compareVersionNames, compareVersions } from './appVersionName'
import { copyText } from '@/utils/clipboard'
import { useAsyncAction } from '@/composables/useAsyncAction'
import BaseIcon from '@/components/base/BaseIcon.vue'
import ManageFormActions from '@/components/manage/ManageFormActions.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageFormGrid from '@/components/manage/ManageFormGrid.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageTextarea from '@/components/manage/ManageTextarea.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageUserPicker, { type UserPickItem } from '@/components/manage/ManageUserPicker.vue'

export interface AppVersionCreatePayload {
  channel: number
  versionCode: number
  versionName: string
  apkUrl: string
  /** 上传接口现算的 APK MD5（小写 32 位）；手填 URL 时为空串（服务端允许为空） */
  md5: string
  changelog: string
  force: boolean
  whitelist: string[]
}

interface Props {
  /** 系统已有用户（页面已拉好；白名单选择器直接展示用户名勾选，不开放手输） */
  users?: UserPickItem[]
}

const props = withDefaults(defineProps<Props>(), { users: () => [] })
const emit = defineEmits<{
  (e: 'confirm', payload: AppVersionCreatePayload): void
  (e: 'cancel'): void
}>()

const siteStore = useSiteStore()

/** 站点域名优先（管理端布局已预热 siteStore）；没配置时退回当前页面 origin —— 不硬编码域名 */
function apkBase(): string {
  return apkFileBase(siteStore.basic?.domain, window.location.origin)
}

const form = reactive({
  channel: CHANNEL_STABLE,
  /** 版本号（原 versionName，如 1.2.1） */
  versionName: '',
  /** 构建号（原 versionCode，如 1235） */
  versionCode: '' as string,
  apkUrl: '',
  changelog: '',
  force: false,
  /** 灰度白名单：用户 ID 的字符串数组（来自选择器勾选）；空 = 全量可见 */
  whitelist: [] as string[],
})

const formApkLink = computed(() => resolveApkLink(form.apkUrl, apkBase()))

const channelOptions = [
  { label: 'stable（全量发布）', value: CHANNEL_STABLE },
  { label: 'beta（灰度白名单）', value: CHANNEL_BETA }
]

/** 只有 beta（灰度）渠道能配灰度名单；stable（全量）渠道不设名单（2026-12-28 用户） */
const isGrayChannel = computed(() => form.channel === CHANNEL_BETA)

/**
 * 该渠道当前最新的一条（versionCode 最大）—— 两个用途：
 *   - 构建号必须大于它的 versionCode（maxCode）；
 *   - 版本号不能小于它的 versionName（latestName），且自动填「最新版本号最后一段 +1」。
 * 不能只看当前分页的 rows：翻到第 2 页时只剩旧记录（2026-12-15 审查发现），所以单独探一次全量。
 */
const maxCode = ref(0)
const latestName = ref('')

async function refreshLatest(): Promise<void> {
  try {
    const res = await manageApi.appVersion.list({ page: 1, size: 200 })
    const list = (res.list ?? []) as AppVersionRow[]
    const top = list
      .filter((r) => r.channel === form.channel)
      .reduce<AppVersionRow | null>((m, r) => (!m || compareVersions(r, m) > 0 ? r : m), null)
    maxCode.value = top?.versionCode ?? 0
    latestName.value = top?.versionName ?? ''
    // 版本号自动 = 当前渠道最新版本号 +1（最后一段数字 +1），如 1.2.0 → 1.2.1
    const auto = bumpLastNumber(latestName.value)
    if (auto) form.versionName = auto
  } catch {
    // 取不到就不给建议值/不设阈值，让服务端裁决（不阻断发版）
    maxCode.value = 0
    latestName.value = ''
  }
}

watch(() => form.channel, () => {
  // 切到全量渠道时把已勾的灰度名单清掉：全量渠道不配名单（服务端也会 422 拒）
  if (form.channel !== CHANNEL_BETA) form.whitelist = []
  void refreshLatest()
})
onMounted(() => void refreshLatest())

const uploading = ref(false)
const uploadProgress = ref(0)
const pickedName = ref('')
const fileInput = ref<HTMLInputElement | null>(null)
/** 最近一次上传得到的地址与 MD5：只有 apkUrl 仍是这个上传结果时才提交 md5（手改 URL 后作废） */
let uploadedUrl = ''
let uploadedMd5 = ''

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
    const up = await manageApi.appVersion.uploadApk(file, (p) => (uploadProgress.value = p))
    form.apkUrl = up.url
    // 2026-12-29：上传时服务端现算的 md5，随建版本记录一起提交（安卓端复用缓存包前校验）
    uploadedMd5 = up.md5
    uploadedUrl = up.url
    toast('success', '安装包已上传')
  } catch (err: unknown) {
    pickedName.value = ''
    toast('error', err instanceof Error ? err.message : '上传失败')
  } finally {
    uploading.value = false
  }
}

async function copyApkLink(url: string): Promise<void> {
  if (!url) return
  if (await copyText(url)) toast('success', '下载链接已复制')
  else toast('error', '复制失败，请长按/右键链接手动复制')
}

const { busy, run } = useAsyncAction()

function cancel(): void {
  emit('cancel')
}

function submit(): void {
  const name = form.versionName.trim()
  const code = Number(form.versionCode)
  if (!form.apkUrl) {
    toast('error', '请先上传安装包')
    return
  }
  if (!name) {
    toast('error', '请填写版本号（如 1.2.1）')
    return
  }
  // 版本号不能小于当前渠道版本（点分数字逐段比；解析不了就不判，不瞎拦）
  if (latestName.value && compareVersionNames(name, latestName.value) === -1) {
    toast('error', `版本号不能小于当前渠道版本 ${latestName.value}`)
    return
  }
  if (!Number.isInteger(code) || code <= 0) {
    toast('error', '构建号必须是正整数')
    return
  }
  if (maxCode.value > 0 && code <= maxCode.value) {
    toast('error', `构建号必须大于当前渠道最大构建号 ${maxCode.value}`)
    return
  }
  // beta（灰度白名单发布）必须有名单：空名单等于不经白名单直接全量（那是 stable 的语义，服务端也会 422）
  if (isGrayChannel.value && !form.whitelist.length) {
    toast('error', '灰度发布必须选择至少一个白名单用户')
    return
  }
  const payload: AppVersionCreatePayload = {
    channel: form.channel,
    versionCode: code,
    versionName: name,
    apkUrl: form.apkUrl,
    // 手填/改过 URL 时上传时算的 md5 就不再对应这份文件 → 不提交（服务端允许为空）
    md5: form.apkUrl === uploadedUrl ? uploadedMd5 : '',
    changelog: form.changelog.trim(),
    force: form.force,
    // 全量渠道不提交名单（选择器都藏了，这里再兵一道，避免旧状态漏出去）
    whitelist: isGrayChannel.value ? [...form.whitelist] : []
  }
  void run({
    action: () => manageApi.appVersion.create(payload, { silent: true }),
    successMsg: '版本已发布',
    after: () => emit('confirm', payload)
  })
}
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <p class="text-xs text-secondary leading-relaxed">
      客户端冷启动时查 <code class="text-primary">/app/version/latest</code>：
      <strong>版本号 + 构建号一起判</strong>——版本号更大（或版本号相同、构建号更大）就弹更新提示；
      <strong>强制更新</strong>不可跳过，可选更新可点「忽略此版本」（同一版本不再打扰）。
    </p>

    <!-- 渠道 + 强制更新（用户要求：强制更新放在渠道右侧） -->
    <ManageFormGrid>
      <ManageFormField
        label="渠道"
        hint="stable 全量发布；beta 灰度白名单发布"
      >
        <ManageSelect v-model="form.channel" :options="channelOptions" />
      </ManageFormField>
      <ManageFormField label="强制更新" hint="开启后客户端弹窗不可跳过（返回键也不行）">
        <div class="flex items-center gap-3">
          <ManageSwitch v-model="form.force" />
          <span class="text-sm" :class="form.force ? 'text-danger' : 'text-secondary'">
            {{ form.force ? '强制更新' : '可选更新' }}
          </span>
        </div>
      </ManageFormField>
    </ManageFormGrid>

    <!-- 版本号 + 构建号（用户要求：一行、版本号在左） -->
    <ManageFormGrid>
      <ManageFormField
        label="版本号"
        :hint="latestName ? `当前渠道版本 ${latestName}，不能更小（已按最新版本号 +1 自动填）` : '点分数字，例如 1.2.1'"
      >
        <ManageInput v-model="form.versionName" placeholder="例如 1.2.1" />
      </ManageFormField>
      <ManageFormField
        label="构建号（versionCode）"
        :hint="maxCode > 0 ? `当前渠道最大构建号 ${maxCode}，必须更大` : '必须大于当前渠道版本的正整数'"
      >
        <ManageInput v-model="form.versionCode" placeholder="例如 1235" />
      </ManageFormField>
    </ManageFormGrid>

    <ManageFormField label="安装包（APK）" hint="上传后自动填入地址；也可直接粘贴完整 URL">
      <div class="flex flex-col gap-2">
        <div class="flex items-center gap-2">
          <ManageButton variant="ghost" :loading="uploading" @click="pickApk">
            <BaseIcon name="upload" size="14px" />
            选择 APK
          </ManageButton>
          <span v-if="pickedName" class="text-xs text-secondary truncate">{{ pickedName }}</span>
          <span v-if="uploading" class="text-xs text-muted">
            {{ Math.round(uploadProgress * 100) }}%
          </span>
        </div>
        <ManageInput v-model="form.apkUrl" placeholder="https://.../Jerocine.apk" />
        <!-- 刚上传还没发布也能先试下载/复制链接（链接按站点域名补全，域名跟站点配置走） -->
        <div v-if="formApkLink" class="flex items-center gap-2 flex-wrap">
          <a
            :href="formApkLink"
            :download="apkFileName(formApkLink)"
            target="_blank"
            rel="noopener noreferrer"
            class="text-link hover:underline text-xs break-all"
            :title="`点击下载：${formApkLink}`"
          >下载：{{ apkFileName(formApkLink) }}</a>
          <ManageButton variant="ghost" size="sm" @click="copyApkLink(formApkLink)">
            <BaseIcon name="copy" size="14px" />
            复制链接
          </ManageButton>
        </div>
        <input ref="fileInput" type="file" accept=".apk" class="hidden" @change="onFilePicked" />
      </div>
    </ManageFormField>

    <ManageFormField label="更新说明" hint="弹窗正文；留空则显示默认提示语">
      <ManageTextarea v-model="form.changelog" :rows="3" placeholder="- 修复若干问题" />
    </ManageFormField>

    <ManageFormField
      v-if="isGrayChannel"
      label="灰度白名单"
      hint="beta 灰度发布必须选至少一个用户（可多选，依据=账号）；只有名单内的登录用户看得到本版本"
    >
      <ManageUserPicker v-model="form.whitelist" :users="props.users" />
    </ManageFormField>

    <ManageFormActions
      dock
      confirm-text="发布"
      cancel-text="取消"
      :busy="busy"
      confirm-type="button"
      @cancel="cancel"
      @confirm="submit"
    />
  </div>
</template>
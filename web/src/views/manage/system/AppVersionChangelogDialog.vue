<script setup lang="ts">
/**
 * 管理端 · APK 版本页「编辑更新说明」弹窗内容组件（2026-12-28）。
 *
 * 用户口径：已发布的版本**不能删除**；但「允许编辑版本的说明」。
 * 所以这里只改 `changelog`（版本号/构建号/安装包/发布范围都不动）——
 * 服务端 `PATCH /manage/app-versions/:id` 也只认 changelog 一个字段。
 */
import { reactive } from 'vue'
import { manageApi } from '@/api'
import type { AppVersionRow } from '@/api/manage/appVersion'
import { useAsyncAction } from '@/composables/useAsyncAction'
import ManageFormActions from '@/components/manage/ManageFormActions.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageTextarea from '@/components/manage/ManageTextarea.vue'

export interface AppVersionChangelogPayload {
  changelog: string
}

const props = defineProps<{ row: AppVersionRow }>()
const emit = defineEmits<{
  (e: 'confirm', payload: AppVersionChangelogPayload): void
  (e: 'cancel'): void
}>()

const form = reactive({ changelog: props.row.changelog ?? '' })
const { busy, run } = useAsyncAction()

function submit(): void {
  const changelog = form.changelog.trim()
  void run({
    action: () => manageApi.appVersion.updateChangelog(props.row.id, changelog, { silent: true }),
    successMsg: '更新说明已保存',
    after: () => emit('confirm', { changelog })
  })
}
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <p class="text-xs text-secondary">
      v{{ props.row.versionName }}（构建号 {{ props.row.versionCode }}）· 已发布的版本不能删除，只能改说明
    </p>
    <ManageFormField label="更新说明" hint="客户端更新弹窗的正文；留空则显示默认提示语">
      <ManageTextarea v-model="form.changelog" :rows="4" placeholder="- 修复若干问题" />
    </ManageFormField>
    <ManageFormActions
      dock
      confirm-text="保存"
      cancel-text="取消"
      :busy="busy"
      confirm-type="button"
      @cancel="emit('cancel')"
      @confirm="submit"
    />
  </div>
</template>
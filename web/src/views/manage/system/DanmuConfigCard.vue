<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { manageApi } from '@/api'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import ManageFormActions from '@/components/manage/ManageFormActions.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import { useAsyncAction } from '@/composables/useAsyncAction'

/**
 * 弹幕服务卡片（后台配置项，默认不启用）。
 * 保存走 PUT /manage/danmu-config（只有总开关）。
 * 生效路径：后端保存后失效配置缓存，弹幕服务的进程内配置快照 30s 刷新 —— 最长 30s 延迟生效。
 * 写操作口径: useAsyncAction + {silent:true}, 成功/失败文案 run 单点。
 */
const loading = ref(true)
/** 加载失败: 展示错误态, 不渲染可编辑的默认表单 —— 否则误点保存会把 {enabled:0} 写库全局关停 */
const loadError = ref(false)
const { busy: submitting, run } = useAsyncAction()

const form = reactive({
  enabled: 0
})

async function load(): Promise<void> {
  loading.value = true
  loadError.value = false
  try {
    const data = await manageApi.danmu.getDanmuConfig()
    form.enabled = data.enabled
  } catch {
    // 失败时不以默认值(enabled=0)渲染可编辑表单: 误点保存会把全局弹幕关停
    loadError.value = true
  } finally {
    loading.value = false
  }
}

async function submit(): Promise<void> {
  await run({
    action: async () => {
      const data = await manageApi.danmu.saveDanmuConfig({ enabled: form.enabled }, { silent: true })
      form.enabled = data.enabled
    },
    successMsg: '弹幕配置已保存，播放页下次进片生效'
  })
}

onMounted(load)
</script>

<template>
  <ManagePanel title="弹幕服务" class="gap-[var(--jc-space-5)]">
    <template #desc>
      总开关默认关闭；开启后播放页按标题提供 dandanplay
      聚合弹幕（整集匹配）。
    </template>

    <div v-if="loading" class="flex flex-col gap-[var(--jc-space-3)]">
      <BaseSkeleton v-for="i in 5" :key="i" shape="rect" height="44px" />
    </div>

    <div
      v-else-if="loadError"
      class="flex flex-col items-center gap-[var(--jc-space-3)] py-[var(--jc-space-8)]"
    >
      <p class="text-sm text-[var(--jc-danger)]">
        弹幕配置读取失败：为避免误存默认值（全局关停），已禁用编辑与保存。
      </p>
      <ManageButton variant="outline" @click="load">重试</ManageButton>
    </div>

    <form v-else class="flex flex-1 flex-col gap-[var(--jc-space-5)]" @submit.prevent="submit">
      <div class="flex items-center gap-[var(--jc-space-3)]">
        <ManageSwitch
          :model-value="form.enabled === 1"
          @update:model-value="form.enabled = $event ? 1 : 0"
        />
        <span class="text-sm" :class="form.enabled === 1 ? 'text-primary' : 'text-muted'">
          {{ form.enabled === 1 ? '已启用' : '未启用（默认）' }}
        </span>
      </div>

      <!-- footer(§C8#2 收口 ManageFormActions): 卡片长表单原款 sticky 吸底 + 点击驱动(confirm-type=button, 表单 @submit 的回车路径仍在) -->
      <ManageFormActions
        :busy="submitting"
        confirm-text="保存"
        cancel-text="重置"
        sticky
        confirm-type="button"
        @cancel="load"
        @confirm="submit"
      />
    </form>
  </ManagePanel>
</template>

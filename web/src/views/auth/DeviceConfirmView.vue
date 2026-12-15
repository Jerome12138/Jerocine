<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useViewMode } from '@/composables/useViewMode'
import * as deviceApi from '@/api/device'
import BaseButton from '@/components/base/BaseButton.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const code = ref(String(route.query.code ?? ''))
const state = ref<'confirm' | 'done' | 'error'>('confirm')
const errorMsg = ref('')
const submitting = ref(false)

onMounted(() => {
  if (!code.value) {
    state.value = 'error'
    errorMsg.value = '链接缺少校验码'
    return
  }
  // 未登录 → 先登录, 登录后回到本确认页
  if (!userStore.isLoggedIn) {
    void router.replace({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
})

async function approve(): Promise<void> {
  submitting.value = true
  errorMsg.value = ''
  try {
    await deviceApi.deviceConfirm(code.value)
    state.value = 'done'
  } catch (e: unknown) {
    state.value = 'error'
    errorMsg.value = e instanceof Error ? e.message : '授权失败，二维码可能已过期'
  } finally {
    submitting.value = false
  }
}

function goHome(): void {
  void router.replace('/index')
}
</script>

<template>
  <!-- ============ 桌面 / 移动(原样) ============ -->
  <div class="flex flex-col gap-[var(--jc-space-6)] text-center">
    <h1
      class="text-[length:var(--jc-fs-2xl)] font-[var(--jc-fw-black)] tracking-tight text-brand-gradient"
    >
      扫码登录确认
    </h1>

    <template v-if="state === 'confirm'">
      <p class="text-secondary text-sm leading-[var(--jc-lh-relaxed)]">
        有一台设备请求用<span class="text-primary font-[var(--jc-fw-semibold)]">「{{ userStore.displayName }}」</span>登录。
        确认是你本人操作再同意。
      </p>
      <p v-if="code" class="text-muted text-xs">
        校验码 <span class="text-primary font-mono tracking-[0.3em]">{{ code }}</span>
      </p>
      <div class="flex gap-[var(--jc-space-3)]">
        <BaseButton variant="ghost" size="lg" class="flex-1" @click="goHome">取消</BaseButton>
        <BaseButton
          variant="gradient"
          size="lg"
          class="flex-1"
          :loading="submitting"
          @click="approve"
        >
          同意登录
        </BaseButton>
      </div>
    </template>

    <template v-else-if="state === 'done'">
      <p class="text-[var(--jc-success)] text-base">✓ 已授权</p>
      <p class="text-secondary text-sm">请回到那台设备，已自动登录。</p>
      <BaseButton variant="ghost" size="lg" @click="goHome">返回首页</BaseButton>
    </template>

    <template v-else>
      <p class="text-[var(--jc-danger)] text-sm">{{ errorMsg }}</p>
      <BaseButton variant="ghost" size="lg" @click="goHome">返回首页</BaseButton>
    </template>
  </div>
</template>

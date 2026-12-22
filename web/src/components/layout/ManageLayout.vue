<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useUserStore } from '@/stores/user'
import { useSiteStore } from '@/stores/site'
import { useViewMode } from '@/composables/useViewMode'
import ManageHeader from './ManageHeader.vue'
import ManageSidebar from './ManageSidebar.vue'
import { useAutoHideScrollbar } from '@/composables/useAutoHideScrollbar'
import { setDefaultThemePreference } from '@/composables/useTheme'

/** 管理后台主区滚动条：滚动时显形、停止 700ms 后收起；可滚时才锁纵向滚动链（用户 2026-11-06 要求） */
const mainEl = ref<HTMLElement | null>(null)
const mainScroll = useAutoHideScrollbar(() => mainEl.value)

const userStore = useUserStore()
const siteStore = useSiteStore()
const { mode, isMobile, isTablet } = useViewMode()

const drawerOpen = ref(false)
function closeDrawer(): void { drawerOpen.value = false }

// 右侧列(头部+主区)左侧 margin = sidebar 实际宽度 (mobile 抽屉不占位, tablet 72 迷你栏, desktop 固定 220)
// 侧栏 fixed 通到视口顶部, 头部/页面标题从侧栏右缘开始排。
const rightMarginLeft = computed(() => {
  if (isMobile.value) return '0px'
  if (isTablet.value) return '72px'
  return '220px'
})

onMounted(async () => {
  await siteStore.ensureLoaded()
  // 站点级「后台默认主题」（未自选主题的后台用户默认值；用户手动切过则以其自己的为准）
  setDefaultThemePreference(siteStore.basic?.adminDefaultTheme)
  if (userStore.isLoggedIn && !userStore.info) {
    try {
      await userStore.fetchInfo()
    } catch {
      // 拦截器会处理 401
    }
  }
})
</script>

<template>
  <div
    class="jc-manage h-screen overflow-hidden flex bg-base text-primary"
    :data-mode="mode"
    :style="{ height: '100dvh' }"
  >
    <ManageSidebar
      :variant="isMobile ? 'drawer' : isTablet ? 'mini' : 'full'"
      :open="drawerOpen"
      @close="closeDrawer"
    />
    <div
      class="flex-1 flex flex-col min-w-0 min-h-0 transition-[margin] duration-[var(--jc-dur-base)]"
      :style="{ marginLeft: rightMarginLeft }"
    >
      <ManageHeader
        :show-hamburger="isMobile"
        @toggle-drawer="drawerOpen = !drawerOpen"
      />
      <main
        class="flex-1 flex flex-col min-h-0 overflow-hidden min-w-0 p-[var(--jc-space-3)] md:p-[var(--jc-space-4)] lg:p-[var(--jc-space-6)]"
      >
        <!-- 内容包裹层: 宽度占满（2026-12-18 用户要求，原 D5「封顶 1440 居中」废止 —— 与 UI 稿
             .mcontent 一致：工具型后台不做阅读宽度限制，宽表用满屏幕）+ 高度链贯通(表格 fit 依赖, D1) -->
        <div
          ref="mainEl"
          class="jc-manage-main relative jc-scrollauto jc-scroll-y flex w-full min-h-0 flex-1 flex-col overflow-y-auto"
          @scroll="mainScroll.onScroll"
        >
          <slot />
        </div>
      </main>
    </div>
  </div>
</template>

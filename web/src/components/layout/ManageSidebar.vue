<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useSiteStore } from '@/stores/site'
import BaseIcon from '@/components/base/BaseIcon.vue'
import { useAutoHideScrollbar } from '@/composables/useAutoHideScrollbar'
import { MANAGE_MENU_GROUPS } from './manageMenu'

/**
 * ManageSidebar —— 管理后台左侧导航（2026-12-18 设计稿 .mside 重做）
 *
 * 三 variant:
 *  - drawer    移动端：Teleport 到 body，全屏遮罩 + 260 左栏
 *  - mini      平板：fixed 72 图标 + 中文标签迷你栏（触屏无 hover 也可辨识）
 *  - full      桌面：fixed 220（折叠能力已移除）
 *
 * 设计稿要点：
 *  - 卡片面侧栏（--jc-bg-surface）+ 右发丝描边 + 10px 内边距；
 *  - 顶部品牌：渐变圆角方块 logo 记号（悬停微转 −8°）+ 原版渐变品牌字「站点名后台」；
 *  - 分组标题：小号 / 大写 / 宽字距 / 弱化色；
 *  - 菜单项 13px / 圆角 9px / hover 淡底 → 选中淡紫底 + 左侧 2px 光条；
 *  - 图标：设计稿同款线性（stroke 1.8）图标（BaseIcon 的 line-* 集）；
 *  - 滚动条滚动显形、停 700ms 渐隐（useAutoHideScrollbar）；
 *  - 底部发丝分隔线上「返回前台」。
 *
 * Drawer 用 "全屏 fixed 容器 + 内部 h-full" 模式（iOS Safari 对 inset-y/100vh 有歧义）。
 */
const props = withDefaults(defineProps<{
  variant?: 'drawer' | 'mini' | 'full'
  open?: boolean
}>(), {
  variant: 'full',
  open: false
})

const emit = defineEmits<{
  (e: 'close'): void
}>()

const siteStore = useSiteStore()

const collapsed = computed(() => props.variant === 'mini')
const siteName = computed(() => siteStore.basic?.siteName || 'Jerocine')
const siteInitial = computed(() => siteName.value.slice(0, 1))

/** 菜单区滚动条：滚动显形 / 停 700ms 渐隐（与 ManageLayout 主区同一套行为） */
const navRef = ref<HTMLElement | null>(null)
const { onScroll: onNavScroll, sync: syncNav } = useAutoHideScrollbar(() => navRef.value)
watch(
  () => props.open,
  async (o) => {
    if (o) {
      await nextTick()
      syncNav()
    }
  }
)

const groups = MANAGE_MENU_GROUPS

function onItemClick(): void {
  if (props.variant === 'drawer') emit('close')
}
</script>

<template>
  <Teleport to="body">
    <!-- ============== DRAWER (移动端) ============== -->
    <Transition name="drawer">
      <div
        v-if="props.variant === 'drawer' && props.open"
        class="jc-drawer-root fixed inset-0 z-[100] flex"
        role="dialog"
        aria-modal="true"
        aria-label="管理菜单"
      >
        <!-- 左侧 260 侧栏主体（同一套 .jc-mside 视觉） -->
        <aside
          class="jc-drawer-panel jc-mside jc-mside--drawer w-[260px] h-full flex flex-col"
          @click.stop
        >
          <div class="jc-mside__logo">
            <span class="jc-mside__brand truncate flex-1" :title="siteName + '后台'">{{ siteName }}后台</span>
            <button
              type="button"
              class="jc-hotarea jc-mside__close shrink-0 flex items-center justify-center rounded-[var(--jc-radius-md)] text-secondary hover:text-primary hover:bg-[var(--jc-bg-hover)] bg-transparent border-0 cursor-pointer"
              aria-label="关闭菜单"
              data-focusable="true"
              @click="emit('close')"
            >
              <BaseIcon name="close" size="20px" />
            </button>
          </div>

          <!-- 菜单（内部滚；滚动条滚动显形、停 700ms 渐隐） -->
          <nav
            ref="navRef"
            class="jc-mside__nav jc-scrollauto jc-scroll-y flex-1 min-h-0 overflow-y-auto"
            @scroll="onNavScroll"
          >
            <div v-for="g in groups" :key="g.title" class="jc-mside__group">
              <div class="jc-mside__grp">{{ g.title }}</div>
              <RouterLink
                v-for="it in g.items"
                :key="it.path"
                :to="it.path"
                class="jc-mside__item jc-mside__item--touch"
                active-class="jc-mside__item--active"
                data-focusable="true"
                @click="onItemClick"
              >
                <BaseIcon :name="it.icon" size="16px" class="jc-mside__icon" />
                <span class="truncate">{{ it.label }}</span>
              </RouterLink>
            </div>
          </nav>

          <!-- 底部：返回前台 -->
          <div class="jc-mside__foot">
            <RouterLink
              to="/"
              class="jc-mside__item jc-mside__item--touch"
              active-class=""
              data-focusable="true"
              @click="onItemClick"
            >
              <BaseIcon name="line-chevron-left" size="16px" class="jc-mside__icon" />
              <span>返回前台</span>
            </RouterLink>
          </div>
        </aside>

        <!-- 右侧遮罩（占满剩余，点击关闭） -->
        <div
          class="jc-drawer-mask flex-1 bg-[var(--jc-scrim)]"
          @click="emit('close')"
        />
      </div>
    </Transition>

    <!-- ============== 非 Drawer (桌面 full / 平板 mini) ============== -->
    <aside
      v-if="props.variant !== 'drawer'"
      class="jc-mside fixed top-0 bottom-0 left-0 z-[80] flex flex-col"
      :class="{ 'jc-mside--mini': collapsed }"
      :style="{ width: collapsed ? '72px' : '220px' }"
    >
      <!-- 品牌：只有渐变品牌字「站点名后台」（用户要求不加图标）；mini 档宽度所限显示首字 -->
      <div class="jc-mside__logo" :title="collapsed ? siteName + '后台' : undefined">
        <span
          v-if="!collapsed"
          class="jc-mside__brand truncate"
        >{{ siteName }}后台</span>
        <span v-else class="jc-mside__brand">{{ siteInitial }}</span>
      </div>

      <!-- 菜单（滚动条滚动显形、停 700ms 渐隐） -->
      <nav
        ref="navRef"
        class="jc-mside__nav jc-scrollauto jc-scroll-y flex-1 min-h-0 overflow-y-auto"
        @scroll="onNavScroll"
      >
        <div v-for="g in groups" :key="g.title" class="jc-mside__group">
          <div v-if="!collapsed" class="jc-mside__grp">{{ g.title }}</div>
          <RouterLink
            v-for="it in g.items"
            :key="it.path"
            :to="it.path"
            class="jc-mside__item"
            :class="{ 'jc-mside__item--mini': collapsed }"
            active-class="jc-mside__item--active"
            :title="collapsed ? it.label : undefined"
            data-focusable="true"
          >
            <BaseIcon :name="it.icon" :size="collapsed ? '18px' : '16px'" class="jc-mside__icon" />
            <span v-if="!collapsed" class="truncate">{{ it.label }}</span>
            <span v-else class="jc-mside__mini-label">{{ it.label }}</span>
          </RouterLink>
        </div>
      </nav>

      <!-- 底部：返回前台 -->
      <div class="jc-mside__foot">
        <RouterLink
          to="/"
          class="jc-mside__item"
          :class="{ 'jc-mside__item--mini': collapsed }"
          active-class=""
          :title="collapsed ? '返回前台' : undefined"
          data-focusable="true"
        >
          <BaseIcon name="line-chevron-left" :size="collapsed ? '18px' : '16px'" class="jc-mside__icon" />
          <span v-if="!collapsed">返回前台</span>
          <span v-else class="jc-mside__mini-label">前台</span>
        </RouterLink>
      </div>
    </aside>
  </Teleport>
</template>

<style scoped>
/* ===== 侧栏主体（设计稿 .mside）: 卡片面 + 右发丝边 + 14/10 内边距 + 12 节律 ===== */
.jc-mside {
  padding: 14px 10px;
  gap: 12px;
  /* 2026-12-18 修正: 设计稿的「card→inset」渐变里 inset 是实色深底; 本项目 --jc-bg-inset 是半透明叠层,
     叠在抽屉(移动端浮在页面之上)上会透出底下的页面 → 改用实色 --jc-bg-base 收尾, 不透明 */
  background-color: var(--jc-bg-surface);
  background-image: linear-gradient(180deg, var(--jc-bg-surface), var(--jc-bg-base));
  border-right: 1px solid var(--jc-border-subtle);
}
.jc-mside--drawer {
  box-shadow: var(--jc-shadow-xl);
}

/* ===== 顶部品牌 ===== */
.jc-mside__logo {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px 10px;
  min-width: 0;
  flex: none;
}
.jc-mside--mini .jc-mside__logo {
  justify-content: center;
  padding: 4px 0 10px;
}
/* 品牌字恢复原版（2026-12-18 用户反馈）：渐变色品牌字，与首页品牌同款 */
.jc-mside__brand {
  font-family: var(--jc-font-display);
  font-size: var(--jc-fs-lg);
  font-weight: var(--jc-fw-bold);
  line-height: 1.2;
  background-image: var(--jc-brand-gradient);
  background-clip: text;
  -webkit-background-clip: text;
  color: transparent;
  -webkit-text-fill-color: transparent;
  white-space: nowrap;
  min-width: 0;
}
.jc-mside__close {
  width: var(--jc-ctrl-h);
  height: var(--jc-ctrl-h);
}

/* ===== 菜单区 ===== */
.jc-mside__nav {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.jc-mside__group {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.jc-mside__grp {
  padding: 8px 8px 4px;
  font-size: 0.65625rem;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  font-weight: var(--jc-fw-bold);
  color: var(--jc-text-muted);
}

/* ===== 菜单项（设计稿 .mnav）===== */
.jc-mside__item {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 8px 10px;
  border-radius: 9px;
  font-size: var(--jc-fs-caption);
  font-weight: var(--jc-fw-medium);
  color: var(--jc-text-secondary);
  text-decoration: none;
  background: transparent;
  transition:
    background-color var(--jc-dur-fast) var(--jc-ease-standard),
    color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-mside__item:hover,
.jc-mside__item:focus-visible {
  background-color: var(--jc-bg-hover);
  color: var(--jc-text-primary);
  outline: none;
}
.jc-mside__item--active,
.jc-mside__item--active:hover {
  background-image: linear-gradient(90deg, var(--jc-bg-selected), transparent);
  box-shadow: inset 3px 0 0 var(--jc-action);
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-semibold);
}
.jc-mside__icon {
  flex: none;
  opacity: 0.85;
}
.jc-mside__item--active .jc-mside__icon {
  opacity: 1;
}
/* drawer 是触屏：菜单项抬到 44px 命中高度 */
.jc-mside__item--touch {
  min-height: 44px;
  padding: 10px;
}

/* ===== 平板 mini 档：图标上、中文标签下（触屏无 hover 也可读） ===== */
.jc-mside__item--mini {
  flex-direction: column;
  justify-content: center;
  gap: 4px;
  padding: 6px 2px;
  min-height: 54px;
  border-radius: 10px;
}
.jc-mside__mini-label {
  font-size: 10px;
  line-height: 1.2;
  letter-spacing: 0.02em;
  white-space: nowrap;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* ===== 底部（设计稿 .mside__foot）：发丝分隔 + 返回前台 ===== */
.jc-mside__foot {
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid var(--jc-border-subtle);
  flex: none;
}

/* Drawer 进出动画: panel 左滑 + 遮罩淡入 */
.drawer-enter-active .jc-drawer-panel,
.drawer-leave-active .jc-drawer-panel {
  transition: transform var(--jc-dur-base) var(--jc-ease-standard);
}
.drawer-enter-from .jc-drawer-panel,
.drawer-leave-to .jc-drawer-panel {
  transform: translateX(-100%);
}
.drawer-enter-active .jc-drawer-mask,
.drawer-leave-active .jc-drawer-mask {
  transition: opacity var(--jc-dur-base) var(--jc-ease-standard);
}
.drawer-enter-from .jc-drawer-mask,
.drawer-leave-to .jc-drawer-mask {
  opacity: 0;
}
</style>
<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import { useUserStore } from '@/stores/user'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageSheet from '@/components/manage/ManageSheet.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseThemeToggle from '@/components/base/BaseThemeToggle.vue'
import PwaUpdateBadge from '@/components/base/PwaUpdateBadge.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import { matchManageMenuGroup } from './manageMenu'
import { refreshManagePage } from '@/composables/usePageRefresh'

/**
 * ManageHeader —— 管理后台顶栏（2026-12-18 设计稿 .mheader 重做）
 *
 * 设计稿要点：54px 高 + 底部发丝描边 + 左右 22px（移动 16px）；
 * 左起：移动汉堡 → 当前页面标题（route.meta.title）→ 版本更新徽标；
 * 右侧：主题切换（亮色只对管理后台开放，本顶栏有；亮色是否生效见 useTheme）→「刷新当前页」→ 头像圆钮（有头像图则显示图，否则渐变字母）。
 * 下拉菜单（修改密码 / 退出登录）与改密弹层保留原有功能。
 */
const props = defineProps<{ showHamburger?: boolean }>()
const emit = defineEmits<{ (e: 'toggle-drawer'): void }>()

const route = useRoute()
const userStore = useUserStore()
const router = useRouter()
const { info, displayName } = storeToRefs(userStore)

/** 顶部页面标题：取路由 meta.title（与浏览器标签同源） */
const pageTitle = computed(() => {
  const t = route.meta?.title
  return typeof t === 'string' && t ? t : '管理后台'
})

/** 面包屑的分组名：与左侧菜单同一份数据（manageMenu.ts），未命中时不显示 */
const groupName = computed(() => matchManageMenuGroup(route.path))

/** 刷新当前页：重挂载当前路由视图（保留登录态/主题，不整页 F5） */
function onRefreshPage(): void {
  refreshManagePage()
}

const dropdownOpen = ref(false)
const dialogOpen = ref(false)
const submitting = ref(false)
const formError = ref('')

const pwdForm = reactive({
  password: '',
  newPassword: '',
  confirmPassword: ''
})

async function handleLogout(): Promise<void> {
  dropdownOpen.value = false
  await userStore.logout()
  await router.replace('/login')
}

function openChangePwd(): void {
  dropdownOpen.value = false
  pwdForm.password = ''
  pwdForm.newPassword = ''
  pwdForm.confirmPassword = ''
  formError.value = ''
  dialogOpen.value = true
}

async function submitPwd(): Promise<void> {
  formError.value = ''
  if (pwdForm.newPassword !== pwdForm.confirmPassword) {
    formError.value = '新密码与确认密码不一致'
    return
  }
  if (pwdForm.newPassword.length < 6) {
    formError.value = '新密码至少 6 位'
    return
  }
  submitting.value = true
  try {
    await userStore.changePassword({
      password: pwdForm.password,
      newPassword: pwdForm.newPassword
    })
    dialogOpen.value = false
  } catch (e: unknown) {
    formError.value = e instanceof Error ? e.message : '修改失败'
  } finally {
    submitting.value = false
  }
}

/** 头像：有真实头像图（非 'empty' 占位）用图，否则用昵称首字渐变圆钮（设计稿 .avatar） */
const avatarImg = computed(() => {
  const a = info.value?.avatar
  return a && a !== 'empty' ? a : ''
})
const avatarInitial = computed(() => (displayName.value || '用').trim().slice(0, 1))
</script>

<template>
  <header
    class="jc-mheader flex items-center justify-between shrink-0 sticky top-0 z-[var(--jc-z-header)] bg-base px-[var(--jc-space-4)] md:px-[22px]"
  >
    <div class="flex items-center gap-[var(--jc-space-3)] min-w-0">
      <!-- 汉堡按钮仅移动端渲染: 侧栏折叠已移除, 桌面/平板侧栏常驻无开关 -->
      <button
        v-if="props.showHamburger"
        type="button"
        class="jc-hotarea text-secondary hover:text-primary !min-h-[var(--jc-ctrl-h)] !min-w-[var(--jc-ctrl-h)] flex items-center justify-center rounded-[var(--jc-radius-md)]"
        data-focusable="true"
        @click="emit('toggle-drawer')"
      >
        <BaseIcon name="line-menu" size="22px" />
        <span class="sr-only">打开菜单</span>
      </button>
      <!-- 面包屑：分组名（与左侧菜单同源） / 页面标题（route.meta.title，同源浏览器标签） -->
      <div class="jc-mheader__crumb flex items-center gap-[6px] min-w-0" aria-label="当前位置">
        <template v-if="groupName">
          <span class="jc-mheader__group">{{ groupName }}</span>
          <span class="jc-mheader__sep" aria-hidden="true">/</span>
        </template>
        <h1 class="jc-mheader__title truncate">{{ pageTitle }}</h1>
      </div>
      <PwaUpdateBadge />
    </div>

    <div class="flex items-center gap-[var(--jc-space-3)] shrink-0">
      <BaseThemeToggle class="jc-mheader__theme w-[var(--jc-ctrl-h)] h-[var(--jc-ctrl-h)] rounded-[var(--jc-radius-md)] text-[length:var(--jc-fs-md)]" />
      <!-- 刷新当前页（头像左侧）：重挂载当前路由视图，保留登录态与主题 -->
      <button
        type="button"
        class="jc-mheader__iconbtn jc-hotarea w-[var(--jc-ctrl-h)] h-[var(--jc-ctrl-h)] flex items-center justify-center rounded-[var(--jc-radius-md)] text-secondary hover:text-primary bg-transparent border-0 cursor-pointer"
        title="刷新当前页"
        aria-label="刷新当前页"
        data-focusable="true"
        @click="onRefreshPage"
      >
        <BaseIcon name="line-refresh" size="18px" />
      </button>
      <div class="relative">
        <button
          type="button"
          class="jc-mheader__user flex items-center gap-[var(--jc-space-2)] rounded-full"
          :title="displayName"
          :aria-label="`账号菜单 ${displayName}`"
          data-focusable="true"
          @click="dropdownOpen = !dropdownOpen"
        >
          <img
            v-if="avatarImg"
            :src="avatarImg"
            alt=""
            class="jc-mheader__avatar jc-mheader__avatar--img"
          />
          <span v-else class="jc-mheader__avatar" aria-hidden="true">{{ avatarInitial }}</span>
          <BaseIcon name="chevron-down" size="14px" class="text-secondary" />
        </button>

        <Transition name="fade-slide">
          <div
            v-if="dropdownOpen"
            class="absolute right-0 mt-[var(--jc-space-2)] w-[180px] bg-elevated border border-default rounded-[var(--jc-radius-md)] shadow-card-lg overflow-hidden z-[var(--jc-z-header)]"
          >
            <button
              type="button"
              class="w-full text-left px-[var(--jc-space-4)] py-[var(--jc-space-3)] text-secondary hover:bg-[var(--jc-bg-hover)] flex items-center gap-[var(--jc-space-3)]"
              data-focusable="true"
              @click="openChangePwd"
            >
              <BaseIcon name="lock" size="16px" /> 修改密码
            </button>
            <button
              type="button"
              class="w-full text-left px-[var(--jc-space-4)] py-[var(--jc-space-3)] text-secondary hover:bg-[var(--jc-bg-hover)] flex items-center gap-[var(--jc-space-3)] border-t border-subtle"
              data-focusable="true"
              @click="handleLogout"
            >
              <BaseIcon name="logout" size="16px" /> 退出登录
            </button>
          </div>
        </Transition>
      </div>
    </div>

    <ManageSheet v-model="dialogOpen" title="修改密码" mobile-mode="sheet">
      <div class="flex flex-col gap-[var(--jc-space-4)]">
        <ManageFormField label="原密码" required>
          <ManageInput v-model="pwdForm.password" type="password" placeholder="原密码" />
        </ManageFormField>
        <ManageFormField label="新密码" required hint="至少 6 位">
          <ManageInput v-model="pwdForm.newPassword" type="password" placeholder="新密码" />
        </ManageFormField>
        <ManageFormField label="确认密码" required>
          <ManageInput
            v-model="pwdForm.confirmPassword"
            type="password"
            placeholder="再次输入新密码"
          />
        </ManageFormField>
        <p v-if="formError" class="text-xs text-[var(--jc-danger)]">
          {{ formError }}
        </p>
      </div>
      <template #footer>
        <ManageButton variant="ghost" @click="dialogOpen = false">取消</ManageButton>
        <ManageButton variant="gradient" :loading="submitting" @click="submitPwd">
          确认
        </ManageButton>
      </template>
    </ManageSheet>
  </header>
</template>

<style scoped>
/* ===== 顶栏（设计稿 .mheader）：54px 高 + 发丝底边 ===== */
.jc-mheader {
  height: var(--jc-mheader-h);
  /* 导航栏下分割线：发丝描边（border-default 0.12，比 sidebar 的 subtle 略亮一档，滚动时仍看得见） */
  border-bottom: 1px solid var(--jc-border-default);
}
.jc-mheader__group {
  font-size: var(--jc-fs-caption);
  font-weight: var(--jc-fw-medium);
  color: var(--jc-text-muted);
  white-space: nowrap;
  flex: none;
}
.jc-mheader__sep {
  font-size: var(--jc-fs-caption);
  color: var(--jc-text-disabled);
  flex: none;
}
.jc-mheader__title {
  font-size: var(--jc-fs-sm);
  font-weight: var(--jc-fw-semibold);
  color: var(--jc-text-primary);
  letter-spacing: -0.005em;
}
.jc-mheader__iconbtn:hover {
  background-color: var(--jc-bg-hover);
}
.jc-mheader__user:hover .jc-mheader__avatar {
  transform: scale(1.06);
}
/* 头像圆钮（设计稿 .avatar）：30px 圆 + 紫→青渐变 + 昵称首字 */
.jc-mheader__avatar {
  width: 30px;
  height: 30px;
  flex: none;
  border-radius: var(--jc-radius-full);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: var(--jc-fw-bold);
  line-height: 1;
  color: var(--jc-on-accent);
  background-image: var(--jc-brand-gradient);
  transition: transform var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-mheader__avatar--img {
  object-fit: cover;
  background-image: none;
}

.fade-slide-enter-active,
.fade-slide-leave-active {
  transition: opacity var(--jc-dur-fast) var(--jc-ease-standard),
    transform var(--jc-dur-fast) var(--jc-ease-standard);
}
.fade-slide-enter-from,
.fade-slide-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}
</style>
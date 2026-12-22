<script setup lang="ts">
import BaseIcon from './BaseIcon.vue'
import { LIGHT_THEME_ENABLED, useTheme } from '@/composables/useTheme'

/**
 * 主题切换按钮（亮/暗两套，2026-12-18）
 * 全站唯一主题入口；放在 PublicHeader / ManageHeader 右侧，样式随所在栏的图标按钮走。
 * 亮色只对管理后台开放（LIGHT_THEME_ENABLED=true；前台强制暗色）—— 本按钮只挂在 ManageHeader。
 */
const { theme, toggleTheme } = useTheme()
const label = (): string => (theme.value === 'dark' ? '切换到亮色主题' : '切换到暗色主题')
</script>

<template>
  <button
    v-if="LIGHT_THEME_ENABLED"
    type="button"
    class="jc-theme-toggle jc-hotarea inline-flex items-center justify-center bg-transparent border-0 cursor-pointer text-secondary hover:text-primary"
    :class="theme === 'dark' ? 'is-dark' : 'is-light'"
    :aria-label="label()"
    :title="label()"
    data-focusable="true"
    @click="toggleTheme"
  >
    <BaseIcon :name="theme === 'dark' ? 'sun' : 'moon'" size="1em" />
  </button>
</template>

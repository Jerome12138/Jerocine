import { computed, ref, watch, type ComputedRef, type Ref } from 'vue'

/**
 * 三档视图模式：mobile / tablet / desktop
 *
 * 2026-12-14：**TV 模式已删除**（Web 端不再有 `data-mode="tv"` 布局体系）。
 * 随之移除：UA/视口 TV 探测、`jc-native-mode` 壳覆盖键与 `window.__jcSetMode` 钩子、
 * Capacitor 平台探测（Web 壳已删除）。
 *
 * 判定（高 → 低）：localStorage['jc-mode'] → URL `?mode=` → 视口宽度
 *   < 768 → mobile，768–1023 → tablet，>= 1024 → desktop
 *
 * 写入 `<html data-mode="...">`，监听 resize 自动切换。
 * 用户手动 setMode 后写 localStorage 持久化（只持久化 mobile / desktop）。
 */

export type ViewMode = 'mobile' | 'tablet' | 'desktop'
export type PersistedMode = 'mobile' | 'desktop'

const STORAGE_KEY = 'jc-mode'

let installed = false
const mode = ref<ViewMode>('desktop')

function readUrlMode(): ViewMode | null {
  if (typeof window === 'undefined') {
    return null
  }
  const sp = new URLSearchParams(window.location.search)
  const v = sp.get('mode')
  if (v === 'mobile' || v === 'desktop') {
    return v
  }
  return null
}

function readPersistedMode(): PersistedMode | null {
  try {
    const v = localStorage.getItem(STORAGE_KEY)
    if (v === 'mobile' || v === 'desktop') {
      return v
    }
  } catch {
    // ignore
  }
  return null
}

function detectMode(): ViewMode {
  const persisted = readPersistedMode()
  if (persisted) {
    return persisted
  }
  const urlMode = readUrlMode()
  if (urlMode) {
    return urlMode
  }
  if (typeof window === 'undefined') {
    return 'desktop'
  }
  const w = window.innerWidth
  if (w < 768) return 'mobile'
  if (w < 1024) return 'tablet'
  return 'desktop'
}

function applyMode(value: ViewMode): void {
  if (typeof document === 'undefined') {
    return
  }
  document.documentElement.setAttribute('data-mode', value)
}

/** 在 main.ts 全局调用一次；resize / storage 监听随 window 生命周期存在 */
export function installViewMode(): void {
  if (installed) {
    return
  }
  installed = true
  mode.value = detectMode()
  applyMode(mode.value)

  if (typeof window === 'undefined') {
    return
  }

  const onResize = (): void => {
    // 用户显式指定过模式 ⇒ 不让 resize 自动改回去
    if (readPersistedMode()) {
      return
    }
    const w = window.innerWidth
    const next: ViewMode = w < 768 ? 'mobile' : w < 1024 ? 'tablet' : 'desktop'
    if (mode.value !== next) {
      mode.value = next
      applyMode(next)
    }
  }
  window.addEventListener('resize', onResize)

  const onStorage = (e: StorageEvent): void => {
    if (e.key === STORAGE_KEY) {
      mode.value = detectMode()
      applyMode(mode.value)
    }
  }
  window.addEventListener('storage', onStorage)
}

function setMode(value: PersistedMode | null): void {
  try {
    if (value === null) {
      localStorage.removeItem(STORAGE_KEY)
    } else {
      localStorage.setItem(STORAGE_KEY, value)
    }
  } catch {
    // ignore
  }
  mode.value = value ?? detectMode()
  applyMode(mode.value)
}

export function useViewMode(): {
  mode: Ref<ViewMode>
  setMode: (value: PersistedMode | null) => void
  isMobile: ComputedRef<boolean>
  isTablet: ComputedRef<boolean>
  isDesktop: ComputedRef<boolean>
  isNarrow: ComputedRef<boolean>
} {
  // 兜底：main.ts 还没 installViewMode（单测/SSR）时首次访问按一次性安装
  if (!installed) {
    installViewMode()
  }

  watch(mode, applyMode, { immediate: true })

  return {
    mode,
    setMode,
    isMobile: computed(() => mode.value === 'mobile'),
    isTablet: computed(() => mode.value === 'tablet'),
    isDesktop: computed(() => mode.value === 'desktop'),
    isNarrow: computed(() => mode.value === 'mobile' || mode.value === 'tablet'),
  }
}
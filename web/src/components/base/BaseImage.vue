<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { resolveBlobUrl } from '@/utils/blobImg'
import { imgHostsList } from '@/utils/imgHosts'

interface Props {
  src?: string
  alt?: string
  /** 宽高比，例如 '2/3' '16/9' */
  ratio?: string
  /** 跳过懒加载，直接立即加载（首屏 hero） */
  eager?: boolean
  /** 圆角类（透传），默认无 */
  rounded?: string
  /** object-fit */
  fit?: 'cover' | 'contain' | 'fill' | 'scale-down'
}

const props = withDefaults(defineProps<Props>(), {
  src: '',
  alt: '',
  ratio: '2/3',
  eager: false,
  rounded: '',
  fit: 'cover'
})

const wrapEl = ref<HTMLElement | null>(null)
const visible = ref(false)
const loaded = ref(false)
const errored = ref(false)
const currentSrc = ref<string>('')

let observer: IntersectionObserver | null = null
let blurClearTimer: ReturnType<typeof setTimeout> | null = null
const blurCleared = ref(false)

// ---- 图床域名链(000041, 2026-11-07): 后台「站点信息」可配, 逗号分隔按序尝试 ----
// 第一个为主图床, 其余为备用域; 原域 onerror 后换链内下一个 host 重试(路径原样保留)。
// 图床家族常换域名(lztutu 被局域网 DNS 屏蔽时切 lzipic), 该机制让站点对单一域死亡免疫。
// 安全边界: 只有失败 host **在链内**才切换 —— 本站 blob/API 图(域不在链内)失败不切, 直接走占位符。
/** 本轮加载已试过的 host(换 src 重置; 防循环) */
let triedHosts: string[] = []

function hostOf(url: string): string | null {
  const m = /^(https?:\/\/)([^/?#]+)/.exec(url)
  return m ? m[2]! : null
}

const aspectStyle = computed(() => {
  if (!props.ratio) {
    // 空 ratio 表示由父容器控制尺寸（hero 全屏背景等场景）
    return { width: '100%', height: '100%' }
  }
  // 用 padding-bottom 百分比撑比例, 不用 aspect-ratio —— Chrome 66 等老内核
  // (旧电视盒 WebView) 不认识 aspect-ratio(88+), 盒子塌成 0 高, 绝对定位的
  // img 随之为 0 —— 表现就是"卡片图全部不显示"(轮播因走父控高分支幸免)。
  // padding 百分比相对宽度, 新旧内核行为一致; 子元素全是 absolute inset-0。
  const m = /^(\d+(?:\.\d+)?)\s*\/\s*(\d+(?:\.\d+)?)$/.exec(props.ratio.trim())
  if (m) {
    const w = Number(m[1])
    const h = Number(m[2])
    if (w > 0 && h > 0) {
      return { width: '100%', height: '0', paddingBottom: `${((h / w) * 100).toFixed(4)}%` }
    }
  }
  return { aspectRatio: props.ratio } // 非 "w/h" 形态兜底
})

/**
 * 基于 src + alt 算稳定 hash（FNV-1a 32-bit），输出 HSL 暗色主调
 * - hue 全谱 (0-360) 保证多样性
 * - saturation 固定在 18%-28%（低饱和，不刺眼）
 * - lightness 固定在 12%-20%（暗色，与卡片背景调性一致）
 */
function hashStringFNV1a(input: string): number {
  let h = 0x811c9dc5
  for (let i = 0; i < input.length; i += 1) {
    h ^= input.charCodeAt(i)
    h = Math.imul(h, 0x01000193) >>> 0
  }
  return h >>> 0
}

const placeholderColor = computed<string>(() => {
  const seed = `${props.src}|${props.alt}` || 'jc-placeholder'
  const h = hashStringFNV1a(seed)
  const hue = h % 360
  const sat = 18 + ((h >> 9) % 11) // 18-28
  const light = 12 + ((h >> 17) % 9) // 12-20
  return `hsl(${hue}, ${sat}%, ${light}%)`
})

const placeholderStyle = computed(() => ({
  backgroundColor: placeholderColor.value
}))

/**
 * 把 http:// 升级成 https:// — 当前页面是 HTTPS 时, 浏览器 (含 WebView) 会
 * 因为 Mixed Content 直接拒掉 http 图片. 多数 CDN 双协议都开, 升级一下能救回
 * 80%+ 的图片. 升级失败的图片走 onerror 回退到占位符.
 */
function safeSrc(raw: string): string {
  if (!raw) return ''
  if (typeof window === 'undefined') return raw
  // 相对 blob 图片(/filestore/..., 旧 /api/upload/...) → API 域绝对地址: 跨域静态部署
  // (web.jerocine.art 等 EdgeOne 域)下相对路径命中自身 SPA 回退(200 text/html)导致裂图; 同源部署原样。
  raw = resolveBlobUrl(raw)
  if (window.location.protocol === 'https:' && raw.startsWith('http://')) {
    return 'https://' + raw.slice('http://'.length)
  }
  return raw
}

function startLoad(): void {
  if (!props.src) {
    errored.value = true
    return
  }
  triedHosts = []
  currentSrc.value = safeSrc(props.src)
}

function onLoaded(): void {
  loaded.value = true
  // 200ms 后清除模糊，形成 blur(8px) → blur(0) 的渐进过渡
  if (blurClearTimer) clearTimeout(blurClearTimer)
  blurClearTimer = setTimeout(() => {
    blurCleared.value = true
  }, 200)
}
function onError(): void {
  const url = currentSrc.value
  const host = url ? hostOf(url) : null
  const chain = imgHostsList()
  // 安全边界(与注释一致): 只有失败 host **在链内**才切换 —— 本站 blob/API 图(域不在链内)
  // 失败不切, 直接走占位符, 不误指到图床域。
  if (url && host && chain.includes(host)) {
    if (!triedHosts.includes(host)) triedHosts.push(host)
    const next = chain.find((h) => !triedHosts.includes(h))
    if (next) {
      const swapped = url.replace(/^(https?:\/\/)([^/?#]+)/, `$1${next}`)
      if (swapped !== url) {
        triedHosts.push(next)
        // 回到骨架态重试(换域后可能再次 onerror → 继续切, 直到链尽走占位符)
        loaded.value = false
        blurCleared.value = false
        currentSrc.value = swapped
        return
      }
    }
  }
  errored.value = true
}

onMounted(() => {
  if (props.eager) {
    visible.value = true
    startLoad()
    return
  }
  if (typeof IntersectionObserver === 'undefined' || !wrapEl.value) {
    visible.value = true
    startLoad()
    return
  }
  // 大屏视口预加载更远，移动端更近
  const dataMode =
    typeof document !== 'undefined' ? document.documentElement.getAttribute('data-mode') : ''
  const rootMargin =
    dataMode === 'tv' ? '600px 0px' : dataMode === 'desktop' ? '400px 0px' : '200px 0px'
  observer = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) {
          visible.value = true
          startLoad()
          observer?.disconnect()
          observer = null
          break
        }
      }
    },
    { rootMargin }
  )
  observer.observe(wrapEl.value)
})

onBeforeUnmount(() => {
  observer?.disconnect()
  observer = null
  if (blurClearTimer) {
    clearTimeout(blurClearTimer)
    blurClearTimer = null
  }
})

watch(
  () => props.src,
  (next) => {
    loaded.value = false
    errored.value = false
    blurCleared.value = false
    triedHosts = []
    if (blurClearTimer) {
      clearTimeout(blurClearTimer)
      blurClearTimer = null
    }
    if (visible.value && next) {
      currentSrc.value = safeSrc(next)
    }
  }
)
</script>

<template>
  <div
    ref="wrapEl"
    class="jc-base-image relative overflow-hidden"
    :class="rounded"
    :style="{ ...aspectStyle, ...placeholderStyle }"
  >
    <!-- 骨架/占位（shimmer 叠加在确定性颜色之上） -->
    <div
      v-if="!loaded && !errored"
      class="absolute inset-0 jc-base-image__skeleton"
      aria-hidden="true"
    />
    <!-- 真实图片 -->
    <img
      v-if="visible && currentSrc && !errored"
      :src="currentSrc"
      :alt="alt"
      :loading="eager ? 'eager' : 'lazy'"
      :fetchpriority="eager ? 'high' : undefined"
      decoding="async"
      class="jc-base-image__img absolute inset-0 w-full h-full"
      :class="[
        loaded ? 'opacity-100' : 'opacity-0',
        loaded && !blurCleared && 'jc-base-image__img--blurred',
        fit === 'cover' && 'object-cover',
        fit === 'contain' && 'object-contain',
        fit === 'fill' && 'object-fill',
        fit === 'scale-down' && 'object-scale-down'
      ]"
      @load="onLoaded"
      @error="onError"
    />
    <!-- 错误回退（无外部 404.png 时使用渐变） -->
    <div
      v-if="errored"
      class="absolute inset-0 flex items-center justify-center text-muted text-sm jc-base-image__fallback"
      role="img"
      :aria-label="alt || 'image failed to load'"
    >
      <BaseIcon name="image" size="32px" />
    </div>
  </div>
</template>

<style scoped>
.jc-base-image__img {
  transition:
    opacity var(--jc-dur-base) var(--jc-ease-standard),
    filter var(--jc-dur-base) var(--jc-ease-standard);
}

.jc-base-image__img--blurred {
  filter: blur(8px);
}

.jc-base-image__skeleton {
  /* 透明度 ≤ 0.12，让确定性背景色"穿透"可见 */
  background: linear-gradient(
    90deg,
    var(--jc-on-media-hover) 0%,
    var(--jc-on-media-hover) 50%,
    var(--jc-on-media-hover) 100%
  );
  background-size: 200% 100%;
  animation: jc-shimmer 1.4s linear infinite;
}

.jc-base-image__fallback {
  background: linear-gradient(135deg, var(--jc-bg-elevated) 0%, var(--jc-bg-elevated) 50%, var(--jc-bg-elevated) 100%);
}

@keyframes jc-shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}
</style>

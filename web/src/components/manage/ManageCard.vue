<script setup lang="ts">
import { computed, type Component } from 'vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
/**
 * ManageCard —— 管理端统计卡的唯一口径（对齐仪表盘 tles 卡）。
 *
 * 布局只有一种（横向）：圆形渐变图标 + 「小标签在上 / 大数值在下」。
 * 图标底色用语义 tone（2026-12-18 令牌统一：原 tint="from-[#xxx] to-[#yyy]" 的
 * Tailwind 色值字符串已废除 —— 颜色只能来自令牌）。
 *
 * 2026-12-18 按设计稿补：顶部 1px 渐变高光 + 悬停上移（.tile::before / .tile:hover）、
 * 可选 sparkline（.spark）与涨跌 pill（.tile__pill）。
 *
 *   <ManageCard :value="12" label="运行中任务" icon="clock" tone="purple" />
 *   <ManageCard danger :value="3" label="今日失败" icon="alert" tone="danger" />
 */
export type ManageCardTone =
  | 'purple'
  | 'cyan'
  | 'brand'
  | 'success'
  | 'warning'
  | 'danger'
  | 'info'
  | 'neutral'

const props = withDefaults(
  defineProps<{
    value?: string | number
    label?: string
    icon?: string
    /** 图标底色（语义色调，不用颜色字面量） */
    tone?: ManageCardTone
    /** 数值用危险色 */
    danger?: boolean
    /** 数值用链接色（卡片可点击时） */
    link?: boolean
    /** 根元素（'div' | 'article' | RouterLink 等组件对象） */
    as?: string | Component
    /** 右上角趋势折线（设计稿 .spark，≥2 个点才画；不传不画） */
    sparkline?: number[]
    /** 涨跌 / 补充 pill 文案（设计稿 .tile__pill，如「+8.2% 较昨日」） */
    delta?: string
    /** 涨跌方向：up 绿 / down 红 / neutral 中性 */
    deltaDir?: 'up' | 'down' | 'neutral'
  }>(),
  { danger: false, link: false, as: 'div', tone: 'purple', deltaDir: 'neutral' }
)

/** 折线路径：viewBox 0 0 76 26，值域归一化到 y∈[4,22] */
const spark = computed(() => {
  const pts = (props.sparkline ?? []).filter((n) => Number.isFinite(n))
  if (pts.length < 2) return null
  const min = Math.min(...pts)
  const max = Math.max(...pts)
  const span = max - min || 1
  const coords = pts.map((v, i) => {
    const x = (i / (pts.length - 1)) * 76
    const y = 22 - ((v - min) / span) * 18
    return `${x.toFixed(1)} ${y.toFixed(1)}`
  })
  const line = `M${coords.join(' L')}`
  const area = `${line} L76 26 L0 26 Z`
  return { line, area }
})
const sparkPath = computed(() => spark.value?.line ?? '')
const sparkArea = computed(() => spark.value?.area ?? '')
</script>

<template>
  <component
    :is="as"
    class="jc-mcard bg-surface rounded-card shadow-card px-[var(--jc-space-3)] py-[var(--jc-space-2)] flex items-center gap-[var(--jc-space-2)] min-h-[76px]"
  >
    <div
      v-if="icon"
      class="jc-mcard__tint h-9 w-9 shrink-0 rounded-full flex items-center justify-center text-[var(--jc-on-accent)]"
      :class="`jc-mcard__tint--${tone}`"
    >
      <BaseIcon :name="icon" size="18px" />
    </div>
    <div class="flex min-w-0 flex-1 flex-col leading-tight">
      <slot>
        <span class="text-secondary text-xs truncate">{{ label }}</span>
        <span
          class="text-[length:var(--jc-fs-lg)] md:text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-black)] tabular-nums truncate"
          :class="danger ? 'text-[var(--jc-danger)]' : (link ? 'text-link' : '')"
        >{{ value }}</span>
      </slot>
      <span v-if="delta" class="jc-mcard__pill mt-1 self-start" :class="`jc-mcard__pill--${deltaDir}`">{{ delta }}</span>
    </div>
    <!-- 设计稿 .spark：右侧趋势折线（可选） -->
    <svg
      v-if="spark"
      class="jc-mcard__spark shrink-0"
      viewBox="0 0 76 26"
      preserveAspectRatio="none"
      aria-hidden="true"
    >
      <path class="jc-mcard__spark-fill" :d="spark.area" />
      <path class="jc-mcard__spark-line" :d="spark.line" />
    </svg>
  </component>
</template>

<style scoped>
/* 卡片描边（四边 1px inset 环，设计稿 .tile: inset 0 0 0 1px var(--b-subtle)）
   + 顶部 1px 渐变高光 + 悬停上移/描边变亮/抬升阴影（.tile::before / .tile:hover） */
.jc-mcard {
  position: relative;
  box-shadow: var(--jc-shadow-card);
  transition: box-shadow var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-mcard::before {
  content: '';
  position: absolute;
  inset: 0 0 auto 0;
  height: 1px;
  border-radius: inherit;
  pointer-events: none;
  background: linear-gradient(90deg, transparent, var(--jc-border-strong), transparent);
}
.jc-mcard:hover {
  /* 2026-12-18: 不再 translateY(-1px) —— 卡片在滚动容器/页面顶部时上移 1px 会被 overflow 裁掉顶部描边;
     悬停反馈只用「描边变亮 + 抬升阴影」 */
  box-shadow: inset 0 0 0 1px var(--jc-border-default), var(--jc-shadow-md);
}
.jc-mcard__tint {
  background-image: var(--jc-brand-gradient);
}
.jc-mcard__tint--purple { background-image: var(--jc-brand-gradient); }
.jc-mcard__tint--cyan {
  background-image: linear-gradient(135deg, var(--jc-brand-cyan), var(--jc-info));
}
.jc-mcard__tint--brand {
  background-image: linear-gradient(135deg, var(--jc-brand-primary), var(--jc-warning));
}
.jc-mcard__tint--success {
  background-image: linear-gradient(135deg, var(--jc-success), var(--jc-brand-cyan));
}
.jc-mcard__tint--warning {
  background-image: linear-gradient(135deg, var(--jc-warning), var(--jc-warning-soft));
}
.jc-mcard__tint--danger {
  background-image: linear-gradient(135deg, var(--jc-danger), var(--jc-warning));
}
.jc-mcard__tint--info {
  background-image: linear-gradient(135deg, var(--jc-info), var(--jc-success));
}
.jc-mcard__tint--neutral {
  background-image: linear-gradient(135deg, var(--jc-text-muted), var(--jc-text-disabled));
}

/* 设计稿 .spark（76×26，1.5px 线 + 10% 填充） */
.jc-mcard__spark {
  width: 76px;
  height: 26px;
}
.jc-mcard__spark-line {
  fill: none;
  stroke: var(--jc-brand-cyan);
  stroke-width: 1.5;
  vector-effect: non-scaling-stroke;
}
.jc-mcard__spark-fill {
  fill: var(--jc-brand-cyan);
  opacity: 0.1;
  stroke: none;
}

/* 设计稿 .tile__pill */
.jc-mcard__pill {
  font-size: var(--jc-fs-badge);
  font-weight: var(--jc-fw-bold);
  padding: 2px 7px;
  border-radius: 9999px;
  white-space: nowrap;
}
.jc-mcard__pill--up {
  background: var(--jc-success-soft);
  color: var(--jc-success);
}
.jc-mcard__pill--down {
  background: var(--jc-danger-soft);
  color: var(--jc-danger);
}
.jc-mcard__pill--neutral {
  background: var(--jc-bg-hover);
  color: var(--jc-text-secondary);
}
</style>
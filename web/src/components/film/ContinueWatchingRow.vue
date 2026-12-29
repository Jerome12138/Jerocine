<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { storeToRefs } from 'pinia'
import { useHistoryStore } from '@/stores'
import { recordToCard, buildPlayLink, type HistoryRecord } from '@/stores/history'
import { progressPercent, episodeLabel, formatRelativeTime } from '@/composables/useTimeBucket'
import FilmCard from '@/components/film/FilmCard.vue'
import EpisodeBadge from '@/components/base/EpisodeBadge.vue'
import SectionHeader from '@/components/base/SectionHeader.vue'

/**
 * 首页「继续观看」横滚区 —— 用户要求首页顶部展示观看历史。
 * 数据取 useHistoryStore.list(已按 timeStamp 倒序; 本地/登录云端自动切换), 取前 12 条。
 * 卡片复用 FilmCard(与首页影片行同款样式):
 *  - 海报左下角 remarks = 影片自身更新状态(HD / 更新至 N 集), 与普通影片卡完全一致;
 *  - 海报左上角角标 = "看到第 N 集"(历史进度, 与观看历史页一致, 属本行独有信息);
 *  - 海报底部进度条 = 观看进度; 标题下方副信息 = 相对时间。
 * 跳转 buildPlayLink 现拼, 保证接着"当前集 + 当前进度"续播。
 * TV(原生 APK) 上会被路由守卫拦截并派发原生播放器续播(带 currentTime)。无历史时整块不渲染。
 */
const historyStore = useHistoryStore()
const { list } = storeToRefs(historyStore)

const recent = computed(() => list.value.slice(0, 12))

/* 2026-12-29：本地历史→云端历史换源时列表 keyed 换序（同一批 mid 只是顺序/条数变了），
 * Vue 会把已有卡片节点搬来搬去 —— Chrome 的 snap 吸附会“粘住”原先吸附的那张卡（snap target
 * sticking），把 scrollLeft 挪到一个奇怪的位置（实测 672 / 352，都不是 0 也不是整位）→ 首卡被裁。
 * 换源后本来就应该回到行首，所以序列一变就显式把轨道拉回 0（同批同序的静默刷新不触发）。 */
const scrollEl = ref<HTMLElement | null>(null)
watch(
  () => recent.value.map((r) => r.id).join(','),
  () => {
    if (scrollEl.value) scrollEl.value.scrollLeft = 0
  },
  { flush: 'post' }
)

function pct(currentTime?: number, duration?: number): number {
  return progressPercent(currentTime, duration)
}

/** "看到第 N 集" 角标文案(无集数信息时返回空串, 由 v-if 隐藏) */
function epLabel(rec: HistoryRecord): string {
  return episodeLabel(rec.episode, rec.episodeIndex)
}
</script>

<template>
  <section
    v-if="recent.length"
    class="jc-continue"
    aria-label="继续观看"
  >
    <!-- 区块标题(W1e): header/h2 类经 props 整组传入逐字保留; 右侧「更多」链接走插槽 —— jc-continue__more 的 hover 样式在页面 scoped 内,
         插槽内容在父作用域编译才能继续命中 -->
    <SectionHeader
      title="继续观看"
      header-class="container-page jc-continue__header flex items-end justify-between gap-[var(--jc-space-4)] mb-[var(--jc-space-3)]"
      title-class="jc-continue__title text-[length:var(--jc-fs-md)] md:text-[length:var(--jc-fs-lg)] font-[var(--jc-fw-bold)] text-primary leading-[var(--jc-lh-snug)]"
    >
      <RouterLink
        to="/history"
        class="jc-continue__more"
        data-focusable="true"
        tabindex="0"
      >
        更多
        <BaseIcon name="chevron-right" size="16px" />
      </RouterLink>
    </SectionHeader>

    <div class="jc-continue__viewport">
      <div ref="scrollEl" class="jc-continue__scroll" data-focus-zone="rail">
        <FilmCard
          v-for="rec in recent"
          :key="rec.id"
          class="jc-continue__item"
          :item="recordToCard(rec)"
          :to="buildPlayLink(rec)"
          :progress="pct(rec.currentTime, rec.duration)"
          :sub-text="formatRelativeTime(rec.timeStamp)"
        >
          <!-- 左上角"看到第 N 集"角标(样式与位置随 W1d 收敛进 EpisodeBadge); 左下角 remarks 由
               recordToCard 提供(item.remarks), 与首页其他影片卡同款 -->
          <template #poster-overlay>
            <EpisodeBadge v-if="epLabel(rec)">{{ epLabel(rec) }}</EpisodeBadge>
          </template>
        </FilmCard>
        <div class="jc-continue__edge" aria-hidden="true" />
      </div>
    </div>
  </section>
</template>

<style scoped>
/* 列数 / 缩进 / 卡间距与 FilmRow 同源（theme.css 的 --jc-rail-*）,
   保证首页各横滚行卡片同宽同距 */
.jc-continue {
  display: flex;
  flex-direction: column;
}
/* 区块标题的 __header/__title 样式已随 W1e 收敛进 SectionHeader(值以 uno 工具类等价承载;
   钩子类 jc-continue__header/__title 保留) */
.jc-continue__more {
  color: var(--jc-text-link);
  font-size: var(--jc-fs-sm);
  display: inline-flex;
  align-items: center;
  gap: var(--jc-space-1);
  text-decoration: none;
  flex-shrink: 0;
}
.jc-continue__more:hover,
.jc-continue__more:focus-visible {
  outline: none;
  color: var(--jc-text-link-hover);
}

.jc-continue__scroll {
  display: flex;
  gap: var(--jc-rail-gap);
  overflow-x: auto;
  scroll-snap-type: x mandatory;
  /* 2026-12-29 根因修复：首部缩进不能当滚动内容里的占位块。
     原写法是「滚动区里最前面放一个宽=edge 的占位 div」+ 后面靠 scroll-padding-left 把吸附点
     推回 0；但 flex 的 gap 会额外加在占位块与首卡之间，吸附点实际按 edge+gap 算，
     且凹下去靠 scroll-padding 算吸附点本身就不可靠（实测仍会停在把首卡顶到左沿/被裁的位置）。
     现在把缩进移出滚动区：滚动容器自己 margin-left = edge → 首卡在 scrollLeft=0 时
     自然与标题对齐，任何吸附点（含浏览器重算）都只会落在 0 / k×(卡宽+间距) 这些整位上。 */
  margin-left: var(--jc-rail-edge);
  scrollbar-width: none;
  -webkit-overflow-scrolling: touch;
  /* 与 FilmRow 同理: overflow-x:auto 会把 overflow-y 强制算成 auto,
     卡片 hover scale(1.04) 上下溢出部分会被纵向裁切(顶部被截断)。
     加 padding-block 让放大溢出的上下部分落在 padding 区(不被裁)。 */
  padding-block: 12px;
}
.jc-continue__scroll::-webkit-scrollbar {
  display: none;
}

.jc-continue__edge {
  flex-shrink: 0;
  /* 首尾缩进（由 theme.css 变量给出） */
  width: var(--jc-rail-edge);
}

.jc-continue__item {
  flex-shrink: 0;
  scroll-snap-align: start;
  /* 与 FilmRow 同一公式（必须逐字一致, 否则首页各横滚行卡片不同宽）:
     (100% - 可见卡间 gap 道数 × 卡间距) / 列数
     —— 首部缩进已改到滚动容器 margin-left（不在滚动内容里），
     所以 100% 已经是「容器宽 - edge」，不再从分子里扣 edge。 */
  width: calc(
    (100% - var(--jc-rail-gaps) * var(--jc-rail-gap)) /
      var(--jc-rail-cols)
  );
}

/* "看到第 N 集" 角标样式已随 W1d 收敛进 EpisodeBadge(variant=rail, 值不变) */
</style>

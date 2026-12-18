<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import * as filmApi from '@/api/film'
import type { Card } from '@/types/film'
import type { PageMeta } from '@/types/api'
import FilmGrid from '@/components/film/FilmGrid.vue'
import FilmCard from '@/components/film/FilmCard.vue'
import { useQuerySync } from '@/composables/useQuerySync'
import { useAbortable } from '@/composables/useAbortable'
import { useViewMode } from '@/composables/useViewMode'
import { useSearchHistory } from '@/composables/useSearchHistory'
import { useNavStore } from '@/stores'

/**
 * /search?search=xxx&current=1
 * STORY-011 关键字搜索页：顶部搜索框 + 结果列表 + 分页
 */

const router = useRouter()
const { isMobile } = useViewMode()

const { params, push } = useQuerySync<{ search: string; current: number }>(
  { search: '', current: 1 },
  {
    path: '/search',
    onChange: () => {
      void load()
    }
  }
)

const inputKeyword = ref<string>(params.value.search)
const list = ref<Card[]>([])
const page = ref<PageMeta>({ size: 10, current: 1, pageCount: 0, total: 0 })
const loading = ref(false)
const loaded = ref(false)
const errorMsg = ref<string>('')

const abortable = useAbortable()

const oldSearch = computed(() => params.value.search)

/** 搜索历史 (localStorage) + 热搜词 (用顶层分类名作为 mock 热词) */
const { history: searchHistory, add: addHistory, remove: removeHistory, clear: clearHistory } = useSearchHistory()
const navStore = useNavStore()
const hotKeywords = computed<string[]>(() =>
  (navStore.list || []).slice(0, 8).map((n) => n.name).filter(Boolean)
)

/** 最佳匹配 = 结果第一条; 其余进网格 */
const bestMatch = computed<Card | null>(() => list.value[0] ?? null)
const restList = computed<Card[]>(() => list.value.slice(1))

/** 选词/输入 → 应用搜索：走 URL push（保持页面可分享、可回退）。 */
function applySearchTerm(kw: string): void {
  const k = kw.trim()
  inputKeyword.value = kw
  void push({ search: k, current: 1 })
}
function pickKeyword(kw: string): void {
  applySearchTerm(kw)
}

watch(
  () => params.value.search,
  (v) => {
    inputKeyword.value = v
  },
  { immediate: true }
)


async function load(): Promise<void> {
  const keyword = (params.value.search || '').trim()
  if (!keyword) {
    list.value = []
    page.value = { size: 10, current: 1, pageCount: 0, total: 0 }
    loaded.value = true
    return
  }
  loading.value = true
  errorMsg.value = ''
  const signal = abortable.refresh()
  try {
    const resp = await filmApi.getFilms(
      {
        keyword,
        page: params.value.current || 1
      },
      { signal }
    )
    list.value = resp.list ?? []
    page.value = resp.page ?? page.value
    loaded.value = true
  } catch (e) {
    // 401/网络错误已被 http 拦截器 toast；这里仅清空业务态
    if ((e as { name?: string })?.name === 'CanceledError') return
    list.value = []
    page.value = { size: 10, current: 1, pageCount: 0, total: 0 }
    errorMsg.value = ''
    loaded.value = true
  } finally {
    loading.value = false
  }
}

function submitSearch(): void {
  const k = inputKeyword.value.trim()
  if (!k) {
    if (params.value.search) applySearchTerm('')
    return
  }
  // 写入搜索历史 (重复会自动去重 + 置顶)
  addHistory(k)
  applySearchTerm(k)
}

function onPaginate(p: number): void {
  void push({ search: params.value.search, current: p })
  if (typeof window !== 'undefined') {
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }
}

function play(id: string | number): void {
  void router.push({
    path: '/play',
    query: { id: String(id), source: '0', episode: '0' }
  })
}

// 首次进入或直接刷新带 query 的 URL：触发一次 load
void load()
</script>

<template>
  <!-- ===================== 桌面 / 移动分支 (原样保留) ===================== -->
  <div class="jc-search container-page py-[var(--jc-space-6)]">
    <!-- 顶部搜索框 -->
    <div class="jc-search__form mx-auto max-w-[640px] mb-[var(--jc-space-8)]">
      <div class="jc-search__input-wrap">
        <BaseIcon name="search" size="20px" class="jc-search__icon" />
        <input
          v-model="inputKeyword"
          class="jc-search__input"
          type="search"
          placeholder="输入关键字搜索 动漫 / 剧集 / 电影"
          aria-label="搜索影片"
          @keydown.enter.prevent="submitSearch"
        />
        <BaseButton
          variant="gradient"
          size="md"
          class="jc-search__btn"
          aria-label="搜索"
          @click="submitSearch"
        >
          <template #icon>
            <BaseIcon name="search" size="18px" />
          </template>
          <span class="hidden sm:inline">搜索</span>
        </BaseButton>
      </div>
    </div>

    <!-- 结果区 -->
    <section v-if="oldSearch" class="jc-search__result">
      <header v-if="!loading" class="mb-[var(--jc-space-6)]">
        <h2
          class="text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-bold)] text-primary mb-[var(--jc-space-1)]"
        >
          {{ oldSearch }}
        </h2>
        <p class="text-secondary text-[length:var(--jc-fs-sm)]">
          找到 <strong class="text-primary">{{ page.total }}</strong> 部与
          "{{ oldSearch }}" 相关的影视作品
        </p>
      </header>

      <!-- loading 骨架 -->
      <div v-if="loading && list.length === 0" class="flex flex-col gap-[var(--jc-space-4)]">
        <SkeletonGrid :count="5" layout="lines" height="180px" />
      </div>

      <!-- 最佳匹配大卡 (bilibili 风格首条放大) -->
      <article
        v-else-if="bestMatch && !loading"
        class="jc-search__best mb-[var(--jc-space-6)]"
      >
        <RouterLink
          :to="{ path: '/filmDetail', query: { link: String(bestMatch.mid) } }"
          class="jc-search__best-poster"
          data-focusable="true"
          tabindex="0"
          :aria-label="bestMatch.name"
        >
          <BaseImage :src="bestMatch.cover" :alt="bestMatch.name" ratio="3/4" fit="cover" />
        </RouterLink>
        <div class="jc-search__best-info">
          <BaseTag variant="brand" size="xs" class="jc-search__best-badge">
            最佳匹配
          </BaseTag>
          <h3 class="jc-search__best-name">{{ bestMatch.name }}</h3>
          <div class="jc-search__best-tags">
            <BaseTag v-if="bestMatch.cName" variant="purple" size="sm">
              {{ bestMatch.cName }}
            </BaseTag>
            <BaseTag v-if="bestMatch.year" size="sm">{{ bestMatch.year }}</BaseTag>
            <BaseTag v-if="bestMatch.area" size="sm">{{ bestMatch.area }}</BaseTag>
            <BaseTag v-if="bestMatch.remarks" size="sm">{{ bestMatch.remarks }}</BaseTag>
          </div>
          <div class="jc-search__best-actions flex gap-[var(--jc-space-3)] mt-[var(--jc-space-3)] flex-wrap">
            <BaseButton variant="gradient" size="md" @click.stop="play(bestMatch.mid)">
              <template #icon>
                <BaseIcon name="play" size="16px" />
              </template>
              立即观看
            </BaseButton>
            <RouterLink
              :to="{ path: '/filmDetail', query: { link: String(bestMatch.mid) } }"
              class="jc-search__best-detail"
            >
              查看详情 ›
            </RouterLink>
          </div>
        </div>
      </article>

      <!-- 移动端：列表卡片 (排除已在最佳匹配大卡里的首条) -->
      <div v-if="!loading && isMobile && restList.length > 0" class="jc-search__list-mobile flex flex-col gap-[var(--jc-space-4)]">
        <article
          v-for="m in restList"
          :key="String(m.mid)"
          class="jc-search__row-mobile"
        >
          <RouterLink
            :to="{ path: '/filmDetail', query: { link: String(m.mid) } }"
            class="jc-search__poster-link"
            data-focusable="true"
            tabindex="0"
            :aria-label="m.name"
          >
            <BaseImage :src="m.cover" :alt="m.name" ratio="3/4" fit="cover" />
          </RouterLink>
          <div class="jc-search__info">
            <h3 class="jc-search__name">{{ m.name }}</h3>
            <div class="jc-search__tags">
              <BaseTag v-if="m.cName" variant="brand" size="xs">{{ m.cName }}</BaseTag>
              <BaseTag v-if="m.year" size="xs">{{ m.year }}</BaseTag>
              <BaseTag v-if="m.area" size="xs">{{ m.area }}</BaseTag>
            </div>
            <p v-if="m.remarks" class="jc-search__line">{{ m.remarks }}</p>
            <BaseButton
              variant="gradient"
              size="sm"
              class="jc-search__play"
              @click.stop="play(m.mid)"
            >
              <template #icon>
                <BaseIcon name="play" size="14px" />
              </template>
              立即播放
            </BaseButton>
          </div>
        </article>
      </div>

      <!-- 桌面: 复用主页标准卡片(海报在上/文字在下), 文字不再被裁 -->
      <FilmGrid
        v-if="!loading && !isMobile && restList.length > 0"
        :items="restList"
      />

      <!-- 分页 -->
      <div
        v-if="!loading && page.total > 0"
        class="jc-search__pagination mt-[var(--jc-space-8)] flex justify-center"
      >
        <BasePagination
          :current="page.current || 1"
          :page-size="page.size || 10"
          :total="page.total"
          @change="onPaginate"
        />
      </div>

      <!-- 空状态 -->
      <BaseEmpty
        v-if="!loading && loaded && list.length === 0"
        title="未查询到对应影片"
        description="换一个关键词试试，或者从首页分类发现内容"
      >
        <template #action>
          <BaseButton variant="gradient" size="md" @click="router.push('/index')">
            返回首页
          </BaseButton>
        </template>
      </BaseEmpty>
    </section>

    <!-- 未输入关键字: 显示热搜词 + 历史搜索 -->
    <section v-else class="jc-search__intro flex flex-col gap-[var(--jc-space-8)]">
      <!-- 热搜词 -->
      <div v-if="hotKeywords.length" class="jc-search__hot">
        <header class="jc-search__intro-header">
          <h2 class="jc-search__intro-title">热门搜索</h2>
        </header>
        <div class="jc-search__chip-row">
          <button
            v-for="(kw, i) in hotKeywords"
            :key="kw"
            type="button"
            class="jc-search__chip"
            :class="i < 3 ? 'jc-search__chip--hot' : ''"
            @click="pickKeyword(kw)"
          >
            <span v-if="i < 3" class="jc-search__chip-rank">{{ i + 1 }}</span>
            {{ kw }}
          </button>
        </div>
      </div>

      <!-- 历史搜索 -->
      <div v-if="searchHistory.length" class="jc-search__history">
        <header class="jc-search__intro-header">
          <h2 class="jc-search__intro-title">历史搜索</h2>
          <button
            type="button"
            class="jc-search__intro-clear"
            @click="clearHistory"
          >
            清空
          </button>
        </header>
        <div class="jc-search__chip-row">
          <span
            v-for="kw in searchHistory"
            :key="kw"
            class="jc-search__chip-wrap"
          >
            <button
              type="button"
              class="jc-search__chip"
              @click="pickKeyword(kw)"
            >
              {{ kw }}
            </button>
            <button
              type="button"
              class="jc-search__chip-remove"
              :aria-label="`移除 ${kw}`"
              @click="removeHistory(kw)"
            >
              <BaseIcon name="close" size="12px" />
            </button>
          </span>
        </div>
      </div>

      <!-- 空白引导 -->
      <BaseEmpty
        v-if="!hotKeywords.length && !searchHistory.length"
        title="开始你的搜索"
        description="输入片名 / 演员 / 关键字，发现更多影视作品"
      />
    </section>
  </div>
</template>

<style scoped>
.jc-search__input-wrap {
  position: relative;
  display: flex;
  align-items: center;
  background-color: var(--jc-bg-elevated);
  border-radius: var(--jc-radius-full);
  padding: 6px 6px 6px var(--jc-space-5);
  border: 1px solid transparent;
  transition: border-color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-search__input-wrap:focus-within {
  border-color: var(--jc-brand-primary);
  box-shadow: var(--jc-shadow-purple-glow);
}

.jc-search__icon {
  color: var(--jc-text-muted);
  flex-shrink: 0;
  margin-right: var(--jc-space-3);
}

.jc-search__input {
  flex: 1;
  height: 44px;
  background-color: transparent;
  border: none;
  outline: none;
  color: var(--jc-text-primary);
  font-size: var(--jc-fs-md);
  padding: 0;
  min-width: 0;
}

.jc-search__input::placeholder {
  color: var(--jc-text-muted);
}
/* 聚焦高亮交给外层 wrap 的 focus-within(紫边+柔光); input 本身不叠加全局 2px outline + 3px 环, 免得又粗又方 */
.jc-search__input:focus,
.jc-search__input:focus-visible {
  outline: none;
  box-shadow: none;
}

/* 右侧按钮做成"胶囊内胶囊": 与外层输入框同高、同圆角语言(radius-full),
   不再是一个独立圆角矩形 —— 之前 size=md 自带 rounded-xl, 和胶囊框不搭。 */
.jc-search__input-wrap .jc-search__btn {
  flex-shrink: 0;
  margin-left: var(--jc-space-2);
  height: 44px;
  min-width: 44px;
  padding: 0 var(--jc-space-4);
  border-radius: var(--jc-radius-full);
  justify-content: center;
}

/* 移动端列表行 (桌面已改用主页标准 FilmCard, 不再有 row-desktop) */
.jc-search__row-mobile {
  display: flex;
  gap: var(--jc-space-4);
  background-color: var(--jc-bg-elevated);
  border-radius: var(--jc-radius-lg);
  padding: var(--jc-space-3);
  transition: background-color var(--jc-dur-fast) var(--jc-ease-standard);
}

.jc-search__row-mobile:hover {
  background-color: var(--jc-bg-hover);
}

.jc-search__poster-link {
  display: block;
  flex-shrink: 0;
  width: 120px;
  border-radius: var(--jc-radius-md);
  overflow: hidden;
  outline: none;
}
.jc-search__poster-link:focus-visible {
  box-shadow: var(--jc-shadow-focus-ring);
}

.jc-search__info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-2);
}

.jc-search__name {
  font-size: var(--jc-fs-lg);
  font-weight: var(--jc-fw-bold);
  color: var(--jc-text-primary);
  line-height: var(--jc-lh-snug);
  overflow: hidden;
  text-overflow: ellipsis;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.jc-search__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--jc-space-1);
}

.jc-search__line {
  color: var(--jc-text-secondary);
  font-size: var(--jc-fs-sm);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.jc-search__play {
  align-self: flex-start;
  margin-top: auto;
}

@media (max-width: 767px) {
  .jc-search__poster-link {
    width: 100px;
  }
  .jc-search__name {
    font-size: var(--jc-fs-md);
  }
}

/* 最佳匹配大卡 */
.jc-search__best {
  display: flex;
  gap: var(--jc-space-5);
  padding: var(--jc-space-5);
  background-image: linear-gradient(
    135deg,
    var(--jc-brand-purple-soft) 0%,
    var(--jc-brand-cyan-soft) 100%
  );
  border-radius: var(--jc-radius-xl);
  border: 1px solid var(--jc-brand-purple-soft);
}
.jc-search__best-poster {
  flex-shrink: 0;
  width: 180px;
  border-radius: var(--jc-radius-md);
  overflow: hidden;
  outline: none;
}
.jc-search__best-poster:focus-visible {
  box-shadow: var(--jc-shadow-focus-ring);
}
.jc-search__best-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-2);
}
.jc-search__best-badge {
  align-self: flex-start;
}
.jc-search__best-name {
  font-size: var(--jc-fs-2xl);
  font-weight: var(--jc-fw-bold);
  color: var(--jc-text-primary);
  line-height: var(--jc-lh-snug);
  margin: 0;
}
.jc-search__best-tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--jc-space-1);
}
.jc-search__best-detail {
  align-self: center;
  color: var(--jc-text-link);
  text-decoration: none;
  font-size: var(--jc-fs-sm);
}
.jc-search__best-detail:hover {
  color: var(--jc-text-link-hover);
}
@media (max-width: 767px) {
  .jc-search__best {
    padding: var(--jc-space-3);
    gap: var(--jc-space-3);
  }
  .jc-search__best-poster {
    width: 100px;
  }
  .jc-search__best-name {
    font-size: var(--jc-fs-lg);
  }
}

/* 引导态 (热搜 / 历史) */
.jc-search__intro {
  max-width: 760px;
  margin-inline: auto;
}
.jc-search__intro-header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: var(--jc-space-3);
}
.jc-search__intro-title {
  font-size: var(--jc-fs-lg);
  font-weight: var(--jc-fw-bold);
  color: var(--jc-text-primary);
}
.jc-search__intro-clear {
  background: transparent;
  border: none;
  color: var(--jc-text-muted);
  font-size: var(--jc-fs-sm);
  cursor: pointer;
}
.jc-search__intro-clear:hover {
  color: var(--jc-text-secondary);
}
.jc-search__chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--jc-space-2);
}
.jc-search__chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: var(--jc-chip-height, 32px);
  padding: 0 var(--jc-chip-padding-x, 14px);
  border-radius: var(--jc-chip-radius, 9999px);
  background-color: var(--jc-bg-hover);
  border: 1px solid var(--jc-border-on-media-subtle);
  color: var(--jc-text-secondary);
  font-size: var(--jc-fs-sm);
  font-weight: var(--jc-fw-medium);
  cursor: pointer;
  transition:
    background-color var(--jc-dur-fast) var(--jc-ease-standard),
    color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-search__chip:hover {
  background-color: var(--jc-bg-active);
  color: var(--jc-text-primary);
}
.jc-search__chip--hot {
  background-image: linear-gradient(135deg, var(--jc-brand-primary-soft), var(--jc-warning-soft));
  border-color: var(--jc-brand-primary);
  color: var(--jc-text-primary);
}
.jc-search__chip-rank {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  border-radius: 9999px;
  background-color: var(--jc-brand-primary);
  color: var(--jc-on-accent);
  font-size: var(--jc-fs-xs);
  font-weight: var(--jc-fw-bold);
  margin-right: 4px;
}
.jc-search__chip-wrap {
  display: inline-flex;
  align-items: center;
  position: relative;
}
.jc-search__chip-remove {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  margin-left: -8px;
  border-radius: 9999px;
  background-color: var(--jc-scrim);
  border: none;
  color: var(--jc-text-muted);
  cursor: pointer;
  opacity: 0;
  transition: opacity var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-search__chip-wrap:hover .jc-search__chip-remove,
.jc-search__chip-wrap:focus-within .jc-search__chip-remove {
  opacity: 1;
}
.jc-search__chip-remove:hover {
  color: var(--jc-text-primary);
  background-color: var(--jc-scrim);
}
</style>

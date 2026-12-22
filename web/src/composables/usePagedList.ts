import { computed, ref, watch, type Ref } from 'vue'

/**
 * 分页列表状态收敛: load/search/翻页/末页回夹/请求序号守卫/loading/loadError
 * 的样板在此单点实现, 列表页只提供 fetch 闭包（筛选参数由闭包捕获）。
 *
 * 行为口径（manage-ui-spec §2.3）:
 *  - current 的 watch 是唯一加载触发器; search() = 回第 1 页（已在第 1 页则直接 load）
 *  - 请求序号守卫: 仅采纳最后一次请求结果, 旧响应后到丢弃
 *  - 末页回夹: 当前页超出总页数且仍有数据 → current 回到最后一个有效页（watch 自动重拉）
 *  - 取消类错误（axios CanceledError / isCancel）静默, 不落 loadError
 */

export interface PagedFetchResult<T> {
  list: T[]
  total: number
}

export interface PagedListOptions<T> {
  /** 拉取函数: 页码与页大小由 usePagedList 传入; 筛选参数由调用方闭包捕获 */
  fetch: (page: number, pageSize: number) => Promise<PagedFetchResult<T>>
  /** 初始页大小, 默认 20 */
  pageSize?: number
  /** 是否立即 load(), 默认 true */
  immediate?: boolean
}

export interface PagedListState<T> {
  rows: Ref<T[]>
  total: Ref<number>
  current: Ref<number>
  pageSize: Ref<number>
  loading: Ref<boolean>
  /** 失败信息文案（= Error.message）, 成功时清空 */
  loadError: Ref<string>
  /** 关键词等条件变化后调用: 回第 1 页并加载 */
  search: () => void
  /** 按当前页码加载（重试 = 直接调它） */
  load: () => Promise<void>
  /** 追加下一页到 rows（移动端「加载更多」，不替换已加载行） */
  loadMore: () => Promise<void>
  /** 是否还有下一页可追加（ManageTable 的「加载更多」自己按 total/current/pageSize 算 remaining，本字段供调用方/测试判断） */
  hasMore: Ref<boolean>
  /** 追加请求进行中（与整页 loading 分开，按钮 loading 用） */
  loadingMore: Ref<boolean>
}

/** 取消类错误静默（与 useAsyncAction 口径一致） */
function isCanceledError(e: unknown): boolean {
  const err = e as { name?: string; isCancel?: boolean; code?: string }
  return err.name === 'CanceledError' || err.isCancel === true || err.code === 'ERR_CANCELED'
}

export function usePagedList<T>(options: PagedListOptions<T>): PagedListState<T> {
  const pageSize = ref(options.pageSize ?? 20)
  const rows = ref<T[]>([]) as Ref<T[]>
  const total = ref(0)
  const current = ref(1)
  const loading = ref(false)
  const loadError = ref('')
  const loadingMore = ref(false)
  const hasMore = computed(() =>
    total.value > current.value * pageSize.value && rows.value.length > 0
  )

  // append 期间 current 的 watch 要抑制（否则触发 load() 把 rows 换回单页）
  let skipWatch = false
  let loadSeq = 0

  async function load(): Promise<void> {
    const my = ++loadSeq
    // 被整页 load 抢占的 loadMore 不会再走自己的 finally（loadSeq 已变）→ 这里先复位，
    // 否则 loadingMore 永远 true，会永久堵死「加载更多」（按钮 loading 不恢复 / 下滑加载失效）。
    loadingMore.value = false
    loading.value = true
    try {
      const resp = await options.fetch(current.value, pageSize.value)
      if (my !== loadSeq) return // 旧响应后到, 丢弃
      rows.value = resp.list
      total.value = resp.total
      loadError.value = ''
      // 末页回夹: 本页已空且当前页超出总页数（数据被删空后停在越界页）
      const pageCount = Math.ceil(resp.total / pageSize.value)
      if (resp.list.length === 0 && current.value > 1 && resp.total > 0 && pageCount < current.value) {
        current.value = pageCount // watch(current) 触发自动重拉
      }
    } catch (e) {
      if (my !== loadSeq) return
      if (!isCanceledError(e)) {
        loadError.value = (e as Error)?.message ?? '加载失败'
      }
    } finally {
      if (my === loadSeq) loading.value = false
    }
  }

  function search(): void {
    if (current.value === 1) {
      void load()
    } else {
      current.value = 1 // watch(current) 触发 load, 避免双请求
    }
  }

  /** 移动端「加载更多」：取 next 页并追加到 rows；current 前进但不触发整页 load */
  async function loadMore(): Promise<void> {
    if (loading.value || loadingMore.value) return
    const next = current.value + 1
    const pageCount = Math.max(1, Math.ceil(total.value / Math.max(1, pageSize.value)))
    if (next > pageCount) return
    const my = ++loadSeq
    loadingMore.value = true
    try {
      const resp = await options.fetch(next, pageSize.value)
      if (my !== loadSeq) return
      rows.value = [...rows.value, ...resp.list]
      total.value = resp.total
      loadError.value = ''
      skipWatch = true
      current.value = next
    } catch (e) {
      if (my !== loadSeq) return
      if (!isCanceledError(e)) {
        loadError.value = (e as Error)?.message ?? '加载失败'
      }
    } finally {
      if (my === loadSeq) loadingMore.value = false
    }
  }

  watch(current, () => {
    if (skipWatch) {
      skipWatch = false
      return
    }
    void load()
  })

  // 每页条数变化（分页条左侧「N / 页」下拉，2026-12-18）：回第 1 页并重拉。
  // 已在第 1 页时直接 load；否则 current 变化由上面的 watch 触发加载（避免双请求）。
  watch(pageSize, () => {
    if (current.value === 1) void load()
    else current.value = 1
  })

  if (options.immediate !== false) {
    void load()
  }

  return { rows, total, current, pageSize, loading, loadError, search, load, loadMore, hasMore, loadingMore }
}

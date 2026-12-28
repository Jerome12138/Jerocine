import { reactive } from 'vue'
import type { Card } from '@/types/film'

/**
 * 首页各分类/热榜行的「子分类 tab」状态（2026-12-28 用户）。
 *
 * 用户口径：标题右边加子分类名称，点击后该分类下面的影片列表改为对应数据；
 * **懒加载**（不在首页进入就加载，点击后再拉）+ loading。
 *
 * 这里只做状态机（不碰 API）：
 *  - `active`：当前选中的 tab id（0 = 「全部」，走行自带数据，不发请求）
 *  - `loading` / `items`：懒加载态与结果；`items = null` 表示用默认数据
 *  - 同一 tab 结果按 `${key}:${tabId}` 缓存，来回切不重复拉
 *  - 切走再切回 / 连点不同 tab：用序号丢弃过期响应（后发先至不覆盖）
 */
export interface RowTab {
  /** 0 = 全部（行默认数据）；其余为分类 id */
  id: number
  name: string
}

export interface RowTabState {
  active: number
  loading: boolean
  items: Card[] | null
}

export function useRowTabs(): {
  states: Record<string, RowTabState>
  stateOf: (key: string) => RowTabState
  select: (key: string, tabId: number, load: () => Promise<Card[]>) => Promise<void>
} {
  const states = reactive<Record<string, RowTabState>>({})
  const cache = new Map<string, Card[]>()
  const seq = new Map<string, number>()

  const FALLBACK: RowTabState = { active: 0, loading: false, items: null }

  function stateOf(key: string): RowTabState {
    return states[key] ?? FALLBACK
  }

  async function select(key: string, tabId: number, load: () => Promise<Card[]>): Promise<void> {
    // 注意：必须先赋值再取 states[key]（取到的是 reactive 代理）。
    // `states[key] ??= {...}` 的表达式值是右侧原始对象，对它赋值不触发响应式。
    if (!states[key]) states[key] = { active: 0, loading: false, items: null }
    const st = states[key] as RowTabState
    st.active = tabId
    if (tabId === 0) {
      // 「全部」= 行默认数据，不发请求
      st.items = null
      st.loading = false
      seq.set(key, (seq.get(key) ?? 0) + 1)
      return
    }
    const ck = `${key}:${tabId}`
    const cached = cache.get(ck)
    if (cached) {
      st.items = cached
      st.loading = false
      return
    }
    const my = (seq.get(key) ?? 0) + 1
    seq.set(key, my)
    st.loading = true
    st.items = null
    try {
      const list = await load()
      if (seq.get(key) !== my) return // 已切到别的 tab → 丢弃这次结果
      cache.set(ck, list)
      st.items = list
    } catch (e) {
      if (seq.get(key) === my) {
        // 失败回退到「全部」，错误交给调用方 toast
        st.active = 0
        st.items = null
      }
      throw e
    } finally {
      if (seq.get(key) === my) st.loading = false
    }
  }

  return { states, stateOf, select }
}

import { ref } from 'vue'

/**
 * 管理后台「刷新当前页」（2026-12-18）
 * 顶栏 ManageHeader 头像左侧的刷新图标调用 `refreshManagePage()`：
 *  - 递增 `managePageRefreshSeq`；App.vue 里 manage 的 RouterView 以 `fullPath + '#' + seq` 为 key
 *    → 当前路由视图重挂载一次，效果等于「刷新当前页」但保留登录态 / 主题 / 布局（不整页 F5）；
 *  - 不改 URL、不跨页，只刷新当前页面（各页 onMounted 里的数据加载会重新跑一遍）。
 */
export const managePageRefreshSeq = ref(0)

export function refreshManagePage(): void {
  managePageRefreshSeq.value += 1
}
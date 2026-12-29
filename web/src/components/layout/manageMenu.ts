/**
 * 管理后台左侧菜单的唯一数据源（2026-12-18）
 * ManageSidebar 渲染菜单、ManageHeader 面包屑取「分组名」都读这里 —— 导航与面包屑不会各写一份而走偏。
 */
export interface ManageMenuItem {
  path: string
  label: string
  icon: string
}

export interface ManageMenuGroup {
  title: string
  items: ManageMenuItem[]
}

/**
 * 分组五段（2026-12-18 定）：概览 / 内容 / 采集与任务 / 用户 / 系统。
 *  - 直播源挪到「采集源」正下方；集名归一、域名替换从内容/系统并入「采集与任务」；
 *  - 采集失败列表(/manage/collect/failures)不再进菜单（路由仍可达；面包屑归「采集与任务」组）；
 *  - 用户管理/注册审核/在线会话从「系统」拆出，单独成「用户」组；
 *  - 采集任务页(CollectJobsView)已删（功能被任务中心「近期任务」覆盖），菜单不再有该项。
 */
export const MANAGE_MENU_GROUPS: ManageMenuGroup[] = [
  {
    title: '概览',
    items: [
      { path: '/manage/index', label: '仪表盘', icon: 'line-grid' },
      { path: '/manage/telemetry', label: '埋点监控', icon: 'line-chart' }
    ]
  },
  {
    title: '内容',
    items: [
      { path: '/manage/film', label: '影片列表', icon: 'line-film' },
      { path: '/manage/film/class', label: '分类管理', icon: 'line-list' },
      { path: '/manage/banner', label: '首页轮播', icon: 'line-banner' }
    ]
  },
  {
    title: '采集与任务',
    items: [
      { path: '/manage/collect', label: '采集源', icon: 'line-download' },
      { path: '/manage/live', label: '直播源', icon: 'line-play-circle' },
      { path: '/manage/system/domain-replace', label: '域名替换', icon: 'line-refresh' },
      { path: '/manage/epid', label: '集名归一', icon: 'line-layers' },
      { path: '/manage/tasks', label: '任务中心', icon: 'line-clock' }
    ]
  },
  {
    title: '用户',
    items: [
      { path: '/manage/user', label: '用户管理', icon: 'line-user' },
      { path: '/manage/register/applies', label: '注册审核', icon: 'line-shield' },
      { path: '/manage/system/sessions', label: '在线会话', icon: 'line-users' }
    ]
  },
  {
    title: '系统',
    items: [
      { path: '/manage/system/site', label: '系统设置', icon: 'line-sliders' },
      { path: '/manage/system/app-version', label: 'APK 版本', icon: 'line-phone' },
      { path: '/manage/file/upload', label: '文件上传', icon: 'line-upload' },
      { path: '/manage/file/gallery', label: '文件库', icon: 'line-folder' },
      { path: '/manage/ui', label: '组件样式', icon: 'line-sparkle' }
    ]
  }
]

/**
 * 按当前路由找所属菜单分组：
 * - 先精确匹配 path（菜单项本身）；
 * - 否则取最长前缀（如 /manage/film/detail 影片详情 → 归「内容」组）；
 * - 未命中返回 null（顶栏面包屑就只显示页面名）。
 */
export function matchManageMenuGroup(path: string): string | null {
  // 精确命中优先（前缀去掉末尾斜杠比较）
  const normalized = path.replace(/\/+$/, '')
  for (const g of MANAGE_MENU_GROUPS) {
    if (g.items.some((it) => it.path === normalized)) return g.title
  }
  let best: { group: string; len: number } | null = null
  for (const g of MANAGE_MENU_GROUPS) {
    for (const it of g.items) {
      if (normalized.startsWith(it.path + '/') && (!best || it.path.length > best.len)) {
        best = { group: g.title, len: it.path.length }
      }
    }
  }
  return best?.group ?? null
}
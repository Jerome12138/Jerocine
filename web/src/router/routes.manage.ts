import type { RouteRecordRaw } from 'vue-router'

/**
 * 后台管理路由
 * 全部 layout='manage'，requiresAuth=true，懒加载
 */
export const manageRoutes: RouteRecordRaw[] = [
  {
    path: '/manage',
    redirect: { path: '/manage/index' }
  },
  {
    path: '/manage/index',
    name: 'manage-dashboard',
    component: () => import('@/views/manage/DashboardView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '仪表盘' }
  },
  {
    path: '/manage/ui',
    name: 'manage-ui',
    component: () => import('@/views/manage/ui/ComponentGalleryView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '组件样式' }
  },
  {
    path: '/manage/live',
    name: 'manage-live',
    component: () => import('@/views/manage/live/LiveSourceListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '直播源' }
  },
  {
    path: '/manage/epid',
    name: 'manage-epid',
    component: () => import('@/views/manage/epid/EpidView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '集身份' }
  },
  {
    path: '/manage/telemetry',
    name: 'manage-telemetry',
    component: () => import('@/views/manage/telemetry/TelemetryView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '埋点监控' }
  },
  {
    path: '/manage/collect',
    name: 'manage-collect',
    component: () => import('@/views/manage/collect/CollectListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '采集源管理' }
  },
  { path: '/manage/collect/index', redirect: '/manage/collect' },
  {
    path: '/manage/collect/jobs',
    name: 'manage-collect-jobs',
    component: () => import('@/views/manage/collect/CollectJobsView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '采集任务监控' }
  },
  {
    path: '/manage/collect/failures',
    name: 'manage-collect-failures',
    component: () => import('@/views/manage/collect/FailureListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '采集失败台账' }
  },
  {
    path: '/manage/tasks',
    name: 'manage-tasks',
    component: () => import('@/views/manage/tasks/TaskManageView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '任务中心' }
  },
  {
    path: '/manage/film',
    name: 'manage-film-list',
    component: () => import('@/views/manage/film/FilmListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '影片管理' }
  },
  {
    path: '/manage/film/class',
    name: 'manage-film-class',
    component: () => import('@/views/manage/film/FilmClassView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '影视分类管理' }
  },
  {
    path: '/manage/banner',
    name: 'manage-banner',
    component: () => import('@/views/manage/banner/BannerListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '首页轮播' }
  },
  {
    path: '/manage/film/detail',
    name: 'manage-film-detail',
    component: () => import('@/views/manage/film/FilmDetailView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '影片详情' }
  },
  {
    path: '/manage/file/upload',
    name: 'manage-file-upload',
    component: () => import('@/views/manage/file/FileUploadView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '文件上传' }
  },
  {
    path: '/manage/file/gallery',
    name: 'manage-file-gallery',
    component: () => import('@/views/manage/file/FileGalleryView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '文件库' }
  },
  {
    path: '/manage/system/site',
    name: 'manage-system-config',
    component: () => import('@/views/manage/system/SiteConfigView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '系统设置' }
  },
  { path: '/manage/system/webSite', redirect: '/manage/system/site' },
  // 原「邮件与注册」独立页已并入系统设置（注册与邮件通道卡片）
  { path: '/manage/system/mail', redirect: '/manage/system/site' },
  {
    path: '/manage/system/domain-replace',
    name: 'manage-system-domain-replace',
    component: () => import('@/views/manage/system/DomainReplaceView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '域名替换' }
  },
  {
    path: '/manage/system/sessions',
    name: 'manage-system-sessions',
    component: () => import('@/views/manage/system/SessionListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '在线会话' }
  },
  {
    // APK 自升级：客户端只读 /app/version/latest，本页维护 app_version（force 即强制更新）
    path: '/manage/system/app-version',
    name: 'manage-system-app-version',
    component: () => import('@/views/manage/system/AppVersionView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: 'APK 版本' }
  },
  {
    path: '/manage/register/applies',
    name: 'manage-register-applies',
    component: () => import('@/views/manage/user/RegisterApplyListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '注册审核' }
  },
  {
    path: '/manage/user',
    name: 'manage-user',
    component: () => import('@/views/manage/user/UserListView.vue'),
    meta: { layout: 'manage', requiresAuth: true, requiresAdmin: true, title: '用户管理' }
  }
]

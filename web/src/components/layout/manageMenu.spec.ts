import { describe, it, expect } from 'vitest'
import { matchManageMenuGroup, MANAGE_MENU_GROUPS } from './manageMenu'

describe('manageMenu：菜单数据 + 面包屑分组匹配', () => {
  it('菜单五段：概览 / 内容 / 采集与任务 / 用户 / 系统', () => {
    expect(MANAGE_MENU_GROUPS.map((g) => g.title)).toEqual(['概览', '内容', '采集与任务', '用户', '系统'])
  })

  it('2026-12-18 菜单调整：用户相关的 3 项单独成「用户」组，不再混在「系统」组', () => {
    const user = MANAGE_MENU_GROUPS.find((g) => g.title === '用户')!
    expect(user.items.map((i) => i.label)).toEqual(['用户管理', '注册审核', '在线会话'])
    const sys = MANAGE_MENU_GROUPS.find((g) => g.title === '系统')!
    expect(sys.items.map((i) => i.label)).toEqual(['系统设置', 'APK 版本', '文件上传', '文件库', '组件样式'])
    expect(matchManageMenuGroup('/manage/user')).toBe('用户')
    expect(matchManageMenuGroup('/manage/register/applies')).toBe('用户')
    expect(matchManageMenuGroup('/manage/system/sessions')).toBe('用户')
  })

  it('采集任务页已删：菜单不再有「采集任务」项（旧地址 /manage/collect/jobs 只留重定向到任务中心）', () => {
    const hrefs = MANAGE_MENU_GROUPS.flatMap((g) => g.items.map((it) => it.path))
    expect(hrefs).not.toContain('/manage/collect/jobs')
  })

  it('精确命中的路由返回所属分组', () => {
    expect(matchManageMenuGroup('/manage/index')).toBe('概览')
    expect(matchManageMenuGroup('/manage/film')).toBe('内容')
    expect(matchManageMenuGroup('/manage/system/site')).toBe('系统')
    expect(matchManageMenuGroup('/manage/ui')).toBe('系统')
  })

  it('未挂菜单的子页取最长前缀分组（/manage/film/detail → 内容）', () => {
    expect(matchManageMenuGroup('/manage/film/detail')).toBe('内容')
    // 末尾斜杠不影响
    expect(matchManageMenuGroup('/manage/film/')).toBe('内容')
  })

  it('2026-12-18 菜单调整：直播源/域名替换/集名归一归「采集与任务」；失败列表不在菜单但面包屑仍归该组', () => {
    expect(matchManageMenuGroup('/manage/live')).toBe('采集与任务')
    expect(matchManageMenuGroup('/manage/system/domain-replace')).toBe('采集与任务')
    expect(matchManageMenuGroup('/manage/epid')).toBe('采集与任务')
    expect(matchManageMenuGroup('/manage/collect/failures')).toBe('采集与任务')
    const hrefs = MANAGE_MENU_GROUPS.flatMap((g) => g.items.map((it) => it.path))
    expect(hrefs).not.toContain('/manage/collect/failures')
    // 直播源紧跟采集源
    const grab = MANAGE_MENU_GROUPS.find((g) => g.title === '采集与任务')!
    expect(grab.items[0].path).toBe('/manage/collect')
    expect(grab.items[1].path).toBe('/manage/live')
  })

  it('不在菜单里的路径返回 null', () => {
    expect(matchManageMenuGroup('/manage/nope')).toBeNull()
    expect(matchManageMenuGroup('/other')).toBeNull()
  })
})

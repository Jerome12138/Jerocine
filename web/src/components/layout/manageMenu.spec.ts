import { describe, it, expect } from 'vitest'
import { matchManageMenuGroup, MANAGE_MENU_GROUPS } from './manageMenu'

describe('manageMenu：菜单数据 + 面包屑分组匹配', () => {
  it('菜单四段：概览 / 内容 / 采集与任务 / 系统', () => {
    expect(MANAGE_MENU_GROUPS.map((g) => g.title)).toEqual(['概览', '内容', '采集与任务', '系统'])
  })

  it('精确命中的路由返回所属分组', () => {
    expect(matchManageMenuGroup('/manage/index')).toBe('概览')
    expect(matchManageMenuGroup('/manage/film')).toBe('内容')
    expect(matchManageMenuGroup('/manage/collect/jobs')).toBe('采集与任务')
    expect(matchManageMenuGroup('/manage/system/site')).toBe('系统')
    expect(matchManageMenuGroup('/manage/ui')).toBe('系统')
  })

  it('未挂菜单的子页取最长前缀分组（/manage/film/detail → 内容）', () => {
    expect(matchManageMenuGroup('/manage/film/detail')).toBe('内容')
    // 末尾斜杠不影响
    expect(matchManageMenuGroup('/manage/film/')).toBe('内容')
  })

  it('2026-12-18 菜单调整：直播源/域名替换/集身份归「采集与任务」；失败列表不在菜单但面包屑仍归该组', () => {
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

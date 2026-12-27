import { describe, expect, it } from 'vitest'
import { apkFileName, apkFileBase, resolveApkLink } from './appVersionLink'

/**
 * 管理端 APK 下载链接口径（2026-12-27）。
 *
 * 锁住：列表/表单里点到的链接必须是**真能下载的绝对地址**，且域名跟站点配置走（不许写死），
 * 服务端已经绝对化的地址不能再被拼错（比如把 https URL 又拼一次域名）。
 */
describe('APK 下载链接', () => {
  it('站点域名没带协议时按 https 补（与服务端 absolutizeAPK 同口径）', () => {
    expect(apkFileBase('web.example.com', 'http://localhost:3600')).toBe('https://web.example.com')
    expect(apkFileBase('https://web.example.com/', 'http://localhost:3600')).toBe('https://web.example.com')
  })

  it('站点域名没配就退回当前 origin（不硬编码域名）', () => {
    expect(apkFileBase('', 'http://localhost:3600')).toBe('http://localhost:3600')
    expect(apkFileBase(undefined, 'http://localhost:3600/')).toBe('http://localhost:3600')
  })

  it('根相对路径补站点域名，已是绝对地址原样返回', () => {
    const base = apkFileBase('web.example.com', 'http://localhost:3600')
    expect(resolveApkLink('/filestore/apk/Jerocine-1.2.0.apk', base)).toBe(
      'https://web.example.com/filestore/apk/Jerocine-1.2.0.apk'
    )
    expect(resolveApkLink('https://cdn.example.com/apk/a.apk', base)).toBe('https://cdn.example.com/apk/a.apk')
    expect(resolveApkLink('//cdn.example.com/apk/a.apk', base)).toBe('https://cdn.example.com/apk/a.apk')
  })

  it('裸 key 兜底拼基址；空值返回空串（页面上显示「缺失」）', () => {
    const base = apkFileBase('web.example.com', 'http://localhost:3600')
    expect(resolveApkLink('apk/a.apk', base)).toBe('https://web.example.com/apk/a.apk')
    expect(resolveApkLink('   ', base)).toBe('')
    expect(resolveApkLink(null, base)).toBe('')
  })

  it('取文件名：去 query/hash 并解码；取不到用默认名', () => {
    expect(apkFileName('https://web.example.com/filestore/apk/Jerocine-1.2.0.apk?v=1')).toBe('Jerocine-1.2.0.apk')
    expect(apkFileName('https://web.example.com/filestore/apk/%E6%B5%8B%E8%AF%95.apk')).toBe('测试.apk')
    expect(apkFileName('')).toBe('Jerocine.apk')
  })
})
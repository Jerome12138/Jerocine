/**
 * 统一的「派发原生(APK)播放器」入口。
 *
 * 背景: 进入原生播放有 3 条路径(详情页直跳 gotoPlay / 路由守卫快捷路径 /play 拦截 /
 * PlayView 兜底), 早期各自构建 playPlaylist 入参 + 建历史 record, 极易漏字段
 * (曾漏 record 致进度不写历史)。
 *
 * 收敛到这一个函数后, 三处只调它, 改/加字段改一处即全覆盖, 不会再漏。
 *
 * 职责: 映射 sources(原始 m3u8) → 建/更新历史 record(否则 native 周期 playerProgress
 * 回传时 updateProgress 因无 record 而 no-op) → 取按片跳过设置 → playPlaylist。
 *
 * @returns 是否成功派发(无可播放集时 false, 调用方据此回退 web 路由)。
 */
import type { FilmDetail } from '@/types/film'
import { jerocine } from '@/utils/jerocineNative'
import { useSkipSettings } from '@/composables/useSkipSettings'
import { useHistoryStore } from '@/stores/history'

/** 自动连播开关的本地持久化键 ('1'=开 '0'=关). PlayView 开关与原生派发共用 */
export const AUTO_PLAY_NEXT_KEY = 'jerocine:autoPlayNext'

/** 读自动连播开关(默认开). 原生派发时透传给 APK 的 outroWatcher */
export function readAutoPlayNext(): boolean {
  try {
    return localStorage.getItem(AUTO_PLAY_NEXT_KEY) !== '0'
  } catch {
    return true
  }
}

export function dispatchNativePlaylist(
  detail: FilmDetail,
  sourceId: string,
  episodeIndex: number,
  resumeSec = 0
): boolean {  const sources = detail.sources ?? []
  const src = sources.find((s) => s.id === sourceId) ?? sources[0]
  if (!src) return false
  const mapped = sources.map((s) => ({
    id: s.id,
    name: s.name,
    episodes: (s.episodes ?? []).map((e) => ({
      url: e.link,
      title: `${detail.name} · ${e.episode ?? ''}`.trim(),
      // F1（2026-11-11 评审）：`title` 是「片名 · 集名」**展示用**拼接串，不能当身份解析基准
      //（片名会被当成栏目名 ⇒ 产错 epid ✗）⇒ 显式带上**裸集名**。
      // U6-c（2026-11-11 拍板）：端侧**已不再用它算 epid**（只读服务端 `epid`）⇒ 该字段现仅作排查/测试用途。
      rawTitle: e.episode ?? '',
      // P1-1b / U3-android：服务端派生表下发的 epid（空串 = 未派生 ⇒ 原生侧回退现算）
      epid: e.epid ?? ''
    }))
  }))
  if (!mapped.some((s) => s.episodes.length > 0)) return false

  const id = String(detail.mid)
  // 历史: 建/更新一条 record。否则从收藏/外链等入口进入, native 回传 playerProgress 时
  // historyStore.updateProgress 因"无已有 record"直接 no-op, 进度/续播都丢。
  try {
    const epLabel = src.episodes?.[episodeIndex]?.episode ?? String(episodeIndex + 1)
    useHistoryStore().record({
      id,
      name: detail.name,
      link:
        `/play?id=${id}&source=${src.id}&episode=${episodeIndex}` +
        (resumeSec > 0 ? `&currentTime=${Math.floor(resumeSec)}` : ''),
      episode: epLabel,
      picture: detail.cover,
      source: src.id,
      episodeIndex,
      // F2（2026-11-11 评审）：`record()` 是**整条替换** ⇒ 不带 epid 会把刚写入的身份抹掉 ✗
      //（该路径此前 P0-3b 失效）。这里带上当前集的 epid（服务端派生表下发；空串 = 未派生 ⇒ 不覆盖）。
      epid: src.episodes?.[episodeIndex]?.epid ?? '',
      currentTime: resumeSec > 0 ? Math.floor(resumeSec) : 0,
      pid: detail.pid,
      cid: detail.cid,
      // 影片自身更新状态(HD / 更新至 N 集): 供首页"继续观看"卡左下角像普通影片卡一样展示
      remarks: detail.remarks
    })
  } catch {
    /* 历史建条失败不阻断播放 */
  }

  // 跳片配置必须**按分类**取（2026-12-11 用户要求「全局开关只对剧集生效」）。
  // 这里原先用 `get(id)`（旧 API，无分类）⇒ 原生端电影/综艺/动漫也会默认跳片头，
  // 与 web 播放器（走 effectiveFor）行为不一致。
  //
  // 另：端侧只认秒数（`skipIntroSec`/`skipOutroSec`，契约见 jerocineNative.ts），
  // 没有 enabled 字段 —— 所以「不跳」必须用 **0/0** 表达。只传秒数不做 enabled 判断
  // 会让 `enabled:false` 的配置照样跳（这是本次审查发现的第二处）。
  const skipCfg = useSkipSettings().getFor(id, detail.cName ?? '')
  const skip = skipCfg.enabled
    ? { intro: skipCfg.intro, outro: skipCfg.outro }
    : { intro: 0, outro: 0 }
  jerocine.playPlaylist({
    sources: mapped,
    currentSourceId: src.id,
    startIndex: episodeIndex,
    resumeAtSec: resumeSec,
    skipIntroSec: skip.intro,
    skipOutroSec: skip.outro,
    autoNext: readAutoPlayNext(),
    filmId: id,
    filmName: detail.name
  })
  return true
}

/**
 * 为「线路测速」在各源里挑出**当前正在播的那一集**。
 *
 * 为什么需要它（2026-12-11 用户反馈）：线路快慢是分片级的，不同集的 CDN 节点/切片
 * 可能完全不同。而各源的集数与起始位置并不一致 —— 同一个下标 5，在 A 源是第 6 集、
 * 在 B 源可能是第 3 集，直接按下标取会让「最快线路」的排名失真（测的根本不是同一集）。
 *
 * 可靠依据是 epid：服务端已按「跨源同集」口径下发相同 epid。
 * 匹配不上（该源没有 epid / 派生缺口）时退回同下标，保证仍能测到东西。
 */

export interface MeasurableEpisode {
  epid?: string
  link: string
}

export function pickEpisodeForMeasure<T extends MeasurableEpisode>(
  episodes: readonly T[],
  index: number,
  epid: string
): T | undefined {
  if (!episodes.length) return undefined
  if (epid) {
    const hit = episodes.find((e) => e.epid === epid)
    if (hit) return hit
  }
  return episodes[index] ?? episodes[0]
}
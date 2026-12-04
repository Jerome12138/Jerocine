package cache

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"fmt"
	"strconv"
	"time"
)

// Redis key 命名: v1:{域}:{标识}。详情/卡片去 cid(mid 全局唯一)。
// 缓存键(db0)与协调态键(db1)分库, 见 platform/db。

// ---- db0 缓存键 ----
func KeyMovieDetail(mid int64) string { return fmt.Sprintf("v1:movie:detail:%d", mid) }
func KeyMovieBasic(mid int64) string  { return fmt.Sprintf("v1:movie:basic:%d", mid) }
func KeyMovieCard(mid int64) string   { return fmt.Sprintf("v1:movie:card:%d", mid) }
func KeyClassify(pid int64) string    { return fmt.Sprintf("v1:classify:%d", pid) }
func KeyRelate(mid int64) string      { return fmt.Sprintf("v1:relate:%d", mid) }
func KeyTagOpts(pid int64) string     { return fmt.Sprintf("v1:tagopts:%d", pid) }

const (
	KeyCatTree    = "v1:cat:tree"
	KeyHomeAgg    = "v1:home:agg"
	KeyCfgSite    = "v1:cfg:site"
	KeyCfgVersion = "v1:cfg:version"
	KeyCfgSources = "v1:cfg:sources"
	KeyBanners    = "v1:cfg:banners"
)

// EpKeyOf 由复合串（episodeId/seasonId 等用户可控长串）派生缓存键片段：
// sha1 前 8 字节 hex（16 字符）—— 防不合法输入制造无界键（8.5/8.6 约定）。
func EpKeyOf(episodeID string) string {
	h := sha1.Sum([]byte(episodeID))
	return hex.EncodeToString(h[:8])
}

// KeyLiveHealth 单频道探源健康缓存（DB0）。value = JSON{alive,cors,at}，TTL 由 service 定。
// srcKey/urlKey 均为 EpKeyOf 哈希（url 是用户可控长串，同 8.5/8.6 约定不得直拼键）。
func KeyLiveHealth(srcKey, urlKey string) string {
	return fmt.Sprintf("v1:live:health:%s:%s", srcKey, urlKey)
}

// ---- 聚合弹幕（dandanplay v2 兼容，按标题匹配；DB0，正 7d/负 2h 由 service 定） ----

// KeyDanmuDdAnime 关键词搜索结果缓存键（kwKey = EpKeyOf(归一化关键词)）。
func KeyDanmuDdAnime(kwKey string) string { return fmt.Sprintf("v1:danmu:dd:anime:%s", kwKey) }

// KeyDanmuDdEps 作品分集列表缓存键。
func KeyDanmuDdEps(animeID int64) string { return fmt.Sprintf("v1:danmu:dd:eps:%d", animeID) }

// KeyDanmuDdCmt 整集弹幕内容缓存键（episodeId 为聚合服务数值 id）。
func KeyDanmuDdCmt(episodeID int64) string { return fmt.Sprintf("v1:danmu:dd:cmt:%d", episodeID) }

// ---- 直播源频道解析（DB0） ----

// KeyLiveChannels 直播源频道解析缓存键（urlKey = EpKeyOf(源 url)，源地址变更即自然换键）。
func KeyLiveChannels(sourceID int64, urlKey string) string {
	return fmt.Sprintf("v1:live:ch:%d:%s", sourceID, urlKey)
}

// KeyLiveChannelsRaw 管理端「原始解析结果」缓存键（DB0）。urlKey = EpKeyOf(源 url)。
//
// 与 KeyLiveChannels 缓存的东西**不同**：那个是叠加覆盖层之后的公开视图
// （隐藏频道已被抹掉），这个是不含覆盖层的解析结果 —— 后台视图必须能看到隐藏项，
// 所以两者不能共用一份缓存。
//
// 「raw:」段是刻意留在 liveChanPatFmt = "v1:live:ch:%d:*" 前缀下的：既有 3 个失效点
// （UpdateLiveSource / DeleteLiveSource / invalidateChannelCache）用 SCAN pattern 一次
// 清掉该源全部频道缓存，本键**零改动**即被覆盖，不会出现「公开端已是新值、后台还是旧解析」。
// 反过来说，也别把它挪出该前缀 —— 那会让 3 个失效点各自漏一个键。
func KeyLiveChannelsRaw(sourceID int64, urlKey string) string {
	return fmt.Sprintf("v1:live:ch:%d:raw:%s", sourceID, urlKey)
}

// KeyLiveEPG 直播源节目单缓存键（DB0）。urlKey = EpKeyOf(epg 地址)，地址变更即自然换键。
func KeyLiveEPG(sourceID int64, urlKey string) string {
	return fmt.Sprintf("v1:live:epg:%d:%s", sourceID, urlKey)
}

// 失效用的 pattern(SCAN, 不用 KEYS)。
const (
	PatMovie    = "v1:movie:*"
	PatClassify = "v1:classify:*"
	PatRelate   = "v1:relate:*"
	PatTagOpts  = "v1:tagopts:*"
)

// ---- db1 协调态键 ----
func KeyLockSF(key string) string      { return "v1:lock:sf:" + key }
func KeyLockCron(taskId string) string { return "v1:lock:cron:" + taskId }

// KeyLockCronTask 采集定时任务的**任务级单飞锁**键（RunCronTask 抢它，一个 cron_task 同时只跑一轮）。
// 抽成函数是为了让"抢锁"和"探测是否在跑"共用同一份键拼法（此前拼在 spider_service 里，
// 任务中心要探测运行时容易拼错/漂移）。
func KeyLockCronTask(id int64) string {
	return KeyLockCron("task:" + strconv.FormatInt(id, 10))
}
func KeyRate(scope, ip string) string    { return fmt.Sprintf("v1:rl:%s:%s", scope, ip) }
func KeyJob(sourceId string) string      { return "v1:job:" + sourceId }
func KeyToken(userId int64) string       { return fmt.Sprintf("v1:token:%d", userId) }
func KeySpiderTemp(siteId string) string { return "v1:spider:temp:" + siteId }

// ---- 注册 / 邮件验证码(协调态, 见 cache/regcode.go) ----
// kind 区分邮件类别, 避免"申请验证码"占掉同邮箱 1 分钟窗口把"激活邮件"挡在门外(审批常紧随申请之后)。
func KeyRegCode(purpose, email string) string { return "v1:regcode:" + purpose + ":" + email }
func KeyRegTry(email string) string           { return "v1:regtry:" + email }                      // 连续校验失败计数(锁 10min)
func KeyRegSendMin(kind, email string) string { return "v1:regsend:min:" + kind + ":" + email }    // 1 分钟 1 封窗口(NX)
func KeyRegSendDay(kind, email string) string { return "v1:regsend:day:" + kind + ":" + email }    // 邮箱日配额计数
func KeyMailQuota(day string) string          { return "v1:mailquota:" + day }                     // 全局日配额计数(YYYYMMDD)
func KeyActivate(token string) string         { return "v1:activate:" + token }                    // 激活 token → apply_id (P2)
func KeyActivateID(applyID int64) string      { return fmt.Sprintf("v1:activate:id:%d", applyID) } // 反向: apply_id → 当前 token(重发作废旧)
func KeyReset(token string) string            { return "v1:reset:" + token }                       // 重置密码 token → user_id (P3)
func KeyResetID(userID int64) string          { return fmt.Sprintf("v1:reset:id:%d", userID) }     // 反向: user_id → 当前 token(重新申请作废旧)

// ---- 登录会话元数据(协调态, 见 cache/session.go) ----
// KeySession 会话 id(sha256 前 16 字节 hex) → HASH{uid,uname,ip,ua,loginAt,token};
// 键名不含原始凭据。KeySessionIdx 按最近活跃排序, 供后台会话列表。
func KeySession(id string) string { return "v1:sess:" + id }

const KeySessionIdx = "v1:sess:idx"

const KeyLockSyncPic = "v1:lock:sync:pic"

// ---- 榜单热度刷新(协调态, 见 service/hot_service.go) ----

// KeyLockHotRun 刷新互斥锁: 每日调度与后台手动触发不能同时打豆瓣(限流红线)。
const KeyLockHotRun = "v1:lock:hot:run"

// KeyLockHotDaily 每日一次的成功标记(按本地日期): 抢到即说明今天还没成功跑过。
// TTL 25h(>24h)覆盖跨天, 重启/多副本也不会当天重复拉榜单。
func KeyLockHotDaily(date string) string { return "v1:lock:hot:daily:" + date }

// LiveHealthGetAll 批量读频道探源健康（key 顺序与返回顺序一致; miss 位返回 nil）。
func LiveHealthGetAll(ctx context.Context, srcKey string, urlKeys []string) ([]string, error) {
	if cacheRdb == nil || len(urlKeys) == 0 {
		return make([]string, len(urlKeys)), nil
	}
	keys := make([]string, len(urlKeys))
	for i, u := range urlKeys {
		keys[i] = KeyLiveHealth(srcKey, u)
	}
	vals, err := cacheRdb.MGet(ctx, keys...).Result()
	if err != nil {
		return nil, err
	}
	out := make([]string, len(vals))
	for i, v := range vals {
		if str, ok := v.(string); ok {
			out[i] = str
		}
	}
	return out, nil
}

// LiveHealthSet 写单频道探源健康（JSON 由调用方序列化）。
func LiveHealthSet(ctx context.Context, srcKey, urlKey, value string, ttl time.Duration) error {
	if cacheRdb == nil {
		return nil
	}
	return cacheRdb.Set(ctx, KeyLiveHealth(srcKey, urlKey), value, ttl).Err()
}

// KeyLiveMiguFail 咪咕频道树「最近一次刷新失败」标记（DB0，短 TTL）。
//
// 为什么需要它：频道树一次刷新是 9 次上游请求（根 + 8 分类）。上游抖动时若每个
// 请求都同步回源，压力是「请求数 × 9」，异常监控只是**观测**到了，并没有**缓解**。
// 失败后写一个 60s 标记，期间的请求直接回落旧值（或空），把压力压回 0。
func KeyLiveMiguFail(vomsID string) string {
	return fmt.Sprintf("v1:live:migu:fail:%s", EpKeyOf(vomsID))
}

// KeyLiveMiguTree 咪咕频道树缓存键（DB0）。
// vomsId 是上游给的非用户可控串，但仍按约定哈希后再拼键（与 EpKeyOf 同口径）。
func KeyLiveMiguTree(vomsID string) string {
	return fmt.Sprintf("v1:live:migu:tree:%s", EpKeyOf(vomsID))
}

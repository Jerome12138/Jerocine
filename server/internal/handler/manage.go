package handler

import (
	"context"
	"crypto/subtle"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/gin-gonic/gin"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/dto"
	"server/internal/platform/mask"
	"server/internal/service"
)

// ---- 仪表盘 / 站点配置 ----

func (h *Handlers) Dashboard(c *gin.Context) {
	d, err := h.Manage.Dashboard(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	d.PendingFails = h.Spider.PendingFailureCount(c.Request.Context())
	dto.OK(c, d)
}

// dashboardTrendsResp 仪表盘「按天趋势 / sparkline / delta」数据源（2026-12-19）。
type dashboardTrendsResp struct {
	Days     int                   `json:"days"`
	NewFilms []repository.DayCount `json:"newFilms"` // 每日新增影片
	PV       []repository.DayCount `json:"pv"`       // 每日 PV（埋点 pv 事件）
	Errors   []repository.DayCount `json:"errors"`   // 每日异常事件数
}

// DashboardTrends GET /manage/dashboard/trends?days=7
// 仪表盘「近 N 天访问趋势」柱状图 + 统计卡 sparkline / 环比 delta 的数据源（缺日已在 service 补 0）。
func (h *Handlers) DashboardTrends(c *gin.Context) {
	days := queryInt(c, "days", 7)
	if days < 1 {
		days = 1
	}
	if days > 30 {
		days = 30
	}
	ctx := c.Request.Context()
	newFilms, err := h.Manage.DailyNewFilms(ctx, days)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	pv, err := h.Telemetry.DailyPV(ctx, days)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	errs, err := h.Telemetry.DailyErrors(ctx, days)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, dashboardTrendsResp{Days: days, NewFilms: newFilms, PV: pv, Errors: errs})
}

// siteConfigResp 站点配置响应: 基础字段 + TMDB key 状态(只出掩码, 明文永不离开服务端)。
type siteConfigResp struct {
	entity.SiteConfig
	TmdbKeyMasked string `json:"tmdbKeyMasked"` // 已配置时的掩码, 如 0c06…676b; 未配置为空串
	TmdbKeySet    bool   `json:"tmdbKeySet"`
}

func (h *Handlers) GetSiteConfig(c *gin.Context) {
	cfg, err := h.Manage.GetSite(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, siteConfigResp{
		SiteConfig:    *cfg,
		TmdbKeyMasked: mask.Middle(cfg.TmdbAPIKey),
		TmdbKeySet:    cfg.TmdbAPIKey != "",
	})
}

func (h *Handlers) SaveSiteConfig(c *gin.Context) {
	var cfg entity.SiteConfig
	if err := c.ShouldBindJSON(&cfg); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SaveSite(c.Request.Context(), &cfg); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, cfg)
}

// tmdbKeyReq POST /manage/tmdb-key 请求体。
type tmdbKeyReq struct {
	Key string `json:"key"`
}

// SetTMDBKey POST /manage/tmdb-key: 保存(验真)+热生效。
func (h *Handlers) SetTMDBKey(c *gin.Context) {
	var req tmdbKeyReq
	if err := c.ShouldBindJSON(&req); err != nil || strings.TrimSpace(req.Key) == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SetTMDBKey(c.Request.Context(), req.Key); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"saved": true})
}

// ClearTMDBKey DELETE /manage/tmdb-key: 清除凭据, 横图回填随下一轮停摆。
func (h *Handlers) ClearTMDBKey(c *gin.Context) {
	if err := h.Manage.ClearTMDBKey(c.Request.Context()); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"cleared": true})
}

// ---- 弹幕服务后台配置 ----

// ---- 直播源管理（/manage/live-sources） ----

// ListLiveSources GET /manage/live-sources — 全量直播源（含停用），带节目单来源三态。
func (h *Handlers) ListLiveSources(c *gin.Context) {
	list, err := h.Live.ListLiveSources(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	if list == nil {
		list = []service.LiveSourceManageView{}
	}
	c.JSON(http.StatusOK, gin.H{"sources": list})
}

// CreateLiveSource POST /manage/live-sources {name,url,remark,sort,state}
func (h *Handlers) CreateLiveSource(c *gin.Context) {
	var req service.LiveSourceInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	src, err := h.Live.CreateLiveSource(c.Request.Context(), req)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, src, nil)
}

// UpdateLiveSource PUT /manage/live-sources/:id {name,url,remark,sort,state} — 整体覆盖。
func (h *Handlers) UpdateLiveSource(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	var req service.LiveSourceInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	respond(c, nil, h.Live.UpdateLiveSource(c.Request.Context(), id, req))
}

// ReorderLiveSources POST /manage/live-sources/reorder {ids:[3,1,2]} — 按数组顺序重写 sort。
//
// 用 POST + 固定子路径：gin 不允许 PUT /live-sources/:id 与 PUT /live-sources/sort 共存
// （静态段与通配符同位置冲突，启动即 panic）。
// 只写 sort 列：广播到整体覆盖接口会要求调用方攒齐全字段，漏 kind 就把咪咕源写成 m3u。
func (h *Handlers) ReorderLiveSources(c *gin.Context) {
	var req struct {
		IDs []int64 `json:"ids"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	respond(c, nil, h.Live.ReorderLiveSources(c.Request.Context(), req.IDs))
}

// DeleteLiveSource DELETE /manage/live-sources/:id — 删除并清该源频道缓存。
func (h *Handlers) DeleteLiveSource(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	respond(c, nil, h.Live.DeleteLiveSource(c.Request.Context(), id))
}

// ResetLiveSourceHealth POST /manage/live-sources/:id/health/reset
// 管理端"恢复"：清空该直播源的失败计数与停用期（审查 I2）。
func (h *Handlers) ResetLiveSourceHealth(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	respond(c, nil, h.Live.ResetSourceHealth(c.Request.Context(), id))
}

// ReportLiveChannelHealth POST /manage/live-sources/:id/health
// 端侧探测结果上报（落地 Redis 健康缓存；每频道只保留最新一条）。
func (h *Handlers) ReportLiveChannelHealth(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	var req service.LiveHealthReportInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "invalid body")
		return
	}
	n, err := h.Live.ReportChannelHealth(c.Request.Context(), id, req)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, gin.H{"updated": n}, nil)
}

// ---- 直播频道管理（/manage/live-channels） ----

// ListLiveChannelsManage GET /manage/live-channels?sourceId= — 解析频道+覆盖层合并（含隐藏项）。
func (h *Handlers) ListLiveChannelsManage(c *gin.Context) {
	id, err := strconv.ParseInt(c.Query("sourceId"), 10, 64)
	if err != nil || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "invalid sourceId")
		return
	}
	resp, err := h.Live.ListChannelsManage(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// UpsertLiveChannel PUT /manage/live-channels {sourceId,url,name,groupName,hidden,displayName}
// — 频道覆盖层写入（解析频道隐藏/改名; 自定义频道增改）。
func (h *Handlers) UpsertLiveChannel(c *gin.Context) {
	var req service.LiveChannelInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "invalid body")
		return
	}
	if err := h.Live.UpsertChannelState(c.Request.Context(), req); err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, nil, nil)
}

// DeleteLiveChannel DELETE /manage/live-channels?sourceId=&url= — 自定义物理删/解析置 hidden。
// SetLiveChannelsHidden POST /manage/live-channels/hide-batch {sourceId, urls, hidden}
func (h *Handlers) SetLiveChannelsHidden(c *gin.Context) {
	var req service.LiveChannelBatchInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "invalid body")
		return
	}
	n, err := h.Live.SetChannelsHidden(c.Request.Context(), req)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, gin.H{"affected": n}, nil)
}

// RefreshLiveSourceChannels POST /manage/live-sources/:id/refresh
func (h *Handlers) RefreshLiveSourceChannels(c *gin.Context) {
	id, err := strconv.ParseInt(c.Param("id"), 10, 64)
	if err != nil || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	res, err := h.Live.RefreshSourceChannels(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, res, nil)
}

func (h *Handlers) DeleteLiveChannel(c *gin.Context) {
	id, err := strconv.ParseInt(c.Query("sourceId"), 10, 64)
	if err != nil || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "invalid sourceId")
		return
	}
	url := strings.TrimSpace(c.Query("url"))
	if url == "" {
		dto.Error(c, http.StatusBadRequest, "missing url")
		return
	}
	if err := h.Live.DeleteChannel(c.Request.Context(), id, url); err != nil {
		dto.Fail(c, err)
		return
	}
	respond(c, nil, nil)
}

// GetLiveNav GET /manage/live-nav — 直播顶栏入口开关。
func (h *Handlers) GetLiveNav(c *gin.Context) {
	on, err := h.Manage.GetLiveNav(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"liveNavEnabled": on})
}

// SaveLiveNav PUT /manage/live-nav {liveNavEnabled} — 保存后失效配置缓存, 公开 /config/site 即时生效。
func (h *Handlers) SaveLiveNav(c *gin.Context) {
	var req struct {
		LiveNavEnabled bool `json:"liveNavEnabled"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SaveLiveNav(c.Request.Context(), req.LiveNavEnabled); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"liveNavEnabled": req.LiveNavEnabled})
}

// GetDanmuConfig GET /manage/danmu-config — 弹幕总开关。
func (h *Handlers) GetDanmuConfig(c *gin.Context) {
	v, err := h.Manage.GetDanmuConfig(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, v)
}

// SaveDanmuConfig PUT /manage/danmu-config {enabled} — 保存后清配置缓存, 弹幕开关最长 30s 生效。
func (h *Handlers) SaveDanmuConfig(c *gin.Context) {
	var req service.DanmuConfigInput
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SaveDanmuConfig(c.Request.Context(), req); err != nil {
		dto.Fail(c, err)
		return
	}
	v, err := h.Manage.GetDanmuConfig(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, v)
}

// ---- 采集源 ----

func (h *Handlers) ListSources(c *gin.Context) {
	list, err := h.Manage.ListSources(c.Request.Context())
	respond(c, list, err)
}

func (h *Handlers) GetSource(c *gin.Context) {
	src, err := h.Manage.GetSource(c.Request.Context(), c.Param("id"))
	respond(c, src, err)
}

func (h *Handlers) UpsertSource(c *gin.Context) {
	var s entity.CollectSource
	if err := c.ShouldBindJSON(&s); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.UpsertSource(c.Request.Context(), &s); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, s)
}

func (h *Handlers) DeleteSource(c *gin.Context) {
	if err := h.Manage.DeleteSource(c.Request.Context(), c.Param("id")); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

func (h *Handlers) TestSource(c *gin.Context) {
	res, err := h.Manage.TestSource(c.Request.Context(), c.Param("id"))
	respond(c, res, err)
}

// SourceSampleM3u8 GET /manage/collect-sources/:id/sample-m3u8 端侧播放测速的样本输入。
func (h *Handlers) SourceSampleM3u8(c *gin.Context) {
	sample, err := h.Manage.SampleM3u8For(c.Request.Context(), c.Param("id"))
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"sampleM3u8": sample})
}

// RecordPlayLatency POST /manage/collect-sources/:id/play-latency 浏览器端播放测速结果回传落库。
func (h *Handlers) RecordPlayLatency(c *gin.Context) {
	var body struct {
		Ms int64 `json:"ms"`
	}
	if err := c.ShouldBindJSON(&body); err != nil || body.Ms < 0 || body.Ms > 600_000 {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.RecordPlayLatency(c.Request.Context(), c.Param("id"), body.Ms); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

func (h *Handlers) TestAllSources(c *gin.Context) {
	res, err := h.Manage.TestAllSources(c.Request.Context())
	respond(c, res, err)
}

func (h *Handlers) ListSourceHealth(c *gin.Context) {
	res, err := h.Manage.ListHealth(c.Request.Context())
	respond(c, res, err)
}

// ---- cron 任务 ----

// cronTaskResp 定时任务响应: 原字段 + 最近一次运行信息(任务台账回填)。
// 定时任务页据此展示"上次运行时间/状态/失败原因", 不再是无历史的黑盒。
type cronTaskResp struct {
	entity.CronTask
	LastRunAt   int64  `json:"lastRunAt"`
	LastStatus  string `json:"lastStatus"`
	LastError   string `json:"lastError"`
	LastMessage string `json:"lastMessage"`
}

func (h *Handlers) ListCrons(c *gin.Context) {
	list, err := h.Manage.ListCrons(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	ids := make([]int64, 0, len(list))
	for i := range list {
		ids = append(ids, list[i].Id)
	}
	latest := map[int64]entity.TaskRun{}
	if h.Tasks != nil && len(ids) > 0 {
		if m, e := h.Tasks.LatestByCron(c.Request.Context(), ids); e == nil {
			latest = m
		}
	}
	out := make([]cronTaskResp, 0, len(list))
	for _, t := range list {
		r := cronTaskResp{CronTask: t}
		if lr, ok := latest[t.Id]; ok {
			r.LastRunAt, r.LastStatus, r.LastError, r.LastMessage = lr.StartedAt, lr.Status, lr.Error, lr.Message
		}
		out = append(out, r)
	}
	dto.OK(c, out)
}

func (h *Handlers) UpsertCron(c *gin.Context) {
	var t entity.CronTask
	if err := c.ShouldBindJSON(&t); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.UpsertCron(c.Request.Context(), &t); err != nil {
		dto.Fail(c, err)
		return
	}
	h.Spider.ReloadCron(c.Request.Context()) // 即时生效
	dto.OK(c, t)
}

func (h *Handlers) DeleteCron(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	if err := h.Manage.DeleteCron(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	h.Spider.ReloadCron(c.Request.Context())
	dto.NoContent(c)
}

// CronRun POST /manage/cron-tasks/:id/run 手动立即执行一次定时任务(不改变调度表)。
func (h *Handlers) CronRun(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	if err := h.Spider.TriggerCron(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"accepted": true})
}

// ---- 分类 ----

func (h *Handlers) ListCategories(c *gin.Context) {
	list, err := h.Manage.ListCategories(c.Request.Context())
	respond(c, list, err)
}

func (h *Handlers) UpsertCategory(c *gin.Context) {
	var cat entity.Category
	if err := c.ShouldBindJSON(&cat); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.UpsertCategory(c.Request.Context(), &cat); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, cat)
}

func (h *Handlers) DeleteCategory(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	if err := h.Manage.DeleteCategory(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

// ---- 文件 / 版本(含上传) ----

func (h *Handlers) ListFiles(c *gin.Context) {
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	list, total, err := h.Manage.ListFiles(c.Request.Context(), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	np := page.Normalize(39)
	dto.Page(c, list, np.Current, np.Size, total)
}

func (h *Handlers) DeleteFile(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	if err := h.Manage.DeleteFile(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

func (h *Handlers) UploadFile(c *gin.Context) {
	data, name, ok := readUpload(c)
	if !ok {
		return
	}
	f, err := h.Manage.UploadImage(c.Request.Context(), name, data, queryInt64(c, "relevanceId"))
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Created(c, gin.H{"id": f.Id, "link": f.Link, "objectKey": f.ObjectKey})
}

func (h *Handlers) ListVersions(c *gin.Context) {
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	list, total, err := h.Manage.ListVersions(c.Request.Context(), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	np := page.Normalize(20)
	dto.Page(c, list, np.Current, np.Size, total)
}

func (h *Handlers) CreateVersion(c *gin.Context) {
	var v entity.AppVersion
	if err := c.ShouldBindJSON(&v); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.CreateVersion(c.Request.Context(), &v); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Created(c, v)
}

// SetVersionActive PUT /manage/app-versions/:id/active —— 手动 生效 / 失效（2026-12-28）。
//
// 生效：该 (channel + 灰度名单) 组里必须**当前没有生效版本**，否则 409（ErrVersionActiveExists）——
// 要先手动把当前生效的那条设为失效，再让旧版生效；
// 失效：只置 0（允许该组一时间没有生效版本，之后手动挑一条旧的再生效）。
func (h *Handlers) SetVersionActive(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	var req struct {
		Active *bool `json:"active"`
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.Active == nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SetVersionActive(c.Request.Context(), id, *req.Active); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "active": *req.Active})
}

// UpdateVersion PATCH /manage/app-versions/:id —— 目前只支持改「更新说明」。
// 已发布的版本不允许删除（2026-12-28 用户），要改内容只能改说明。
func (h *Handlers) UpdateVersion(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	var req struct {
		Changelog *string `json:"changelog"`
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.Changelog == nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.UpdateVersionChangelog(c.Request.Context(), id, *req.Changelog); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id})
}

func (h *Handlers) UploadApk(c *gin.Context) {
	data, name, ok := readUpload(c)
	if !ok {
		return
	}
	url, md5, err := h.Manage.UploadApk(c.Request.Context(), name, data)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Created(c, gin.H{"url": url, "md5": md5})
}

// ---- 榜单热度 ----

// HotRefresh POST /manage/hot/refresh 手动跑一轮豆瓣榜单刷新。
//
// 与每日 04:00 的自动刷新共用一把锁: 撞车时返 409(而不是排队, 免得后台连点把豆瓣打爆)。
// 响应体是这一轮的观测值(fetched/matched/fellOff/dbIdFilled/scoreFilled/applied/...), 抓取不可信时
// 返回 502 且**不落库** —— 保留上一轮快照。每次触发都会登记一条任务台账(hot_refresh)。
func (h *Handlers) HotRefresh(c *gin.Context) {
	if h.Hot == nil {
		dto.Error(c, http.StatusServiceUnavailable, "hot service unavailable")
		return
	}
	rep, err := h.runHotRefresh(c.Request.Context())
	if err != nil {
		if errors.Is(err, service.ErrHotBusy) {
			dto.Error(c, http.StatusConflict, err.Error())
			return
		}
		c.JSON(http.StatusBadGateway, gin.H{"message": err.Error(), "report": rep})
		return
	}
	dto.OK(c, rep)
}

// runHotRefresh 执行一轮榜单刷新并登记任务台账(手动刷新内联等待用)。
//
// 刷新实测 1-2 分钟, 必须与 HTTP 请求生命周期解耦: 网关默认 60s 读超时会先掐连接,
// 请求 ctx 随之取消, 抓取半路夭折、零落库(2026-10-23 线上事故)。WithoutCancel 保留
// 请求上的取值, 只剥离取消信号, 另加 10min 硬上限防悬挂 —— 客户端断开只影响响应送达,
// 服务端照常跑完落库, 结果看任务台账。
func (h *Handlers) runHotRefresh(ctx context.Context) (service.HotRefreshReport, error) {
	runId := h.Tasks.Start(entity.TaskRunKindManual, entity.TaskRunHotRefresh, 0, "", "榜单热度刷新", 0)
	return h.execHotRefresh(ctx, runId)
}

// execHotRefresh 跑一轮刷新并把结果写回台账行(runId 须已登记)。同步执行。
func (h *Handlers) execHotRefresh(ctx context.Context, runId int64) (service.HotRefreshReport, error) {
	ctx = context.WithoutCancel(ctx)
	var cancel context.CancelFunc
	ctx, cancel = context.WithTimeout(ctx, 10*time.Minute)
	defer cancel()
	rep, err := h.Hot.Refresh(ctx)
	if err != nil {
		status := entity.TaskRunFailed
		if errors.Is(err, service.ErrHotBusy) {
			status = entity.TaskRunCanceled // 上一轮未结束, 本轮未执行
		}
		h.Tasks.Finish(runId, status, 0, 0, 0, "", err.Error())
		return rep, err
	}
	msg := fmt.Sprintf("抓取 %d 条, 匹配 %d 部, 应用 %d 行, 耗时 %dms",
		rep.Fetched, rep.Matched, rep.Applied, rep.ElapsedMs)
	h.Tasks.Finish(runId, entity.TaskRunSuccess, 0, 0, 0, msg, "")
	return rep, nil
}

// startHotRefreshAsync 后台受理一轮榜单刷新(历史任务重跑用): 先同步登记台账行,
// 随即脱离请求生命周期执行 —— 刷新实测 1-2 分钟, 内联跑必被网关 60s 读超时先掐断,
// 客户端误报"重跑失败"而服务端照常跑完(与 2026-10-23 事故同根因)。结果写回台账,
// 页面轮询/翻历史页签可见。
func (h *Handlers) startHotRefreshAsync() {
	runId := h.Tasks.Start(entity.TaskRunKindManual, entity.TaskRunHotRefresh, 0, "", "榜单热度刷新", 0)
	go func() {
		defer func() {
			if r := recover(); r != nil {
				log.Printf("manage: hot_refresh 后台执行 panic: %v", r)
				h.Tasks.Finish(runId, entity.TaskRunFailed, 0, 0, 0, "", "后台执行 panic")
			}
		}()
		_, _ = h.execHotRefresh(context.Background(), runId)
	}()
}

// ---- 任务管理(运行台账) ----

// TaskCenterPendingRuns GET /manage/task-center/runs/pending?limit=
// "待处理异常"：failed 且未忽略、且其后没有同一任务的成功运行（已重跑成功的旧失败不再打扰人）。
// 与「历史记录」的全量台账（含已处理的失败）是**两个口径**，别再混在一起展示。
func (h *Handlers) TaskCenterPendingRuns(c *gin.Context) {
	limit := queryInt(c, "limit", 200)
	list, err := h.Tasks.ListUnhandledFailed(c.Request.Context(), limit)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	// count 是**本次返回条数**（不是全库总数）——字段名如实说明，避免被当成 total 用。
	// truncated=true 表示可能被 limit 截断（返回条数已达上限）。
	dto.OK(c, gin.H{"items": list, "count": len(list), "limit": limit, "truncated": len(list) >= limit})
}

// TaskRuns GET /manage/tasks/runs?status=&type=&page=&size= 任务运行台账分页。
// status: running | success | failed | canceled; type: collect | recover | category_cover | hot_refresh。
// type 也接受 `cron:<id>`：只取该定时任务的记录（「计划任务」行的「历史」按钮用它精确跳转）。
func (h *Handlers) TaskRuns(c *gin.Context) {
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	// ignored: ""=不过滤 / "true"=只看已忽略 / "false"=只看未忽略（异常页默认 false）
	var ignored *bool
	switch c.Query("ignored") {
	case "true":
		v := true
		ignored = &v
	case "false":
		v := false
		ignored = &v
	}
	typ := c.Query("type")
	var cronId int64
	if rest, ok := strings.CutPrefix(typ, "cron:"); ok {
		if id, err := strconv.ParseInt(rest, 10, 64); err == nil && id > 0 {
			cronId = id
			typ = ""
		}
	}
	list, total, err := h.Tasks.ListFiltered(c.Request.Context(),
		repository.TaskRunFilter{Status: c.Query("status"), Type: typ, CronId: cronId, Ignored: ignored}, page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	np := page.Normalize(20)
	dto.Page(c, list, np.Current, np.Size, total)
}

// TaskOverview GET /manage/tasks/overview 任务管理页统计卡。
// Running = Redis 活跃采集 job(在跑/暂停) + 台账 running 行数, 两侧按源 id 去重:
// 一次采集会同时有 Redis job(engine.Collect→JobStart)与台账 running 行
// (StartCollect 登记), 不去重的话一个任务被数成两个。
func (h *Handlers) TaskOverview(c *gin.Context) {
	jobs, _ := h.Spider.Jobs(c.Request.Context())
	active := make(map[string]bool)
	for _, j := range jobs {
		if j.State == cache.JobRunning || j.State == cache.JobPaused {
			active[j.SourceId] = true
		}
	}
	o := h.Tasks.Overview(c.Request.Context(), active, h.Spider.PendingFailureCount(c.Request.Context()))
	dto.OK(c, o)
}

// TaskRerun POST /manage/tasks/:id/rerun 重跑一条历史任务(按其类型重放动作, 会登记一条新记录)。
func (h *Handlers) TaskRerun(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	run, err := h.Tasks.Get(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	switch run.Type {
	case entity.TaskRunCollect:
		if err := h.Spider.StartCollect(run.SourceId, run.Hours); err != nil {
			dto.Fail(c, err)
			return
		}
	case entity.TaskRunRecover:
		h.Spider.RecoverAsync(nil) // 重跑补采 = 补采全部待处理
	case entity.TaskRunCategoryCover:
		if err := h.Spider.CategoryCover(c.Request.Context(), run.SourceId); err != nil {
			dto.Fail(c, err)
			return
		}
	case entity.TaskRunHotRefresh:
		if h.Hot == nil {
			dto.Error(c, http.StatusServiceUnavailable, "hot service unavailable")
			return
		}
		// 后台受理: 刷新 1-2 分钟, 内联跑会被网关 60s 读超时掐断, 客户端必然误报失败。
		h.startHotRefreshAsync()
	default:
		dto.Error(c, http.StatusBadRequest, "unsupported task type: "+run.Type)
		return
	}
	dto.Accepted(c, gin.H{"accepted": true, "type": run.Type})
}

// ---- 运行参数(后台「系统设置」: 账号与安全 / 采集性能) ----

// GetRuntimeSettings GET /manage/settings — 登录策略与采集并发。
func (h *Handlers) GetRuntimeSettings(c *gin.Context) {
	v, err := h.Manage.RuntimeSettings(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, v)
}

// SaveRuntimeSettings PUT /manage/settings — 保存(1h~1年 / 1~50 设备 / 1~256 并发)。
// 都是"下次生效"的项: 登录策略在下次登录应用, 采集并发在下一轮采集应用。
func (h *Handlers) SaveRuntimeSettings(c *gin.Context) {
	var req service.RuntimeSettings
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SaveRuntimeSettings(c.Request.Context(), req); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, req)
}

// ---- 在线会话(当前生效的登录凭据) ----

// ManageSessions GET /manage/sessions?keyword=&limit= — 最近活跃会话(按最近活跃倒序)。
func (h *Handlers) ManageSessions(c *gin.Context) {
	list := h.User.ListLoginSessions(c.Request.Context(), c.Query("keyword"), queryInt(c, "limit", 0))
	dto.OK(c, gin.H{"list": list, "total": len(list)})
}

// ManageRevokeSession DELETE /manage/sessions/:id — 踢掉单个会话(其它设备不受影响)。
func (h *Handlers) ManageRevokeSession(c *gin.Context) {
	id := strings.TrimSpace(c.Param("id"))
	if id == "" {
		dto.Error(c, http.StatusBadRequest, "bad id")
		return
	}
	if err := h.User.RevokeLoginSession(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "revoked": true})
}

// ---- 用户 ----

func (h *Handlers) CreateUser(c *gin.Context) {
	var req struct {
		UserName string `json:"userName"`
		Password string `json:"password"`
		Role     int    `json:"role"`
		Email    string `json:"email"` // 可选: 手工建号也可带邮箱(email_verified=0, 不强制验证)
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.UserName == "" || req.Password == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "userName/password required")
		return
	}
	u, err := h.Manage.CreateUser(c.Request.Context(), req.UserName, req.Password, req.Role, req.Email)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Created(c, gin.H{"id": u.ID, "userName": u.UserName, "role": u.Role})
}

func (h *Handlers) ListUsers(c *gin.Context) {
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	list, total, err := h.Manage.ListUsers(c.Request.Context(), c.Query("keyword"), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	np := page.Normalize(20)
	dto.Page(c, list, np.Current, np.Size, total) // entity.User.Password json:"-" 已脱敏
}

// ---- 影片管理 ----

// taskKey 取任务标识：优先路径参数，其次 query（兼容前端对 cron:3 的编码差异）。
func taskKey(c *gin.Context) string {
	if k := strings.TrimSpace(c.Param("key")); k != "" {
		return k
	}
	return strings.TrimSpace(c.Query("key"))
}

// TaskCenterUpdateSetting PUT /manage/task-center/tasks/:key/setting
// 编辑任务配置：内置任务写 task_setting（启用/周期/备注/间隔），cron 任务写 cron_task（启用/计划/备注）。
// 停用时若该任务正在跑，返回 deferred=true（本轮跑完才真正停下，前端据此如实提示）。
func (h *Handlers) TaskCenterUpdateSetting(c *gin.Context) {
	var in service.TaskSettingInput
	if err := c.ShouldBindJSON(&in); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "参数不合法")
		return
	}
	deferred, err := h.TaskCenter.UpdateSetting(c.Request.Context(), taskKey(c), in)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true, "deferred": deferred})
}

// TaskCenterBatchState POST /manage/task-center/tasks/batch-state {keys, enabled}
// 批量启用/停用（采集任务写 cron_task.state，内置任务写 task_setting.enabled）。
func (h *Handlers) TaskCenterBatchState(c *gin.Context) {
	var req struct {
		Keys    []string `json:"keys"`
		Enabled bool     `json:"enabled"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "参数不合法")
		return
	}
	if len(req.Keys) == 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "keys 不能为空")
		return
	}
	ok, deferred, errs := h.TaskCenter.BatchSetEnabled(c.Request.Context(), req.Keys, req.Enabled)
	dto.OK(c, gin.H{"ok": ok, "deferred": deferred, "errors": errs})
}

// TaskCenterPauseAll POST /manage/task-center/pause {by, ttlMinutes}
// 打开"维护窗口"：窗口内不触发新任务，并把此刻在跑的采集任务协作暂停。
// 给部署/迁移 agent 在动作前调用（动作结束后调 /task-center/resume）。
func (h *Handlers) TaskCenterPauseAll(c *gin.Context) {
	var req struct {
		By         string `json:"by"`
		TTLMinutes int    `json:"ttlMinutes"`
	}
	_ = c.ShouldBindJSON(&req) // 允许空 body：by 缺省 unknown、ttl 缺省 60 分钟
	rep, err := h.TaskCenter.PauseAll(c.Request.Context(), req.By, req.TTLMinutes)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, rep)
}

// TaskCenterResumeAll POST /manage/task-center/resume
// 关闭维护窗口，并只恢复"因窗口而暂停"的采集任务（不误恢复手工暂停的）。
func (h *Handlers) TaskCenterResumeAll(c *gin.Context) {
	rep, err := h.TaskCenter.ResumeAll(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, rep)
}

// TaskCenterControl GET /manage/task-center/control
// 维护窗口状态：开没开、谁开的、还有多久自动关闭、暂停了哪些采集源。
func (h *Handlers) TaskCenterControl(c *gin.Context) {
	st, err := h.TaskCenter.ControlState(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, st)
}

// TaskCenterSchedule GET /manage/task-center/schedule
// 调度态只读诊断：每个任务**生效**的周期 + 下次触发时刻 + 是否在跑 + 维护窗口是否开着。
// 排查"任务为什么没跑"时第一时间看这个（NextAt=0 说明调度器还没给它算下次时间）。
func (h *Handlers) TaskCenterSchedule(c *gin.Context) {
	items, gateOpen, tickMs := h.TaskCenter.ScheduleSnapshot(c.Request.Context())
	dto.OK(c, gin.H{"items": items, "gateOpen": gateOpen, "tickMs": tickMs, "now": time.Now().UnixMilli()})
}

// TaskCenterRerun POST /manage/task-center/runs/:id/rerun
// 按一条**台账记录**重跑对应任务（异常处理：重新执行）。
func (h *Handlers) TaskCenterRerun(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid id")
		return
	}
	if err := h.TaskCenter.RerunRun(c.Request.Context(), id); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"accepted": true})
}

// TaskCenterIgnoreRun POST /manage/task-center/runs/:id/ignore {ignored?}
// 忽略一条异常（默认 true；传 false 可恢复）。不删行，保留审计。
func (h *Handlers) TaskCenterIgnoreRun(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid id")
		return
	}
	var req struct {
		Ignored *bool `json:"ignored"`
	}
	_ = c.ShouldBindJSON(&req)
	ignored := true
	if req.Ignored != nil {
		ignored = *req.Ignored
	}
	if err := h.TaskCenter.SetRunIgnored(c.Request.Context(), id, ignored); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true, "ignored": ignored})
}

// TaskCenterRun POST /manage/task-center/tasks/:key/run
func (h *Handlers) TaskCenterRun(c *gin.Context) {
	if err := h.TaskCenter.RunTask(c.Request.Context(), taskKey(c)); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"accepted": true})
}

// TaskCenterPause / Resume / Stop：只对正在运行的采集任务（key=job:<sourceId>）生效。
func (h *Handlers) TaskCenterPause(c *gin.Context) {
	if err := h.TaskCenter.PauseTask(c.Request.Context(), taskKey(c)); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true})
}

func (h *Handlers) TaskCenterResume(c *gin.Context) {
	if err := h.TaskCenter.ResumeTask(c.Request.Context(), taskKey(c)); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true})
}

func (h *Handlers) TaskCenterStop(c *gin.Context) {
	if err := h.TaskCenter.StopTask(c.Request.Context(), taskKey(c)); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true})
}

// TaskCenterTasks GET /manage/task-center/tasks?kind=builtin|collect
// 统一任务中心：内置任务 + 采集(cron) 任务合并列表（状态/进度已归一）。
func (h *Handlers) TaskCenterTasks(c *gin.Context) {
	list, err := h.TaskCenter.List(c.Request.Context(), c.Query("kind"))
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"list": list})
}

// TaskCenterOverview GET /manage/task-center/overview
func (h *Handlers) TaskCenterOverview(c *gin.Context) {
	ov, err := h.TaskCenter.Overview(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, ov)
}

// DoubanScoreBackfill POST /manage/douban/score-backfill/run {limit?}
// 手动触发"有豆瓣 id 无评分"的欠账补查（默认不启用定时，只手动）。
func (h *Handlers) DoubanScoreBackfill(c *gin.Context) {
	var req struct {
		Limit int `json:"limit"`
	}
	_ = c.ShouldBindJSON(&req)
	if err := h.Film.StartDoubanScoreBackfill(c.Request.Context(), req.Limit); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"accepted": true})
}

// DoubanScoreBackfillProgress GET /manage/douban/score-backfill/progress
// DoubanBatchPause POST /manage/douban/batch/pause
// 暂停当前豆瓣批次（在下一部之前停下，可 resume 继续；游标落库，重启后也能续）。
func (h *Handlers) DoubanBatchPause(c *gin.Context) {
	dto.OK(c, gin.H{"paused": h.Film.PauseDoubanBatch()})
}

// DoubanBatchResume POST /manage/douban/batch/resume
func (h *Handlers) DoubanBatchResume(c *gin.Context) {
	dto.OK(c, gin.H{"resumed": h.Film.ResumeDoubanBatch()})
}

// DoubanBatchStop POST /manage/douban/batch/stop
// 中止当前正在跑的豆瓣批次（评分同步 / 欠账补查）。stopped=false 表示没有批次在跑。
func (h *Handlers) DoubanBatchStop(c *gin.Context) {
	stopped := h.Film.StopDoubanBatch()
	dto.OK(c, gin.H{"stopped": stopped})
}

func (h *Handlers) DoubanScoreBackfillProgress(c *gin.Context) {
	dto.OK(c, h.Film.DoubanBatchProgress())
}

// FilmDoubanCandidates GET /manage/films/:mid/douban/candidates?name=
// 按片名取豆瓣候选（name 可改；缺省用影片名），供管理端挑选。
func (h *Handlers) FilmDoubanCandidates(c *gin.Context) {
	mid, _ := strconv.ParseInt(c.Param("mid"), 10, 64)
	if mid <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid mid")
		return
	}
	name := strings.TrimSpace(c.Query("name"))
	if name == "" {
		m, err := h.Film.FilmBrief(c.Request.Context(), mid)
		if err != nil {
			dto.Fail(c, err)
			return
		}
		name = m.Name
	}
	list, err := h.Film.SearchDoubanCandidates(c.Request.Context(), name)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"list": list, "keyword": name})
}

// FilmDoubanRefresh POST /manage/films/:mid/douban {dbId?}
// dbId 有值 = 用用户选中的条目；否则按片名自动匹配（宁缺勿错）。写 movie + movie_search。
func (h *Handlers) FilmDoubanRefresh(c *gin.Context) {
	mid, _ := strconv.ParseInt(c.Param("mid"), 10, 64)
	if mid <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid mid")
		return
	}
	var req struct {
		DbId int64 `json:"dbId"`
	}
	_ = c.ShouldBindJSON(&req)
	res, err := h.Film.RefreshFilmDouban(c.Request.Context(), mid, req.DbId)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, res)
}

// ManageFilms GET /manage/films 后台影片搜索(分页 {list,page})。
// status 取 active(默认, 仅在架) | deleted(回收站) | all(全部)。
func (h *Handlers) ManageFilms(c *gin.Context) {
	// cid 兼容前端 cid / 旧 category 两种入参
	cid := queryInt64(c, "cid")
	if cid == 0 {
		cid = queryInt64(c, "category")
	}
	// IncludeHidden 恒 true: 管理后台影片列表/搜索不受"影片可见"开关影响, 所有影片都可见。
	// catIds=1,2,3 分类级联多选(前端确定后传入); 与 pid/cid 单值互斥使用(前端保证)。
	// sort=hot|latest|update_stamp|score(白名单见 search_repo.orderForSpec, 空走默认热度);
	// 关键字与无关键字两条路径都消费该字段, 保证列表排序口径一致。
	spec := repository.FilterSpec{
		Keyword: c.Query("keyword"), Pid: queryInt64(c, "pid"), Cid: cid,
		Sort:    c.Query("sort"),
		Deleted: deletedMode(c.Query("status")), IncludeHidden: true,
		CatIDs: queryInt64s(c, "catIds"),
	}
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	res, err := h.Manage.SearchFilms(c.Request.Context(), spec, page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	// 源数列: 口径对齐详情页(主源行 ∪ match_key 关联行, 按 site+playFrom 去重, 见 CountSources)。
	// 统计失败降级为空表(行按 0/"—" 显示), 不因统计失败拖垮列表。
	counts, err := h.Manage.CountSources(c.Request.Context(), res.List)
	if err != nil {
		log.Printf("manage films: count sources err: %v", err)
		counts = nil
	}
	dto.Page(c, dto.ToManageFilmRows(res.List, counts), res.Page.Current, res.Page.Size, res.Total)
}

// deletedMode 把后台的 status 查询串映射成软删态过滤维度。
func deletedMode(status string) int {
	switch strings.ToLower(strings.TrimSpace(status)) {
	case "deleted", "trash":
		return repository.DeletedOnly
	case "all", "any":
		return repository.DeletedInclude
	default:
		return repository.DeletedExclude
	}
}

// DeleteFilm DELETE /manage/films/:mid 软删影片(可在回收站恢复)。
func (h *Handlers) DeleteFilm(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	respond(c, nil, h.Manage.SoftDeleteFilm(c.Request.Context(), mid))
}

// RestoreFilm POST /manage/films/:mid/restore 恢复被软删的影片。
func (h *Handlers) RestoreFilm(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	respond(c, nil, h.Manage.RestoreFilm(c.Request.Context(), mid))
}

// ManageFilmDetail GET /manage/films/:mid/detail 后台影片详情(影片 + 全部源与集, 实时读库)。
func (h *Handlers) ManageFilmDetail(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	d, err := h.Manage.FilmDetail(c.Request.Context(), mid)
	respond(c, d, err)
}

// ManageDeleteFilmSourceRow DELETE /manage/films/:mid/sources/:rowId
// 删一条「重复源行」：仅允许删同组多行中未被采纳的那条（服务端重新算择优）。
func (h *Handlers) ManageDeleteFilmSourceRow(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	rowId, ok := pathInt64(c, "rowId")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid rowId")
		return
	}
	respond(c, nil, h.Manage.DeletePlaySourceRow(c.Request.Context(), mid, rowId))
}

// SpiderSearch POST /manage/spider/search {keyword, sources[]} 按片名搜索各源影片信息(只读, 不落库)。
func (h *Handlers) SpiderSearch(c *gin.Context) {
	var req struct {
		Keyword string   `json:"keyword"`
		Sources []string `json:"sources"`
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.Keyword == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "keyword required")
		return
	}
	res, err := h.Spider.SearchSources(c.Request.Context(), req.Keyword, req.Sources)
	respond(c, res, err)
}

// CollectFilm POST /manage/spider/collect-film {sources[]|sourceId, keyword|mid, vodId} 智能采集。
// 传 mid: 按"已有影片匹配逻辑"用 NormalizeName(片名) 作搜索关键字(影片详情"按源采集该片"用);
// 传 keyword: 直接用该关键字(新增页"按名采集"用)。
// 智能采集分流:
//   - 传 sourceId(单源): 调 CollectOneSource(sourceId, keyword, vodId), 返回单个 SourceFilmResult。
//     vodId>0 时精确采该片(前端从候选选定后回调); vodId==0 时智能匹配(精确唯一即采, 多义返 candidates 待前端选)。
//   - 否则(sources[]/全部): 走多源 CollectFilm(各源独立智能匹配)。
func (h *Handlers) CollectFilm(c *gin.Context) {
	var req struct {
		Keyword  string   `json:"keyword"`
		Mid      int64    `json:"mid"`
		Sources  []string `json:"sources"`
		SourceId string   `json:"sourceId"`
		VodId    int64    `json:"vodId"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	keyword := strings.TrimSpace(req.Keyword)
	// 显式给了 keyword 就用它（允许管理员改搜索词重试）；没给才按 mid 的片名派生。
	if req.Mid > 0 && keyword == "" {
		m, err := h.Manage.GetFilm(c.Request.Context(), req.Mid)
		if err != nil {
			dto.Fail(c, err)
			return
		}
		// 搜索词保留中文序号（见 domain.SearchKeyword 注释）：上游以中文写法为主，
		// 用归一后的阿拉伯写法去搜会降低召回。匹配侧仍走 NormalizeName。
		keyword = domain.SearchKeyword(m.Name)
	}
	// 单源: 智能采集(支持 vodId 精确采)。vodId>0 时无需 keyword(前端已选定具体片)。
	if req.SourceId != "" {
		if keyword == "" && req.VodId <= 0 {
			dto.Error(c, http.StatusUnprocessableEntity, "keyword or mid or vodId required")
			return
		}
		res, err := h.Spider.CollectOneSource(c.Request.Context(), req.SourceId, keyword, req.VodId)
		respond(c, res, err)
		return
	}
	// 多源/全部: 按片名智能采集。
	if keyword == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "keyword or mid required")
		return
	}
	res, err := h.Spider.CollectFilm(c.Request.Context(), keyword, req.Sources)
	respond(c, res, err)
}

// CollectIds POST /manage/spider/collect-ids {sourceId, ids[], batch?} —— 按上游 vod id **批量**补采。
//
// 与 `collect-film` 的分工：那个是"按片名 / 单 vodId"（管理端 UI 逐片用）；本入口专给**定向批量补采**用
// （如"双写副本判定残留的 5.3 万个 (站, vod) 补 `source_name`/`source_douban_id`"）。
// 同步执行；单次 ≤ `maxCollectIdsPerRequest` 个 id（内部**再**按 batch 切片，默认 100、上限 500），
// 大批量由调用方分多次请求（避免被网关超时截断）。
func (h *Handlers) CollectIds(c *gin.Context) {
	var req struct {
		SourceId string  `json:"sourceId"`
		Ids      []int64 `json:"ids"`
		Batch    int     `json:"batch"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if req.SourceId == "" || len(req.Ids) == 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "sourceId and ids required")
		return
	}
	if len(req.Ids) > maxCollectIdsPerRequest {
		dto.Error(c, http.StatusUnprocessableEntity, "too many ids (max 3000 per request)")
		return
	}
	res, err := h.Spider.CollectIds(c.Request.Context(), req.SourceId, req.Ids, req.Batch)
	respond(c, res, err)
}

// maxCollectIdsPerRequest 单次批量补采的 id 上限：内部按 100/批 ⇒ 最多 30 次上游请求，
// 避免同步 HTTP 被拖过网关超时（这也是"引擎能批量、但没有客户端分片"的兜底约束）。
const maxCollectIdsPerRequest = 3000

func (h *Handlers) ManageGetFilm(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	m, err := h.Manage.GetFilm(c.Request.Context(), mid)
	respond(c, m, err)
}

func (h *Handlers) AddFilm(c *gin.Context) {
	var m entity.Movie
	if err := c.ShouldBindJSON(&m); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	mid, err := h.Manage.AddFilm(c.Request.Context(), &m)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Created(c, gin.H{"mid": mid})
}

// ---- 采集控制 ----

func (h *Handlers) SpiderJobs(c *gin.Context) {
	jobs, err := h.Spider.Jobs(c.Request.Context())
	respond(c, jobs, err)
}

func (h *Handlers) SpiderStart(c *gin.Context) {
	var req struct {
		SourceId string `json:"sourceId"`
		Duration int    `json:"duration"` // -1 全量 / >0 增量小时
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.SourceId == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "sourceId required")
		return
	}
	if err := h.Spider.StartCollect(req.SourceId, req.Duration); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"sourceId": req.SourceId, "accepted": true})
}

// SpiderPause/SpiderResume/SpiderCancel 此前忽略服务层结果恒返 {"ok":true}:
// 任务不存在/已结束、Redis 不可用都假成功。现在 respond 传播错误(404/409/5xx)。
func (h *Handlers) SpiderPause(c *gin.Context) {
	respond(c, gin.H{"ok": true}, h.Spider.PauseJob(c.Request.Context(), c.Param("id")))
}
func (h *Handlers) SpiderResume(c *gin.Context) {
	respond(c, gin.H{"ok": true}, h.Spider.ResumeJob(c.Request.Context(), c.Param("id")))
}
func (h *Handlers) SpiderCancel(c *gin.Context) {
	respond(c, gin.H{"ok": true}, h.Spider.CancelJob(c.Request.Context(), c.Param("id")))
}

func (h *Handlers) SpiderReset(c *gin.Context) {
	var req struct {
		Confirm string `json:"confirm"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "confirm required")
		return
	}
	// 常量时间比较二次确认 token, 防破坏性误触/爆破
	if subtle.ConstantTimeCompare([]byte(req.Confirm), []byte(h.ResetToken)) != 1 {
		dto.Error(c, http.StatusUnprocessableEntity, "确认令牌不匹配")
		return
	}
	if err := h.Spider.FilmZero(c.Request.Context()); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"ok": true})
}

func (h *Handlers) CategoryCover(c *gin.Context) {
	var req struct {
		SourceId string `json:"sourceId"`
	}
	if err := c.ShouldBindJSON(&req); err != nil || req.SourceId == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "sourceId required")
		return
	}
	if err := h.Spider.CategoryCover(c.Request.Context(), req.SourceId); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Accepted(c, gin.H{"ok": true})
}

// ---- 采集失败台账 ----

// ListCollectFailures GET /manage/collect-failures?status=&page=&size=
// status 缺省 = -1(不限); 0 待补采 / 1 已处理。越界取值直接 400, 不静默截断。
func (h *Handlers) ListCollectFailures(c *gin.Context) {
	status, ok := failureStatus(c.Query("status"))
	if !ok {
		dto.Error(c, http.StatusBadRequest, "status 只能是 -1(不限)/0(待补采)/1(已处理)")
		return
	}
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	list, total, err := h.Spider.ListFailures(c.Request.Context(), status, page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	np := page.Normalize(service.FailurePageSize) // 与取数层同一默认值, 见 SpiderService.ListFailures
	dto.Page(c, list, np.Current, np.Size, total)
}

// failureStatus 解析 status 查询参数。缺省(空串) = FailureStatusAny。
//
// 早先写的是 int8(queryInt(c, "status", -1)): Atoi 出来的 int 直接窄化会**静默截断** ——
// status=999 被截成 -25、status=257 被截成 1(当成"已处理"), 前者查询恒空却不报错。
// 现在先按 int 判范围, 合法了再转 int8。
func failureStatus(raw string) (int8, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return entity.FailureStatusAny, true
	}
	n, err := strconv.Atoi(raw)
	if err != nil || n < int(entity.FailureStatusAny) || n > int(entity.FailureHandled) {
		return 0, false
	}
	return int8(n), true
}

// RecoverCollectFailures POST /manage/collect-failures/recover {ids?}
// ids 为空 → 补采全部待处理记录; 非空 → 只补这些。后台异步执行(逐源逐页可能很久), 立即返回 202。
func (h *Handlers) RecoverCollectFailures(c *gin.Context) {
	var req struct {
		Ids []int64 `json:"ids"`
	}
	// 允许没有请求体(等价于"补采全部待处理"); 但**有**请求体就必须能解析 ——
	// 早先是 `_ = c.ShouldBindJSON(&req)`, 把"body 写错/字段类型不对"也当成"没带 body",
	// 于是本意"只补这几条"会静默退化成"补采全部待处理", 破坏面被放大。
	if c.Request.ContentLength != 0 {
		switch err := c.ShouldBindJSON(&req); {
		case err == nil:
		case errors.Is(err, io.EOF): // ContentLength 未知(-1)时, 空 body 会走到这里 → 仍按"全部"处理
		default:
			dto.Error(c, http.StatusBadRequest, "invalid body")
			return
		}
	}
	ids := make([]int64, 0, len(req.Ids))
	for _, id := range req.Ids {
		if id > 0 {
			ids = append(ids, id)
		}
	}
	h.Spider.RecoverAsync(ids)
	dto.Accepted(c, gin.H{
		"accepted": true,
		"pending":  h.Spider.PendingFailureCount(c.Request.Context()),
	})
}

// ClearHandledFailures DELETE /manage/collect-failures/handled 清理已处理记录。
// DeleteSourceData DELETE /manage/spider/sources/:id/data?confirm=<id>
//
// 按源清空 movie_play_source。**破坏性操作**，故要求 confirm 显式等于源 id（防误触）。
// 只删源行：movie/movie_search 不动；派生表 movie_episode_epid 会留孤儿，删完应跑该源 rebuild。
// ActorFacets GET /films/by-actor/facets?name= —— 演员页筛选维度计数（年份/分类）
// DomainReplaceFetch POST /manage/domain-replace/fetch {source?}
// 拉取公告页 → 解析（严格 host→host）→ **只写规则表**，不碰业务数据。
func (h *Handlers) DomainReplaceFetch(c *gin.Context) {
	var req struct {
		Source string `json:"source"`
	}
	_ = c.ShouldBindJSON(&req)
	res, err := h.Film.FetchDomainRules(c.Request.Context(), req.Source)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, res)
}

// DomainReplaceSources GET /manage/domain-replace/sources
// 当前支持的公告来源清单（管理端「立即拉取公告」弹窗用；新增站点只改后端注册表）。
func (h *Handlers) DomainReplaceSources(c *gin.Context) {
	dto.OK(c, gin.H{"list": h.Film.ListDomainSources()})
}

// DomainReplaceRules GET /manage/domain-replace/rules?state=pending&page=1&size=24
func (h *Handlers) DomainReplaceRules(c *gin.Context) {
	page, _ := strconv.Atoi(c.DefaultQuery("page", "1"))
	size, _ := strconv.Atoi(c.DefaultQuery("size", "24"))
	rules, total, counts, stale, err := h.Film.ListDomainRules(
		c.Request.Context(), c.Query("state"), c.Query("keyword"), page, size)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	// counts/stale 是全量计数（不受分页与筛选影响），供页签数字与超期告警
	dto.OK(c, gin.H{"list": rules, "total": total, "page": page, "size": size, "counts": counts, "stale": stale})
}

// DomainReplaceCreate POST /manage/domain-replace/rules
// **手工录入规则**（公告页没有、或需要人工修正时用）：只写规则表，不碰业务数据。
func (h *Handlers) DomainReplaceCreate(c *gin.Context) {
	var req service.DomainManualRule
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "参数不合法")
		return
	}
	if err := h.Film.UpsertManualDomainRule(c.Request.Context(), req); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"ok": true})
}

// DomainReplaceUpdate PUT /manage/domain-replace/rules/:id
// **手工编辑单条规则**（原地改，不新增行）；改 from/to 会把状态重置为 pending。
func (h *Handlers) DomainReplaceUpdate(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	var req service.DomainManualRule
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "参数不合法")
		return
	}
	if err := h.Film.EditDomainRule(c.Request.Context(), id, req); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "ok": true})
}

// DomainReplaceApply POST /manage/domain-replace/rules/:id/apply
// **执行替换（会改动业务数据）**：必须逐字传入 confirmFrom/confirmTo 做二次确认；
// 支持 vod_pic（movie.cover）与 vod_play_url（movie_play_source.episodes_json）；
// 异步执行，前端轮询 /progress；分批游标 + 每行写审计。
func (h *Handlers) DomainReplaceApply(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	var req struct {
		ConfirmFrom string `json:"confirmFrom"`
		ConfirmTo   string `json:"confirmTo"`
		Batch       int    `json:"batch"`
		SleepMs     int    `json:"sleepMs"`
	}
	_ = c.ShouldBindJSON(&req)
	if err := h.Film.StartDomainRuleApply(c.Request.Context(), id, req.ConfirmFrom, req.ConfirmTo, req.Batch, req.SleepMs); err != nil {
		dto.Fail(c, err)
		return
	}
	// 异步执行：前端轮询 /progress 拿进度
	dto.Accepted(c, gin.H{"id": id, "started": true})
}

// DomainReplaceProgress GET /manage/domain-replace/rules/:id/progress
// 替换进度（异步任务）：total/done/updated/state，前端 1s 轮询。
func (h *Handlers) DomainReplaceProgress(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	p, ok := h.Film.DomainRuleProgress(id)
	if !ok {
		dto.OK(c, gin.H{"ruleId": id, "state": "idle"})
		return
	}
	dto.OK(c, p)
}

// DomainReplaceSetState POST /manage/domain-replace/rules/:id/state
// 人工标记规则状态（applied 已完成 / rejected 拒绝 / pending 复位 / merged 已被新公告合并）。
func (h *Handlers) DomainReplaceSetState(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	var req struct {
		State string `json:"state"`
		Note  string `json:"note"`
	}
	_ = c.ShouldBindJSON(&req)
	switch req.State {
	case "pending", "applied", "merged", "rejected", "skipped":
	default:
		dto.Error(c, http.StatusUnprocessableEntity, "state must be pending/applied/merged/rejected/skipped")
		return
	}
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	if err := h.Film.SetDomainRuleState(c.Request.Context(), id, req.State, req.Note); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "state": req.State})
}

// DomainReplacePreview GET /manage/domain-replace/rules/:id/preview
// 影响面预览（**只读**）：命中行数 + 前 20 条 before→after 样例。
func (h *Handlers) DomainReplacePreview(c *gin.Context) {
	id, _ := strconv.ParseInt(c.Param("id"), 10, 64)
	if id <= 0 {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	res, err := h.Film.PreviewDomainRule(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, res)
}

func (h *Handlers) ActorFacets(c *gin.Context) {
	years, cats, err := h.Film.ActorFacets(c.Request.Context(), c.Query("name"))
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"years": years, "categories": cats})
}

func (h *Handlers) DeleteSourceData(c *gin.Context) {
	id := strings.TrimSpace(c.Param("id"))
	if id == "" || c.Query("confirm") != id {
		dto.Error(c, http.StatusUnprocessableEntity, "confirm must equal source id")
		return
	}
	n, err := h.Spider.DeleteSourceData(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	// 源表已同步删除；派生表 movie_episode_epid 在后台分批清（见 SpiderService.DeleteSourceData）。
	// 派生快照仍会偏旧，建议随后手动跑一次派生重算。
	dto.OK(c, gin.H{
		"siteId":          id,
		"deleted":         n,
		"epidPurgeAsync":  true,
		"rebuildRequired": n > 0,
	})
}

// SourcePurgeProgress GET /manage/spider/sources/:id/purge-progress
// 返回按源清空的后台派生清理进度（弹窗轮询）：stage=deleting|done|failed|idle。
func (h *Handlers) SourcePurgeProgress(c *gin.Context) {
	id := strings.TrimSpace(c.Param("id"))
	if id == "" {
		dto.Error(c, http.StatusUnprocessableEntity, "id required")
		return
	}
	if p := h.Spider.PurgeProgressOf(id); p != nil {
		dto.OK(c, p)
		return
	}
	dto.OK(c, gin.H{"siteId": id, "stage": "idle", "total": 0, "done": 0, "rows": 0, "percent": 0})
}

func (h *Handlers) ClearHandledFailures(c *gin.Context) {
	n, err := h.Spider.ClearHandledFailures(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"deleted": n})
}

// ---- helpers ----

func respond(c *gin.Context, data any, err error) {
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, data)
}

// readUpload 读取 multipart 文件(限 64MB)。
func readUpload(c *gin.Context) ([]byte, string, bool) {
	fh, err := c.FormFile("file")
	if err != nil {
		dto.Error(c, http.StatusBadRequest, "missing file")
		return nil, "", false
	}
	if fh.Size > 64<<20 {
		dto.Error(c, http.StatusBadRequest, "file too large")
		return nil, "", false
	}
	f, err := fh.Open()
	if err != nil {
		dto.Error(c, http.StatusInternalServerError, "open file")
		return nil, "", false
	}
	defer f.Close()
	data, err := io.ReadAll(io.LimitReader(f, 64<<20))
	if err != nil {
		dto.Error(c, http.StatusInternalServerError, "read file")
		return nil, "", false
	}
	return data, fh.Filename, true
}

// ---- 用户管理 ----

// ManageUsers GET /manage/users?keyword=&page=&size= — 用户列表(用户名模糊搜索)。
func (h *Handlers) ManageUsers(c *gin.Context) {
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	list, total, err := h.User.ManageListUsers(c.Request.Context(), c.Query("keyword"), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	n := page.Normalize(20)
	dto.Page(c, list, n.Current, n.Size, total)
}

// manageUserDisabledReq PATCH /manage/users/:id/disabled 请求体。
type manageUserDisabledReq struct {
	Disabled bool `json:"disabled"`
}

// ManageUserSetDisabled 禁用/启用用户。禁用立即踢下线; 不能操作自己(防自锁)。
func (h *Handlers) ManageUserSetDisabled(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "bad id")
		return
	}
	var req manageUserDisabledReq
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "bad body")
		return
	}
	if err := h.User.ManageSetUserDisabled(c.Request.Context(), uint(currentUserID(c)), uint(id), req.Disabled); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "disabled": req.Disabled})
}

// manageUserPasswordReq PATCH /manage/users/:id/password 请求体。
type manageUserPasswordReq struct {
	Password string `json:"password"`
}

// ManageUserResetPassword 管理员重置用户密码(不校验旧密码), 重置后该用户全部设备下线。
// 不能重置自己的密码(重置即清全部 token, 会把当前会话也踢下线)。
func (h *Handlers) ManageUserResetPassword(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "bad id")
		return
	}
	var req manageUserPasswordReq
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "bad body")
		return
	}
	if err := h.User.ManageResetUserPassword(c.Request.Context(), uint(currentUserID(c)), uint(id), req.Password); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "reset": true})
}

// manageUserUpdateReq PUT /manage/users/:id 请求体。
// email 选填: 空串 = 解绑邮箱; 填了服务端校验格式与唯一性(改地址会把 email_verified 重置为 0)。
type manageUserUpdateReq struct {
	UserName string `json:"userName"`
	Role     int    `json:"role"`
	Email    string `json:"email"`
}

// ManageUserUpdate 编辑用户(用户名/角色/邮箱)。角色变化后该用户全部设备下线; 不能改自己的角色。
func (h *Handlers) ManageUserUpdate(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "bad id")
		return
	}
	var req manageUserUpdateReq
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusBadRequest, "bad body")
		return
	}
	if err := h.User.ManageUpdateUser(c.Request.Context(), uint(currentUserID(c)), uint(id), req.UserName, req.Role, req.Email); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "userName": req.UserName, "role": req.Role, "email": req.Email})
}

// ManageUserDelete 删除用户(硬删, 连同其历史/收藏/跳过设置), 删除后踢下线; 不能删除自己。
func (h *Handlers) ManageUserDelete(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok || id <= 0 {
		dto.Error(c, http.StatusBadRequest, "bad id")
		return
	}
	if err := h.User.ManageDeleteUser(c.Request.Context(), uint(currentUserID(c)), uint(id)); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, gin.H{"id": id, "deleted": true})
}

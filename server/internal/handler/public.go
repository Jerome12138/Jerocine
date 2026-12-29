package handler

import (
	"context"
	"net/http"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/dto"
	"server/internal/live"
	"server/internal/middleware"
	"server/internal/service"
)

// LiveSources GET /live/sources —— 启用的直播源列表（直播页源切换）。
func (h *Handlers) LiveSources(c *gin.Context) {
	resp, err := h.Live.LiveSources(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// LiveChannels GET /live/sources/:id/channels —— 解析指定直播源的 m3u 出频道列表（带缓存）。
// 停用/不存在的源一律 404。公开无鉴权，必须限流（路由层 RateLimit）。
func (h *Handlers) LiveChannels(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	resp, err := h.Live.LiveChannels(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// LiveEPG GET /live/sources/:id/epg?tvgId=&tvgName=&name= —— 指定频道的节目单（XMLTV，带缓存）。
//
// 三个查询参数都是**匹配线索**（优先 tvgId，其次 tvgName/name）；全不命中返回空节目列表
// （宁缺勿错，前端据此不渲染指南列）。源未配 epg_url 时同样返回空，不报错。
func (h *Handlers) LiveEPG(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	tvgID := strings.TrimSpace(c.Query("tvgId"))
	tvgName := strings.TrimSpace(c.Query("tvgName"))
	name := strings.TrimSpace(c.Query("name"))
	// 三个线索都超长直接拒（防止构造超长键/放大解析开销）
	for _, v := range []string{tvgID, tvgName, name} {
		if len(v) > 128 {
			dto.Error(c, http.StatusBadRequest, "query too long")
			return
		}
	}
	resp, err := h.Live.LiveEPG(c.Request.Context(), id, tvgID, tvgName, name)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// LiveEPGNow GET /live/sources/:id/epg/now —— 整源频道的「正在播/接下来」批量查询。
// 频道列表页用：一次请求代替逐频道 N 次。未配 EPG 的源返回空数组（前端不渲染）。
func (h *Handlers) LiveEPGNow(c *gin.Context) {
	id, ok := pathInt64(c, "id")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid id")
		return
	}
	resp, err := h.Live.LiveEPGNow(c.Request.Context(), id)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// MiguSign GET /live/migu/sign?pid=&timestamp=&salt= —— 咪咕 playurl 签名（服务端参考实现）。
//
// 服务器只算签名、客户端取流：上游按**请求方 IP** 判断地域（服务器在新加坡调 playurl
// 恒 403 COPYRIGHT_AREA_INVALID），而签名本身不绑定计算方 IP —— 所以客户端用国内 IP
// 带着服务端算出的 sign 取流即可，地域不受影响。上游改签名算法/常量时只改服务端。
//
// 参数：pid（频道号）、timestamp（毫秒，客户端现算，与取流用同值）、salt（客户端生成，
// 6 位随机数字 + "25"）。服务端只取 salt 前 4 位参与签名，其余原样透传。
func (h *Handlers) MiguSign(c *gin.Context) {
	pid := strings.TrimSpace(c.Query("pid"))
	if pid == "" {
		dto.Error(c, http.StatusBadRequest, "missing pid")
		return
	}
	if len([]rune(pid)) > 64 {
		dto.Error(c, http.StatusBadRequest, "pid too long")
		return
	}
	salt := strings.TrimSpace(c.Query("salt"))
	if len(salt) < 4 {
		dto.Error(c, http.StatusBadRequest, "salt too short")
		return
	}
	if len([]rune(salt)) > 16 {
		dto.Error(c, http.StatusBadRequest, "salt too long")
		return
	}
	ts, err := strconv.ParseInt(strings.TrimSpace(c.Query("timestamp")), 10, 64)
	if err != nil || ts <= 0 {
		dto.Error(c, http.StatusBadRequest, "invalid timestamp")
		return
	}
	sign := live.SignMigu(ts, pid, salt)
	if sign == "" {
		dto.Error(c, http.StatusBadRequest, "invalid salt")
		return
	}
	c.JSON(http.StatusOK, gin.H{"sign": sign})
}

// MiguSignConfig GET /live/migu/sign-config —— 下发咪咕签名配置（方案 C）。
//
// 安卓拿到后写本地签名器做本地签名：上游改常量时只改服务端，安卓下次拉配置即生效，
// 不必更 APK；同时消除「每频道请求一次签名」的跨境 RTT。配置很小，可被 nginx 缓存。
func (h *Handlers) MiguSignConfig(c *gin.Context) {
	c.JSON(http.StatusOK, live.SignConfigData())
}

// DanmuAggregate GET /danmu/aggregate?title=&episode=&year=&from=&to= —— 按标题匹配的聚合弹幕。
// from/to（秒, 可选）: 分片过滤 time∈[from,to) —— 前端懒加载起播段+按进度预取；
// 缺省返回整集。响应 total = 整集总条数（与 comments 数对比判断是否拉完）。
// 公开无鉴权必须限流（路由层 RateLimit("danmu", 30, 10)）；查无作品/集 → 404。
func (h *Handlers) DanmuAggregate(c *gin.Context) {
	title := strings.TrimSpace(c.Query("title"))
	if title == "" {
		dto.Error(c, http.StatusBadRequest, "missing title")
		return
	}
	if len([]rune(title)) > 128 {
		dto.Error(c, http.StatusBadRequest, "title too long")
		return
	}
	episode := queryInt(c, "episode", 1)
	if episode < 1 || episode > 9999 {
		dto.Error(c, http.StatusBadRequest, "invalid episode")
		return
	}
	year := queryInt(c, "year", 0)
	// 年份仅作匹配打分: 越界值按 0 处理(避免 year=2 之类把标题含"2"的作品全部加分)
	if year < 1900 || year > 2100 {
		year = 0
	}
	from := queryInt(c, "from", 0)
	to := queryInt(c, "to", 0)
	// epTitle（可选, 2026-11-06）: App 侧集名, 用于与弹幕库按「同日期/同期号 + 同变体」对集
	// （综艺类第三方源集序号与库期号普遍错位）。限长防滥用；非法/超长一律当未提供。
	epTitle := strings.TrimSpace(c.Query("epTitle"))
	if len([]rune(epTitle)) > 64 {
		epTitle = ""
	}
	// epNum（可选, 2026-11-07 v2）: App 侧**现算期号**（A2）—— 前端经他源桥接把纯日期集名的期号归一后传来,
	// 注入键的 Num 后纯日期/纯期号形态也能键匹配（PickEpisode 门禁同步补「期号参数非空」）。
	// 非法/越界一律当未提供（沿用 epTitle 的做法）。
	epNum := queryInt(c, "epNum", 0)
	if epNum < 0 || epNum > 9999 {
		epNum = 0
	}
	// epk（可选, 2026-11-10 P0-1b）: App 侧**结构化身份字段串**（集名解析结果），形如
	// `v1|d=20260803|n=1|e=0|p=中上|v=特辑|vn=2|s=|o=0|from=none`
	// （P0-1c 起**无独立 `u=` 段**，主部分为复合单段；末段 `from=` 为期号来源，P1-3）。服务端**优先采用**并与 epTitle
	// 交叉校验（date/num 冲突以 epTitle 为准，冲突记日志+计数）；版本不识别/超长一律当未提供
	// （沿用 epTitle 的做法 ⇒ 旧客户端行为不变）。
	epk := strings.TrimSpace(c.Query("epk"))
	if len(epk) > 160 {
		epk = ""
	}
	// epid（可选，2026-11-16 方案 α）：**该集的服务器身份串**（端侧从 `episodes[].epid` 取，未派生即空）。
	// 服务端**优先用它**当挑集特征（信息比 epk 更全：s/v/p/n/d），未命中 ⇒ 回退 epk/epTitle（epTitle 保留作备用）。
	// 非法/超长一律当未提供（沿用 epk/epTitle 的做法 ⇒ 旧客户端行为不变）。
	epid := strings.TrimSpace(c.Query("epid"))
	if len(epid) > 160 {
		epid = ""
	}
	// 分片参数合理性: from/to 负值按缺省(整集)处理; to 不得小于 from
	if from < 0 {
		from = 0
	}
	if to < from {
		to = 0
	}
	resp, err := h.Danmu.DanmuAggregate(c.Request.Context(), title, year, episode, from, to, epTitle, epNum, epk, epid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	c.JSON(http.StatusOK, resp)
}

// Home GET /home
func (h *Handlers) Home(c *gin.Context) {
	data, err := h.Film.Home(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, dto.ToHome(data), 300)
}

// Categories GET /categories
func (h *Handlers) Categories(c *gin.Context) {
	nav, err := h.Film.NavCategories(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, dto.ToNavList(nav), 300)
}

// Filters GET /categories/:pid/filters
func (h *Handlers) Filters(c *gin.Context) {
	pid, ok := pathInt64(c, "pid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid pid")
		return
	}
	opts, err := h.Film.TagOptions(c.Request.Context(), pid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, opts, 3600)
}

// Films GET /films  (keyword 走全文检索, 否则多维筛选)
func (h *Handlers) Films(c *gin.Context) {
	ctx := c.Request.Context()
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	keyword := c.Query("keyword")
	var cp service.CardPage
	var err error
	if keyword != "" {
		cp, err = h.Film.Search(ctx, keyword, page)
	} else {
		spec := repository.FilterSpec{
			Pid: queryInt64(c, "pid"), Cid: queryInt64(c, "category"),
			Plot: c.Query("plot"), Area: c.Query("area"), Language: c.Query("language"),
			Year: queryInt(c, "year", 0), Sort: c.Query("sort"),
		}
		cp, err = h.Film.Filter(ctx, spec, page)
	}
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Page(c, dto.ToCards(cp.List), cp.Page.Current, cp.Page.Size, cp.Total)
}

// ActorFilms GET /films/by-actor?name=&page=&size= 演员影片列表。
// 详情页「演职人员」的演员名可点进入; 口径见 FilmService.ActorFilms(本库 actor 列精确归集)。
func (h *Handlers) ActorFilms(c *gin.Context) {
	ctx := c.Request.Context()
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	// 演员页筛选：year / pid（0 = 不筛）
	cp, err := h.Film.ActorFilms(ctx, c.Query("name"), queryInt(c, "year", 0), int64(queryInt(c, "pid", 0)), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Page(c, dto.ToCards(cp.List), cp.Page.Current, cp.Page.Size, cp.Total)
}

// HotBoard GET /hotboard?board=&pid=&year=&area=&language=&sort=&page=&size=
// board 为空 = 全榜混排(按 hot_score, 枪版动态降级); board 指定 = 该榜视图(按榜位次)。
func (h *Handlers) HotBoard(c *gin.Context) {
	ctx := c.Request.Context()
	page := repository.Page{Current: queryInt(c, "page", 1), Size: queryInt(c, "size", 0)}
	spec := repository.FilterSpec{
		Pid:  queryInt64(c, "pid"),
		Area: c.Query("area"), Language: c.Query("language"),
		Year: queryInt(c, "year", 0),
	}
	cp, err := h.Film.HotBoard(ctx, c.Query("board"), spec, c.Query("sort"), page)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.Page(c, dto.ToCards(cp.List), cp.Page.Current, cp.Page.Size, cp.Total)
}

// HotBoardFilters GET /hotboard/filters —— 榜单固定 + 年份/地区/语言聚合。
func (h *Handlers) HotBoardFilters(c *gin.Context) {
	data, err := h.Film.HotBoardFilters(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, data, 3600)
}

// Classify GET /films/classify?pid=
func (h *Handlers) Classify(c *gin.Context) {
	ctx := c.Request.Context()
	pid := queryInt64(c, "pid")
	if pid <= 0 {
		dto.Error(c, http.StatusBadRequest, "missing pid")
		return
	}
	data, err := h.Film.Classify(ctx, pid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	title, _ := h.Film.PidCategory(ctx, pid)
	dto.WriteCached(c, dto.ToClassify(data, title), 300)
}

// Detail GET /films/:mid
//
// 返回「影片详情 + 相关推荐」。两者**并行**取（2026-12-15）：Recommendations 要查候选池并做
// 相关性抽样，比详情本身重得多；串行时接口耗时等于「详情 + 推荐」两者相加，冷缓存下
// 详情页会一直等推荐算完才出画面（用户反馈「详情页请求有点慢」）。
//
// `?related=0` 可**跳过推荐**：端侧详情页要的是「主信息先出、推荐后补」，
// 一次拿主信息、再单独请求 `/films/:mid/related` 填充，避免主信息被推荐拖住。
// 不传参数时行为不变（web 端仍是一次拿全）。
func (h *Handlers) Detail(c *gin.Context) {
	ctx := c.Request.Context()
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	wantRelated := wantsRelated(c.Query("related"))

	// related 跑在独立 goroutine 里；用 buffered channel 收结果 —— 详情失败时提前 return，
	// 那个 goroutine 也不会因为无人接收而泄漏（缓冲长度为 1，写完即退）。
	type relateResult struct{ cards []entity.MovieSearch }
	relateCh := make(chan relateResult, 1)
	if wantRelated {
		go func() {
			cards, _ := h.Film.Related(ctx, mid) // 推荐失败不影响主信息，与原来"忽略 err"同口径
			relateCh <- relateResult{cards: cards}
		}()
	}

	d, found, err := h.Film.Detail(ctx, mid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	if !found {
		dto.Error(c, http.StatusNotFound, "movie not found")
		return
	}

	var related []entity.MovieSearch
	if wantRelated {
		related = (<-relateCh).cards
	}
	detail := dto.ToFilmDetail(d)
	h.applySourceMeta(ctx, detail.Sources)
	dto.WriteCached(c, dto.FilmDetailResp{Detail: detail, Related: dto.ToCards(related)}, 300)
}

// wantsRelated 判定是否计算相关推荐。
//
// 语义（2026-12-15）：**只有显式 `related=0` 才跳过**，缺省/其它值一律计算。
// 这个方向不能反 —— web 端调用 `GET /films/:mid` 时不带该参数，若改成"必须 related=1
// 才算推荐"，web 的相关推荐会静默变成空列表。
func wantsRelated(query string) bool {
	return query != "0"
}

// Related GET /films/:mid/related
func (h *Handlers) Related(c *gin.Context) {
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	related, err := h.Film.Related(c.Request.Context(), mid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, dto.ToCards(related), 300)
}

// Play GET /films/:mid/play?source=&episode=
func (h *Handlers) Play(c *gin.Context) {
	ctx := c.Request.Context()
	mid, ok := pathInt64(c, "mid")
	if !ok {
		dto.Error(c, http.StatusBadRequest, "invalid mid")
		return
	}
	d, found, err := h.Film.Detail(ctx, mid)
	if err != nil {
		dto.Fail(c, err)
		return
	}
	if !found {
		dto.Error(c, http.StatusNotFound, "movie not found")
		return
	}
	detail := dto.ToFilmDetail(d)
	h.applySourceMeta(ctx, detail.Sources)
	source := c.Query("source")
	episode := queryInt(c, "episode", 0)
	if source == "" && len(detail.Sources) > 0 {
		source = detail.Sources[0].Id
	}
	var current dto.Episode
	for _, s := range detail.Sources {
		if s.Id == source {
			if episode >= 0 && episode < len(s.Episodes) {
				current = s.Episodes[episode]
			}
			break
		}
	}
	related, _ := h.Film.Related(ctx, mid)
	dto.WriteCached(c, dto.PlayInfoResp{
		Detail: detail, Current: current, CurrentSource: source, CurrentEpisode: episode,
		Related: dto.ToCards(related),
	}, 120)
}

// applySourceMeta 给 sources[] 挂采集源画像：tier（质量档位）+ resolution（主分辨率）+ label（标签）。
// sources[].id 形如「采集源id:playFrom」（见 dto.toSources），按 ':' 前段去 SourceMetaMap 查。
// 三者的取数口径不同（见 ManageService.SourceMetaMap）：label 来自 collect_source（填了就有），
// tier / resolution 只有近 30 天有播放侧样本的源才有 —— 无样本时 Tier 空 = 未评、Resolution 空 = 未知。
func (h *Handlers) applySourceMeta(ctx context.Context, sources []dto.PlaySource) {
	if h.Manage == nil || len(sources) == 0 {
		return
	}
	meta := h.Manage.SourceMetaMap(ctx)
	if len(meta) == 0 {
		return
	}
	for i := range sources {
		sid := sources[i].Id
		if k := strings.IndexByte(sid, ':'); k > 0 {
			sid = sid[:k]
		}
		if m, ok := meta[sid]; ok {
			sources[i].Tier = m.Tier
			sources[i].Resolution = m.Resolution
			sources[i].Label = m.Label
		}
	}
}

// SiteConfig GET /config/site
func (h *Handlers) SiteConfig(c *gin.Context) {
	cfg, err := h.Config.SiteConfig(c.Request.Context())
	if err != nil {
		dto.Fail(c, err)
		return
	}
	dto.WriteCached(c, cfg, 600)
}

// VersionLatest GET /app/version/latest?channel=
//
// <p>可选鉴权（middleware.OptionalAuthToken）：没登录 = 0，只拿稳定版；
// 登录了才可能命中该版本的 `whitelist`（灰度）。白名单语义见 ConfigService.LatestVersion。
func (h *Handlers) VersionLatest(c *gin.Context) {
	channel := int8(queryInt(c, "channel", 0))
	dto.OK(c, h.Config.LatestVersion(c.Request.Context(), channel, c.GetInt64(middleware.CtxUserID)))
}

// TelemetryIngest POST /telemetry/events  (公开)
func (h *Handlers) TelemetryIngest(c *gin.Context) {
	ua := c.GetHeader("User-Agent")
	// 反扫描/反撞IP域名: 来源域非本站 或 bot UA → 静默丢弃(204, 不回显给攻击者, 不落库)。
	if h.Telemetry.IsNoise(c.Request.Context(), c.Request.Host, c.GetHeader("Origin"), c.GetHeader("Referer"), ua) {
		c.Status(http.StatusNoContent)
		return
	}
	var body struct {
		Events []service.IngestEvent `json:"events"`
	}
	if err := c.ShouldBindJSON(&body); err != nil {
		dto.Error(c, http.StatusBadRequest, "invalid body")
		return
	}
	srcHost := h.Telemetry.SourceHost(c.Request.Host, c.GetHeader("Origin"), c.GetHeader("Referer"))
	if err := h.Telemetry.Ingest(c.Request.Context(), body.Events, nil, c.ClientIP(), ua, srcHost); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

// SourceSpeedReport POST /source-speed/samples (公开, 限流) —— 安卓播放器源测速结果上报。
// 每次「测速」一轮一批(每源一条样本); 落库 source_speed_sample(30 天滚动保留),
// 供采集源管理页的 P90 延时标记。只认已知采集源 id(服务层过滤)。
func (h *Handlers) SourceSpeedReport(c *gin.Context) {
	var body struct {
		Samples []service.PlayerSpeedItem `json:"samples"`
	}
	if err := c.ShouldBindJSON(&body); err != nil || len(body.Samples) == 0 || len(body.Samples) > 200 {
		dto.Error(c, http.StatusBadRequest, "invalid body")
		return
	}
	if err := h.Manage.RecordPlayerSpeeds(c.Request.Context(), body.Samples); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.NoContent(c)
}

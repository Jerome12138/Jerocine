// Package tmdb TMDB(The Movie Database)检索客户端 —— 按片名(+年份)取影片横图(backdrop)。
//
// 背景: 采集源(MacCMS)的 vod_pic_slide 填充率≈0%, 上游 GoFilm 也不消费; 横图只能自建。
// 服务器直连 api.themoviedb.org 可达; 图片 image.tmdb.org 在大陆被墙 —— 所以只把
// backdrop_path 取回来, 图片本体由后台 worker 经 blobstore 下载到本地存储, 终端用户永远不直连 TMDB。
package tmdb

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// MissMark 检索无果哨兵: 写回 movie.backdrop, 避免每轮 worker 都重查同一批查不到的片。
// 对外 DTO 会把它归一为空串, 前端永远见不到这个值。
const MissMark = "-"

// Client TMDB v3/v4 API 客户端。key 可运行期热替换(管理后台维护), 为空时检索调用返回错误
// (功能关闭), 调用方无需判空客户端本体。
type Client struct {
	mu      sync.RWMutex
	apiKey  string // 空串 = 未配置; SetKey 运行期热更新(后台保存即生效)
	lang    string
	baseURL string // 默认 https://api.themoviedb.org/3, 可被配置覆盖(自建反代)
	image   string // 图片 CDN 前缀, 如 https://image.tmdb.org/t/p/
	hc      *http.Client
}

// New 构造客户端。apiKey 可为空(功能待配置), 后续经 SetKey 热更新。
func New(apiKey, lang, apiBase, imageBase string) *Client {
	if lang == "" {
		lang = "zh-CN"
	}
	if apiBase == "" {
		apiBase = "https://api.themoviedb.org/3"
	}
	if imageBase == "" {
		imageBase = "https://image.tmdb.org/t/p/"
	}
	return &Client{
		apiKey:  apiKey,
		lang:    lang,
		baseURL: strings.TrimRight(apiBase, "/"),
		image:   strings.TrimRight(imageBase, "/") + "/",
		hc:      &http.Client{Timeout: 10 * time.Second},
	}
}

// SetKey 运行期替换凭据(空串 = 关闭)。供管理后台保存/清除后热生效, 无需重启。
func (c *Client) SetKey(key string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.apiKey = key
}

// key 当前凭据快照。
func (c *Client) key() string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return c.apiKey
}

// ImageURL 由 backdrop_path 拼出 w1280 规格(轮播/详情 hero 够用)的图片 URL。
func (c *Client) ImageURL(path string) string {
	if path == "" {
		return ""
	}
	return c.image + "w1280" + path
}

// isJWTToken 判别 v4 Read Access Token(eyJ...三段式 JWT)与 v3 API Key(32 位十六进制)。
func isJWTToken(key string) bool {
	return len(key) > 100 && strings.Count(key, ".") == 2
}

// searchResp TMDB /search/{kind} 响应（拉平 movie/tv 两类结果）。
type searchResp struct {
	Results []tmdbHit `json:"results"`
}

// tmdbHit 一条搜索结果（movie 用 title/release_date；tv 用 name/first_air_date）。
type tmdbHit struct {
	ID           int64   `json:"id"`
	Title        string  `json:"title"`
	Name         string  `json:"name"`
	ReleaseDate  string  `json:"release_date"`   // movie: YYYY-MM-DD
	FirstAirDate string  `json:"first_air_date"` // tv: YYYY-MM-DD
	BackdropPath *string `json:"backdrop_path"`
	PosterPath   *string `json:"poster_path"`
	Overview     string  `json:"overview"`
}

// BackdropMatch TMDB 检索命中: 横图路径 + 条目 id + 类型(movie/tv)。
type BackdropMatch struct {
	Path string
	ID   int64
	Kind string
}

// Candidate 后台「回填横图」候选条目（先列 TMDB 搜到的条目让人挑，再按 id 回填）。
type Candidate struct {
	ID           int64  `json:"id"`
	Kind         string `json:"kind"` // movie / tv
	Title        string `json:"title"`
	Year         int    `json:"year"`
	BackdropPath string `json:"backdropPath"`
	PosterPath   string `json:"posterPath"`
	Overview     string `json:"overview"`
	Image        string `json:"image"` // w780 预览图
	Thumb        string `json:"thumb"` // w300 小图
}

// SearchBackdrop 按片名(+年份, 0=不限)检索, 返回第一个带 backdrop 的结果（含 TMDB id 与类型）。
// 先按 movie 搜(年份可精确过滤), 再试 tv, 都没有时再各做一次不带年份的兜底 —— 采集源年份
// 常见错标, 宽松兜底比精确无果更符合"有横图比没有强"的目标。
// 无命中返回 Path=MissMark。
func (c *Client) SearchBackdrop(ctx context.Context, name string, year int) (BackdropMatch, error) {
	if c.key() == "" {
		return BackdropMatch{}, fmt.Errorf("tmdb: api key not configured")
	}
	name = strings.TrimSpace(name)
	if name == "" {
		return BackdropMatch{}, fmt.Errorf("tmdb: empty query")
	}
	rateLimited := false
	for _, withYear := range []bool{true, false} {
		for _, kind := range []string{"movie", "tv"} {
			hits, limited, err := c.searchHits(ctx, kind, name, year, withYear)
			if err != nil {
				return BackdropMatch{}, err
			}
			if limited {
				rateLimited = true
				continue
			}
			for _, h := range hits {
				if h.BackdropPath != nil && *h.BackdropPath != "" {
					return BackdropMatch{Path: *h.BackdropPath, ID: h.ID, Kind: kind}, nil
				}
			}
		}
	}
	if rateLimited {
		// 有尝试被 429 挡下 → 不能判「TMDB 里没有」(MissMark 会落库成永久「无横图」且不再重查),
		// 返回错误让调用方按失败处理、下一轮/下次点击自然重试。
		return BackdropMatch{}, fmt.Errorf("tmdb: rate limited (429), 请稍后重试")
	}
	return BackdropMatch{Path: MissMark}, nil
}

// SearchCandidates 按片名(+年份)列出 TMDB 候选: movie 与 tv 都搜, 只收带横图的条目
// (后台「回填横图」弹窗先让人看清条目再点选回填)。带年份搜不到时各做一次不带年份兜底。
func (c *Client) SearchCandidates(ctx context.Context, name string, year int) ([]Candidate, error) {
	if c.key() == "" {
		return nil, fmt.Errorf("tmdb: api key not configured")
	}
	name = strings.TrimSpace(name)
	if name == "" {
		return nil, fmt.Errorf("tmdb: empty query")
	}
	out := make([]Candidate, 0, 12)
	for _, kind := range []string{"movie", "tv"} {
		hits, limited, err := c.searchHits(ctx, kind, name, year, year > 0)
		if err != nil {
			return nil, err
		}
		if limited {
			return nil, fmt.Errorf("tmdb: rate limited (429), 请稍后重试")
		}
		hasBackdrop := false
		for _, h := range hits {
			if h.BackdropPath != nil && *h.BackdropPath != "" {
				hasBackdrop = true
				break
			}
		}
		if !hasBackdrop && year > 0 {
			hits, limited, err = c.searchHits(ctx, kind, name, 0, false)
			if err != nil {
				return nil, err
			}
			if limited {
				return nil, fmt.Errorf("tmdb: rate limited (429), 请稍后重试")
			}
		}
		for _, h := range hits {
			if h.BackdropPath == nil || *h.BackdropPath == "" {
				continue
			}
			title := h.Title
			if title == "" {
				title = h.Name
			}
			cand := Candidate{
				ID: h.ID, Kind: kind, Title: title,
				Year:         yearFromDate(h.ReleaseDate, h.FirstAirDate),
				BackdropPath: *h.BackdropPath, Overview: h.Overview,
				Image: c.image + "w780" + *h.BackdropPath,
				Thumb: c.image + "w300" + *h.BackdropPath,
			}
			if h.PosterPath != nil {
				cand.PosterPath = *h.PosterPath
			}
			out = append(out, cand)
		}
	}
	if len(out) > 20 {
		out = out[:20]
	}
	return out, nil
}

// BackdropByID 按 TMDB 条目 id+类型直接取横图路径（候选中选定某条后回填用）。
// 该条目没有横图时返回 ""（调用方按 miss 处理）。
func (c *Client) BackdropByID(ctx context.Context, kind string, id int64) (string, error) {
	if c.key() == "" {
		return "", fmt.Errorf("tmdb: api key not configured")
	}
	if kind != "tv" {
		kind = "movie"
	}
	key := c.key()
	q := url.Values{}
	q.Set("language", c.lang)
	if !isJWTToken(key) {
		q.Set("api_key", key)
	}
	endpoint := c.baseURL + "/" + kind + "/" + strconv.FormatInt(id, 10) + "?" + q.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return "", err
	}
	if isJWTToken(key) {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	req.Header.Set("Accept", "application/json")
	resp, err := c.hc.Do(req)
	if err != nil {
		return "", fmt.Errorf("tmdb: request %s/%d: %w", kind, id, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("tmdb: %s/%d status %d", kind, id, resp.StatusCode)
	}
	var d struct {
		BackdropPath *string `json:"backdrop_path"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&d); err != nil {
		return "", fmt.Errorf("tmdb: decode %s/%d: %w", kind, id, err)
	}
	if d.BackdropPath == nil {
		return "", nil
	}
	return *d.BackdropPath, nil
}

// yearFromDate 从 YYYY-MM-DD / YYYY 取年份, 解析不到为 0。
func yearFromDate(dates ...string) int {
	for _, d := range dates {
		if len(d) >= 4 {
			if y, err := strconv.Atoi(d[:4]); err == nil && y > 0 {
				return y
			}
		}
	}
	return 0
}

// searchHits 单类目检索一次: withYear=false 时忽略年份过滤。
// 返回 limited=true 表示被 429 限流挡下(非「无命中」) —— 调用方据此决定是报错重试还是判未命中。
func (c *Client) searchHits(ctx context.Context, kind, name string, year int, withYear bool) (hits []tmdbHit, limited bool, err error) {
	key := c.key()
	q := url.Values{}
	q.Set("query", name)
	q.Set("language", c.lang)
	q.Set("include_adult", "false")
	q.Set("page", "1")
	if withYear && year > 0 {
		if kind == "movie" {
			q.Set("year", strconv.Itoa(year))
		} else {
			q.Set("first_air_date_year", strconv.Itoa(year))
		}
	}
	// 鉴权二选一: v4 Read Access Token(三段式长 JWT)走 Bearer 头;
	// 常见的 v3 API Key(32 位十六进制)走 api_key 查询参数, 放 Bearer 头会 401。
	if !isJWTToken(key) {
		q.Set("api_key", key)
	}
	endpoint := c.baseURL + "/search/" + kind + "?" + q.Encode()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil, false, err
	}
	if isJWTToken(key) {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	req.Header.Set("Accept", "application/json")

	resp, err := c.hc.Do(req)
	if err != nil {
		return nil, false, fmt.Errorf("tmdb: request %s: %w", kind, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusTooManyRequests {
		// 免费档限流: 交调用方节奏消化(但绝不能被当成「无命中」写 miss 哨兵)
		log.Printf("tmdb: 429 rate limited on %s search", kind)
		return nil, true, nil
	}
	if resp.StatusCode != http.StatusOK {
		return nil, false, fmt.Errorf("tmdb: %s search status %d", kind, resp.StatusCode)
	}
	var out searchResp
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return nil, false, fmt.Errorf("tmdb: decode %s: %w", kind, err)
	}
	return out.Results, false, nil
}

// authResp /authentication 的响应(只关心 success)。
type authResp struct {
	Success bool `json:"success"`
}

// Verify 校验候选凭据是否有效(v3 key / v4 token 均可), 供管理后台保存前验真,
// 避免存进一个错 key 之后横图静默不回填。网络错误原样返回, 由调用方提示重试。
func (c *Client) Verify(ctx context.Context, key string) error {
	key = strings.TrimSpace(key)
	if key == "" {
		return fmt.Errorf("tmdb: empty key")
	}
	endpoint := c.baseURL + "/authentication"
	if !isJWTToken(key) {
		endpoint += "?" + url.Values{"api_key": {key}}.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return err
	}
	if isJWTToken(key) {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	req.Header.Set("Accept", "application/json")

	resp, err := c.hc.Do(req)
	if err != nil {
		return fmt.Errorf("tmdb: verify request: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusUnauthorized {
		return fmt.Errorf("tmdb: key 无效(401), 请检查后重试")
	}
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("tmdb: verify status %d", resp.StatusCode)
	}
	var out authResp
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return fmt.Errorf("tmdb: decode verify: %w", err)
	}
	if !out.Success {
		return fmt.Errorf("tmdb: key 无效, 请检查后重试")
	}
	return nil
}

// yearSearchResp /search/{movie,tv} 的**精简**响应：只需要日期字段，
// 故不复用既有 searchResp（避免为取年份去动横图相关的结构）。
type yearSearchResp struct {
	Results []struct {
		Title        string `json:"title"`
		Name         string `json:"name"`
		ReleaseDate  string `json:"release_date"`
		FirstAirDate string `json:"first_air_date"`
	} `json:"results"`
}

// SearchYear 按片名查年份（先 movie 再 tv），供「年份脏值异步核实」使用。
//
// 口径与 searchOne 保持一致：鉴权二选一（v3 api_key / v4 Bearer）；429 视为"本轮跳过"
// （返回 0 且无错，交给调用方节奏消化）；无 key / 无命中 / 解析失败均返回 0。
func (c *Client) SearchYearNamed(ctx context.Context, name string) (int, string, error) {
	key := c.key()
	name = strings.TrimSpace(name)
	if key == "" || name == "" {
		return 0, "", nil
	}
	for _, kind := range []string{"movie", "tv"} {
		q := url.Values{}
		q.Set("query", name)
		q.Set("language", c.lang)
		q.Set("include_adult", "false")
		q.Set("page", "1")
		if !isJWTToken(key) {
			q.Set("api_key", key)
		}
		endpoint := c.baseURL + "/search/" + kind + "?" + q.Encode()
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
		if err != nil {
			return 0, "", err
		}
		if isJWTToken(key) {
			req.Header.Set("Authorization", "Bearer "+key)
		}
		req.Header.Set("Accept", "application/json")
		resp, err := c.hc.Do(req)
		if err != nil {
			return 0, "", fmt.Errorf("tmdb: year search %s: %w", kind, err)
		}
		if resp.StatusCode == http.StatusTooManyRequests {
			resp.Body.Close()
			log.Printf("tmdb: 429 rate limited on %s year search", kind)
			return 0, "", nil
		}
		if resp.StatusCode != http.StatusOK {
			resp.Body.Close()
			return 0, "", fmt.Errorf("tmdb: %s year search status %d", kind, resp.StatusCode)
		}
		var out yearSearchResp
		err = json.NewDecoder(resp.Body).Decode(&out)
		resp.Body.Close()
		if err != nil {
			return 0, "", fmt.Errorf("tmdb: decode %s year: %w", kind, err)
		}
		for _, r := range out.Results {
			d := r.ReleaseDate
			if d == "" {
				d = r.FirstAirDate
			}
			if len(d) >= 4 {
				if y, e := strconv.Atoi(d[:4]); e == nil && y > 0 {
					t := r.Title
					if t == "" {
						t = r.Name
					}
					return y, t, nil
				}
			}
		}
	}
	return 0, "", nil
}

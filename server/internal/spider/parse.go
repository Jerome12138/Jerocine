package spider

import (
	"log"
	"regexp"
	"strconv"
	"strings"
	"time"

	"server/internal/domain"
	"server/internal/domain/entity"
)

var reYear4 = regexp.MustCompile(`[1-9][0-9]{3}`)

// rePubDate 从源站 vod_pubdate 的开头抠 ISO 日期前缀(年 / 年月 / 年月日三档)。
// 刻意用 ^ 锚定开头 —— 源站值形如 "2026-09-11(中国大陆)" / "2026-07(日本)",
// 锚定后括号里的地区后缀自然被丢弃, 不必额外写剥后缀的逻辑。
var rePubDate = regexp.MustCompile(`^([0-9]{4})(?:-([0-9]{2}))?(?:-([0-9]{2}))?`)

// toMovie 把 maccms 详情映射为领域影片实体。
func toMovie(d filmDetail) *entity.Movie {
	return &entity.Movie{
		Mid: int64(d.VodID), Cid: int64(d.TypeID), Pid: int64(d.TypeID1), Name: d.VodName, SubTitle: d.VodSub,
		CName: d.TypeName, EnName: d.VodEn, Initial: d.VodLetter, ClassTag: d.VodClass,
		Area: d.VodArea, Language: d.VodLang, Year: parseYear(d.VodPubDate, string(d.VodYear)),
		PubDate: parsePubDate(d.VodPubDate),
		Actor:   d.VodActor, Director: d.VodDirector, Writer: d.VodWriter, Content: d.VodContent,
		DbId: int64(d.VodDouBanID), DbScore: parseScore(string(d.VodDouBanScore), string(d.VodScore)), Hits: int64(d.VodHits),
		State: d.VodState, Remarks: d.VodRemarks, Cover: d.VodPic,
		PlayFrom:     splitNonEmpty(d.VodPlayFrom, firstNonEmpty(d.VodPlayNote, "$$$")),
		DownFrom:     d.VodDownFrom,
		ReleaseStamp: int64(d.VodTimeAdd), UpdateStamp: parseTimeUnix(d.VodTime),
	}
}

type playGroup struct {
	Name     string
	Episodes []entity.Episode
}

// parsePlayGroups 按分组分隔符 note 把 from/url 对齐(先 zip 再过滤, 避免旧实现过滤后错位),
// 仅保留含 m3u8/mp4 的分组。
func parsePlayGroups(playFrom, playURL, note string) []playGroup {
	if note == "" {
		note = "$$$"
	}
	names := strings.Split(playFrom, note)
	groups := strings.Split(playURL, note)
	out := make([]playGroup, 0, len(groups))
	for i, g := range groups {
		if !strings.Contains(g, ".m3u8") && !strings.Contains(g, ".mp4") {
			continue
		}
		name := ""
		if i < len(names) {
			name = strings.TrimSpace(names[i])
		}
		if name == "" {
			name = "线路" + strconv.Itoa(i+1)
		}
		out = append(out, playGroup{Name: name, Episodes: splitEpisodes(g)})
	}
	return out
}

// splitEpisodes 把一组播放串("名$链接#名$链接")拆成集列表。
func splitEpisodes(group string) []entity.Episode {
	parts := strings.Split(group, "#")
	eps := make([]entity.Episode, 0, len(parts))
	for _, p := range parts {
		if p == "" {
			continue
		}
		if i := strings.IndexByte(p, '$'); i >= 0 {
			eps = append(eps, entity.Episode{Episode: p[:i], Link: p[i+1:]})
		} else {
			eps = append(eps, entity.Episode{Episode: "正片", Link: p})
		}
	}
	return eps
}

// buildPlaySources 把一部影片的播放分组映射为多源行。
// master(mid!=nil): 按 mid 关联, match_key=hash(片名)。
// slave(mid==nil): 额外按 hash(dbId) 再存一份以提高跨站匹配率; 跳过"解说"类。
// isCommentary 是否「解说」类（2026-11-18 用户定，O6）。
//
// 判定：**类型名或片名**任一含「解说」即可（实测 `[电影解说]` 有时在片名里、TypeName 却是普通电影类）。
// 目的：
//  1. **不生成豆瓣 key** —— 否则解说会按正片 douban id 被并进正片（实测 300/324 解说 mk 带正片豆瓣 id）；
//  2. **不写 `source_douban_id`** —— 清掉这个"正片豆瓣号"，避免后续按豆瓣 id 的匹配再次污染；
//  3. 解说只能靠**名字键**独立成片（作为单独片名呈现，不挂正片）。
func isCommentary(name, typeName string) bool {
	return strings.Contains(typeName, "解说") || strings.Contains(name, "解说")
}

func buildPlaySources(d filmDetail, siteId string, mid *int64) []entity.MoviePlaySource {
	cmt := isCommentary(d.VodName, d.TypeName)
	if cmt && d.VodDouBanID > 0 {
		// O6（2026-11-18 用户定）：解说**不挂在正片下**，且**必须作为单独片名呈现**。
		// 隔离靠"名字键"：解说名含「解说」⇒ hash 与正片不同 ⇒ 天然不合并。
		// 若出现"按名匹配上了正片"，只可能是：① 解说名称缺「解说」标识（被当正片名）② 类型归类错。
		// 这两种都要**人工核对**，此处打痕以便排查（不自动改归属，避免误伤主站解说自己的片）。
		log.Printf("[spider] 解说带豆瓣id需核对: name=%q type=%q douban=%d site=%s（是名称缺「解说」标识，还是类型归类错？）",
			d.VodName, d.TypeName, d.VodDouBanID, siteId)
	}
	groups := parsePlayGroups(d.VodPlayFrom, d.VodPlayURL, d.VodPlayNote)
	if len(groups) == 0 {
		return nil
	}
	keys := []string{domain.GenerateHashKey(d.VodName)}
	if mid == nil && d.VodDouBanID > 0 && !cmt { // O6：解说不生成豆瓣 key，避免与正片合并
		keys = append(keys, domain.GenerateHashKey(int64(d.VodDouBanID)))
	}
	// 上游元数据（000052，2026-11-14）：**可空**落库，存量行不回填（不触发全库重采）。
	// 用途：判定双写副本时直接用 `hash(source_name)` / `hash(source_douban_id)` 得到两个键，
	// 不再依赖"我们库内是否有这部片"（此前反推只能到 ≈69.8%）。
	// 两种键的行**都带上** —— 它们描述的是**上游这部片**、不是某一个键 ⇒ 任一行都能自证身份。
	var srcName *string
	if d.VodName != "" {
		v := d.VodName
		srcName = &v
	}
	var srcDouban *int64
	if d.VodDouBanID > 0 && !cmt { // O6：解说清空 source_douban_id（防按豆瓣 id 再次污染）
		v := int64(d.VodDouBanID)
		srcDouban = &v
	}
	out := make([]entity.MoviePlaySource, 0, len(groups)*len(keys))
	for ki, k := range keys {
		// DupCopy（2026-11-13）：**按"这个键的来源"标，不做任何判断** —— `keys[0]` 恒由 `d.VodName` 生成
		// （片名键 ⇒ 主份 0），其余键由 `d.VodDouBanID` 生成（豆瓣键 ⇒ 副本 1）。
		// 口径含义与用途见 `entity.MoviePlaySource.DupCopy` 与迁移 000050。
		dup := int8(0)
		if ki > 0 {
			dup = 1
		}
		for _, g := range groups {
			out = append(out, entity.MoviePlaySource{
				Mid: mid, SiteId: siteId, MatchKey: k, SourceVodID: int64(d.VodID),
				PlayFrom: g.Name, Episodes: g.Episodes, DupCopy: dup,
				SourceName: srcName, SourceDoubanID: srcDouban,
			})
		}
	}
	return out
}

// jsonEpisodeCount 取该影片最长线路的集数(供搜索预览展示, 与播放装配口径一致: 仅含 m3u8/mp4 线路)。
func jsonEpisodeCount(d filmDetail) int {
	max := 0
	for _, g := range parsePlayGroups(d.VodPlayFrom, d.VodPlayURL, d.VodPlayNote) {
		if n := len(g.Episodes); n > max {
			max = n
		}
	}
	return max
}

// xmlEpisodeCount 同 jsonEpisodeCount, XML 形态。
func xmlEpisodeCount(v videoDetail) int {
	max := 0
	for _, dd := range v.DL.DD {
		if !strings.Contains(dd.Value, ".m3u8") && !strings.Contains(dd.Value, ".mp4") {
			continue
		}
		if n := len(splitEpisodes(dd.Value)); n > max {
			max = n
		}
	}
	return max
}

// parseCategories 扁平化 maccms 分类(默认展示)。
func parseCategories(list []filmClass) []entity.Category {
	out := make([]entity.Category, 0, len(list))
	for i, c := range list {
		out = append(out, entity.Category{Id: int64(c.TypeID), Pid: int64(c.TypePid), Name: c.TypeName, Show: true, SidebarShow: true, FilmVisible: true, Sort: i})
	}
	return out
}

// ---- XML ----

func xmlToMovie(v videoDetail) *entity.Movie {
	return &entity.Movie{
		Mid: v.ID, Cid: v.Tid, Name: v.Name.Text, CName: v.Type, Cover: v.Pic,
		Language: v.Lang, Area: v.Area, Year: parseYear(v.Year, v.Year), State: v.State,
		Remarks: v.Note.Text, Actor: v.Actor.Text, Director: v.Director.Text, Content: v.Des.Text,
	}
}

func xmlPlaySources(v videoDetail, siteId string, mid *int64) []entity.MoviePlaySource {
	out := make([]entity.MoviePlaySource, 0, len(v.DL.DD))
	key := domain.GenerateHashKey(v.Name.Text)
	for _, dd := range v.DL.DD {
		if !strings.Contains(dd.Value, ".m3u8") && !strings.Contains(dd.Value, ".mp4") {
			continue
		}
		name := dd.Flag
		if name == "" {
			name = "线路"
		}
		out = append(out, entity.MoviePlaySource{
			Mid: mid, SiteId: siteId, MatchKey: key, SourceVodID: v.ID,
			PlayFrom: name, Episodes: splitEpisodes(dd.Value),
		})
	}
	return out
}

// ---- helpers ----

func parseScore(douban, vod string) float64 {
	if f, err := strconv.ParseFloat(strings.TrimSpace(douban), 64); err == nil && f > 0 {
		return f
	}
	if f, err := strconv.ParseFloat(strings.TrimSpace(vod), 64); err == nil {
		return f
	}
	return 0
}

func parseYear(pubDate, fallback string) int {
	if y := reYear4.FindString(pubDate); y != "" {
		n, _ := strconv.Atoi(y)
		return n
	}
	if y := reYear4.FindString(fallback); y != "" {
		n, _ := strconv.Atoi(y)
		return n
	}
	return 0
}

// parsePubDate 把源站 vod_pubdate 规范化为 ISO 前缀串 —— 保留源站给出的精度, 绝不臆造:
// "2026-09-11(中国大陆)" → "2026-09-11"; "2026-07(日本)" → "2026-07"; "2007" → "2007"。
// 月/日越界时降级到更高的精度段(如 "2026-13-01" → "2026"); 无法解析返回空串。
// ISO 前缀的字典序等于时间序, 故结果列可直接参与 ORDER BY。
func parsePubDate(s string) string {
	m := rePubDate.FindStringSubmatch(strings.TrimSpace(s))
	if m == nil {
		return ""
	}
	y, mo, day := m[1], m[2], m[3]
	if mo == "" {
		return y
	}
	if month, err := strconv.Atoi(mo); err != nil || month < 1 || month > 12 {
		return y
	}
	if day == "" {
		return y + "-" + mo
	}
	if d, err := strconv.Atoi(day); err != nil || d < 1 || d > 31 {
		return y + "-" + mo
	}
	return y + "-" + mo + "-" + day
}

func parseTimeUnix(s string) int64 {
	s = strings.TrimSpace(s)
	if s == "" {
		return 0
	}
	if t, err := time.ParseInLocation("2006-01-02 15:04:05", s, time.Local); err == nil {
		return t.Unix()
	}
	return 0
}

func splitNonEmpty(s, sep string) entity.StringSlice {
	if s == "" {
		return nil
	}
	parts := strings.Split(s, sep)
	out := make(entity.StringSlice, 0, len(parts))
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

func firstNonEmpty(a, b string) string {
	if a != "" {
		return a
	}
	return b
}

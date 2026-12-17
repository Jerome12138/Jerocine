package spider

import (
	"context"
	"net/http"
	"strings"
	"testing"
)

func TestParseDetailJSON(t *testing.T) {
	body := []byte(`{"code":1,"pagecount":10,"total":195,"list":[
		{"vod_id":1,"vod_name":"片A","vod_play_from":"snm3u8","vod_play_url":"第1集$https://cdn.x/a/1.m3u8#第2集$https://cdn.x/a/2.m3u8"},
		{"vod_id":2,"vod_name":"片B"},
		{"vod_id":3,"vod_name":"片C"}]}`)
	films, pageCount, total, sample, err := parseDetailJSON(body)
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if films != 3 || pageCount != 10 || total != 195 {
		t.Fatalf("films=%d pageCount=%d total=%d", films, pageCount, total)
	}
	if sample != "https://cdn.x/a/1.m3u8" {
		t.Fatalf("sample m3u8 = %q", sample)
	}
}

func TestParseDetailJSON_NoM3u8(t *testing.T) {
	body := []byte(`{"code":1,"pagecount":2,"list":[{"vod_id":1,"vod_name":"片A","vod_play_from":"mp4","vod_play_url":"正片$https://x/a.mp4"}]}`)
	_, _, _, sample, err := parseDetailJSON(body)
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if sample != "" {
		t.Fatalf("expected no m3u8 sample, got %q", sample)
	}
}

func TestParseDetailXML(t *testing.T) {
	body := []byte(`<?xml version="1.0" encoding="utf-8"?>
<rss version="5.1"><list page="1" pagecount="5" pagesize="20" recordcount="100">
  <video><id>1</id><name><![CDATA[片A]]></name></video>
  <video><id>2</id><name><![CDATA[片B]]></name></video>
</list></rss>`)
	films, pageCount, err := parseDetailXML(body)
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if films != 2 || pageCount != 5 {
		t.Fatalf("films=%d pageCount=%d", films, pageCount)
	}
}

func TestParseDetailMalformed(t *testing.T) {
	if _, _, _, _, err := parseDetailJSON([]byte(`not json`)); err == nil {
		t.Fatal("expected parse error for malformed JSON")
	}
	if _, _, err := parseDetailXML([]byte(`<rss><broken`)); err == nil {
		t.Fatal("expected parse error for malformed XML")
	}
}

// 按片名搜索参数: ac=detail + pg + wd(关键字)。
func TestSearchParams(t *testing.T) {
	p := searchParams(2, "凡人修仙传")
	if p.Get("ac") != "detail" {
		t.Fatalf("ac=%q want detail", p.Get("ac"))
	}
	if p.Get("pg") != "2" {
		t.Fatalf("pg=%q want 2", p.Get("pg"))
	}
	if p.Get("wd") != "凡人修仙传" {
		t.Fatalf("wd=%q want 凡人修仙传", p.Get("wd"))
	}
}

// 按 vodId 精确取详情参数: ac=detail + ids(逗号分隔)。
func TestIdsParams(t *testing.T) {
	p := idsParams("12,34,56")
	if p.Get("ac") != "detail" {
		t.Fatalf("ac=%q want detail", p.Get("ac"))
	}
	if p.Get("ids") != "12,34,56" {
		t.Fatalf("ids=%q want 12,34,56", p.Get("ids"))
	}
	if p.Get("wd") != "" || p.Get("pg") != "" {
		t.Fatalf("ids 精确取片不应带 wd/pg: %v", p)
	}
}

// joinIds: 拼逗号串, 跳过非正数。
func TestJoinIds(t *testing.T) {
	if got := joinIds([]int64{12, 34, 56}); got != "12,34,56" {
		t.Fatalf("joinIds=%q want 12,34,56", got)
	}
	if got := joinIds([]int64{0, 7, -1, 9}); got != "7,9" {
		t.Fatalf("joinIds 应跳过非正数, got %q want 7,9", got)
	}
	if got := joinIds(nil); got != "" {
		t.Fatalf("joinIds(nil)=%q want 空", got)
	}
	if got := joinIds([]int64{0, -5}); got != "" {
		t.Fatalf("全非正数应为空, got %q", got)
	}
}

// 源返回纯文本(如 okzyw 的「暂不支持搜索」): 给可读错误, 而非 json 语法错误。
func TestBadJSONBody_PlainText(t *testing.T) {
	err := badJSONBody([]byte("暂不支持搜索"), "按名搜索")
	if err == nil {
		t.Fatal("expected error for non-JSON body")
	}
	if !strings.Contains(err.Error(), "不支持") {
		t.Fatalf("error should be human-readable, got %q", err.Error())
	}
}

// 空响应体(源站故障/反爬)。
func TestBadBody_Empty(t *testing.T) {
	if err := badJSONBody([]byte("  \n"), "按名搜索"); err == nil || !strings.Contains(err.Error(), "为空") {
		t.Fatalf("expected empty-body error, got %v", err)
	}
	if err := badXMLBody(nil, "按名搜索"); err == nil {
		t.Fatal("expected error for empty XML body")
	}
}

// 正常 JSON(对象/数组)与 XML 首字符应放行。
func TestBadBody_OK(t *testing.T) {
	if err := badJSONBody([]byte(`{"code":1}`), "采集"); err != nil {
		t.Fatalf("json object should pass: %v", err)
	}
	if err := badJSONBody([]byte(`[]`), "采集"); err != nil {
		t.Fatalf("json array should pass: %v", err)
	}
	if err := badXMLBody([]byte("<rss/>"), "采集"); err != nil {
		t.Fatalf("xml should pass: %v", err)
	}
}

// parseDetailJSON 对纯文本也应报可读错误(不暴露 json 语法细节)。
func TestParseDetailJSON_PlainText(t *testing.T) {
	_, _, _, _, err := parseDetailJSON([]byte("暂不支持搜索"))
	if err == nil || !strings.Contains(err.Error(), "可解析") {
		t.Fatalf("expected readable error, got %v", err)
	}
}

// 采集请求必须带浏览器 UA：Go 默认 Go-http-client/1.1 会被部分源站(非凡/电影天堂)WAF 403。
func TestNewGetRequest_BrowserUA(t *testing.T) {
	req, err := newGetRequest(context.Background(), "https://example.com/api.php/provide/vod/?ac=detail&pg=1")
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if req.Method != http.MethodGet {
		t.Fatalf("method=%q want GET", req.Method)
	}
	ua := req.Header.Get("User-Agent")
	if ua != browserUA {
		t.Fatalf("UA=%q want %q", ua, browserUA)
	}
	if strings.Contains(ua, "Go-http-client") {
		t.Fatalf("UA 不应是 Go 默认值: %q", ua)
	}
}

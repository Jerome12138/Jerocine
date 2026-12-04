package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"

	"server/internal/domain/entity"
	"server/internal/live"
)

// ---- 重新拉取的失败语义（RefreshChannelsResult.FetchFailed） ----
//
// 以前「回源失败」与「源真的没有频道」都是 total=0 且 err=nil，前端只能提示
// 「共 0 个频道」，用户会以为源空了。两者必须能区分。

// 回源失败 → FetchFailed=true，且不得改动现有缓存（旧数据继续服务）。
func TestRefreshSourceChannels_marksFetchFailed(t *testing.T) {
	// 指向一个必然连不上的地址（端口 1）→ client.Fetch 报错
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "坏源", URL: "http://127.0.0.1:1/list.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, nil, live.NewClient())

	res, err := svc.RefreshSourceChannels(context.Background(), 9)
	if err != nil {
		t.Fatalf("回源失败不应向上抛错（前端要拿 fetchFailed 分支）: %v", err)
	}
	if !res.FetchFailed {
		t.Fatal("回源失败必须置 FetchFailed，否则前端会说「共 0 个频道」")
	}
	if res.Total != 0 {
		t.Fatalf("失败时 Total 应为 0, got %d", res.Total)
	}
}

// 回源成功但解析出 0 个频道 → FetchFailed=false（这是「源真的空了」，不是失败）。
func TestRefreshSourceChannels_emptyButNotFailed(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("#EXTM3U\n")) // 合法但 0 频道
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		10: {Id: 10, Name: "空源", URL: srv.URL + "/list.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, nil, live.NewClient())

	res, err := svc.RefreshSourceChannels(context.Background(), 10)
	if err != nil {
		t.Fatalf("RefreshSourceChannels: %v", err)
	}
	if res.FetchFailed {
		t.Fatal("拉到空表不算失败（源确实没有频道），不能骗用户说拉取失败")
	}
	if res.Total != 0 {
		t.Fatalf("want Total=0, got %d", res.Total)
	}
}

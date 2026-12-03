package live

import (
	"strings"
	"testing"
)

const miguRootJSON = `{"code":200,"message":"ok","body":{
 "liveList":[
   {"name":"热门","vomsID":"v-hot"},
   {"name":"体育","vomsID":"v-sport"},
   {"name":"央视","vomsID":"v-cctv"},
   {"name":"卫视","vomsID":"v-sat"}
 ],
 "dataList":[
   {"name":"CCTV1综合","pID":"608807420","pics":{"highResolutionV":"https://p/1v.jpg","highResolutionH":"https://p/1h.jpg"}},
   {"name":"CCTV3综艺","pID":"111111","pics":{"highResolutionV":"jpg"}}
 ],
 "nowVomsId":"v-cctv"}}`

const miguSportJSON = `{"code":200,"body":{"dataList":[
 {"name":"CCTV5体育","pID":"641886683","pics":{"highResolutionV":"https://p/5.jpg"}},
 {"name":"CCTV5+体育赛事","pID":"641886773"}
]}}`

func TestParseMiguCategories(t *testing.T) {
	cats, err := ParseMiguCategories([]byte(miguRootJSON))
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if len(cats) != 4 {
		t.Fatalf("分类数 = %d, want 4", len(cats))
	}
	if cats[0].Name != "热门" || cats[0].VomsID != "v-hot" {
		t.Fatalf("首个分类 = %+v", cats[0])
	}
}

func TestParseMiguCategories_errorCode(t *testing.T) {
	// 实测上游退化时会回 200 但 liveList 只有 1 条；真正错误码时直接报错
	if _, err := ParseMiguCategories([]byte(`{"code":410,"message":"liveList is empty"}`)); err == nil {
		t.Fatal("code=410 应报错")
	}
}

func TestParseMiguChannels(t *testing.T) {
	chs, err := ParseMiguChannels([]byte(miguRootJSON))
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if len(chs) != 2 {
		t.Fatalf("频道数 = %d, want 2", len(chs))
	}
	if chs[0].PID != "608807420" || chs[0].Name != "CCTV1综合" {
		t.Fatalf("首条 = %+v", chs[0])
	}
	// 台标只接受 http(s)：上游退化时会给 "jpg" 这种只有后缀的值
	if chs[0].Logo != "https://p/1v.jpg" {
		t.Fatalf("台标 = %q, want 竖版地址", chs[0].Logo)
	}
	if chs[1].Logo != "" {
		t.Fatalf("占位台标应被丢弃, got %q", chs[1].Logo)
	}
}

func TestParseMiguChannels_skipsEmpty(t *testing.T) {
	chs, err := ParseMiguChannels([]byte(`{"code":200,"body":{"dataList":[
		{"name":"","pID":"1"},{"name":"x","pID":""},{"name":"ok","pID":"2"}]}}`))
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if len(chs) != 1 || chs[0].PID != "2" {
		t.Fatalf("应只保留完整条目, got %+v", chs)
	}
}

func TestBuildMiguChannels_priorityAndDedup(t *testing.T) {
	cats := []MiguCategory{
		{Name: "热门", VomsID: "v-hot"},
		{Name: "体育", VomsID: "v-sport"},
		{Name: "央视", VomsID: "v-cctv"},
	}
	byVoms := map[string][]MiguRaw{
		"v-hot":   {{Name: "CCTV1综合", PID: "608807420"}},
		"v-sport": {{Name: "CCTV5体育", PID: "641886683"}},
		"v-cctv":  {{Name: "CCTV1综合", PID: "608807420"}, {Name: "CCTV2财经", PID: "608807421"}},
	}
	chs := BuildMiguChannels(cats, byVoms, true)
	if len(chs) != 3 {
		t.Fatalf("去重后应 3 条, got %d: %+v", len(chs), chs)
	}
	// 央视优先：CCTV1 归到「央视」而不是「热门」
	if chs[0].Group != "央视" || chs[0].PID != "608807420" {
		t.Fatalf("首条应归央视: %+v", chs[0])
	}
	// 顺序：央视(2 条) → 体育 → 热门(已被去重夺走，剩 0)
	if chs[2].Group != "体育" {
		t.Fatalf("第三条应为体育, got %+v", chs[2])
	}
}

func TestBuildMiguChannels_virtualURL(t *testing.T) {
	chs := BuildMiguChannels(
		[]MiguCategory{{Name: "央视", VomsID: "v"}},
		map[string][]MiguRaw{"v": {{Name: "CCTV1", PID: "608807420"}}}, true)
	if len(chs) != 1 {
		t.Fatalf("want 1, got %d", len(chs))
	}
	if chs[0].URL != "migu://608807420?f=flv" {
		t.Fatalf("url = %q", chs[0].URL)
	}
	if !IsMiguVirtualURL(chs[0].URL) {
		t.Fatal("应识别为咪咕虚拟地址")
	}

	hls := BuildMiguChannels(
		[]MiguCategory{{Name: "央视", VomsID: "v"}},
		map[string][]MiguRaw{"v": {{Name: "CCTV1", PID: "608807420"}}}, false)
	if hls[0].URL != "migu://608807420?f=hls" {
		t.Fatalf("hls url = %q", hls[0].URL)
	}
}

func TestMiguVirtualURL_dirtyPID(t *testing.T) {
	// 脏 pid 也必须拼出 schema 可识别的地址（否则端侧判不出 migu scheme）
	u := MiguVirtualURL("60 88:07", "flv")
	if !strings.HasPrefix(u, "migu:") {
		t.Fatalf("url = %q", u)
	}
	if !IsMiguVirtualURL(u) {
		t.Fatalf("应识别为 migu, got %q", u)
	}
}

func TestIsDegenerateMiguTree(t *testing.T) {
	// 实测退化的真实形态：1 分类 1 频道 + pID 全 1
	degraded := []MiguChannel{{Name: "CCTV3综艺", Group: "央视", PID: "111111"}}
	if !IsDegenerateMiguTree(degraded) {
		t.Fatal("1 条频道应判为退化")
	}

	// 数量够但过半是占位号 → 仍算退化
	placeholderHeavy := make([]MiguChannel, 0, 20)
	for i := 0; i < 20; i++ {
		placeholderHeavy = append(placeholderHeavy, MiguChannel{PID: "111111"})
	}
	if !IsDegenerateMiguTree(placeholderHeavy) {
		t.Fatal("占位号过半应判为退化")
	}

	// 正常量级 + 真实 pid → 不退化
	healthy := make([]MiguChannel, 0, 40)
	for i := 0; i < 40; i++ {
		healthy = append(healthy, MiguChannel{PID: "6088074" + string(rune('0'+i%10))})
	}
	if IsDegenerateMiguTree(healthy) {
		t.Fatal("正常列表不应判为退化")
	}
}

package live

import (
	"bytes"
	"compress/gzip"
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// 构造一个返回固定字节的测试服务器。
func epgTestServer(t *testing.T, body []byte, contentType string) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if contentType != "" {
			w.Header().Set("Content-Type", contentType)
		}
		_, _ = w.Write(body)
	}))
	t.Cleanup(srv.Close)
	return srv
}

func gzipBytes(t *testing.T, raw []byte) []byte {
	t.Helper()
	var buf bytes.Buffer
	zw := gzip.NewWriter(&buf)
	if _, err := zw.Write(raw); err != nil {
		t.Fatalf("gzip write: %v", err)
	}
	if err := zw.Close(); err != nil {
		t.Fatalf("gzip close: %v", err)
	}
	return buf.Bytes()
}

const epgXMLSample = `<?xml version="1.0" encoding="UTF-8"?><tv><channel id="1"><display-name>测试台</display-name></channel></tv>`

// .gz 文件分发（Content-Type: application/gzip，非 Content-Encoding）必须被自动解压，
// 否则二进制会被当文本交给 XML 解析 → 必然失败 → 节目单恒空。
func TestFetchBig_gunzipsGzFile(t *testing.T) {
	gz := gzipBytes(t, []byte(epgXMLSample))
	srv := epgTestServer(t, gz, "application/gzip")

	got, err := NewClient().FetchBig(context.Background(), srv.URL)
	if err != nil {
		t.Fatalf("FetchBig: %v", err)
	}
	if got != epgXMLSample {
		t.Fatalf("解压结果不符\n got=%q\nwant=%q", got, epgXMLSample)
	}
}

// 明文 XML 原样返回（不被魔数误伤）。
func TestFetchBig_plainTextUntouched(t *testing.T) {
	srv := epgTestServer(t, []byte(epgXMLSample), "text/xml; charset=utf-8")
	got, err := NewClient().FetchBig(context.Background(), srv.URL)
	if err != nil {
		t.Fatalf("FetchBig: %v", err)
	}
	if got != epgXMLSample {
		t.Fatalf("明文被改动: %q", got)
	}
}

// 坏 gz（魔数对但内容坏）不能 panic，也不能把程序带崩：保留原体交上层报错。
func TestFetchBig_corruptGzDoesNotPanic(t *testing.T) {
	bad := []byte{0x1f, 0x8b, 0x08, 0x00, 0xde, 0xad, 0xbe, 0xef}
	srv := epgTestServer(t, bad, "application/gzip")
	got, err := NewClient().FetchBig(context.Background(), srv.URL)
	if err != nil {
		t.Fatalf("FetchBig 不应因坏 gz 报错: %v", err)
	}
	if !bytes.Equal([]byte(got), bad) {
		t.Fatalf("坏 gz 应保留原体")
	}
}

// m3u 小体积走 Fetch（8s client），gz 同样可解 —— 两条路径共用解压逻辑。
func TestFetch_alsoGunzips(t *testing.T) {
	raw := "#EXTM3U\n#EXTINF:-1,CCTV1\nhttp://x/1.m3u8\n"
	srv := epgTestServer(t, gzipBytes(t, []byte(raw)), "application/gzip")
	got, err := NewClient().Fetch(context.Background(), srv.URL)
	if err != nil {
		t.Fatalf("Fetch: %v", err)
	}
	if !strings.Contains(got, "CCTV1") {
		t.Fatalf("解压后应含频道名: %q", got)
	}
}

// 非 200 必须报错（沿用原语义）。
func TestFetchBig_nonOKStatus(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNotFound)
	}))
	defer srv.Close()
	if _, err := NewClient().FetchBig(context.Background(), srv.URL); err == nil {
		t.Fatal("404 应报错")
	}
}

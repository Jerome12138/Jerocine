package live

import (
	"bytes"
	"compress/gzip"
	"context"
	"fmt"
	"io"
	"net/http"
	"time"
)

// Client 直播源拉取客户端（m3u 播放列表文本 / XMLTV 节目单）。
type Client struct {
	hc *http.Client
	// hcBig 大体积文本（EPG 节目单）专用：超时放宽，不与 m3u 的 8s 共用。
	// 实测 epg.pw 全量 CN 节目单明文 7.85MB / 约 12s，gz 384KB / 约 3s ——
	// 用 8s 那个 client 会必然超时，故单开一条。
	hcBig *http.Client
}

// NewClient 构造。清单文件小（几十 KB 级）；冷缓存时频道列表会逐源串行替抓，
// 20s 的坏源会把直播首开拖到分钟级 —— 2026-11-05 起收紧为 8s（拉不动的源由负缓存兜底）。
func NewClient() *Client {
	return &Client{
		hc:    &http.Client{Timeout: 8 * time.Second},
		hcBig: &http.Client{Timeout: 45 * time.Second},
	}
}

// Fetch 拉取 m3u 文本（body 上限 16MB，防异常源拖垮内存；8s 超时）。
func (c *Client) Fetch(ctx context.Context, url string) (string, error) {
	return c.do(ctx, c.hc, url, 16<<20, 16<<20)
}

// FetchBig 拉取大体积文本（XMLTV 节目单；45s 超时）。
//
// 与 Fetch 分开的唯一原因是超时：节目单明文动辄数 MB、十几秒，套 8s 必挂。
// 压缩包上限仍按 16MB（gz 通常远小于此），解压后上限 64MB。
func (c *Client) FetchBig(ctx context.Context, url string) (string, error) {
	return c.do(ctx, c.hcBig, url, 16<<20, 64<<20)
}

// do 统一拉取：读体 → 按魔数解 gz → 返回文本。
func (c *Client) do(ctx context.Context, hc *http.Client, url string, rawLimit, outLimit int64) (string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return "", err
	}
	// 部分直播源站校验 UA，伪装常规播放器 UA 提高兼容面
	req.Header.Set("User-Agent", "Lavf/60.16.100")
	req.Header.Set("Accept", "*/*")
	resp, err := hc.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("live playlist status %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, rawLimit))
	if err != nil {
		return "", err
	}
	// 部分 EPG 源以 **.gz 文件**分发（Content-Type: application/gzip，且**不是**
	// Content-Encoding）—— 那种情况 Go 的 transport 不会自动解压，二进制被当文本
	// 交给 XML 解析必然失败。这里按 gzip 魔数 0x1f 0x8b 识别后解压。
	// 注：Content-Encoding: gzip 的情形 transport 已透明解压，不会走到这里。
	if len(body) > 1 && body[0] == 0x1f && body[1] == 0x8b {
		if un, ok := gunzip(body, outLimit); ok {
			body = un
		}
	}
	return string(body), nil
}

// gunzip 解压；失败或非 gz 时返回 ok=false（由调用方保留原体，交给上层解析报错）。
func gunzip(body []byte, limit int64) ([]byte, bool) {
	zr, err := gzip.NewReader(bytes.NewReader(body))
	if err != nil {
		return nil, false
	}
	defer zr.Close()
	out, err := io.ReadAll(io.LimitReader(zr, limit))
	if err != nil {
		return nil, false
	}
	return out, true
}

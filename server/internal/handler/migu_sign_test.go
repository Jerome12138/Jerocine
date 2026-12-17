package handler

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"

	"server/internal/live"
)

// MiguSign 的参数校验与端到端签名一致性（方案 B：服务器算签名）。
func TestMiguSign(t *testing.T) {
	gin.SetMode(gin.TestMode)
	r := gin.New()
	h := &Handlers{} // 该 handler 不依赖 Handlers 字段（纯计算）
	r.GET("/sign", h.MiguSign)

	send := func(path string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		w := httptest.NewRecorder()
		r.ServeHTTP(w, req)
		return w
	}

	// ① 缺 pid
	if w := send("/sign?timestamp=1797504451686&salt=00853425"); w.Code != http.StatusBadRequest {
		t.Errorf("缺 pid 应 400, got %d", w.Code)
	}

	// ② salt 短于 4 位
	if w := send("/sign?pid=651632648&timestamp=1797504451686&salt=123"); w.Code != http.StatusBadRequest {
		t.Errorf("salt 短应 400, got %d", w.Code)
	}

	// ③ timestamp 非法
	if w := send("/sign?pid=651632648&timestamp=abc&salt=00853425"); w.Code != http.StatusBadRequest {
		t.Errorf("timestamp 非法应 400, got %d", w.Code)
	}

	// ④ timestamp 非正
	if w := send("/sign?pid=651632648&timestamp=0&salt=00853425"); w.Code != http.StatusBadRequest {
		t.Errorf("timestamp=0 应 400, got %d", w.Code)
	}

	// ⑤ 正常：与 live.SignMigu 一致，且命中安卓黄金样本
	w := send("/sign?pid=651632648&timestamp=1797504451686&salt=00853425")
	if w.Code != http.StatusOK {
		t.Fatalf("正常应 200, got %d: %s", w.Code, w.Body.String())
	}
	body := w.Body.String()
	want := live.SignMigu(1797504451686, "651632648", "00853425")
	if !strings.Contains(body, want) {
		t.Errorf("响应应含服务端签名 %q, got %s", want, body)
	}
	// 端到端黄金样本：与安卓侧逐字一致（上游改算法这里就红）
	if want != "466609984e2b104384caeead5a7bbeb9" {
		t.Errorf("黄金样本不符，got %q", want)
	}
}

// 方案 C：配置下发接口返回签名常量，安卓本地签名用。
func TestMiguSignConfig(t *testing.T) {
	gin.SetMode(gin.TestMode)
	r := gin.New()
	h := &Handlers{}
	r.GET("/sign-config", h.MiguSignConfig)

	w := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/sign-config", nil)
	r.ServeHTTP(w, req)

	if w.Code != http.StatusOK {
		t.Fatalf("配置应 200, got %d", w.Code)
	}
	var cfg live.SignConfig
	if err := json.Unmarshal(w.Body.Bytes(), &cfg); err != nil {
		t.Fatalf("配置应为合法 JSON: %v, body=%s", err, w.Body.String())
	}
	if cfg.Version == "" {
		t.Error("配置应带算法结构版本号")
	}
	if cfg.Constants.AppVersion == "" || cfg.Constants.KeyPrefix == "" || cfg.Constants.SaltTail == "" {
		t.Errorf("常量字段不应为空: %+v", cfg)
	}
	// 算法模板必须完整（inner/outer 表达式非空）
	if cfg.Algorithm.Inner == "" || cfg.Algorithm.Outer == "" {
		t.Errorf("算法模板不完整: %+v", cfg.Algorithm)
	}
	// 下发的常量必须与服务端签名算法使用的一致（否则安卓本地签出来对不上）
	if cfg.Constants.AppVersion != live.MiguAppVersion || cfg.Constants.KeyPrefix != live.MiguKeyPrefix || cfg.Constants.SaltTail != live.MiguSaltTail {
		t.Errorf("配置与算法常量不一致: cfg=%+v", cfg)
	}
	// 用下发的常量算出的签名，必须与服务端 SignMigu 一致（端到端对齐）
	sig := live.SignMigu(1797504451686, "651632648", "00853425")
	if sig != "466609984e2b104384caeead5a7bbeb9" {
		t.Errorf("用下发常量算签名不符黄金样本，got %q", sig)
	}
}

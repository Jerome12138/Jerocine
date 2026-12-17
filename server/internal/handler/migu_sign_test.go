package handler

import (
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

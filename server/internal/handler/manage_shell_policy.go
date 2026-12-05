package handler

import (
	"net/http"

	"github.com/gin-gonic/gin"

	"server/internal/dto"
)

// GetShellPolicy GET /manage/shell-policy
// 返回库内壳灰度策略（已归一化：空串按 auto、百分数夹 0..100）。
func (h *Handlers) GetShellPolicy(c *gin.Context) {
	dto.OK(c, h.Config.ShellPolicyView(c.Request.Context()))
}

// SaveShellPolicy PUT /manage/shell-policy
// 写壳灰度策略。归一化与夹值都在 service.SetShellPolicy 一处（复用 normalizeShellDefault），
// handler 不做任何规则判断；落库走 SaveSite 的 Get→改→存。
func (h *Handlers) SaveShellPolicy(c *gin.Context) {
	var req struct {
		Default       string `json:"default"`
		NativePercent int    `json:"nativePercent"`
	}
	if err := c.ShouldBindJSON(&req); err != nil {
		dto.Error(c, http.StatusUnprocessableEntity, "invalid body")
		return
	}
	if err := h.Manage.SetShellPolicy(c.Request.Context(), req.Default, req.NativePercent); err != nil {
		dto.Fail(c, err)
		return
	}
	dto.OK(c, h.Config.ShellPolicyView(c.Request.Context()))
}

package mysql

import (
	"context"
	"errors"
	"math"
	"time"

	"gorm.io/gorm"

	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

type liveSourceRepo struct{ db *gorm.DB }

// NewLiveSourceRepository 构造直播源仓储。
func NewLiveSourceRepository(db *gorm.DB) repository.LiveSourceRepository {
	return &liveSourceRepo{db: db}
}

func (r *liveSourceRepo) ListEnabled(ctx context.Context) ([]entity.LiveSource, error) {
	var out []entity.LiveSource
	// 只取"可用"的源：启用的 + 未处于阶梯停用期的（迁移 000078）
	err := dbFrom(ctx, r.db).
		Where("state = ?", entity.LiveSourceEnabled).
		Where("disabled_until = 0 OR disabled_until < ?", time.Now().UnixMilli()).
		Order("sort ASC, id ASC").
		Find(&out).Error
	return out, err
}

// ListNeedProbe 待复探的源：启用中、曾经失败过（fail_streak >= 1）、且未处于长期停用。
// 只探"失败过"的源是刻意的成本控制——探源会并发请求该源的全部频道地址，全量探一次代价很高。
func (r *liveSourceRepo) ListNeedProbe(ctx context.Context, limit int) ([]entity.LiveSource, error) {
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	var out []entity.LiveSource
	err := dbFrom(ctx, r.db).
		Where("state = ?", entity.LiveSourceEnabled).
		Where("fail_streak >= 1").
		Where("disabled_until <> ?", int64(math.MaxInt64)).
		Order("last_fail_at ASC, id ASC").
		Limit(limit).
		Find(&out).Error
	return out, err
}

// 阶梯停用时长的唯一事实来源：1 次 30 分钟，2 次 24 小时，>=3 次长期停用。
func liveSourceCooldownMs(streak int) int64 {
	switch {
	case streak <= 1:
		return 30 * 60 * 1000
	case streak == 2:
		return 24 * 60 * 60 * 1000
	default:
		return math.MaxInt64
	}
}

// RecordFail 记一次失败并按阶梯延长停用期，返回本次停用截止时刻。
func (r *liveSourceRepo) RecordLiveSourceFail(ctx context.Context, id int64) (int64, error) {
	var src entity.LiveSource
	if err := dbFrom(ctx, r.db).Where("id = ?", id).First(&src).Error; err != nil {
		return 0, err
	}
	streak := src.FailStreak + 1
	cd := liveSourceCooldownMs(streak)
	now := time.Now().UnixMilli()
	// 长期停用直接落哨兵 MaxInt64，**不参与加法**（now+MaxInt64 会溢出成负数，
	// 导致"停用源仍下发给用户 + 仍被复探"，2026-12-02 审查 C1）
	until := int64(math.MaxInt64)
	if cd != math.MaxInt64 {
		until = now + cd
	}
	err := dbFrom(ctx, r.db).Model(&entity.LiveSource{}).Where("id = ?", id).
		Updates(map[string]any{
			"fail_streak":    streak,
			"disabled_until": until,
			"last_fail_at":   now,
		}).Error
	return until, err
}

// RecordSuccess 成功一次即清零健康计数。
func (r *liveSourceRepo) RecordLiveSourceSuccess(ctx context.Context, id int64) error {
	return dbFrom(ctx, r.db).Model(&entity.LiveSource{}).Where("id = ?", id).
		Updates(map[string]any{"fail_streak": 0, "disabled_until": 0}).Error
}

// ResetHealth 管理端"恢复"：清空失败计数与停用期。
func (r *liveSourceRepo) ResetLiveSourceHealth(ctx context.Context, id int64) error {
	return r.RecordLiveSourceSuccess(ctx, id)
}

func (r *liveSourceRepo) ListAll(ctx context.Context) ([]entity.LiveSource, error) {
	var out []entity.LiveSource
	err := dbFrom(ctx, r.db).Order("sort ASC, id ASC").Find(&out).Error
	return out, err
}

func (r *liveSourceRepo) Get(ctx context.Context, id int64) (*entity.LiveSource, error) {
	var s entity.LiveSource
	err := dbFrom(ctx, r.db).Where("id = ?", id).First(&s).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, domain.ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	return &s, nil
}

func (r *liveSourceRepo) Create(ctx context.Context, s *entity.LiveSource) error {
	return dbFrom(ctx, r.db).Create(s).Error
}

// Update 按 id 整体覆盖（存在性单独 Count —— RowsAffected 语义坑见 banner_repo 同款注释）。
func (r *liveSourceRepo) Update(ctx context.Context, s *entity.LiveSource) error {
	db := dbFrom(ctx, r.db)
	var n int64
	if err := db.Model(&entity.LiveSource{}).Where("id = ?", s.Id).Count(&n).Error; err != nil {
		return err
	}
	if n == 0 {
		return domain.ErrNotFound
	}
	return db.Model(&entity.LiveSource{}).Where("id = ?", s.Id).
		Updates(map[string]any{
			"name":   s.Name,
			"url":    s.URL,
			"remark": s.Remark,
			"sort":   s.Sort,
			"state":  s.State,
		}).Error
}

func (r *liveSourceRepo) Delete(ctx context.Context, id int64) error {
	res := dbFrom(ctx, r.db).Where("id = ?", id).Delete(&entity.LiveSource{})
	if res.Error != nil {
		return res.Error
	}
	if res.RowsAffected == 0 {
		return domain.ErrNotFound
	}
	return nil
}

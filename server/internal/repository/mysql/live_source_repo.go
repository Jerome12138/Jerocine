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
	now := time.Now().UnixMilli()
	// I1：改成单条原子 SQL —— 原"读-改-写"在手动探源与定时复探并发时会丢更新（阶梯升级偏慢），
	// 且返回值与库中最终值可能不一致。这里用 gorm.Expr 让 SQL 侧完成 +1 与 CASE 阶梯，避免竞争。
	err := dbFrom(ctx, r.db).Model(&entity.LiveSource{}).Where("id = ?", id).
		Updates(map[string]any{
			"fail_streak": gorm.Expr("fail_streak + 1"),
			"disabled_until": gorm.Expr("CASE fail_streak + 1 WHEN 1 THEN ? WHEN 2 THEN ? ELSE ? END",
				now+30*60*1000, now+24*60*60*1000, int64(math.MaxInt64)),
			"last_fail_at": now,
		}).Error
	if err != nil {
		return 0, err
	}
	// 回读，保证返回值与落库一致
	var src entity.LiveSource
	if err := dbFrom(ctx, r.db).Where("id = ?", id).First(&src).Error; err != nil {
		return 0, err
	}
	return src.DisabledUntil, nil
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

// UpdateSort 只写 sort 列（重排专用）。
//
// 不用 Update 走整体覆盖：重排只关心顺序，整表覆盖会把 kind / epg_url / health 字段
// 一并重写（还要求调用方攒齐全字段，漏一个就是事故）。
func (r *liveSourceRepo) UpdateSort(ctx context.Context, id int64, sort int) error {
	res := dbFrom(ctx, r.db).Model(&entity.LiveSource{}).
		Where("id = ?", id).Update("sort", sort)
	if res.Error != nil {
		return res.Error
	}
	if res.RowsAffected == 0 {
		// sort 值没变时 MySQL 报 0 行；用 EXISTS 区分「无此源」与「值未变」
		var n int64
		if err := dbFrom(ctx, r.db).Model(&entity.LiveSource{}).
			Where("id = ?", id).Count(&n).Error; err != nil {
			return err
		}
		if n == 0 {
			return domain.ErrNotFound
		}
	}
	return nil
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

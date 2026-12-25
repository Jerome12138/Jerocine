package mysql

import (
	"context"

	"gorm.io/gorm"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

type sourceSpeedSampleRepo struct{ db *gorm.DB }

// NewSourceSpeedSampleRepository 构造采集源测速样本仓储。
func NewSourceSpeedSampleRepository(db *gorm.DB) repository.SourceSpeedSampleRepository {
	return &sourceSpeedSampleRepo{db: db}
}

// Insert 批量写入测速样本(空列表 = 不写)。
func (r *sourceSpeedSampleRepo) Insert(ctx context.Context, samples []entity.SourceSpeedSample) error {
	if len(samples) == 0 {
		return nil
	}
	return dbFrom(ctx, r.db).Create(&samples).Error
}

// sourceSpeedP90SQL 近窗口每源延时 P90(最近秩法: 第 ceil(0.9n) 个, 1基)。
// 只算**播放侧**成功样本(kind app/play)且延时>0 —— 服务端采集 API 测速(kind api)是
// 采集接口延迟(几十~几百 ms, 每小时一条且无集上下文), 与播放测速不同量纲, 混进来会把
// P90 冲淡成采集接口延时(档位/自动切源都在看播放速度, 口径必须一致)。
// 窗口覆盖 30 天, 样本表有 (source_id, created_at) 索引。
// MySQL 8 窗口函数(线上 8.0.36); 语义与旧 Go 版 percentile90 一致(已用虚拟数据核对)。
const sourceSpeedP90SQL = `SELECT source_id, latency_ms AS p90_ms, cnt AS samples FROM (
  SELECT source_id, latency_ms,
         ROW_NUMBER() OVER (PARTITION BY source_id ORDER BY latency_ms) AS rn,
         COUNT(*) OVER (PARTITION BY source_id) AS cnt
  FROM source_speed_sample
  WHERE created_at >= ? AND ok = 1 AND latency_ms > 0 AND kind IN ('app','play')
) t WHERE t.rn = CEIL(0.9 * t.cnt)`

// sourceSpeedResolutionSQL 近窗口每源「主要分辨率」: 出现次数最多的非空分辨率
// (同票按分辨率字符串降序取一个, 确定性)。只统计成功样本(app 测速把 master 清单 RESOLUTION 记在样本上)。
const sourceSpeedResolutionSQL = `SELECT source_id, resolution FROM (
  SELECT source_id, resolution,
         ROW_NUMBER() OVER (PARTITION BY source_id ORDER BY COUNT(*) DESC, resolution DESC) AS rn
  FROM source_speed_sample
  WHERE created_at >= ? AND ok = 1 AND resolution <> ''
  GROUP BY source_id, resolution
) t WHERE t.rn = 1`

// P90Since 取 sinceMs 之后各源「成功且延时>0」样本的 P90 延时与样本数。
func (r *sourceSpeedSampleRepo) P90Since(ctx context.Context, sinceMs int64) ([]entity.SourceSpeedP90, error) {
	var out []entity.SourceSpeedP90
	err := dbFrom(ctx, r.db).Raw(sourceSpeedP90SQL, sinceMs).Scan(&out).Error
	return out, err
}

// DominantResolutionSince 取 sinceMs 之后各源的主要分辨率(出现最多的非空分辨率)。
func (r *sourceSpeedSampleRepo) DominantResolutionSince(ctx context.Context, sinceMs int64) ([]entity.SourceSpeedResolution, error) {
	var out []entity.SourceSpeedResolution
	err := dbFrom(ctx, r.db).Raw(sourceSpeedResolutionSQL, sinceMs).Scan(&out).Error
	return out, err
}

// DeleteBefore 删除 beforeMs 之前的样本(30 天滚动保留的清理口), 返回删除行数。
func (r *sourceSpeedSampleRepo) DeleteBefore(ctx context.Context, beforeMs int64) (int64, error) {
	res := dbFrom(ctx, r.db).Where("created_at < ?", beforeMs).Delete(&entity.SourceSpeedSample{})
	return res.RowsAffected, res.Error
}

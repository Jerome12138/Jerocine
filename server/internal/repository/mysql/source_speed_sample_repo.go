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
// 只算成功且延时>0 的样本; 窗口覆盖 30 天, 样本表有 (source_id, created_at) 索引。
// MySQL 8 窗口函数(线上 8.0.36); 语义与旧 Go 版 percentile90 一致(已用虚拟数据核对)。
const sourceSpeedP90SQL = `SELECT source_id, latency_ms AS p90_ms, cnt AS samples FROM (
  SELECT source_id, latency_ms,
         ROW_NUMBER() OVER (PARTITION BY source_id ORDER BY latency_ms) AS rn,
         COUNT(*) OVER (PARTITION BY source_id) AS cnt
  FROM source_speed_sample
  WHERE created_at >= ? AND ok = 1 AND latency_ms > 0
) t WHERE t.rn = CEIL(0.9 * t.cnt)`

// P90Since 取 sinceMs 之后各源「成功且延时>0」样本的 P90 延时与样本数。
func (r *sourceSpeedSampleRepo) P90Since(ctx context.Context, sinceMs int64) ([]entity.SourceSpeedP90, error) {
	var out []entity.SourceSpeedP90
	err := dbFrom(ctx, r.db).Raw(sourceSpeedP90SQL, sinceMs).Scan(&out).Error
	return out, err
}

// DeleteBefore 删除 beforeMs 之前的样本(30 天滚动保留的清理口), 返回删除行数。
func (r *sourceSpeedSampleRepo) DeleteBefore(ctx context.Context, beforeMs int64) (int64, error) {
	res := dbFrom(ctx, r.db).Where("created_at < ?", beforeMs).Delete(&entity.SourceSpeedSample{})
	return res.RowsAffected, res.Error
}

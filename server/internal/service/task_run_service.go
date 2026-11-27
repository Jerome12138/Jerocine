package service

import (
	"context"
	"errors"
	"log"
	"time"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// TaskRunService 任务运行台账: 登记/收尾/查询/统计。
// 台账是尽力而为的观测设施 —— 仓库为 nil(未注入)时写入静默跳过, 绝不干扰采集主流程。
type TaskRunService struct {
	runs repository.TaskRunRepository
}

func NewTaskRunService(runs repository.TaskRunRepository) *TaskRunService {
	return &TaskRunService{runs: runs}
}

// ErrTasksUnavailable 台账仓库未注入(不应出现在正常部署)。
var ErrTasksUnavailable = errors.New("task_run repository not configured")

func (s *TaskRunService) enabled() bool { return s.runs != nil }

// Start 登记一条运行记录, 返回台账 id(仓库 nil 或写入失败返回 0, 调用方不必处理)。
func (s *TaskRunService) Start(kind, taskType string, cronId int64, sourceId, name string, hours int) int64 {
	if !s.enabled() {
		return 0
	}
	now := time.Now().UnixMilli()
	r := &entity.TaskRun{
		Kind: kind, Type: taskType, CronId: cronId, SourceId: sourceId,
		Name: name, Hours: hours, Status: entity.TaskRunRunning,
		StartedAt: now, CreatedAt: now,
	}
	if err := s.runs.Create(context.Background(), r); err != nil {
		log.Printf("task_run: 登记任务失败 kind=%s type=%s name=%s: %v", kind, taskType, name, err)
		return 0
	}
	return r.Id
}

// Finish 收尾一条运行记录。id<=0(登记失败)时忽略。
func (s *TaskRunService) Finish(id int64, status string, total, done, failed int, message, errMsg string) {
	if !s.enabled() || id <= 0 {
		return
	}
	ctx := context.Background()
	cur, gerr := s.runs.Get(ctx, id)
	if gerr != nil || cur == nil {
		return // 行已不存在(清理过), 不再补写
	}
	errMsg = TruncateErr(errMsg)
	message = TruncateMsg(message)
	cur.Status = status
	cur.Total = total
	cur.Done = done
	cur.Failed = failed
	cur.Message = message
	cur.Error = errMsg
	cur.EndedAt = time.Now().UnixMilli()
	if err := s.runs.Update(ctx, cur); err != nil {
		log.Printf("task_run: 收尾任务失败 id=%d: %v", id, err)
	}
}

// Record 直接插入一条**已结束**的运行记录（不经历 running 阶段）。
//
// 用途：一类是"高频任务成功不记、失败记"（QuietOnSuccess）—— 成功时根本不该留行，
// 失败时行直接就是终态；另一类是补记历史。有了它，内置任务与采集任务的台账写入
// 可以共用本服务（此前内置任务由调度器直连 repo 写，与这里两套实现、两套口径）。
func (s *TaskRunService) Record(kind, taskType string, cronId int64, sourceId, name string,
	status string, total, done, failed int, message, errMsg string) int64 {
	if !s.enabled() {
		return 0
	}
	now := time.Now().UnixMilli()
	r := &entity.TaskRun{
		Kind: kind, Type: taskType, CronId: cronId, SourceId: sourceId,
		Name: name, Status: status, Total: total, Done: done, Failed: failed,
		Message: TruncateMsg(message), Error: TruncateErr(errMsg),
		StartedAt: now, EndedAt: now, CreatedAt: now,
	}
	if err := s.runs.Create(context.Background(), r); err != nil {
		log.Printf("task_run: 直接记录任务失败 kind=%s type=%s name=%s: %v", kind, taskType, name, err)
		return 0
	}
	return r.Id
}

// TruncateMsg / TruncateErr 台账字段长度上限（与列宽一致，单点截断）。
func TruncateMsg(s string) string {
	if len(s) > 255 {
		return s[:255]
	}
	return s
}

func TruncateErr(s string) string {
	if len(s) > 512 {
		return s[:512]
	}
	return s
}

// Get 取一条运行记录(仓库未注入返回 ErrTasksUnavailable)。
func (s *TaskRunService) Get(ctx context.Context, id int64) (*entity.TaskRun, error) {
	if !s.enabled() {
		return nil, ErrTasksUnavailable
	}
	return s.runs.Get(ctx, id)
}

// ListFiltered 台账分页（支持 ignored 过滤）。
func (s *TaskRunService) ListFiltered(ctx context.Context, f repository.TaskRunFilter, page repository.Page) ([]entity.TaskRun, int64, error) {
	if !s.enabled() {
		return nil, 0, nil
	}
	return s.runs.List(ctx, f, page.Normalize(20))
}

// List 台账分页(status/type 为空则不过滤)。
func (s *TaskRunService) List(ctx context.Context, status, taskType string, page repository.Page) ([]entity.TaskRun, int64, error) {
	if !s.enabled() {
		return nil, 0, nil
	}
	return s.runs.List(ctx, repository.TaskRunFilter{Status: status, Type: taskType}, page.Normalize(20))
}

// ListUnhandledFailed 未处理的失败（异常页"待处理"口径）。
func (s *TaskRunService) ListUnhandledFailed(ctx context.Context, limit int) ([]entity.TaskRun, error) {
	if !s.enabled() {
		return nil, nil
	}
	return s.runs.ListUnhandledFailed(ctx, limit)
}

// LatestByCron 每个定时任务最近一次运行。
func (s *TaskRunService) LatestByCron(ctx context.Context, cronIds []int64) (map[int64]entity.TaskRun, error) {
	if !s.enabled() {
		return map[int64]entity.TaskRun{}, nil
	}
	return s.runs.LatestByCron(ctx, cronIds)
}

// TaskOverview 任务管理页统计卡。
type TaskOverview struct {
	Running      int   `json:"running"`      // 运行中任务数(活跃采集 job + 台账 running, 按源 id 去重)
	TodaySuccess int64 `json:"todaySuccess"` // 今日成功任务数
	TodayFailed  int64 `json:"todayFailed"`  // 今日失败任务数
	// TodayHealed 今日失败里"已自愈"的条数（之后同任务又跑成功过）—— 卡片小字「自愈 N 条」。
	TodayHealed     int64 `json:"todayHealed"`
	PendingFailures int64 `json:"pendingFailures"` // 待补采失败页数
}

// Overview 统计卡。activeJobs 为 Redis 活跃采集 job 的源 id 集合(在跑/暂停):
// 一次采集同时有 Redis job 与台账 running 行, 台账侧剔除同名源的行再并入,
// 否则"运行中任务数"对同一任务双计(手动单源显 2, cron 批量 N 源显 N+1)。
func (s *TaskRunService) Overview(ctx context.Context, activeJobs map[string]bool, pendingFailures int64) TaskOverview {
	o := TaskOverview{Running: len(activeJobs), PendingFailures: pendingFailures}
	if !s.enabled() {
		return o
	}
	now := time.Now()
	startOfDay := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())
	succ, fail, err := s.runs.CountSince(ctx, startOfDay.UnixMilli())
	if err == nil {
		o.TodaySuccess, o.TodayFailed = succ, fail
		// 已自愈 = 今日失败 - 仍待处理（待处理 = 其后没有同任务成功）
		if pending, perr := s.runs.CountPendingFailedSince(ctx, startOfDay.UnixMilli()); perr == nil && pending <= fail {
			o.TodayHealed = fail - pending
		}
	}
	o.Running += s.countRunning(ctx, activeJobs)
	return o
}

func (s *TaskRunService) countRunning(ctx context.Context, activeJobs map[string]bool) int {
	if !s.enabled() {
		return 0
	}
	exclude := make([]string, 0, len(activeJobs))
	for id := range activeJobs {
		exclude = append(exclude, id)
	}
	n, err := s.runs.CountRunning(ctx, exclude)
	if err != nil {
		return 0
	}
	return int(n)
}

// MarkInterrupted 服务重启引导时调用: 把遗留 running 行标记为"服务重启, 任务中断",
// 避免进程重启后台账里出现永远"运行中"的幽灵任务。
func (s *TaskRunService) MarkInterrupted(ctx context.Context) {
	if !s.enabled() {
		return
	}
	if err := s.runs.MarkInterrupted(ctx); err != nil {
		log.Printf("task_run: 标记中断任务失败: %v", err)
	}
}

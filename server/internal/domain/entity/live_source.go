package entity

// LiveSource 直播源（m3u 播放列表）(table: live_source)。
// 一条直播源 = 一个 m3u 地址；频道与分组由服务端按需拉取解析并缓存（键含源地址 hash，
// 地址变更即自然换键，无需显式失效）。
type LiveSource struct {
	Id        int64  `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	Name      string `gorm:"column:name" json:"name"`
	URL       string `gorm:"column:url" json:"url"`
	Remark    string `gorm:"column:remark" json:"remark"`
	Sort      int    `gorm:"column:sort" json:"sort"`
	State     int8   `gorm:"column:state" json:"state"`
	// 源类型（迁移 000079）：0 = m3u 播放列表（url 存 http 地址）
	//                   1 = 咪咕内置（url 存 vomsID，空 = 用默认根；频道由频道树接口拉取）
	Kind int8 `gorm:"column:kind" json:"kind"`
	// 健康度阶梯停用（迁移 000078）
	FailStreak    int   `gorm:"column:fail_streak" json:"failStreak"`
	DisabledUntil int64 `gorm:"column:disabled_until" json:"disabledUntil"`
	LastFailAt    int64 `gorm:"column:last_fail_at" json:"lastFailAt"`
	// EPG 节目单地址（迁移 000080）；空 = 不拉节目单
	EPGURL    string `gorm:"column:epg_url" json:"epgUrl"`
	CreatedAt int64  `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
	UpdatedAt int64  `gorm:"column:updated_at;autoUpdateTime:milli" json:"updatedAt"`
}

func (LiveSource) TableName() string { return "live_source" }

// 状态: 与站内其它开关同口径(0 启用 / 1 停用)。
const (
	LiveSourceEnabled  int8 = 0
	LiveSourceDisabled int8 = 1
)

// 源类型（迁移 000079）。
const (
	LiveSourceKindM3U  int8 = 0 // m3u 播放列表（现状）
	LiveSourceKindMigu int8 = 1 // 咪咕内置频道树
)

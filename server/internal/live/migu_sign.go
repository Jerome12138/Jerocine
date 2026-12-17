package live

import (
	"crypto/md5"
	"encoding/hex"
	"fmt"
)

// 咪咕 playurl 签名常量（与安卓端 MiguSigner 同源，方案 C 形态 1：本地签名 + 模板下发）。
//
// 这些常量随 App 公开（反编译即得），写在服务端不产生泄密增量。
const (
	// 旧版客户端版本号：新版只给 540P，旧版能给 720P（rateType=3）。
	MiguAppVersion = "2600034600"
	// 签名拼接用的固定前缀。
	MiguKeyPrefix = "2cac4f2c6c3346a5b34e085725ef7e33migu"
	// salt 末两位固定为 "25"（安卓端 newSalt 的 SALT_TAIL）。
	MiguSaltTail = "25"
)

// md5Hex 小写十六进制 MD5，与安卓侧 java.security.MessageDigest 输出一致。
func md5Hex(s string) string {
	h := md5.Sum([]byte(s))
	return hex.EncodeToString(h[:])
}

// SignMigu 复刻安卓端 MiguSigner.sign 的算法。
//
// 该函数是算法的**服务端参考实现**：安卓端做本地签名（方案 C，2026-12-17 用户定），
// 但签名常量由本服务通过 /live/migu/sign-config 下发，上游改常量时只改服务端、不必更 APK。
// 本函数保留用于校验下发的常量与算法一致，以及服务端自测。
//
// 算法（与安卓逐字一致）：
//
//	inner = md5(timestamp + pid + appVersion[0:8])
//	sign  = md5(inner + keyPrefix + salt[0:4])
//
// 参数校验：salt 参与签名的至少 4 位，过短直接 panic 由调用方兜底（此处返回空由上层报错）。
func SignMigu(tsMs int64, pid, salt string) string {
	if len(salt) < 4 {
		return ""
	}
	inner := md5Hex(fmt.Sprintf("%d%s%s", tsMs, pid, MiguAppVersion[:8]))
	suffix := MiguKeyPrefix + salt[:4]
	return md5Hex(inner + suffix)
}

// SignConfig 签名配置（方案 C 形态 1：算法模板 + 常量下发）。
//
// 安卓拿到后用通用签名器按 algorithm 模板本地算签名；上游改常量或**取值结构**
// （如改哈希拼接顺序、改切片下标）时只改服务端，安卓下次拉配置即生效，不必更 APK。
//
// Version 是**算法结构版本号**（不是配置版本）：当服务端算法结构超出客户端可解析范围
// 时 bump 该值。客户端持有的支持上限低于此值时，明确提示「需升级 App」才可用。
type SignConfig struct {
	Version   string         `json:"version"`   // 算法结构版本号（门控用）
	Algorithm SignAlgorithm  `json:"algorithm"`  // 算法模板
	Constants SignConstants  `json:"constants"`  // 常量
}

// SignAlgorithm 算法模板（表达式形式，客户端解析执行）。
//
// 当前结构（两次 md5 + 切片拼接）：
//   inner = md5(ts + pid + appVer[0:8])
//   sign  = md5(inner + prefix + salt[0:4])
//
// 表达式语法：md5(<项> + <项> ...)，项为 var 名或 var[start:end] 切片。
// 支持的 var：ts / pid / inner / salt；常量通过 constants 名经前缀名映射。
type SignAlgorithm struct {
	Version string `json:"version"` // 算法模板版本（与 SignConfig.Version 对齐）
	Inner   string `json:"inner"`   // 内层哈希表达式
	Outer   string `json:"outer"`   // 外层哈希表达式（结果即 sign）
}

// SignConstants 签名常量。
type SignConstants struct {
	AppVersion string `json:"appVersion"` // 旧版客户端版本号
	KeyPrefix  string `json:"keyPrefix"`  // 外层哈希固定前缀
	SaltTail   string `json:"saltTail"`   // salt 固定后两位
}

// SignConfigData 返回当前生效的签名配置。
//
// 算法模板描述当前结构（两次 md5 + 切片）。Version 即算法结构版本号：
// 服务端算法结构改动超出客户端可解析范围时，改这里并 bump Version。
func SignConfigData() SignConfig {
	return SignConfig{
		Version: "2",
		Algorithm: SignAlgorithm{
			Version: "2",
			Inner:   "md5(ts + pid + appVer[0:8])",
			Outer:   "md5(inner + prefix + salt[0:4])",
		},
		Constants: SignConstants{
			AppVersion: MiguAppVersion,
			KeyPrefix:  MiguKeyPrefix,
			SaltTail:   MiguSaltTail,
		},
	}
}

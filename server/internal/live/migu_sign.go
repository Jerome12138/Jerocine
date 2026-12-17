package live

import (
	"crypto/md5"
	"encoding/hex"
	"fmt"
)

// 咪咕 playurl 签名常量（与安卓端 MiguSigner 同源，方案 B：服务器算签名、客户端取流）。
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

// SignConfig 签名配置（方案 C：下发给安卓做本地签名）。
//
// 安卓拿到后写入 MiguSigner，本地算签名；上游改常量时只改服务端配置，
// 安卓下次拉配置即生效，不必更 APK。
type SignConfig struct {
	Version    string `json:"version"`    // 配置版本（便于排查/缓存判定）
	AppVersion string `json:"appVersion"` // 旧版客户端版本号（8 位参与内层哈希，10 位整体作 AppVersion 头）
	KeyPrefix  string `json:"keyPrefix"`  // 外层哈希固定前缀
	SaltTail   string `json:"saltTail"`   // salt 固定后两位
}

// SignConfigData 返回当前生效的签名配置。
func SignConfigData() SignConfig {
	return SignConfig{
		Version:    "1",
		AppVersion: MiguAppVersion,
		KeyPrefix:  MiguKeyPrefix,
		SaltTail:   MiguSaltTail,
	}
}

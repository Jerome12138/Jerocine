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
// 为什么放服务端（方案 B，2026-12-17 用户定）：上游按**请求方 IP** 判断地域
// （服务器在新加坡调 playurl 恒 403 COPYRIGHT_AREA_INVALID，客户端在国内 200），
// 而签名本身不绑定计算方 IP —— 所以「服务器只算签名、客户端取流」可行。
// 上游改签名算法/常量时只改服务端，不必更安卓 APK。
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

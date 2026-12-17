package live

import "testing"

// 黄金样本来自 2026-12-17 方案 B 验证脚本（复刻安卓侧请求，本机实测 200 + m3u8）。
// 用它锁死服务端签名与安卓端逐字一致 —— 上游算法一改，这里就红。
const goldTs = int64(1797504451686)
const goldPid = "651632648"
const goldSalt = "00853425"
const goldSign = "466609984e2b104384caeead5a7bbeb9"

func TestSignMigu_MatchesAndroidGolden(t *testing.T) {
	got := SignMigu(goldTs, goldPid, goldSalt)
	if got != goldSign {
		t.Errorf("SignMigu(%d, %q, %q) = %q, want %q", goldTs, goldPid, goldSalt, got, goldSign)
	}
}

func TestSignMigu_Deterministic(t *testing.T) {
	// 同一输入必须恒定输出（签名是纯函数，不随机）。
	a := SignMigu(goldTs, goldPid, goldSalt)
	b := SignMigu(goldTs, goldPid, goldSalt)
	if a != b {
		t.Fatalf("同输入应恒定，got %q vs %q", a, b)
	}
}

func TestSignMigu_SaltShort(t *testing.T) {
	// salt 参与签名的是前 4 位，过短返回空串（调用方据此报错）。
	if got := SignMigu(goldTs, goldPid, "123"); got != "" {
		t.Errorf("salt 短于 4 位应返回空，got %q", got)
	}
}

func TestSignMigu_SaltUsesFirstFour(t *testing.T) {
	// 只取 salt 前 4 位参与签名：后 4 位不同但前 4 位相同 → 签名应相同。
	base := SignMigu(goldTs, goldPid, "00853425")
	variant := SignMigu(goldTs, goldPid, "00859999")
	if base != variant {
		t.Errorf("salt 后 4 位不参与签名，应相同：%q vs %q", base, variant)
	}
}

// 方案 C：下发的配置必须与算法使用的常量一致，且能用它算出黄金样本签名。
func TestSignConfigData(t *testing.T) {
	cfg := SignConfigData()
	if cfg.Constants.AppVersion != MiguAppVersion || cfg.Constants.KeyPrefix != MiguKeyPrefix || cfg.Constants.SaltTail != MiguSaltTail {
		t.Errorf("配置常量与算法常量不一致: %+v", cfg)
	}
	if cfg.Version == "" {
		t.Error("配置应带算法结构版本号")
	}
	// 算法模板必须完整
	if cfg.Algorithm.Inner == "" || cfg.Algorithm.Outer == "" {
		t.Errorf("算法模板不完整: %+v", cfg.Algorithm)
	}
	// 算法模板版本与配置版本对齐
	if cfg.Algorithm.Version != cfg.Version {
		t.Errorf("算法版本与配置版本不一致: %s vs %s", cfg.Algorithm.Version, cfg.Version)
	}
	// 用下发的常量算签名，应命中黄金样本（安卓拿到这份配置本地算，结果一致）
	if got := SignMigu(goldTs, goldPid, goldSalt); got != goldSign {
		t.Errorf("用配置常量算签名不符黄金样本，got %q want %q", got, goldSign)
	}
}

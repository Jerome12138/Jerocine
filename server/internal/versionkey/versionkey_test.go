package versionkey

import (
	"reflect"
	"testing"
)

func TestKey(t *testing.T) {
	cases := []struct {
		name string
		code int
		want string
	}{
		{"1.2.0", 1234, "0010020001234"},
		{"1.2", 1234, "0010020001234"},  // 缺位补 0，与 1.2.0 等价
		{"1", 7, "0010000000007"},       // 只填一段也补成 3 段
		{"v1.2.1", 9, "0010020010009"},  // 容忍 v 前缀
		{" 1.2.0 ", 9, "0010020000009"}, // 容忍首尾空白
		{"", 1234, "0000000001234"},     // 版本号解析不了 → 前三段 000
		{"abc", 1234, "0000000001234"},  // 同上
		{"1.2.0-beta", 5, "0000000000005"},
		{"1.2.0.5", 9, "0010020000009"}, // 超过 3 段只取前 3 段
	}
	for _, c := range cases {
		got := Key(c.name, c.code)
		if got != c.want {
			t.Fatalf("Key(%q,%d)=%q want %q", c.name, c.code, got, c.want)
		}
		if len(got) != KeyLen {
			t.Fatalf("Key(%q,%d) 长度应为 %d，got %d", c.name, c.code, KeyLen, len(got))
		}
	}
}

func TestCompareVersion(t *testing.T) {
	cases := []struct {
		an   string
		ac   int
		bn   string
		bc   int
		want int
	}{
		{"1.1.9", 9999, "1.2.0", 1000, -1}, // 版本号小的就算构建号大也旧
		{"1.2.0", 1000, "1.1.9", 9999, 1},
		{"1.2.0", 1000, "1.2.0", 1000, 0},
		{"1.2.0", 1001, "1.2.0", 1000, 1},  // 版本号相同 → 最后 4 位（构建号）分大小
		{"1.2.0", 999, "1.2.0", 1000, -1},  // 同上
		{"1.2", 1000, "1.2.0", 1000, 0},    // 缺位按 0
		{"1.10.0", 1000, "1.9.9", 1000, 1}, // 定宽补齐 → 逐位比数字，不是字符串比
		{"v1.2.1", 1000, "1.2.0", 1000, 1},
		{"", 1000, "1.2.0", 1000, -1}, // 版本号解析不了 → 前三段 000，比不过有版本号的
		{"", 1000, "", 1000, 0},       // 两边都没版本号 → 只比构建号
		{"", 1000, "", 999, 1},
		// 溢出位宽（构建号 ≥ 10000）→ 退回逐段数字比，结论仍然正确
		{"1.2.0", 12345, "1.2.0", 9999, 1},
		{"1.2.0", 9999, "1.2.0", 12345, -1},
		{"1.2.0", 12345, "1.3.0", 1, -1}, // 版本号仍然优先于构建号
	}
	for _, c := range cases {
		if got := CompareVersion(c.an, c.ac, c.bn, c.bc); got != c.want {
			t.Fatalf("CompareVersion(%q,%d,%q,%d)=%d want %d", c.an, c.ac, c.bn, c.bc, got, c.want)
		}
	}
}

func TestCompare(t *testing.T) {
	// 定宽 key 直接比串即可（等长 → 字典序 == 数值序）
	if Compare(Key("1.2.0", 1234), Key("1.2.0", 1235)) != -1 {
		t.Fatal("同版本号时构建号大的更大")
	}
	if Compare(Key("1.2.0", 9999), Key("1.2.1", 1)) != -1 {
		t.Fatal("版本号更大时更大（哪怕构建号小）")
	}
	if Compare(Key("1.2.0", 1234), Key("1.2.0", 1234)) != 0 {
		t.Fatal("相等")
	}
}

func TestParseName(t *testing.T) {
	if got := ParseName(" v1.2.0 "); !reflect.DeepEqual(got, []int{1, 2, 0}) {
		t.Fatalf("ParseName 应容忍 v 前缀与空白，got %v", got)
	}
	for _, bad := range []string{"", "abc", "1.2.0-beta", "1..2", "-1.0"} {
		if got := ParseName(bad); got != nil {
			t.Fatalf("ParseName(%q) 应返回 nil，got %v", bad, got)
		}
	}
}

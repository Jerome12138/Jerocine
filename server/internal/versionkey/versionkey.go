// Package versionkey —— APK 版本大小比较的**唯一口径**（2026-12-28 用户：把版本号每一位补齐成定宽数字，
// 再把构建号接在后面当最后一段，统一判断）。
//
// 做法：把 (版本号, 构建号) 拼成**一个定宽零填充的数字串**，比较就是直接比这个串（等长时字典序 == 数值序）：
//
//	版本号前三段各补 3 位（000–999），构建号补 4 位（0000–9999），合计 13 位：
//	("1.2.0", 1234) → "0010020001234"
//	("1.2.1", 1000) → "0010020011000"   // 版本号更大 → 比前者新（构建号小也一样）
//	("1.2.0", 1235) → "0010020001235"   // 版本号相同 → 由最后 4 位（构建号）分大小
//
// 版本号不是纯点分数字（空串 / 带后缀 / 老记录没填）→ 前三段按 000，只剩最后 4 位的构建号参与比较。
// 版本号超过 3 段只取前 3 段（本项目的版本号就是 x.y.z）。
//
// 某段超出位宽（构建号 ≥ 10000 之类）时定宽串会变长、直接比串就不再正确 —— 那种情况 CompareVersion
// 自动退回逐段数字比较，结论仍然正确。
//
// 全仓同口径：服务端（发版校验、全量顶灰度、下发取最大）用本包；
// 管理端 `appVersionName.ts` 的 versionKey/compareVersions、安卓 `shell-core` 的 VersionKey 与之等价。
package versionkey

import (
	"strconv"
	"strings"
)

const (
	// NameSegments 版本号取几段
	NameSegments = 3
	// NameWidth 版本号每段补齐到几位（000–999）
	NameWidth = 3
	// CodeWidth 构建号补齐到几位（0000–9999）
	CodeWidth = 4
	// KeyLen 定宽 key 的总长度（3*3 + 4 = 13）；长度不等于它就是有段溢出了位宽
	KeyLen = NameSegments*NameWidth + CodeWidth
)

// Key 把 (版本号, 构建号) 拼成定宽零填充的数字串（前 3 段各 3 位 + 构建号 4 位）：
//
//	("1.2.0", 1234) → "0010020001234"
//	("1.2", 1234)   → "0010020001234"（缺位补 0，与 "1.2.0" 等价）
//	("", 1234)      → "0000000001234"（版本号解析不了，只剩构建号）
func Key(name string, code int) string {
	parts := ParseName(name)
	var b strings.Builder
	b.Grow(KeyLen)
	for i := 0; i < NameSegments; i++ {
		v := 0
		if i < len(parts) {
			v = parts[i]
		}
		writePadded(&b, v, NameWidth)
	}
	writePadded(&b, code, CodeWidth)
	return b.String()
}

// writePadded 按位宽左补 0（超宽就原样写，串会变长 → 交给调用方走溢出兜底）。
func writePadded(b *strings.Builder, v, width int) {
	s := strconv.Itoa(v)
	for i := len(s); i < width; i++ {
		b.WriteByte('0')
	}
	b.WriteString(s)
}

// Compare 直接比两个定宽 key（等长 → 字典序就是数值序），返回 -1 / 0 / 1。
func Compare(a, b string) int {
	return strings.Compare(a, b)
}

// CompareVersion 便捷入口：直接拿 (版本号, 构建号) 比大小，返回 -1 / 0 / 1。
//
// 正常情况下就是比 Key 拼出来的定宽数字串；某段溢出位宽（串长不等于 KeyLen，如构建号 ≥ 10000）
// 时退回逐段数字比较，保证结论仍然正确。
func CompareVersion(aName string, aCode int, bName string, bCode int) int {
	ka, kb := Key(aName, aCode), Key(bName, bCode)
	if len(ka) == KeyLen && len(kb) == KeyLen {
		return Compare(ka, kb)
	}
	return compareParts(ParseName(aName), aCode, ParseName(bName), bCode)
}

// compareParts 溢出兜底：版本号段（缺位按 0）+ 构建号逐段比数字。
func compareParts(aParts []int, aCode int, bParts []int, bCode int) int {
	a := append(padTo(aParts, NameSegments), aCode)
	b := append(padTo(bParts, NameSegments), bCode)
	n := len(a)
	if len(b) > n {
		n = len(b)
	}
	for i := 0; i < n; i++ {
		x, y := 0, 0
		if i < len(a) {
			x = a[i]
		}
		if i < len(b) {
			y = b[i]
		}
		if x != y {
			if x < y {
				return -1
			}
			return 1
		}
	}
	return 0
}

func padTo(parts []int, n int) []int {
	out := make([]int, 0, n)
	out = append(out, parts...)
	for len(out) < n {
		out = append(out, 0)
	}
	return out
}

// ParseName 版本号 → 数字段（"v1.2.0" → [1 2 0]）；不是纯点分数字（空串 / 带后缀 / 负数段）返回 nil。
// 允许前缀 v/V 与首尾空白。
func ParseName(v string) []int {
	t := strings.TrimSpace(v)
	t = strings.TrimPrefix(strings.TrimPrefix(t, "v"), "V")
	if t == "" {
		return nil
	}
	segs := strings.Split(t, ".")
	out := make([]int, 0, len(segs))
	for _, s := range segs {
		if s == "" {
			return nil
		}
		n, err := strconv.Atoi(s)
		if err != nil || n < 0 {
			return nil
		}
		out = append(out, n)
	}
	return out
}

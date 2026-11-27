package domain

import "testing"

func TestNormalizeDbScore(t *testing.T) {
	cases := []struct {
		in, want float64
	}{
		{0, 0},
		{8.7, 8.7},
		{10, 10},
		{99.9, 0},  // 线上实测的脏值
		{-1, 0},
		{10.1, 0},
	}
	for _, c := range cases {
		if got := NormalizeDbScore(c.in); got != c.want {
			t.Fatalf("NormalizeDbScore(%v) = %v, want %v", c.in, got, c.want)
		}
	}
}

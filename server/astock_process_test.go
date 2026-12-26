package main

import (
	"fmt"
	"strings"
	"testing"
)

func astockTestBars(n int) []astockBar {
	bars := make([]astockBar, n)
	p := 100.0
	for i := 0; i < n; i++ {
		p *= 1.002
		bars[i] = astockBar{Date: fmt.Sprintf("2026-01-%02d", i%28+1),
			O: p * 0.999, C: p, H: p * 1.005, L: p * 0.995, V: 10000 + float64(i*10), Pct: 0.2}
	}
	return bars
}

func TestAstockProcess(t *testing.T) {
	bars := astockTestBars(120)
	ind := astockIndicators(bars)
	for _, k := range []string{"ma5", "ma20", "dif", "rsi14", "kdj_k", "boll_up", "cci14", "vol_ratio"} {
		if ind[k] == nil {
			t.Fatalf("indicator %s nil", k)
		}
	}
	a := astockAnalysis("1.600519", "贵州茅台", "eastmoney", bars)
	if a["score"].(int) < 50 || a["processed_by"] != "pc-server" {
		t.Fatalf("analysis bad: %v", a["score"])
	}
	bt := astockBacktest(bars)
	strats := bt["strategies"].(map[string]any)
	if len(strats) != 4 {
		t.Fatal("backtest strategies")
	}
	ma := strats["ma_cross"].(map[string]any)
	if ma["return_pct"].(float64) <= 0 {
		t.Fatalf("ma backtest should profit in uptrend: %v", ma)
	}
	stats := astockSectorStats([]map[string]any{
		{"f14": "银行", "f3": 1.5, "f62": 1e8},
		{"f14": "地产", "f3": -2.0, "f62": -3e8},
		{"f14": "医药", "f3": 0.0, "f62": 5e7},
	})
	if stats["up"] != 1 || stats["down"] != 1 || stats["flat"] != 1 {
		t.Fatalf("sector stats: %v", stats)
	}
}

func TestAstockLocalAggregate(t *testing.T) {
	rows := []string{}
	for i := 1; i <= 28; i++ {
		rows = append(rows, astockRow(fmt.Sprintf("2026-02-%02d", i), 10, 10+float64(i)*0.1, 11, 9, 100, 1000, 1))
	}
	monthly := astockAggregate(rows, "103")
	if len(monthly) != 1 || !strings.HasPrefix(monthly[0], "2026-02-28,10.000,12.800") {
		t.Fatalf("monthly aggregate: %v", monthly)
	}
	weekly := astockAggregate(rows, "102")
	if len(weekly) < 4 {
		t.Fatalf("weekly aggregate: %d", len(weekly))
	}
}

func TestAstockSourceCode(t *testing.T) {
	if _, _, s := astockCode("1.600519"); s != "sh600519" {
		t.Fatal(s)
	}
	if _, _, s := astockCode("0.000001"); s != "sz000001" {
		t.Fatal(s)
	}
}

func TestAstockYouzi(t *testing.T) {
	bars := astockTestBars(80)
	turn := make([]float64, 80)
	for i := range turn {
		turn[i] = 1.0
		if i >= 75 {
			turn[i] = 1.8
		}
		bars[i].Turnover = turn[i]
	}
	yz := astockYouziScore(bars, turn, []float64{1e7, 2e7, -1e6, 3e7, 1e7})
	if yz["score"].(float64) < 40 {
		t.Fatalf("youzi score low: %v reasons=%v", yz["score"], yz["reasons"])
	}
	yz2 := astockYouziScore(bars, turn, nil)
	if yz2["dims"].(map[string]any)["flow"].(map[string]any)["score"] != nil {
		t.Fatal("flow missing should be nil score")
	}
}

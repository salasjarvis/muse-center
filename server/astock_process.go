package main

// A股加工层：免费数据抓到后存本地库并加工——指标/形态/策略信号/选股/回测/板块统计，
// App读加工结果（action=analysis|screen|backtest|sector_stats），不只读原始行情。

import (
	"fmt"
	"math"
	"sort"
	"strings"
)

type astockBar struct {
	Date               string
	O, C, H, L, V      float64
	Amt, Pct, Turnover float64
}

func astockParseRows(rows []string) []astockBar {
	out := make([]astockBar, 0, len(rows))
	for _, r := range rows {
		f := strings.Split(r, ",")
		if len(f) < 7 {
			continue
		}
		b := astockBar{Date: f[0], O: fnum(f[1]), C: fnum(f[2]), H: fnum(f[3]), L: fnum(f[4]), V: fnum(f[5]), Amt: fnum(f[6])}
		if len(f) > 8 {
			b.Pct = fnum(f[8])
		}
		if len(f) > 10 {
			b.Turnover = fnum(f[10])
		}
		if b.C > 0 {
			out = append(out, b)
		}
	}
	return out
}

func astockCloses(bars []astockBar) []float64 {
	c := make([]float64, len(bars))
	for i, b := range bars {
		c[i] = b.C
	}
	return c
}

func astockMA(c []float64, n int) []float64 {
	out := make([]float64, len(c))
	for i := range c {
		if i < n-1 {
			out[i] = math.NaN()
			continue
		}
		s := 0.0
		for j := i - n + 1; j <= i; j++ {
			s += c[j]
		}
		out[i] = s / float64(n)
	}
	return out
}

func astockEMA(c []float64, n int) []float64 {
	out := make([]float64, len(c))
	if len(c) == 0 {
		return out
	}
	k := 2 / float64(n+1)
	out[0] = c[0]
	for i := 1; i < len(c); i++ {
		out[i] = c[i]*k + out[i-1]*(1-k)
	}
	return out
}

func astockRSI(c []float64, n int) float64 {
	if len(c) <= n {
		return math.NaN()
	}
	g, l := 0.0, 0.0
	for i := len(c) - n; i < len(c); i++ {
		d := c[i] - c[i-1]
		if d > 0 {
			g += d
		} else {
			l -= d
		}
	}
	if l == 0 {
		return 100
	}
	return 100 - 100/(1+g/l)
}

// 指标加工：MA/MACD/RSI/KDJ/BOLL/CCI/量比/20日高低
func astockIndicators(bars []astockBar) map[string]any {
	c := astockCloses(bars)
	i := len(c) - 1
	ma5, ma10, ma20, ma60 := astockMA(c, 5), astockMA(c, 10), astockMA(c, 20), astockMA(c, 60)
	e12, e26 := astockEMA(c, 12), astockEMA(c, 26)
	dif := make([]float64, len(c))
	for j := range c {
		dif[j] = e12[j] - e26[j]
	}
	dea := astockEMA(dif, 9)
	// KDJ
	k, d := 50.0, 50.0
	for j := max(0, i-60); j <= i; j++ {
		lo, hi := math.Inf(1), math.Inf(-1)
		for x := max(0, j-8); x <= j; x++ {
			lo = math.Min(lo, bars[x].L)
			hi = math.Max(hi, bars[x].H)
		}
		rsv := 50.0
		if hi > lo {
			rsv = (bars[j].C - lo) / (hi - lo) * 100
		}
		k = 2.0/3*k + 1.0/3*rsv
		d = 2.0/3*d + 1.0/3*k
	}
	// BOLL(20,2) + CCI(14)
	mid, sd := ma20[i], 0.0
	if !math.IsNaN(mid) {
		for j := i - 19; j <= i; j++ {
			sd += (c[j] - mid) * (c[j] - mid)
		}
		sd = math.Sqrt(sd / 20)
	}
	cci := math.NaN()
	if i >= 13 {
		tps := make([]float64, 0, 14)
		sum := 0.0
		for j := i - 13; j <= i; j++ {
			tp := (bars[j].H + bars[j].L + bars[j].C) / 3
			tps = append(tps, tp)
			sum += tp
		}
		mean := sum / 14
		md := 0.0
		for _, tp := range tps {
			md += math.Abs(tp - mean)
		}
		md /= 14
		if md > 0 {
			cci = (tps[13] - mean) / (0.015 * md)
		}
	}
	vol5, hi20, lo20 := 0.0, math.Inf(-1), math.Inf(1)
	for j := max(0, i-5); j < i; j++ {
		vol5 += bars[j].V
	}
	vol5 /= 5
	for j := max(0, i-19); j <= i; j++ {
		hi20 = math.Max(hi20, bars[j].H)
		lo20 = math.Min(lo20, bars[j].L)
	}
	volRatio := 1.0
	if vol5 > 0 {
		volRatio = bars[i].V / vol5
	}
	r2 := func(v float64) any {
		if math.IsNaN(v) || math.IsInf(v, 0) {
			return nil
		}
		return math.Round(v*1000) / 1000
	}
	return map[string]any{
		"ma5": r2(ma5[i]), "ma10": r2(ma10[i]), "ma20": r2(ma20[i]), "ma60": r2(ma60[i]),
		"dif": r2(dif[i]), "dea": r2(dea[i]), "macd": r2((dif[i] - dea[i]) * 2),
		"rsi14": r2(astockRSI(c, 14)), "kdj_k": r2(k), "kdj_d": r2(d), "kdj_j": r2(3*k - 2*d),
		"boll_mid": r2(mid), "boll_up": r2(mid + 2*sd), "boll_low": r2(mid - 2*sd),
		"cci14": r2(cci), "vol_ratio": r2(volRatio), "hi20": r2(hi20), "lo20": r2(lo20),
	}
}

// 形态识别（近几根K线）
func astockPatterns(bars []astockBar) []string {
	var out []string
	n := len(bars)
	if n < 5 {
		return out
	}
	last, prev := bars[n-1], bars[n-2]
	body := math.Abs(last.C - last.O)
	rng := last.H - last.L
	if rng > 0 && body/rng < 0.1 {
		out = append(out, "十字星")
	}
	if last.C > last.O && prev.C < prev.O && last.C >= prev.O && last.O <= prev.C {
		out = append(out, "阳包阴")
	}
	if last.C < last.O && prev.C > prev.O && last.C <= prev.O && last.O >= prev.C {
		out = append(out, "阴包阳")
	}
	if n >= 4 && bars[n-1].C > bars[n-2].C && bars[n-2].C > bars[n-3].C && bars[n-3].C > bars[n-4].C {
		out = append(out, "三连阳")
	}
	if n >= 4 && bars[n-1].C < bars[n-2].C && bars[n-2].C < bars[n-3].C && bars[n-3].C < bars[n-4].C {
		out = append(out, "三连阴")
	}
	hi20 := math.Inf(-1)
	for j := max(0, n-21); j < n-1; j++ {
		hi20 = math.Max(hi20, bars[j].H)
	}
	if last.C > hi20 {
		out = append(out, "突破20日新高")
	}
	lo20 := math.Inf(1)
	for j := max(0, n-21); j < n-1; j++ {
		lo20 = math.Min(lo20, bars[j].L)
	}
	if last.C < lo20 {
		out = append(out, "跌破20日新低")
	}
	if rng > 0 && last.O == last.L && last.C > last.O && (last.H-last.C)/rng < 0.05 {
		out = append(out, "光头阳线")
	}
	if rng > 0 && (math.Min(last.O, last.C)-last.L)/rng > 0.6 {
		out = append(out, "长下影")
	}
	if rng > 0 && (last.H-math.Max(last.O, last.C))/rng > 0.6 {
		out = append(out, "长上影")
	}
	return out
}

// 策略信号：均线多头/MACD金叉/放量突破/超卖反弹/缩量回踩/三连阳
func astockSignals(bars []astockBar, ind map[string]any) []map[string]any {
	var out []map[string]any
	n := len(bars)
	if n < 30 {
		return out
	}
	c := astockCloses(bars)
	ma5, ma10, ma20 := astockMA(c, 5), astockMA(c, 10), astockMA(c, 20)
	i := n - 1
	add := func(name string, hit bool, note string) {
		out = append(out, map[string]any{"name": name, "hit": hit, "note": note})
	}
	add("均线多头", ma5[i] > ma10[i] && ma10[i] > ma20[i], "MA5>MA10>MA20")
	e12, e26 := astockEMA(c, 12), astockEMA(c, 26)
	dif := make([]float64, n)
	for j := range c {
		dif[j] = e12[j] - e26[j]
	}
	dea := astockEMA(dif, 9)
	add("MACD金叉", dif[i-1] <= dea[i-1] && dif[i] > dea[i], "DIF上穿DEA")
	vr, _ := ind["vol_ratio"].(float64)
	hi20, _ := ind["hi20"].(float64)
	add("放量突破", vr > 1.6 && bars[i].C >= hi20*0.995, "量比>1.6且近20日高")
	rsi, _ := ind["rsi14"].(float64)
	add("超卖反弹", rsi < 35 && bars[i].C > bars[i-1].C, "RSI<35且收涨")
	add("缩量回踩", vr < 0.7 && !math.IsNaN(ma20[i]) && bars[i].C > ma20[i] && bars[i].L <= ma20[i]*1.02, "缩量踩MA20不破")
	add("三连阳", bars[i].C > bars[i-1].C && bars[i-1].C > bars[i-2].C && bars[i-2].C > bars[i-3].C, "连涨3日")
	return out
}

// 综合评分+操作分类（服务器加工，口径与App本地一致）
func astockScore(bars []astockBar, ind map[string]any) (int, string, []string) {
	score := 50
	var notes []string
	ma5, _ := ind["ma5"].(float64)
	ma10, _ := ind["ma10"].(float64)
	ma20, _ := ind["ma20"].(float64)
	if ma5 > 0 && ma10 > 0 && ma20 > 0 {
		if ma5 > ma10 && ma10 > ma20 {
			score += 16
			notes = append(notes, "均线多头排列")
		} else if ma5 < ma10 && ma10 < ma20 {
			score -= 16
			notes = append(notes, "均线空头排列")
		} else {
			notes = append(notes, "均线交织，方向未明")
		}
	}
	dif, _ := ind["dif"].(float64)
	dea, _ := ind["dea"].(float64)
	if dif > dea {
		score += 10
		notes = append(notes, "MACD金叉区")
	} else {
		score -= 10
		notes = append(notes, "MACD死叉区")
	}
	if rsi, ok := ind["rsi14"].(float64); ok {
		if rsi > 75 {
			score -= 8
			notes = append(notes, "RSI偏热")
		} else if rsi < 30 {
			score += 8
			notes = append(notes, "RSI超卖")
		}
	}
	last := bars[len(bars)-1]
	if vr, ok := ind["vol_ratio"].(float64); ok && vr > 1.6 {
		if last.C >= last.O {
			score += 8
		} else {
			score -= 8
		}
		notes = append(notes, "明显放量")
	}
	if score < 5 {
		score = 5
	}
	if score > 95 {
		score = 95
	}
	class := "观望"
	switch {
	case score >= 75:
		class = "短线强势"
	case score >= 60:
		class = "波段偏多"
	case score >= 45:
		class = "中性观望"
	case score >= 30:
		class = "波段偏空"
	default:
		class = "长线等待"
	}
	return score, class, notes
}

// analysis加工结果
func astockAnalysis(secid, name, source string, bars []astockBar) map[string]any {
	ind := astockIndicators(bars)
	score, class, notes := astockScore(bars, ind)
	last := bars[len(bars)-1]
	return map[string]any{
		"ok": true, "_source": source, "secid": secid, "name": name,
		"date": last.Date, "close": last.C, "pct": last.Pct,
		"indicators": ind, "patterns": astockPatterns(bars),
		"signals": astockSignals(bars, ind),
		"score":   score, "class": class, "notes": notes,
		"bars": len(bars), "processed_by": "pc-server",
	}
}

// 回测加工：三策略（均线金叉持有/MACD金叉持有/放量突破持有5日），不含费用滑点，明示
func astockBacktest(bars []astockBar) map[string]any {
	n := len(bars)
	c := astockCloses(bars)
	ma5, ma20 := astockMA(c, 5), astockMA(c, 20)
	e12, e26 := astockEMA(c, 12), astockEMA(c, 26)
	dif := make([]float64, n)
	for j := range c {
		dif[j] = e12[j] - e26[j]
	}
	dea := astockEMA(dif, 9)
	run := func(hold func(i int) bool) map[string]any {
		eq, peak, maxDD, trades, wins := 1.0, 1.0, 0.0, 0, 0
		inPos := false
		entry := 0.0
		for i := 1; i < n; i++ {
			h := hold(i - 1)
			if h && !inPos {
				inPos, entry, trades = true, c[i], trades+1
			}
			if !h && inPos {
				inPos = false
				if c[i] > entry {
					wins++
				}
			}
			if h {
				eq *= c[i] / c[i-1]
			}
			peak = math.Max(peak, eq)
			maxDD = math.Min(maxDD, eq/peak-1)
		}
		winRate := 0.0
		if trades > 0 {
			winRate = float64(wins) / float64(trades) * 100
		}
		return map[string]any{"return_pct": math.Round((eq-1)*10000) / 100,
			"max_drawdown_pct": math.Round(maxDD*10000) / 100, "trades": trades,
			"win_rate_pct": math.Round(winRate*10) / 10}
	}
	holdUntil := -1
	breakout := run(func(i int) bool {
		if i < 21 {
			return false
		}
		hi := math.Inf(-1)
		vol := 0.0
		for j := i - 20; j < i; j++ {
			hi = math.Max(hi, bars[j].H)
			vol += bars[j].V
		}
		vol /= 20
		if c[i] > hi && vol > 0 && bars[i].V > vol*1.6 {
			holdUntil = i + 5
		}
		return i <= holdUntil
	})
	return map[string]any{
		"ok": true, "bars": n, "processed_by": "pc-server",
		"note": "回测不含费用滑点停牌涨跌停限制，不保证收益",
		"strategies": map[string]any{
			"ma_cross": run(func(i int) bool { return !math.IsNaN(ma5[i]) && !math.IsNaN(ma20[i]) && ma5[i] > ma20[i] }),
			"macd":     run(func(i int) bool { return dif[i] > dea[i] }),
			"breakout": breakout,
			"buy_hold": run(func(i int) bool { return true }),
		},
	}
}

// 板块统计加工：涨跌家数/均涨幅/资金净流入合计（基于东财板块成分快照行）
func astockSectorStats(rows []map[string]any) map[string]any {
	up, down, flat := 0, 0, 0
	sumPct, sumFlow := 0.0, 0.0
	type kv struct {
		Name string  `json:"name"`
		Pct  float64 `json:"pct"`
		Flow float64 `json:"flow"`
	}
	var list []kv
	for _, r := range rows {
		pct := fnum(r["f3"])
		flow := fnum(r["f62"])
		switch {
		case pct > 0:
			up++
		case pct < 0:
			down++
		default:
			flat++
		}
		sumPct += pct
		sumFlow += flow
		list = append(list, kv{fmt.Sprint(r["f14"]), pct, flow})
	}
	sort.Slice(list, func(i, j int) bool { return math.Abs(list[i].Flow) > math.Abs(list[j].Flow) })
	avg := 0.0
	if len(rows) > 0 {
		avg = sumPct / float64(len(rows))
	}
	top := list
	if len(top) > 5 {
		top = top[:5]
	}
	return map[string]any{"ok": true, "processed_by": "pc-server", "count": len(rows),
		"up": up, "down": down, "flat": flat,
		"avg_pct": math.Round(avg*100) / 100, "net_flow": sumFlow, "top_flow": top}
}

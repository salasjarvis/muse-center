package main

// 游资低吸痕迹信号评分：资金（主力净流入）+换手变化+筹码集中+量价变化四维判断。
// 筹码集中为量价分布近似（近60日成交量按典型价分档），非交易所真实筹码，明示口径。

import (
	"math"
	"sort"
	"strings"
)

// flowRows: 东财资金流行 日期,主力净流入,小单,中单,大单,超大单,...（f51..）
func astockParseFlow(rows []string) []float64 {
	out := []float64{}
	for _, r := range rows {
		f := strings.Split(r, ",")
		if len(f) > 1 {
			out = append(out, fnum(f[1]))
		}
	}
	return out
}

func astockYouziScore(bars []astockBar, turnover []float64, flow []float64) map[string]any {
	n := len(bars)
	if n < 30 {
		return map[string]any{"score": nil, "level": "数据不足"}
	}
	last := bars[n-1]
	score := 0.0
	var reasons []string
	dims := map[string]any{}

	// 1) 资金：近5日主力净流入为正、且股价未大涨（低位吸筹痕迹）
	if len(flow) > 0 {
		sum := 0.0
		posDays := 0
		for _, v := range flow {
			sum += v
			if v > 0 {
				posDays++
			}
		}
		pct5 := 0.0
		if n > 5 && bars[n-6].C > 0 {
			pct5 = (last.C/bars[n-6].C - 1) * 100
		}
		flowScore := 0.0
		if sum > 0 {
			flowScore += 15
			reasons = append(reasons, "近5日主力净流入为正")
		}
		if posDays >= 3 {
			flowScore += 8
			reasons = append(reasons, "主力连续净流入")
		}
		if sum > 0 && pct5 < 3 {
			flowScore += 7
			reasons = append(reasons, "资金进但股价未涨，疑似低吸")
		}
		dims["flow"] = map[string]any{"score": flowScore, "net5": sum, "pos_days": posDays, "pct5": math.Round(pct5*100) / 100}
		score += flowScore
	} else {
		dims["flow"] = map[string]any{"score": nil, "msg": "资金流接口未连通，本维不计分"}
	}

	// 2) 换手变化：低位换手温和放大（有人接筹）优于爆量出货
	turnScore := 0.0
	if len(turnover) >= 10 {
		recent := turnover[len(turnover)-5:]
		before := turnover[len(turnover)-10 : len(turnover)-5]
		avg := func(a []float64) float64 {
			s := 0.0
			for _, v := range a {
				s += v
			}
			return s / float64(len(a))
		}
		ratio := 0.0
		if avg(before) > 0 {
			ratio = avg(recent) / avg(before)
		}
		switch {
		case ratio >= 1.2 && ratio <= 2.5:
			turnScore = 20
			reasons = append(reasons, "换手温和放大，有资金接筹")
		case ratio > 2.5:
			turnScore = 8
			reasons = append(reasons, "换手爆量，需防出货")
		case ratio >= 0.8:
			turnScore = 10
		default:
			turnScore = 4
			reasons = append(reasons, "换手萎缩，关注度低")
		}
		dims["turnover"] = map[string]any{"score": turnScore, "ratio": math.Round(ratio*100) / 100,
			"recent_avg": math.Round(avg(recent)*100) / 100}
	} else {
		// 无换手数据用成交量比近似
		vr := 1.0
		v5, vPrev := 0.0, 0.0
		for i := n - 5; i < n; i++ {
			v5 += bars[i].V
		}
		for i := n - 10; i < n-5; i++ {
			vPrev += bars[i].V
		}
		if vPrev > 0 {
			vr = v5 / vPrev
		}
		if vr >= 1.2 && vr <= 2.5 {
			turnScore = 16
			reasons = append(reasons, "成交量温和放大（换手缺失以量比近似）")
		} else if vr >= 0.8 {
			turnScore = 8
		}
		dims["turnover"] = map[string]any{"score": turnScore, "vol_ratio5": math.Round(vr*100) / 100, "approx": true}
	}
	score += turnScore

	// 3) 筹码集中：近60日量价分布，成本中心与集中度；现价贴近/低于成本中心=低吸区
	chipScore := 0.0
	{
		start := max(0, n-60)
		type bin struct{ price, vol float64 }
		bins := map[int]float64{}
		totalVol, costSum := 0.0, 0.0
		for i := start; i < n; i++ {
			tp := (bars[i].H + bars[i].L + bars[i].C) / 3
			key := int(tp / last.C * 100) // 1%一档
			bins[key] += bars[i].V
			totalVol += bars[i].V
			costSum += tp * bars[i].V
		}
		cost := 0.0
		if totalVol > 0 {
			cost = costSum / totalVol
		}
		vols := []float64{}
		for _, v := range bins {
			vols = append(vols, v)
		}
		sort.Sort(sort.Reverse(sort.Float64Slice(vols)))
		topShare := 0.0
		for i := 0; i < 5 && i < len(vols); i++ {
			topShare += vols[i]
		}
		if totalVol > 0 {
			topShare /= totalVol
		}
		dev := 0.0
		if cost > 0 {
			dev = (last.C/cost - 1) * 100
		}
		if topShare > 0.45 {
			chipScore += 12
			reasons = append(reasons, "筹码较集中")
		} else if topShare > 0.32 {
			chipScore += 7
		}
		if dev >= -8 && dev <= 3 {
			chipScore += 13
			reasons = append(reasons, "现价贴近筹码成本中心，低吸区")
		} else if dev < -8 {
			chipScore += 6
			reasons = append(reasons, "现价低于成本中心较多，套牢盘重")
		}
		dims["chip"] = map[string]any{"score": chipScore, "cost_center": math.Round(cost*1000) / 1000,
			"dev_pct": math.Round(dev*100) / 100, "top5_share": math.Round(topShare*1000) / 1000,
			"note": "量价分布近似，非真实筹码"}
	}
	score += chipScore

	// 4) 变化情况：缩量止跌后放量阳线、长下影、低位横盘突破前高
	chgScore := 0.0
	{
		lo20, hiPrev := math.Inf(1), math.Inf(-1)
		for i := max(0, n-20); i < n-1; i++ {
			lo20 = math.Min(lo20, bars[i].L)
			hiPrev = math.Max(hiPrev, bars[i].H)
		}
		posInRange := 0.5
		if hiPrev > lo20 {
			posInRange = (last.C - lo20) / (hiPrev - lo20)
		}
		if posInRange < 0.4 {
			chgScore += 6
			reasons = append(reasons, "处20日区间低位")
		}
		if last.C > last.O && last.Pct > 1 {
			v5 := 0.0
			for i := n - 6; i < n-1; i++ {
				v5 += bars[i].V
			}
			v5 /= 5
			if v5 > 0 && last.V > v5*1.4 {
				chgScore += 8
				reasons = append(reasons, "低位放量阳线")
			}
		}
		rng := last.H - last.L
		if rng > 0 && (math.Min(last.O, last.C)-last.L)/rng > 0.5 {
			chgScore += 6
			reasons = append(reasons, "长下影承接")
		}
		dims["change"] = map[string]any{"score": chgScore, "pos20": math.Round(posInRange*100) / 100}
	}
	score += chgScore

	if score > 100 {
		score = 100
	}
	level := "痕迹弱"
	switch {
	case score >= 70:
		level = "低吸痕迹明显"
	case score >= 50:
		level = "有低吸迹象"
	case score >= 35:
		level = "轻微迹象"
	}
	return map[string]any{"score": math.Round(score), "level": level,
		"reasons": reasons, "dims": dims,
		"note": "资金/换手/筹码集中/量价变化四维评分，筹码为近似，不保证收益"}
}

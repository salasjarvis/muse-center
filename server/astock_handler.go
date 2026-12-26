package main

// A股多源入口：kline/trend走 东财->新浪/腾讯->本地库 自动切换；
// analysis/screen/backtest/sector_stats 为服务器加工结果；其余走旧缓存通道。

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

func astockCacheFile(key string) string {
	sum := sha256.Sum256([]byte(key))
	return filepath.Join(astockDir(), "缓存", hex.EncodeToString(sum[:])+".json")
}

func astockCacheGet(key string, ttl time.Duration) ([]byte, bool) {
	f := astockCacheFile(key)
	if st, err := os.Stat(f); err == nil && time.Since(st.ModTime()) < ttl {
		if b, err := os.ReadFile(f); err == nil && len(b) > 0 {
			return b, true
		}
	}
	return nil, false
}

func astockCacheStale(key string) ([]byte, bool) {
	b, err := os.ReadFile(astockCacheFile(key))
	return b, err == nil && len(b) > 0
}

func astockWriteRaw(w http.ResponseWriter, b []byte, cache string) {
	w.Header().Set("Content-Type", "application/json;charset=utf-8")
	w.Header().Set("X-Astock-Cache", cache)
	w.Write(b)
}

// 东财K线/分时并标注来源；日K顺手存本地库加工
func astockEast(action, secid, klt string) ([]byte, error) {
	q := url.Values{"secid": {secid}, "klt": {klt}}
	up, _, ok := astockUpstream(action, q)
	if !ok {
		return nil, errBadParam
	}
	b, err := astockFetch(up, "https://quote.eastmoney.com/")
	if err != nil {
		return nil, err
	}
	var root map[string]any
	if json.Unmarshal(b, &root) != nil {
		return nil, errBadParam
	}
	data, _ := root["data"].(map[string]any)
	if data == nil {
		return nil, errBadParam
	}
	if action == "kline" {
		kl, _ := data["klines"].([]any)
		if len(kl) == 0 {
			return nil, errBadParam
		}
		if klt == "101" {
			rows := make([]string, 0, len(kl))
			for _, v := range kl {
				if s, ok := v.(string); ok {
					rows = append(rows, s)
				}
			}
			astockLocalSave(secid, fmt.Sprint(data["name"]), rows)
		}
	} else {
		tr, _ := data["trends"].([]any)
		if len(tr) == 0 {
			return nil, errBadParam
		}
	}
	root["_source"] = "eastmoney"
	root["ok"] = true
	return json.Marshal(root)
}

var errBadParam = &astockErr{"bad param"}

type astockErr struct{ s string }

func (e *astockErr) Error() string { return e.s }

// K线多源链：东财 -> 新浪 -> 腾讯 -> 本地库
func astockKlineChain(secid, klt string) ([]byte, string, error) {
	type src struct {
		name string
		fn   func() ([]byte, error)
	}
	chain := []src{
		{"eastmoney", func() ([]byte, error) { return astockEast("kline", secid, klt) }},
		{"sina", func() ([]byte, error) { return astockSinaKline(secid, klt) }},
		{"tencent", func() ([]byte, error) { return astockTencentKline(secid, klt) }},
		{"local", func() ([]byte, error) { return astockLocalKline(secid, klt) }},
	}
	var lastErr error
	for _, s := range chain {
		if s.name != "local" && !astockSourceOK(s.name) {
			continue
		}
		b, err := s.fn()
		if err == nil && len(b) > 0 {
			astockSourceGood(s.name)
			return b, s.name, nil
		}
		lastErr = err
		if s.name != "local" {
			astockSourceFail(s.name)
		}
	}
	return nil, "", lastErr
}

// 分时多源链：东财 -> 腾讯
func astockTrendChain(secid string) ([]byte, string, error) {
	type src struct {
		name string
		fn   func() ([]byte, error)
	}
	chain := []src{
		{"eastmoney", func() ([]byte, error) { return astockEast("trend", secid, "") }},
		{"tencent", func() ([]byte, error) { return astockTencentTrend(secid) }},
	}
	var lastErr error
	for _, s := range chain {
		if !astockSourceOK(s.name) {
			continue
		}
		b, err := s.fn()
		if err == nil && len(b) > 0 {
			astockSourceGood(s.name)
			return b, s.name, nil
		}
		lastErr = err
		astockSourceFail(s.name)
	}
	return nil, "", lastErr
}

func astockGetBars(secid string) (string, string, []astockBar, error) {
	key := "kline:" + secid + ":101"
	if b, ok := astockCacheGet(key, 5*time.Minute); ok {
		name, source, bars := astockParseKlineJSON(b)
		if len(bars) > 0 {
			return name, source, bars, nil
		}
	}
	b, source, err := astockKlineChain(secid, "101")
	if err != nil {
		if stale, ok := astockCacheStale(key); ok {
			name, src, bars := astockParseKlineJSON(stale)
			return name, src + "-stale", bars, nil
		}
		return "", "", nil, err
	}
	os.WriteFile(astockCacheFile(key), b, 0644)
	name, _, bars := astockParseKlineJSON(b)
	return name, source, bars, nil
}

func astockParseKlineJSON(b []byte) (string, string, []astockBar) {
	var root struct {
		Source string `json:"_source"`
		Data   struct {
			Name   string   `json:"name"`
			Klines []string `json:"klines"`
		} `json:"data"`
	}
	if json.Unmarshal(b, &root) != nil {
		return "", "", nil
	}
	return root.Data.Name, root.Source, astockParseRows(root.Data.Klines)
}

func handleAstock(w http.ResponseWriter, r *http.Request, p string) bool {
	if p != "/apps/astock/data" {
		return false
	}
	q := r.URL.Query()
	action := q.Get("action")
	secid := q.Get("secid")
	switch action {
	case "daily_status":
		writeJSON(w, astockDailyStatus())
		return true
	case "sources":
		astockHealthMu.Lock()
		down := []string{}
		for s, until := range astockFailUntil {
			if time.Now().Before(until) {
				down = append(down, s)
			}
		}
		astockHealthMu.Unlock()
		writeJSON(w, map[string]any{"ok": true,
			"chain_kline": []string{"eastmoney", "sina", "tencent", "local"},
			"chain_trend": []string{"eastmoney", "tencent"},
			"熔断中":         down, "daily": astockDailyStatus()})
		return true
	case "kline", "trend":
		if !astockSecidRe.MatchString(secid) {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "参数不对"})
			return true
		}
		klt := q.Get("klt")
		if klt != "101" && klt != "102" && klt != "103" {
			klt = "101"
		}
		key := action + ":" + secid + ":" + klt
		ttl := 5 * time.Minute
		if action == "trend" {
			ttl = 60 * time.Second
		}
		if b, ok := astockCacheGet(key, ttl); ok {
			astockWriteRaw(w, b, "hit")
			return true
		}
		lock := astockKeyLock(key)
		lock.Lock()
		defer lock.Unlock()
		if b, ok := astockCacheGet(key, ttl); ok { // 等锁期间别人已填缓存，降频
			astockWriteRaw(w, b, "hit")
			return true
		}
		var b []byte
		var err error
		if action == "kline" {
			b, _, err = astockKlineChain(secid, klt)
		} else {
			b, _, err = astockTrendChain(secid)
		}
		if err != nil || len(b) == 0 {
			if stale, ok := astockCacheStale(key); ok {
				astockWriteRaw(w, stale, "stale")
				return true
			}
			w.WriteHeader(502)
			writeJSON(w, map[string]any{"ok": false, "msg": "多源行情都连不上，请稍后重试"})
			return true
		}
		os.WriteFile(astockCacheFile(key), b, 0644)
		astockWriteRaw(w, b, "miss")
		return true
	case "analysis", "backtest":
		if !astockSecidRe.MatchString(secid) {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "参数不对"})
			return true
		}
		name, source, bars, err := astockGetBars(secid)
		if err != nil || len(bars) < 30 {
			w.WriteHeader(502)
			writeJSON(w, map[string]any{"ok": false, "msg": "加工数据不足，多源连不上"})
			return true
		}
		if action == "analysis" {
			out := astockAnalysis(secid, name, source, bars)
			out["youzi"] = astockYouziScore(bars, astockTurnovers(bars), astockGetFlow(secid))
			writeJSON(w, out)
		} else {
			out := astockBacktest(bars)
			out["secid"], out["name"], out["_source"] = secid, name, source
			writeJSON(w, out)
		}
		return true
	case "screen":
		// 服务器加工选股：选股池逐只算评分/信号，按评分排序；cond=信号名逗号分隔过滤命中
		conds := map[string]bool{}
		for _, c := range strings.Split(q.Get("cond"), ",") {
			if c = strings.TrimSpace(c); c != "" {
				conds[c] = true
			}
		}
		type item struct {
			Name    string   `json:"name"`
			Secid   string   `json:"secid"`
			Close   float64  `json:"close"`
			Pct     float64  `json:"pct"`
			Score   int      `json:"score"`
			Class   string   `json:"class"`
			Signals []string `json:"signals"`
			Youzi   any      `json:"youzi_score"`
			YouziLv string   `json:"youzi_level"`
			Source  string   `json:"_source"`
		}
		var items []item
		failed := 0
		for _, u := range astockUniverse {
			name, source, bars, err := astockGetBars(u[1])
			if err != nil || len(bars) < 30 {
				failed++
				continue
			}
			if name == "" {
				name = u[0]
			}
			ind := astockIndicators(bars)
			score, class, _ := astockScore(bars, ind)
			var hits []string
			for _, s := range astockSignals(bars, ind) {
				if s["hit"] == true {
					hits = append(hits, s["name"].(string))
				}
			}
			if len(conds) > 0 {
				okAll := true
				for c := range conds {
					found := false
					for _, h := range hits {
						if h == c {
							found = true
						}
					}
					if !found {
						okAll = false
					}
				}
				if !okAll {
					continue
				}
			}
			last := bars[len(bars)-1]
			yz := astockYouziScore(bars, astockTurnovers(bars), astockGetFlow(u[1]))
			items = append(items, item{name, u[1], last.C, last.Pct, score, class, hits, yz["score"], fmt.Sprint(yz["level"]), source})
		}
		sort.Slice(items, func(i, j int) bool { return items[i].Score > items[j].Score })
		writeJSON(w, map[string]any{"ok": true, "processed_by": "pc-server",
			"pool": len(astockUniverse), "failed": failed, "items": items})
		return true
	case "sector_stats":
		// 板块统计加工：拉板块榜后服务器算涨跌家数/均涨幅/资金
		up, _, _ := astockUpstream("sector", q)
		b, err := astockFetch(up, "https://quote.eastmoney.com/")
		if err != nil {
			w.WriteHeader(502)
			writeJSON(w, map[string]any{"ok": false, "msg": "板块源连不上"})
			return true
		}
		var root struct {
			Data struct {
				Diff []map[string]any `json:"diff"`
			} `json:"data"`
		}
		if json.Unmarshal(b, &root) != nil {
			w.WriteHeader(502)
			writeJSON(w, map[string]any{"ok": false, "msg": "板块数据异常"})
			return true
		}
		writeJSON(w, astockSectorStats(root.Data.Diff))
		return true
	}
	return handleAstockLegacy(w, r, p)
}

// 资金流（东财，缓存30分钟）供游资低吸评分；失败返回空，该维不计分明示
func astockGetFlow(secid string) []float64 {
	key := "flow:" + secid
	if b, ok := astockCacheGet(key, 30*time.Minute); ok {
		var root struct {
			Data struct {
				Klines []string `json:"klines"`
			} `json:"data"`
		}
		if json.Unmarshal(b, &root) == nil {
			return astockParseFlow(root.Data.Klines)
		}
	}
	up, _, ok := astockUpstream("flow", url.Values{"secid": {secid}})
	if !ok {
		return nil
	}
	b, err := astockFetch(up, "https://quote.eastmoney.com/")
	if err != nil {
		return nil
	}
	os.WriteFile(astockCacheFile(key), b, 0644)
	var root struct {
		Data struct {
			Klines []string `json:"klines"`
		} `json:"data"`
	}
	if json.Unmarshal(b, &root) != nil {
		return nil
	}
	return astockParseFlow(root.Data.Klines)
}

func astockTurnovers(bars []astockBar) []float64 {
	out := make([]float64, 0, len(bars))
	for _, b := range bars {
		if b.Turnover > 0 {
			out = append(out, b.Turnover)
		}
	}
	return out
}

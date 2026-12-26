package main

// A股多源备份+本地库+加工层（老板2026-12-25批准）：
// 东财主源 -> 新浪备源 -> 腾讯备源 -> 本地日K库，自动切换；
// 收盘后全市场日K快照存本地库（数据/软件数据/astock/日K库/）；
// 盘中缓存+全局限频+失败熔断降频；服务器加工指标/形态/策略信号/选股/回测/板块统计，App读加工结果。

import (
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// ---------- 限频与熔断 ----------
var (
	astockFetchMu   sync.Mutex
	astockLastFetch time.Time
	astockHealthMu  sync.Mutex
	astockFailUntil = map[string]time.Time{}
	astockKeyLocks  sync.Map // cacheKey -> *sync.Mutex
)

func astockKeyLock(key string) *sync.Mutex {
	m, _ := astockKeyLocks.LoadOrStore(key, &sync.Mutex{})
	return m.(*sync.Mutex)
}

func astockSourceOK(src string) bool {
	astockHealthMu.Lock()
	defer astockHealthMu.Unlock()
	return time.Now().After(astockFailUntil[src])
}

func astockSourceFail(src string) {
	astockHealthMu.Lock()
	astockFailUntil[src] = time.Now().Add(2 * time.Minute) // 熔断2分钟降频
	astockHealthMu.Unlock()
}

func astockSourceGood(src string) {
	astockHealthMu.Lock()
	delete(astockFailUntil, src)
	astockHealthMu.Unlock()
}

// astockFetch 全局限频：上游请求间隔>=250ms，防限流封IP
func astockFetch(rawurl, referer string) ([]byte, error) {
	astockFetchMu.Lock()
	if d := time.Since(astockLastFetch); d < 250*time.Millisecond {
		time.Sleep(250*time.Millisecond - d)
	}
	astockLastFetch = time.Now()
	astockFetchMu.Unlock()
	req, err := http.NewRequest("GET", rawurl, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
	if referer != "" {
		req.Header.Set("Referer", referer)
	}
	client := &http.Client{Timeout: 12 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != 200 || len(b) == 0 {
		return nil, fmt.Errorf("http %d", resp.StatusCode)
	}
	return b, nil
}

func astockCode(secid string) (market, code, symbol string) {
	parts := strings.Split(secid, ".")
	if len(parts) != 2 {
		return "", "", ""
	}
	market, code = parts[0], parts[1]
	if market == "1" {
		symbol = "sh" + code
	} else {
		symbol = "sz" + code
	}
	return
}

func fnum(v any) float64 {
	switch x := v.(type) {
	case float64:
		return x
	case string:
		f, _ := strconv.ParseFloat(strings.TrimSpace(x), 64)
		return f
	}
	return 0
}

// 统一K线行格式与东财一致: 日期,开,收,高,低,量,额,振幅,涨跌幅,涨跌额,换手
func astockRow(date string, o, c, h, l, v, amt, pct float64) string {
	return fmt.Sprintf("%s,%.3f,%.3f,%.3f,%.3f,%.0f,%.0f,0,%.2f,0,0", date, o, c, h, l, v, amt, pct)
}

func astockKlineJSON(name, source string, rows []string) []byte {
	b, _ := json.Marshal(map[string]any{
		"ok": true, "_source": source,
		"data": map[string]any{"name": name, "klines": rows},
	})
	return b
}

// ---------- 新浪备源K线 ----------
func astockSinaKline(secid, klt string) ([]byte, error) {
	_, _, symbol := astockCode(secid)
	scale := "240"
	if klt == "102" {
		scale = "1200"
	} else if klt == "103" {
		scale = "7200"
	}
	u := "https://money.finance.sina.com.cn/quotes_service/api/json_v2.php/CN_MarketData.getKLineData?symbol=" +
		symbol + "&scale=" + scale + "&ma=no&datalen=500"
	b, err := astockFetch(u, "https://finance.sina.com.cn/")
	if err != nil {
		return nil, err
	}
	var arr []map[string]any
	if err := json.Unmarshal(b, &arr); err != nil || len(arr) == 0 {
		return nil, fmt.Errorf("sina kline parse")
	}
	rows := make([]string, 0, len(arr))
	prev := 0.0
	for _, r := range arr {
		c := fnum(r["close"])
		pct := 0.0
		if prev > 0 {
			pct = (c/prev - 1) * 100
		}
		prev = c
		rows = append(rows, astockRow(fmt.Sprint(r["day"]), fnum(r["open"]), c,
			fnum(r["high"]), fnum(r["low"]), fnum(r["volume"]), 0, pct))
	}
	return astockKlineJSON(astockUniverseName(secid), "sina", rows), nil
}

// ---------- 腾讯备源K线 ----------
func astockTencentKline(secid, klt string) ([]byte, error) {
	_, _, symbol := astockCode(secid)
	period := "day"
	if klt == "102" {
		period = "week"
	} else if klt == "103" {
		period = "month"
	}
	u := "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=" + symbol + "," + period + ",,,500,qfq"
	b, err := astockFetch(u, "https://gu.qq.com/")
	if err != nil {
		return nil, err
	}
	var root struct {
		Data map[string]map[string]json.RawMessage `json:"data"`
	}
	if err := json.Unmarshal(b, &root); err != nil {
		return nil, err
	}
	node, ok := root.Data[symbol]
	if !ok {
		return nil, fmt.Errorf("tencent kline empty")
	}
	var raw json.RawMessage
	for _, k := range []string{"qfq" + period, period} {
		if v, ok := node[k]; ok {
			raw = v
			break
		}
	}
	var arr [][]any
	if raw == nil || json.Unmarshal(raw, &arr) != nil || len(arr) == 0 {
		return nil, fmt.Errorf("tencent kline parse")
	}
	rows := make([]string, 0, len(arr))
	prev := 0.0
	for _, r := range arr {
		if len(r) < 6 {
			continue
		}
		c := fnum(r[2])
		pct := 0.0
		if prev > 0 {
			pct = (c/prev - 1) * 100
		}
		prev = c
		rows = append(rows, astockRow(fmt.Sprint(r[0]), fnum(r[1]), c, fnum(r[3]), fnum(r[4]), fnum(r[5]), 0, pct))
	}
	if len(rows) == 0 {
		return nil, fmt.Errorf("tencent kline no rows")
	}
	return astockKlineJSON(astockUniverseName(secid), "tencent", rows), nil
}

// ---------- 腾讯备源分时 ----------
func astockTencentTrend(secid string) ([]byte, error) {
	_, _, symbol := astockCode(secid)
	u := "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=" + symbol
	b, err := astockFetch(u, "https://gu.qq.com/")
	if err != nil {
		return nil, err
	}
	var root struct {
		Data map[string]struct {
			Data struct {
				Data []string `json:"data"`
				Date string   `json:"date"`
			} `json:"data"`
			Qt map[string][]any `json:"qt"`
		} `json:"data"`
	}
	if err := json.Unmarshal(b, &root); err != nil {
		return nil, err
	}
	node, ok := root.Data[symbol]
	if !ok || len(node.Data.Data) == 0 {
		return nil, fmt.Errorf("tencent trend empty")
	}
	name := ""
	pre := 0.0
	if qt, ok := node.Qt[symbol]; ok && len(qt) > 4 {
		name = fmt.Sprint(qt[1])
		pre = fnum(qt[4])
	}
	date := node.Data.Date
	if len(date) == 8 {
		date = date[:4] + "-" + date[4:6] + "-" + date[6:]
	}
	trends := make([]string, 0, len(node.Data.Data))
	cumAmt, cumVol := 0.0, 0.0
	for _, s := range node.Data.Data {
		f := strings.Fields(s)
		if len(f) < 3 {
			continue
		}
		tm := f[0]
		if len(tm) == 4 {
			tm = tm[:2] + ":" + tm[2:]
		}
		p := fnum(f[1])
		vol := fnum(f[2])
		amt := 0.0
		if len(f) > 3 {
			amt = fnum(f[3])
		}
		cumAmt += amt
		cumVol += vol
		avg := p
		if cumVol > 0 && cumAmt > 0 {
			avg = cumAmt / (cumVol * 100)
			if avg <= 0 || avg > p*3 {
				avg = p
			}
		}
		// 东财分时行: 时间,开,收,高,低,量,额,均价
		trends = append(trends, fmt.Sprintf("%s %s,%.3f,%.3f,%.3f,%.3f,%.0f,%.0f,%.3f",
			date, tm, p, p, p, p, vol, amt, avg))
	}
	if len(trends) == 0 {
		return nil, fmt.Errorf("tencent trend no rows")
	}
	out, _ := json.Marshal(map[string]any{"ok": true, "_source": "tencent",
		"data": map[string]any{"name": name, "preClose": pre, "trends": trends}})
	return out, nil
}

// ---------- 本地日K库 ----------
type astockLocal struct {
	Name string            `json:"name"`
	Rows map[string]string `json:"rows"` // 日期 -> 东财格式行
}

func astockLocalPath(secid string) string {
	return filepath.Join(astockDir(), "日K库", secid+".json")
}

func astockLocalLoad(secid string) *astockLocal {
	b, err := os.ReadFile(astockLocalPath(secid))
	if err != nil {
		return &astockLocal{Rows: map[string]string{}}
	}
	var l astockLocal
	if json.Unmarshal(b, &l) != nil || l.Rows == nil {
		return &astockLocal{Rows: map[string]string{}}
	}
	return &l
}

func astockLocalSave(secid, name string, rows []string) {
	if len(rows) == 0 {
		return
	}
	lock := astockKeyLock("local:" + secid)
	lock.Lock()
	defer lock.Unlock()
	l := astockLocalLoad(secid)
	if name != "" {
		l.Name = name
	}
	for _, r := range rows {
		if i := strings.Index(r, ","); i == 10 {
			l.Rows[r[:10]] = r
		}
	}
	os.MkdirAll(filepath.Join(astockDir(), "日K库"), 0755)
	b, _ := json.Marshal(l)
	tmp := astockLocalPath(secid) + ".tmp"
	if os.WriteFile(tmp, b, 0644) == nil {
		os.Rename(tmp, astockLocalPath(secid))
	}
}

func (l *astockLocal) sortedRows() []string {
	dates := make([]string, 0, len(l.Rows))
	for d := range l.Rows {
		dates = append(dates, d)
	}
	sort.Strings(dates)
	rows := make([]string, 0, len(dates))
	for _, d := range dates {
		rows = append(rows, l.Rows[d])
	}
	return rows
}

// 本地库K线：日K直接给，周/月由日K聚合
func astockLocalKline(secid, klt string) ([]byte, error) {
	l := astockLocalLoad(secid)
	rows := l.sortedRows()
	if len(rows) == 0 {
		return nil, fmt.Errorf("local empty")
	}
	if klt == "102" || klt == "103" {
		rows = astockAggregate(rows, klt)
	}
	if len(rows) > 500 {
		rows = rows[len(rows)-500:]
	}
	return astockKlineJSON(l.Name, "local", rows), nil
}

func astockAggregate(rows []string, klt string) []string {
	type bar struct {
		date       string
		o, c, h, l float64
		v, amt     float64
	}
	var out []bar
	var cur *bar
	curKey := ""
	for _, r := range rows {
		f := strings.Split(r, ",")
		if len(f) < 7 {
			continue
		}
		t, err := time.Parse("2006-01-02", f[0])
		if err != nil {
			continue
		}
		key := f[0][:7]
		if klt == "102" {
			y, w := t.ISOWeek()
			key = fmt.Sprintf("%d-%02d", y, w)
		}
		o, c, h, lo := fnum(f[1]), fnum(f[2]), fnum(f[3]), fnum(f[4])
		if cur == nil || key != curKey {
			out = append(out, bar{date: f[0], o: o, c: c, h: h, l: lo})
			cur = &out[len(out)-1]
			curKey = key
		} else {
			cur.date = f[0]
			cur.c = c
			cur.h = math.Max(cur.h, h)
			cur.l = math.Min(cur.l, lo)
		}
		cur.v += fnum(f[5])
		cur.amt += fnum(f[6])
	}
	res := make([]string, 0, len(out))
	prev := 0.0
	for _, b := range out {
		pct := 0.0
		if prev > 0 {
			pct = (b.c/prev - 1) * 100
		}
		prev = b.c
		res = append(res, astockRow(b.date, b.o, b.c, b.h, b.l, b.v, b.amt, pct))
	}
	return res
}

// ---------- 收盘全市场快照 ----------
func astockDailyStatus() map[string]any {
	b, err := os.ReadFile(filepath.Join(astockDir(), "日K库", "_status.json"))
	if err != nil {
		return map[string]any{"ok": true, "date": "", "count": 0, "source": "", "msg": "本地库尚未收盘入库，收盘后自动存全市场日K"}
	}
	var m map[string]any
	if json.Unmarshal(b, &m) != nil {
		return map[string]any{"ok": true, "date": "", "count": 0}
	}
	m["ok"] = true
	return m
}

var astockSnapshotMu sync.Mutex

// 全市场快照：东财clist分页拿全A当日OHLCV，失败切新浪Market_Center分页
func astockDailySnapshot() (int, string, error) {
	astockSnapshotMu.Lock()
	defer astockSnapshotMu.Unlock()
	today := time.Now().Format("2006-01-02")
	type item struct{ secid, name, row string }
	var items []item
	source := "eastmoney"
	fs := "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23"
	for pn := 1; pn <= 20; pn++ {
		u := "https://push2.eastmoney.com/api/qt/clist/get?pn=" + strconv.Itoa(pn) +
			"&pz=500&po=1&np=1&fltt=2&invt=2&fid=f12&fs=" + url.QueryEscape(fs) +
			"&fields=f12,f13,f14,f2,f3,f5,f6,f15,f16,f17&ut=" + astockUT
		b, err := astockFetch(u, "https://quote.eastmoney.com/")
		if err != nil {
			break
		}
		var root struct {
			Data struct {
				Total int              `json:"total"`
				Diff  []map[string]any `json:"diff"`
			} `json:"data"`
		}
		if json.Unmarshal(b, &root) != nil || len(root.Data.Diff) == 0 {
			break
		}
		for _, d := range root.Data.Diff {
			code := fmt.Sprint(d["f12"])
			if len(code) != 6 || fnum(d["f2"]) <= 0 {
				continue
			}
			secid := fmt.Sprintf("%d.%s", int(fnum(d["f13"])), code)
			items = append(items, item{secid, fmt.Sprint(d["f14"]),
				astockRow(today, fnum(d["f17"]), fnum(d["f2"]), fnum(d["f15"]), fnum(d["f16"]),
					fnum(d["f5"]), fnum(d["f6"]), fnum(d["f3"]))})
		}
		if len(items) >= root.Data.Total || len(root.Data.Diff) < 500 {
			break
		}
	}
	if len(items) < 1000 { // 东财不全，切新浪
		items = nil
		source = "sina"
		for pn := 1; pn <= 60; pn++ {
			u := "https://vip.stock.finance.sina.com.cn/quotes_service/api/json_v2.php/Market_Center.getHQNodeData?page=" +
				strconv.Itoa(pn) + "&num=500&sort=symbol&asc=1&node=hs_a&symbol=&_s_r_a=page"
			b, err := astockFetch(u, "https://finance.sina.com.cn/")
			if err != nil {
				break
			}
			var arr []map[string]any
			if json.Unmarshal(b, &arr) != nil || len(arr) == 0 {
				break
			}
			for _, d := range arr {
				sym := fmt.Sprint(d["symbol"])
				code := fmt.Sprint(d["code"])
				if len(code) != 6 || fnum(d["trade"]) <= 0 {
					continue
				}
				mkt := "0"
				if strings.HasPrefix(sym, "sh") {
					mkt = "1"
				}
				items = append(items, item{mkt + "." + code, fmt.Sprint(d["name"]),
					astockRow(today, fnum(d["open"]), fnum(d["trade"]), fnum(d["high"]), fnum(d["low"]),
						fnum(d["volume"])/100, fnum(d["amount"]), fnum(d["changepercent"]))})
			}
			if len(arr) < 100 { // 新浪单页上限100
				break
			}
		}
	}
	if len(items) == 0 {
		return 0, source, fmt.Errorf("snapshot empty")
	}
	for _, it := range items {
		astockLocalSave(it.secid, it.name, []string{it.row})
	}
	st, _ := json.Marshal(map[string]any{"date": today, "count": len(items), "source": source,
		"updated_at": time.Now().Format("2006-01-02 15:04:05")})
	os.MkdirAll(filepath.Join(astockDir(), "日K库"), 0755)
	os.WriteFile(filepath.Join(astockDir(), "日K库", "_status.json"), st, 0644)
	return len(items), source, nil
}

// 收盘入库调度：工作日15:35后、今日未入库则跑（服务器晚开也补）
func astockDailyLoop() {
	for {
		time.Sleep(2 * time.Minute)
		now := time.Now()
		if now.Weekday() == time.Saturday || now.Weekday() == time.Sunday {
			continue
		}
		if now.Hour()*60+now.Minute() < 15*60+35 {
			continue
		}
		st := astockDailyStatus()
		if fmt.Sprint(st["date"]) == now.Format("2006-01-02") && fnum(st["count"]) >= 1000 {
			continue
		}
		if n, src, err := astockDailySnapshot(); err == nil {
			logf("A股收盘入库完成 %d只 来源=%s", n, src)
		} else {
			logf("A股收盘入库失败: %v", err)
		}
	}
}

func astockUniverseName(secid string) string {
	for _, u := range astockUniverse {
		if u[1] == secid {
			return u[0]
		}
	}
	if l := astockLocalLoad(secid); l.Name != "" {
		return l.Name
	}
	return ""
}

package main

// A股识别数据服务 v1.5.30：归类隔离。
// 接口 /apps/astock/data?action=...，数据目录 数据/软件数据/astock/ 独立缓存，
// 不与任务群(muse中心数据.json)、卡密数据混。App/网页只读本服务器，
// 不直连第三方；服务器统一拉东方财富免费行情并缓存，参数白名单防滥用代理。

import (
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var astockSecidRe = regexp.MustCompile(`^[01]\.\d{6}$`)

func astockDir() string {
	d := filepath.Join(cfg.DataDir, "软件数据", "astock")
	os.MkdirAll(filepath.Join(d, "缓存"), 0755)
	return d
}

const astockUT = "fa5fd1943c7b386f172d6893dbfba10b"

// 选股池放服务器，App 只读；后续扩全市场只改这里/服务器文件
var astockUniverse = [][2]string{
	{"贵州茅台", "1.600519"}, {"宁德时代", "0.300750"}, {"招商银行", "1.600036"}, {"比亚迪", "0.002594"}, {"中芯国际", "1.688981"},
	{"中国平安", "1.601318"}, {"五粮液", "0.000858"}, {"美的集团", "0.000333"}, {"长江电力", "1.600900"}, {"恒瑞医药", "1.600276"},
	{"立讯精密", "0.002475"}, {"东方财富", "0.300059"}, {"隆基绿能", "1.601012"}, {"药明康德", "1.603259"}, {"海康威视", "0.002415"},
	{"格力电器", "0.000651"}, {"万科A", "0.000002"}, {"平安银行", "0.000001"}, {"兴业银行", "1.601166"}, {"中信证券", "1.600030"},
	{"中国中免", "1.601888"}, {"韦尔股份", "1.603501"}, {"北方华创", "0.002371"}, {"汇川技术", "0.300124"}, {"阳光电源", "0.300274"},
	{"赛力斯", "1.601127"}, {"工业富联", "1.601138"}, {"紫金矿业", "1.601899"}, {"中国石油", "1.601857"}, {"工商银行", "1.601398"},
}

func astockUpstream(action string, q url.Values) (string, time.Duration, bool) {
	secid := q.Get("secid")
	switch action {
	case "universe":
		return "", 0, true
	case "kline":
		if !astockSecidRe.MatchString(secid) {
			return "", 0, false
		}
		klt := q.Get("klt")
		if klt != "101" && klt != "102" && klt != "103" {
			klt = "101"
		}
		lmt, _ := strconv.Atoi(q.Get("lmt"))
		if lmt < 10 || lmt > 800 {
			lmt = 500
		}
		return "https://push2his.eastmoney.com/api/qt/stock/kline/get?secid=" + secid + "&ut=" + astockUT +
			"&fields1=f1,f2,f3,f4,f5,f6&fields2=f51,f52,f53,f54,f55,f56,f57,f58,f59,f60,f61&klt=" + klt +
			"&fqt=1&end=20500101&lmt=500", 5 * time.Minute, true
	case "trend":
		if !astockSecidRe.MatchString(secid) {
			return "", 0, false
		}
		return "https://push2his.eastmoney.com/api/qt/stock/trends2/get?secid=" + secid + "&ut=" + astockUT +
				"&fields1=f1,f2,f3,f4,f5,f6,f7,f8,f9,f10,f11,f12,f13&fields2=f51,f52,f53,f54,f55,f56,f57,f58&iscr=0&iscca=0&ndays=1",
			60 * time.Second, true
	case "sector":
		fs := "m:90+t:2"
		if q.Get("type") == "concept" {
			fs = "m:90+t:3"
		}
		return "https://push2.eastmoney.com/api/qt/clist/get?pn=1&pz=15&po=1&np=1&fltt=2&invt=2&fid=f3&fs=" +
			url.QueryEscape(fs) + "&fields=f12,f14,f3,f62,f128,f136&ut=" + astockUT, 60 * time.Second, true
	case "flow":
		if !astockSecidRe.MatchString(secid) {
			return "", 0, false
		}
		return "https://push2his.eastmoney.com/api/qt/stock/fflow/daykline/get?secid=" + secid + "&ut=" + astockUT +
				"&fields1=f1,f2,f3,f7&fields2=f51,f52,f53,f54,f55,f56,f57,f58,f59,f60,f61,f62,f63&lmt=5",
			10 * time.Minute, true
	case "billboard":
		return "https://datacenter-web.eastmoney.com/api/data/v1/get?reportName=RPT_DAILYBILLBOARD_DETAILSNEW&columns=SECURITY_CODE,SECURITY_NAME_ABBR,TRADE_DATE,CHANGE_RATE,BILLBOARD_NET_AMT&pageNumber=1&pageSize=10&sortColumns=TRADE_DATE&sortTypes=-1",
			30 * time.Minute, true
	case "search":
		kw := strings.TrimSpace(q.Get("kw"))
		if kw == "" || len([]rune(kw)) > 20 {
			return "", 0, false
		}
		return "https://searchapi.eastmoney.com/api/suggest/get?input=" + url.QueryEscape(kw) +
			"&type=14&token=D43BF722C8E33BDC906FB84D85E326E8&count=10", 10 * time.Minute, true
	}
	return "", 0, false
}

func handleAstockLegacy(w http.ResponseWriter, r *http.Request, p string) bool {
	if p != "/apps/astock/data" {
		return false
	}
	action := r.URL.Query().Get("action")
	if action == "universe" {
		list := make([]map[string]string, 0, len(astockUniverse))
		for _, u := range astockUniverse {
			list = append(list, map[string]string{"name": u[0], "secid": u[1]})
		}
		writeJSON(w, map[string]any{"ok": true, "source": "pc-server", "universe": list})
		return true
	}
	up, ttl, ok := astockUpstream(action, r.URL.Query())
	if !ok {
		w.WriteHeader(400)
		writeJSON(w, map[string]any{"ok": false, "msg": "参数不对"})
		return true
	}
	sum := sha256.Sum256([]byte(up))
	cacheFile := filepath.Join(astockDir(), "缓存", hex.EncodeToString(sum[:])+".json")
	if st, err := os.Stat(cacheFile); err == nil && time.Since(st.ModTime()) < ttl {
		if b, err := os.ReadFile(cacheFile); err == nil && len(b) > 0 {
			w.Header().Set("Content-Type", "application/json;charset=utf-8")
			w.Header().Set("X-Astock-Cache", "hit")
			w.Write(b)
			return true
		}
	}
	client := &http.Client{Timeout: 12 * time.Second}
	var resp *http.Response
	var err error
	for attempt := 0; attempt < 3; attempt++ {
		var req *http.Request
		req, _ = http.NewRequest("GET", up, nil)
		req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
		req.Header.Set("Referer", "https://quote.eastmoney.com/")
		resp, err = client.Do(req)
		if err == nil && resp.StatusCode == 200 {
			break
		}
		if resp != nil {
			resp.Body.Close()
			resp = nil
		}
		time.Sleep(time.Duration(attempt+1) * 800 * time.Millisecond)
	}
	if err != nil {
		// 上游失败：有旧缓存先给旧缓存并明示，没有才报错，不编造
		if b, e2 := os.ReadFile(cacheFile); e2 == nil && len(b) > 0 {
			w.Header().Set("Content-Type", "application/json;charset=utf-8")
			w.Header().Set("X-Astock-Cache", "stale")
			w.Write(b)
			return true
		}
		w.WriteHeader(502)
		writeJSON(w, map[string]any{"ok": false, "msg": "行情源连不上，请稍后重试"})
		return true
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if resp.StatusCode != 200 || len(b) == 0 {
		w.WriteHeader(502)
		writeJSON(w, map[string]any{"ok": false, "msg": "行情源返回异常"})
		return true
	}
	os.WriteFile(cacheFile, b, 0644)
	w.Header().Set("Content-Type", "application/json;charset=utf-8")
	w.Header().Set("X-Astock-Cache", "miss")
	w.Write(b)
	return true
}

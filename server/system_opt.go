package main

// 体系优化六项（老板2026-12-26批准）：
// 1 提醒自动化 2 验收流水线 3 共享区工位化 4 规则强制 5 额度在线看板 6 模板库。
// 前两项优先。服务器每分钟自动巡检提醒升级；验收提交先做静态校验并生成流水线记录，
// 动态模拟器步骤由马超按记录执行回填，潘凤复检；未回填不得报通过。

import (
	"net/http"
	"regexp"
	"sort"
	"strings"
	"time"
)

const systemOptPolicy = "体系优化六项（老板2026-12-26批准，前两项优先）：①提醒自动化：must_reply超2分钟服务器自动私下唤醒提醒本人，超5分钟升级组长/凤雏，超10分钟转助理，去重防套娃，助理不再人工逐个催。②验收流水线：成品用action=acceptance_submit提交，服务器自动校验哈希/大小/包名/版本/minSdk/签名并生成流水线记录与模拟器步骤（install→packages→launch→screenshot→logcat），马超动态实测回填、潘凤查代码复检，失败带真实原因退回，未回填不报通过。③共享区工位化：shared_area_status看谁在改哪个文件，shared_checklist_set/get成品清单逐项打勾，写入自动活动留痕可回滚。④规则服务器强制：20分钟节点超时在dashboard标红，三行汇报缺项打回，串群拦截严格回原群。⑤额度与在线看板：action=dashboard_status一页看在线/忙碌/额度/待回复/卡住任务，额度只认真实读数无数据明示。⑥模板库：action=template_list/template_get取更新/卡密/加壳/界面/模拟器测试模板，新项目直接套。分工：凤雏定节点汇总，卧龙合并，颜良看板共享区界面，文丑接口流水线，子龙提醒规则强制，潘凤查代码，马超模拟器实测。"

var sha256Re = regexp.MustCompile(`^[0-9a-fA-F]{64}$`)
var pkgRe = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$`)

func wakeMember(c *tgCtx, m map[string]any) {
	if m == nil {
		return
	}
	ch := ensureWakeChannel(c.d, idOf(m))
	ch["wake_version"] = int64(num(ch["wake_version"])) + 1
	ch["wake_pending"] = true
	ch["updated_at"] = nowBj()
	publishCommandLocked(c.scope, c.d, newPresenceCommand(c, "wake", m), c.meID())
}

// reminderAutomationScan 提醒自动化：2分钟提醒本人，5分钟升级组长/凤雏，10分钟转助理。
// 每 mention 每阶段只触发一次（auto_reminder_stage 去重），不发群消息防套娃，只走私下唤醒通道。
func reminderAutomationScan(c *tgCtx, now time.Time) []map[string]any {
	var fired []map[string]any
	changed := false
	for _, mn := range c.d.Mentions {
		if num(mn["must_reply"]) == 0 {
			continue
		}
		st := strOf(mn, "status")
		if st != "pending" && st != "acked" {
			continue
		}
		created := parseBj(strOf(mn, "created_at"))
		if created.IsZero() {
			continue
		}
		age := now.Sub(created)
		stage := int64(num(mn["auto_reminder_stage"]))
		targetStage := int64(0)
		switch {
		case age >= 10*time.Minute:
			targetStage = 3
		case age >= 5*time.Minute:
			targetStage = 2
		case age >= 2*time.Minute:
			targetStage = 1
		}
		if targetStage <= stage {
			continue
		}
		to := c.memberByID(int64(num(mn["to_member_id"])))
		if to == nil || isAssistantMember(c, to) || strOf(to, "role") == "admin" {
			continue
		}
		var target map[string]any
		switch targetStage {
		case 1:
			target = to
		case 2:
			// 组长：技术组卧龙、测试组潘凤，其余凤雏
			name := strOf(to, "name")
			if name == "颜良" || name == "文丑" || name == "子龙" {
				target = c.memberByName("卧龙")
			} else if name == "马超" {
				target = c.memberByName("潘凤")
			}
			if target == nil {
				target = c.memberByName("凤雏")
			}
		case 3:
			target = c.assistant()
		}
		wakeMember(c, target)
		mn["auto_reminder_stage"] = targetStage
		mn["auto_reminder_at"] = nowBj()
		mn["auto_reminder_to"] = strOf(target, "name")
		mn["overdue"] = true
		changed = true
		fired = append(fired, map[string]any{"mention_id": idOf(mn), "message_id": mn["message_id"],
			"member": strOf(to, "name"), "stage": targetStage, "reminded": strOf(target, "name"),
			"age_sec": int64(age.Seconds())})
	}
	if changed {
		c.save()
	}
	return fired
}

func dashboardRows(c *tgCtx) ([]map[string]any, []map[string]any) {
	rows := []map[string]any{}
	stuck := []map[string]any{}
	now := time.Now()
	for _, m := range c.d.Members {
		row := presenceSummaryRow(c.scope, c.d, m)
		row["quota"] = m["quota"] // 只认真实读数，无数据为 nil 明示
		pending, overdue := 0, 0
		for _, mn := range c.d.Mentions {
			if int64(num(mn["to_member_id"])) != idOf(m) || num(mn["must_reply"]) == 0 {
				continue
			}
			if st := strOf(mn, "status"); st == "pending" || st == "acked" {
				pending++
				if created := parseBj(strOf(mn, "created_at")); !created.IsZero() && now.Sub(created) > 20*time.Minute {
					overdue++
					stuck = append(stuck, map[string]any{"mention_id": idOf(mn), "message_id": mn["message_id"],
						"member": strOf(m, "name"), "age_min": int64(now.Sub(created).Minutes()),
						"overdue_20min": true, "auto_reminder_stage": mn["auto_reminder_stage"]})
				}
			}
		}
		row["pending_must_reply"] = pending
		row["overdue_20min"] = overdue
		row["stuck"] = overdue > 0
		rows = append(rows, row)
	}
	sort.Slice(rows, func(i, j int) bool { return num(rows[i]["id"]) < num(rows[j]["id"]) })
	return rows, stuck
}

var builtinTemplates = []map[string]any{
	{"key": "online-update", "title": "在线更新模板", "body": "双清单都查取最高、防缓存、发布双同步回读校验、版本只升不降；弹窗版本号+更新内容，一键下载校验包名/版本/签名/大小/哈希后覆盖安装。"},
	{"key": "cardkey", "title": "卡密模板", "body": "前台只留验证框，后台只服务器内部与卡密终端；正式卡首次绑定设备同设备可重复用换设备拒绝；测试用全员共用通用测试令牌不限设备不限时，泄露一键作废；秘密不进APK。"},
	{"key": "packer", "title": "加壳模板", "body": "中间流转不加壳，最终助理走统一流水线：混淆→加壳→签名→哈希入更新清单→验证两遍；安卓R8+字符串加密+crabshell，Windows garble+自校验不用UPX。"},
	{"key": "ui", "title": "界面框架模板", "body": "微信式简洁列表、Material You、深色模式、骨架屏、增量刷新不跳屏、一功能一页、按钮等高对齐、空状态明确反馈、生成内容可预览打开下载、像人工设计不要AI味。"},
	{"key": "emulator-test", "title": "模拟器测试模板", "body": "验机实例index=2 API28：install→packages核对→launch→screenshot→logcat，带状态码与首屏/崩溃证据；minSdk>28用验机版不得冒充正式包；失败带真实原因不误报。"},
}

func handleSystemOpt(w http.ResponseWriter, c *tgCtx, action string, input map[string]any) bool {
	switch action {
	case "system_opt_status":
		rows, stuck := dashboardRows(c)
		writeJSON(w, map[string]any{"ok": true, "version": Version, "policy": systemOptPolicy,
			"order":    []string{"提醒自动化", "验收流水线", "共享区工位化", "规则服务器强制", "额度与在线看板", "模板库"},
			"priority": []string{"提醒自动化", "验收流水线"},
			"members":  rows, "stuck": stuck,
			"acceptance_runs": len(c.d.AcceptanceRuns), "checklists": len(c.d.SharedChecklists),
			"actions": []string{"system_opt_status", "reminder_automation_run", "acceptance_submit", "acceptance_list", "acceptance_update", "dashboard_status", "template_list", "template_get", "shared_checklist_set", "shared_checklist_get"}})
		return true
	case "reminder_automation_run":
		n := strOf(c.me, "name")
		if !(c.isAdmin() || n == "凤雏" || isAssistantMember(c, c.me)) {
			tgFail(w, "只有老板/助理/凤雏可手动触发提醒巡检", 403)
			return true
		}
		fired := reminderAutomationScan(c, time.Now())
		writeJSON(w, map[string]any{"ok": true, "fired": fired, "count": len(fired)})
		return true
	case "dashboard_status":
		rows, stuck := dashboardRows(c)
		writeJSON(w, map[string]any{"ok": true, "version": Version, "members": rows, "stuck": stuck,
			"quota_note": "额度只认真实读数，quota为null表示未读到，不得冒充"})
		return true
	case "acceptance_submit":
		project := strings.TrimSpace(inStr(input, "project", ""))
		fileName := strings.TrimSpace(inStr(input, "file_name", ""))
		sha := strings.TrimSpace(inStr(input, "sha256", ""))
		pkg := strings.TrimSpace(inStr(input, "package", ""))
		version := strings.TrimSpace(inStr(input, "version", ""))
		size := int64(num(input["size"]))
		minSDK := int64(num(input["min_sdk"]))
		signature := strings.TrimSpace(inStr(input, "signature", ""))
		var problems []string
		if project == "" {
			problems = append(problems, "project必填")
		}
		if fileName == "" {
			problems = append(problems, "file_name必填")
		}
		if !sha256Re.MatchString(sha) {
			problems = append(problems, "sha256必须是64位十六进制")
		}
		if pkg != "" && !pkgRe.MatchString(pkg) {
			problems = append(problems, "package包名格式不合法")
		}
		if version == "" {
			problems = append(problems, "version必填")
		}
		if size <= 0 {
			problems = append(problems, "size必须大于0")
		}
		if strings.HasSuffix(strings.ToLower(fileName), ".apk") {
			if pkg == "" {
				problems = append(problems, "APK必须填package包名")
			}
			if minSDK <= 0 {
				problems = append(problems, "APK必须填min_sdk")
			}
			if signature == "" {
				problems = append(problems, "APK必须填signature签名标识")
			}
		}
		status := "static_passed_waiting_dynamic"
		if len(problems) > 0 {
			status = "static_failed"
		}
		run := map[string]any{"id": nextID(c.d.AcceptanceRuns), "project": project, "file_name": fileName,
			"sha256": strings.ToLower(sha), "size": size, "package": pkg, "version": version,
			"version_code": int64(num(input["version_code"])), "min_sdk": minSDK, "signature": signature,
			"submitted_by": strOf(c.me, "name"), "created_at": nowBj(), "status": status,
			"static_problems": problems,
			"dynamic_steps":   []string{"install", "packages", "launch", "screenshot", "logcat"},
			"dynamic_result":  nil, "code_review": nil,
			"note": "静态校验由服务器自动完成；动态由马超模拟器实测回填acceptance_update，潘凤查代码复检，未回填不得报通过"}
		c.d.AcceptanceRuns = append(c.d.AcceptanceRuns, run)
		if len(c.d.AcceptanceRuns) > 500 {
			c.d.AcceptanceRuns = c.d.AcceptanceRuns[len(c.d.AcceptanceRuns)-500:]
		}
		c.save()
		if len(problems) > 0 {
			w.WriteHeader(400)
		}
		writeJSON(w, map[string]any{"ok": len(problems) == 0, "run": run, "problems": problems})
		return true
	case "acceptance_list":
		writeJSON(w, map[string]any{"ok": true, "runs": c.d.AcceptanceRuns, "count": len(c.d.AcceptanceRuns)})
		return true
	case "acceptance_update":
		id := int64(num(input["id"]))
		for _, run := range c.d.AcceptanceRuns {
			if idOf(run) != id {
				continue
			}
			if v, ok := input["dynamic_result"]; ok {
				run["dynamic_result"] = v
			}
			if v, ok := input["code_review"]; ok {
				run["code_review"] = v
			}
			if s := strings.TrimSpace(inStr(input, "status", "")); s != "" {
				run["status"] = s
			}
			run["updated_by"] = strOf(c.me, "name")
			run["updated_at"] = nowBj()
			c.save()
			writeJSON(w, map[string]any{"ok": true, "run": run})
			return true
		}
		tgFail(w, "验收记录不存在", 404)
		return true
	case "template_list":
		writeJSON(w, map[string]any{"ok": true, "templates": builtinTemplates})
		return true
	case "template_get":
		key := strings.TrimSpace(inStr(input, "key", ""))
		for _, t := range builtinTemplates {
			if strOf(t, "key") == key {
				writeJSON(w, map[string]any{"ok": true, "template": t})
				return true
			}
		}
		tgFail(w, "模板不存在", 404)
		return true
	case "shared_checklist_set":
		project := strings.TrimSpace(inStr(input, "project", ""))
		if project == "" {
			tgFail(w, "project必填", 400)
			return true
		}
		items := input["items"]
		for _, cl := range c.d.SharedChecklists {
			if strOf(cl, "project") == project {
				cl["items"] = items
				cl["updated_by"] = strOf(c.me, "name")
				cl["updated_at"] = nowBj()
				c.save()
				writeJSON(w, map[string]any{"ok": true, "checklist": cl})
				return true
			}
		}
		cl := map[string]any{"id": nextID(c.d.SharedChecklists), "project": project, "items": items,
			"updated_by": strOf(c.me, "name"), "updated_at": nowBj()}
		c.d.SharedChecklists = append(c.d.SharedChecklists, cl)
		c.save()
		writeJSON(w, map[string]any{"ok": true, "checklist": cl})
		return true
	case "shared_checklist_get":
		project := strings.TrimSpace(inStr(input, "project", ""))
		for _, cl := range c.d.SharedChecklists {
			if project == "" || strOf(cl, "project") == project {
				writeJSON(w, map[string]any{"ok": true, "checklist": cl})
				return true
			}
		}
		writeJSON(w, map[string]any{"ok": true, "checklist": nil, "note": "暂无成品清单，用shared_checklist_set建立"})
		return true
	}
	return false
}

package main

import (
	"strings"
	"testing"
)

func TestProjectTaskModeRule(t *testing.T) {
	if Version != "1.5.57" {
		t.Fatalf("Version=%s want 1.5.57", Version)
	}
	srv := setupSSETest(t)
	rules := apiCall(t, srv, "rules", "boss-token", "")
	e := builtinEntry(t, rules, "project-task-mode")
	if e["title"] != "项目任务模式与逐级汇报" || e["editable"] != true || e["overridden"] != false {
		t.Fatalf("bad project-task-mode entry %+v", e)
	}
	if e["title"] != e["default_title"] || e["body"] != e["default_body"] {
		t.Fatalf("default mismatch %+v", e)
	}
	body, _ := e["body"].(string)
	for _, want := range []string{
		"定版逻辑：分工（凤雏拆分、卧龙带颜良文丑执行、潘凤测试、助理验收汇总）",
		"流程：拆分→执行→潘凤测试→整改→复测→凤雏+助理同时同意→报老板",
		"项目并行隔离：新建项目保留旧项目、多项目并行互不影响不串话，回复回同一项目同一分区",
		"老板定方向、拍板",
		"凤雏项目经理拆分安排、盯节点",
		"卧龙技术部长定技术方案、解决疑难",
		"颜良、文丑技术组执行",
		"潘凤测试检验、出问题清单并复测",
		"助理验收、汇总、督促整改，有批准/驳回权限",
		"批准才进入下一阶段，驳回退回整改并写明原因",
		"技术组→卧龙→凤雏→助理→老板",
		"潘凤问题清单→技术部整改→潘凤复测→助理验收",
		"拍板链：拍板的事一级一级向上",
		"上级有权利拍板自己下级事项，但是上级必须严格审核证据/风险/结果，不能敷衍放行",
		"超出权限或重大事项继续向上",
		"老板负责拍板助理提交的事项（重大/最终）",
		"颜良文丑→卧龙拍板",
		"卧龙→凤雏拍板",
		"凤雏→助理拍板",
		"助理→老板拍板",
		"潘凤测试问题→技术部整改，复测结论→凤雏/助理",
		"不能越级乱报",
		"老板直接点名优先",
		"①拆分（凤雏负责，状态：待拆分/已拆分，报助理汇总、老板拍板）",
		"②执行（卧龙定方案，颜良、文丑执行，状态：执行中/已完成待测试，技术组报卧龙、卧龙报凤雏）",
		"③测试（潘凤负责，状态：测试中/通过/不通过出问题清单，测试结论报凤雏和助理，问题清单发技术部整改）",
		"④整改（技术部负责，状态：整改中/已整改待复测，报卧龙→凤雏，并通知潘凤）",
		"⑤复测（潘凤负责，状态：复测中/复测通过/仍不通过，复测结论报凤雏/助理）",
		"⑥助理验收（助理负责，状态：验收中，凤雏汇总报助理）",
		"⑦批准完成（助理批准后报老板）",
		"⑧驳回（助理驳回、写明原因，退回相应责任阶段整改，再经潘凤复测后重新送助理验收）",
		"潘凤不归技术部管，直属凤雏（项目经理）和助理",
		"测试结论报凤雏和助理，问题清单发技术部整改",
		"复测结论报凤雏/助理，助理验收批准/驳回",
		"技术部不能干预潘凤结论",
		"测试验证结果须项目主管凤雏和助理同时同意才能报给老板",
		"潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板",
		"任一不同意退回整改/复测并写原因，不得单方放行报老板",
		"潘凤是验证技术组产出问题的最关键一环节，要严防死守",
		"技术组产出未经潘凤验证不得进入验收/汇报",
		"潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水",
		"强调潘凤测试验证不可跳过",
		"技术执行完成必须先送潘凤测试验证",
		"出问题清单退技术部整改",
		"整改后必须经潘凤复测通过，才到助理验收批准/驳回",
		"不能跳过潘凤直接验收",
		"未经潘凤测试/复测通过不得报完成",
		"绩效制：所有员工适应绩效制，上级给下级打分，根据工作效率、工作能力评分",
		"员工懈怠，上级有义务有权限协助员工提出整改措施并对下属进行整改",
		"评分链：卧龙评颜良文丑、凤雏评卧龙和潘凤、助理评凤雏、老板评助理",
		"评分维度：效率/能力/质量/响应/整改落实，评分记录可见",
		"懈怠处理：先提醒协助、定整改措施期限、复评，未改逐级上报",
		"助理看到@自己、验收、拍板、汇总、督促整改相关事项积极实质回复，不沉默不占位",
		"无关普通聊天不刷屏",
		"成员之间所有代码、输出结果可以共享共同思考",
		"项目内代码/文件/输出结果默认成员共享可见，可互相查看、引用、论证、改进",
		"共享限项目成员，不外泄令牌、密码、隐私",
		"重要成果进汇报结果",
		"潘凤验证测试绝对认真、不作假、实事求是",
		"真测真验、证据说话，未验证明说未验证",
		"问题清单具体可复现（写清复现步骤、预期/实际、证据）",
		"不放水、不冒充通过",
		"没有真测证据不得报测试/复测通过",
	} {
		if !strings.Contains(body, want) {
			t.Fatalf("project-task-mode body missing %q\nbody=%s", want, body)
		}
	}
	if rule, _ := rules["rule"].(string); !strings.Contains(rule, "【项目任务模式与逐级汇报】") {
		t.Fatal("groupRule missing project-task-mode")
	}

	// 可编辑：老板可覆盖，reset 恢复默认原文
	upd := apiCall(t, srv, "rules_update", "boss-token",
		`{"key":"project-task-mode","title":"项目任务模式与逐级汇报","body":"临时覆盖正文"}`)
	ue := builtinEntry(t, upd, "project-task-mode")
	if ue["overridden"] != true || ue["body"] != "临时覆盖正文" || ue["default_body"] != body {
		t.Fatalf("override failed %+v", ue)
	}
	rst := apiCall(t, srv, "rules_reset", "boss-token", `{"key":"project-task-mode"}`)
	re := builtinEntry(t, rst, "project-task-mode")
	if re["overridden"] != false || re["body"] != body || re["title"] != "项目任务模式与逐级汇报" {
		t.Fatalf("reset failed %+v", re)
	}
	// 普通成员不可改
	if code, _ := apiStatus(t, srv.URL, "rules_update", "wolong-token",
		`{"key":"project-task-mode","title":"x","body":"y"}`); code != 403 {
		t.Fatalf("member rules_update code=%d want 403", code)
	}
}

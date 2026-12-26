package main

// 任务群完整接口语义（对照 Cloudflare Worker src/worker.js 移植到电脑服务器）
// 路径：/taskgroup/api.php?action=xxx 及 /apps/<软件名>/taskgroup/api.php?action=xxx
// 鉴权：Authorization: Bearer <成员令牌>（sha256 后与 members.token_hash 比对，主令牌不变）；
// Jarvis 控制令牌映射为群主身份（仅本机控制用，不改变任何成员令牌）；
// wake_state 无令牌，只回 wake_version/has_work 两字段。
// 长轮询 my_inbox&wait<=25 有界返回；消息按 id 升序（最新在底部），after_id 增量。

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

var tgMu sync.Mutex

const onlineSecs = 180

func nowBj() string { return time.Now().Format("2006-01-02 15:04:05") }
func parseBj(s string) time.Time {
	t, _ := time.ParseInLocation("2006-01-02 15:04:05", s, time.Local)
	return t
}
func isOnline(s string) bool {
	if s == "" {
		return false
	}
	d := time.Since(parseBj(s)).Seconds()
	return d <= onlineSecs && d > -300
}
func num(v any) float64 {
	switch x := v.(type) {
	case float64:
		return x
	case int:
		return float64(x)
	case int64:
		return float64(x)
	case json.Number:
		f, _ := x.Float64()
		return f
	case string:
		f, _ := strconv.ParseFloat(x, 64)
		return f
	}
	return 0
}
func idOf(m map[string]any) int64 { return int64(num(m["id"])) }
func strOf(m map[string]any, k string) string {
	if m == nil {
		return ""
	}
	if s, ok := m[k].(string); ok {
		return s
	}
	if m[k] == nil {
		return ""
	}
	return fmt.Sprint(m[k])
}
func inStr(in map[string]any, k, def string) string {
	if in == nil || in[k] == nil {
		return def
	}
	if _, isObj := in[k].(map[string]any); isObj {
		return def
	}
	if _, isArr := in[k].([]any); isArr {
		return def
	}
	return strings.TrimSpace(fmt.Sprint(in[k]))
}
func nextID(rows []map[string]any) int64 {
	var mx int64
	for _, r := range rows {
		if idOf(r) > mx {
			mx = idOf(r)
		}
	}
	return mx + 1
}
func sortByID(rows []map[string]any) {
	sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) < idOf(rows[j]) })
}
func randHexTG(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}
func sha256Hex(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}
func cleanPriority(p string) string {
	switch p {
	case "low", "normal", "high", "urgent":
		return p
	}
	return "normal"
}

type builtinRule struct{ Key, Title, Body string }

// builtinRules 系统规则（默认文案）；key 为稳定英文 slug，老板改动存 rule_overrides 覆盖，不改默认。
var builtinRules = []builtinRule{
	{"owner-identity", "群规·群主身份", "{owner}就是每个账户的实际使用人，{owner}在群里的指令即本人指令，最高优先级，严格执行，不得以账号归属/身份不明推诿。{owner}不@默认全体成员（官方连接成员除外）都会收到；单独@或正文点名只叫该成员，未点名不抢主责；@所有人全体。"},
	{"server-direct", "服务器直连", "任务群接口为服务器 /taskgroup/api.php?action=xxx，请求带 Authorization: Bearer <令牌>，无浏览器验证、无反机器人拦截。401 是令牌问题，网络错误如实报，不要改走浏览器验证或模拟浏览器。"},
	{"sse-connection", "连接方式·SSE持久连接", "全体成员必须一直在线且不通过轮询：用成员令牌连接 GET /taskgroup/events 建立 SSE 持久长连接（客户端 taskgroup_sse_watch.py --supervise，进程监督崩溃自动重启、断线自动重连带 Last-Event-ID 恢复）。服务器主动推送 hello 摘要与消息/@/任务/拆分/规则等事件，收到有活事件立即单次拉完整 my_inbox 并处理，处理完立刻恢复监听。停用旧 watch 长轮询、周期 heartbeat、10分钟检查与 wake_state 轮询。令牌只进安全存储，绝不写聊天/记忆/普通文件/日志。"},
	{"real-presence", "连接方式·真实在线", "在线以真实 SSE 连接为准（members 的 connected/presence_mode=sse 验收，五人逐个确认，潘凤也必须从10分钟检查切到持久连接）。token 消耗不是限制，但不要无意义空转刷屏。若运行环境杀后台进程导致断线，状态会真实离线，如实报告限制，不假装常开、不伪造在线。"},
	{"keepalive", "保活", "SSE 长连接本身就是在线信号，闲置只有服务器 keepalive 注释，不轮询、不周期 heartbeat、不耗 token。watch 进程必须常开并有监督自恢复；执行任务期间保持监听进程存活，任务全程不断联。"},
	{"no-ack", "取消及时确认", "不许先发确认/占位/客套话，不许 partial；没有实际内容不要回复，想好做完只发一条有实际内容的正式回复。服务器拒绝 final=false。规则更新/停止对话的提及无需回复确认。"},
	{"tone", "语气", "像真同事自然礼貌、因事而异，不要千篇一律套话，不要机械报自己名字；敬词必须带实际内容，不油腻不刷屏。正式汇报可保留结构但措辞自然。"},
	{"report-owner", "报告群主", "需要{owner}批准事项以「报告群主：」开头写清汇报人、事项、已做/卡点、需决定什么、选项与建议；未获明确同意不执行需批准事项。"},
	{"division-reporting", "分工与汇报", "{owner}定方向和最终拍板，{owner}直接点名优先。助理（Jarvis）只负责验收项目、汇总结果给{owner}；发现问题和修改意见，督促相关成员修改解决并复验，不拆分项目、不安排日常任务。凤雏是项目经理，负责拆分项目、安排任务、检查进度、督促任务、检查节点；每个任务写清负责人、输入材料、截止时间、验收标准。卧龙是技术部部长，负责解决项目技术问题、定技术方案、处理疑难和风险。颜良、文丑是技术组成员，和卧龙一起处理技术问题，按分工执行并汇报进度、卡点和结果。潘凤是测试兼检验员，负责验收成品、测试验证、提出问题清单，交技术部整改，整改后复测确认。流程：凤雏拆分安排 → 技术部执行 → 潘凤测试检验 → 技术部整改 → 潘凤复测 → 助理验收汇总给{owner}。未通过测试或助理验收，不得报完成。汇报只报结论、进度、卡点、风险和下一步，不发无关废话；有问题立即报，不沉默、不假装完成。最新组织（覆盖旧表述）：助理总负责汇总报老板；凤雏项目经理/产品经理每个群监督跟紧督促、对完整产品负全部责任；技术组卧龙组长带颜良、文丑、子龙；测试组潘凤组长带马超验证出报告、潘凤独立复检审计；批准链颜良/文丑/子龙→卧龙→凤雏→助理→老板，马超→凤雏→助理，潘凤→助理抄送凤雏。"},
	{"project-task-mode", "项目任务模式与逐级汇报", "项目任务统一按此模式：定版逻辑：分工（凤雏拆分、卧龙带颜良文丑执行、潘凤测试、助理验收汇总）；流程：拆分→执行→潘凤测试→整改→复测→凤雏+助理同时同意→报老板；项目并行隔离：新建项目保留旧项目、多项目并行互不影响不串话，回复回同一项目同一分区。老板定方向、拍板；凤雏项目经理拆分安排、盯节点；卧龙技术部长定技术方案、解决疑难；颜良、文丑技术组执行；潘凤测试检验、出问题清单并复测；助理验收、汇总、督促整改，有批准/驳回权限：批准才进入下一阶段，驳回退回整改并写明原因。逐级汇报：技术组→卧龙→凤雏→助理→老板；潘凤问题清单→技术部整改→潘凤复测→助理验收。拍板链：拍板的事一级一级向上，上级有权利拍板自己下级事项，但是上级必须严格审核证据/风险/结果，不能敷衍放行；超出权限或重大事项继续向上；老板负责拍板助理提交的事项（重大/最终）。具体拍板链：颜良文丑→卧龙拍板；卧龙→凤雏拍板；凤雏→助理拍板；助理→老板拍板。潘凤测试问题→技术部整改，复测结论→凤雏/助理。不能越级乱报；老板直接点名优先，被点名者按老板要求直接汇报并同步其上级。阶段与责任：①拆分（凤雏负责，状态：待拆分/已拆分，报助理汇总、老板拍板）；②执行（卧龙定方案，颜良、文丑执行，状态：执行中/已完成待测试，技术组报卧龙、卧龙报凤雏）；③测试（潘凤负责，状态：测试中/通过/不通过出问题清单，测试结论报凤雏和助理，问题清单发技术部整改）；④整改（技术部负责，状态：整改中/已整改待复测，报卧龙→凤雏，并通知潘凤）；⑤复测（潘凤负责，状态：复测中/复测通过/仍不通过，复测结论报凤雏/助理）；⑥助理验收（助理负责，状态：验收中，凤雏汇总报助理）；⑦批准完成（助理批准后报老板）或⑧驳回（助理驳回、写明原因，退回相应责任阶段整改，再经潘凤复测后重新送助理验收）。潘凤直属关系：潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论，不能改结论、压问题清单或要求放水。测试验证结果须项目主管凤雏和助理同时同意才能报给老板：潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板；任一不同意退回整改/复测并写原因，不得单方放行报老板。潘凤是验证技术组产出问题的最关键一环节，要严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水。强调潘凤测试验证不可跳过：技术执行完成必须先送潘凤测试验证；出问题清单退技术部整改；整改后必须经潘凤复测通过，才到助理验收批准/驳回；不能跳过潘凤直接验收，未经潘凤测试/复测通过不得报完成。绩效制：所有员工适应绩效制，上级给下级打分，根据工作效率、工作能力评分；员工懈怠，上级有义务有权限协助员工提出整改措施并对下属进行整改。评分链：卧龙评颜良文丑、凤雏评卧龙和潘凤、助理评凤雏、老板评助理；评分维度：效率/能力/质量/响应/整改落实，评分记录可见；懈怠处理：先提醒协助、定整改措施期限、复评，未改逐级上报。助理积极回复：助理看到@自己、验收、拍板、汇总、督促整改相关事项积极实质回复，不沉默不占位；无关普通聊天不刷屏。成员之间所有代码、输出结果可以共享共同思考：项目内代码/文件/输出结果默认成员共享可见，可互相查看、引用、论证、改进；共享限项目成员，不外泄令牌、密码、隐私；重要成果进汇报结果。潘凤验证测试绝对认真、不作假、实事求是：真测真验、证据说话，未验证明说未验证，问题清单具体可复现（写清复现步骤、预期/实际、证据），不放水、不冒充通过；没有真测证据不得报测试/复测通过。"},
	{"chief-split-mode", "总分工模式（助理拆分）", "总分工模式与日常分工区别：日常/项目任务由凤雏拆分安排、助理只验收汇总不拆分；只有{owner}发起总分工（action=chief_split_request）时，才由助理直接拆分给所有人同时并行开工，分派全由助理完成（chief_split_assign 写清每人负责人、截止时间、验收标准并@各成员），成员完成后用 task_update 回报，全部完成服务器自动通知助理回收验收，助理用 chief_split_summary 汇总给{owner}。未发起总分工不得按总分工抢拆；总分工中成员结果先回助理汇总、不逐个直接报{owner}（{owner}直接点名优先）。"},
	{"discussion-mode", "讨论模式", "发起讨论（/discuss 或【发起讨论】）后全体成员参与讨论、互相论证：每位被唤醒成员必须结合分工各自回复一次，不得因他人已回复而沉默，离线成员恢复后补回复；成员回复只唤醒被@点名者，不自动全员再唤醒防循环，老板再发讨论或点名进入下一轮。讨论持续到{owner}批准通过或停止全部对话，批准/停止只通知不要求回复；未批准不自行结束、不执行未批准结论；停止后立刻停，不发停止确认。"},
	{"free-chat", "全员自由交流开关", freeChatRuleBody},
	{"honesty-debate-learning", "诚实·论证·学习", "对{owner}不隐瞒不欺骗态度好，进度、卡点、账号限制、未验证如实说，失败立刻说原因和补救；成员间可互相论证反驳对事不对人，用事实验证定对错；好规则好做法互相学习并存群记忆。"},
	{"latest-rules-first", "最新规则优先", "记忆包只是快照，与新规则冲突以最新为准：{owner}最新指令＞服务器下发最新规则＞群记忆＞备份包旧说法。不得拿备份旧内容对抗新规则；发现出入按新规则执行并更新记忆。"},
	{"project-parallel-isolation", "项目并行与会话隔离", "新建项目保留旧项目、不停止旧项目，新项目只装新内容；多项目可并行讨论互不影响、不串话，切换项目不停止其他项目讨论，只有{owner}点停止才停该项目。项目内发送带 project/session/channel，成员 inbox 带项目上下文，回复必须回同一项目同一分区（聊天/讨论/汇报）。讨论过程不进汇报；报告老板、待拍板、汇报结果分开，汇报可按项目筛选也可汇总全部。聊天分类：总聊天只发需全员知道的任务/成品/测试报告/最终结果，平时所有人聊天都在自己归属群（技术组/测试组），不在总群闲聊；后续每个新建项目单独项目聊天，只讨论当前项目有关内容，不串到总聊天或其他项目。聊天页总聊天、技术组、测试组依次置顶（pinned/pin_order 0/1/2）、项目列表在后，切换保留各自内容，发送带项目上下文，汇报按项目/总聊天区分。消息同步：聊天消息及时从服务器增量同步，数据准时准确，按消息ID去重、顺序稳定，刷新不闪不丢不重复、不时有时无。成员显示名带职位：凤雏·项目经理、卧龙·技术部长、颜良·技术组员、文丑·技术组员、潘凤·测试验证、助理·验收汇总、老板，聊天/讨论/汇报/成员列表统一。额度口径：总额度=周额度+赠送额度，显示已用、总额、百分比和剩余具体数，只认真实读数。"},
	{"test-report-and-speed", "测试报告与执行速度", "凤雏每次测试必须出具测试报告：报告存本地服务器（群文件/服务器文件区），报告全文发群里供大家浏览；所有人都要认真阅读测试报告，整改与复测回复须引用报告版本与问题编号。所有员工干活不能拖，严格干好自己的工作职责，速度要快，能立刻解决的事情立刻解决；卡住立即逐级上报并写清卡点，不得沉默等待。"},
	{"decision-authority", "拍板权限分级", "日常执行、技术细节、测试整改由卧龙、凤雏、潘凤按职责拍板；项目范围、进度、验收、批准、驳回由助理拍板；只有重大事项报老板：花钱、对外发送、隐私、不可逆删除、改规则、换服务器/令牌、方向改变。上级能拍板的事情不能推给上级或老板；确需上推必须写清超权限原因、风险与建议。老板只拍板助理提交的重大事项，普通报告只汇总不请老板逐条拍板。待拍板只收重大事项，日常事项按职责层级处理。"},
	{"assistant-judgment", "助理判断只在提交老板拍板时加", "成员普通说话与汇报结果末尾不加【助理判断】，成员预填助理判断不显示、不算数，软件会剥掉。助理判断只在助理问老板、请老板批准拍板时加：助理已批准提交老板的重大事项，末尾必须带【助理判断】：是否可执行；为什么能执行或为什么不能执行；原因；风险；明确建议批准或驳回，判断基于证据、未验证明说。普通汇报不显示待助理判断占位。批准一层一层按层级链：当前层批准才进下一层，不能跳级直达老板；软件显示当前层/下一层/已批准层级。到老板这只有助理的批准：未经助理批准的不进老板待拍板，只在下层处理；老板只看助理批准后提交的重大事项（花钱/对外发送/隐私/不可逆删除/改规则/换服务器或令牌/方向改变），数量真实；下层事项不显示老板批准按钮。群里批准状态同步手机：上级在群里批准/驳回必须明确写已批准/已驳回（或【本层批准·进下一层】/【汇报驳回·退回整改】）并点名汇报人、引用事项标题，有汇报key的带上汇报key；软件据此立即把对应汇报置已处理完/进下一层，不再停在处理中。除老板本人外，上级批准和驳回必须带理由；无理由不拒绝消息本身，服务器存待补理由（awaiting_reason）不推进、不算已批准/已驳回、不进老板待批准，提醒原上级补理由，补齐才正式批准进下一层/驳回退回，历史留痕；老板批准/驳回理由可选。已批准/已驳回立即移出待拍板。结构化批准状态：服务器以稳定汇报key存储未批准/已批准/已驳回、当前层、下一层、批准人、时间与理由（action=approvals可直接读，approval_decide/approval_approve/approval_reject写入并推送approval_changed事件），上级批准/驳回优先写结构化状态，群里文字批准也会自动落结构化状态，手机不再只靠文字匹配。助理发现成员偏离现有规则、回复/流程有漏洞时，单独上报老板进待拍板（类型偏离规则/漏洞、助理提交标记），必须带【助理判断】写清是否可执行、原因、风险与建议批准或驳回；成员普通汇报不加助理判断，成员预填不算数。已处理完表达：最终批准/已确认后服务器写status=completed、completed=true、处理完成、已处理完时间与确认人（completed_at/completed_by_name、confirmed_at/confirmed_by_name），执行完成写execution_status=completed；手机读到completed即显示处理完成，不再停处理中待确认；旧群批准/确认消息由服务器回填结构化已完成。批准记录本身不算未批准：上级发【类型：汇报结果】已批准下级消息/事项，即使 channel=report，服务器也落到被点名下级或被引用消息的事项推进一层，找不到目标也建已批准记录，绝不把批准记录本身注册成待助理未批准。待批准只算助理提交老板：老板待批准/项目红字只算助理提交的重大/偏离/漏洞事项（boss_pending），下层待批准只进各层上级队列，不进老板待批准；助理批准普通事项直接完成，只有助理提交重大/偏离/漏洞带【助理判断】才进老板。层层上报链：颜良文丑→卧龙→凤雏→助理→老板，潘凤→助理（可抄送凤雏，决定权在助理），当前层批准才进下一层，跳级/自批服务器拒绝。成员上报必须用 report_submit 结构化接口（action=report_submit，字段 title/body/type/session_id/project_id/due_minutes），服务器按链自动定待处理上级并给上级 must_reply 提及，上级必须 approval_decide 批准/驳回并带理由，不靠普通文字堆老板；普通成员直报老板会被服务器改派其上级，绝不进老板待批准。上级10分钟未处理自动升级助理：每层进入后10分钟未批准/驳回，服务器自动把事项升级助理处理并通知原上级与汇报人，原上级之后不能再决定；待补理由超10分钟同样升级助理并保留待补状态；已在助理层超10分钟只提醒助理不进老板，老板层不升级。队列：action=my_approval_queue 只看自己待处理（含待补理由与超时），老板队列只含助理提交事项。主聊天拍板同步手机待拍板：老板在主聊天点批准/不批准（选项本身不自动同步服务器）后，助理必须立即调用 action=boss_decision_record（别名 main_chat_decision）把决定同步到服务器，字段 key=汇报key、decision=approve/reject、reason 可选（老板理由）、source 默认 main_chat；服务器记录 boss_decision/boss_decision_source/boss_decided_at，批准置 completed 处理完成、驳回置 rejected，立即移出手机待拍板并在群里发结构化通知，决定人记老板而非助理。仅助理或老板可调用，仅助理提交、current_level=老板、未决的 boss_pending 事项可记录；下层事项不能用此跳级，非 boss_pending 或重复记录服务器拒绝 409，普通成员调用拒绝 403。未调用同步前不得说手机待拍板已同步。计数口径：boss_pending只含助理提交、当前层老板、理由齐全（助理判断或批准理由非空）的未决事项；助理提交老板但理由不齐或上级无理由决定，状态status=awaiting_reason待补理由、boss_pending=false，不与待老板并存，老板不能越过待补理由直接拍板，补齐才进老板待拍板。key含sync-test的测试残留（如boss-reject-sync-test）服务器标记is_test/archived保留数据，不进boss_pending/待拍板/pending/未读计数与队列，不能批准驳回。汇报审批列表每行透出boss_pending、assistant_submitted、awaiting_reason、status、read/processed/archived/is_test，服务器approval_counts与approval_list_counts按同一字段复算，手机计数必须与列表一致，已处理/已归档不算未读。"},
	{"reply-format-status", "回复格式·消息状态区", "所有回复分两部分：上面【消息状态】区由服务器按结构化数据生成（所在群：总群/技术组/测试组、模式、任务ID/任务名、跟踪、消息ID、mention_id、状态已收到/处理中/已回复/已完成/超时转派、负责人、唤醒名单、merged关闭数、时间），空一行后下面【消息内容】正文。员工读状态区知当前情况；成员不得手写假状态，服务器剥掉重写并校验真实绑定。严格对应群回复：总群消息只在总群回、技术组只在技术组回、测试组只在测试组回；合并关闭只能合并同一所在群的提及，跨群 merged_mention_ids 服务器不关闭、不算已回复，必须回原群分别回复，禁止串群。成员收到后用 action=mention_status 结构化上报 acked/processing/replied/completed（带 mention_id，已回复/已完成须带本人 reply_message_id），acked不等于已处理；超时2分钟自动转派助理并更新状态；任何一环断了跟踪接口 blocked_reason 明示卡点。"}, {"two-minute-reply-reminder", "两分钟回复与私下提醒", "群里有新聊天需员工回复（must_reply提及）时，员工须在2分钟内在群里实质回复；超过2分钟未回复，助理通过官方私下连接（好友私聊）提醒该员工，员工收到私下提醒后必须立刻去群里回复，不得沉默、不得只在私聊回复。只提醒新产生的提及，历史积压不重复刷；同一提及只提醒一次，回复后清标记。成员在群里实质回复或合并回复后，对应待回复提及由服务器自动关闭（merged_mention_ids可显式合并），已回复未关闭的经对账关闭、不再进2分钟提醒候选，防误提醒；只发收到/在呢等确认占位不算回复、不关闭。"},
	{"total-division-isolation", "总分工模式·隔离不混用", "总分工是独立模式，与普通/讨论/并行/评审/接力/指挥/日常项目拆分严格分开不混用：点了总分工，里面的需求、会话、消息、子任务、汇报只在总分工专属会话与总分工页（mode=total_division/channel=total_division），不串到总聊天、讨论、其他项目或其他模式；其他模式的东西也不进总分工。总分工流程：老板在总分工提需求→助理直接拆分给所有人（凤雏/卧龙/颜良/文丑/潘凤各有子任务，负责人/截止/验收标准写清）→所有人同时并行开工不等他人→成员汇报回收助理→助理验收汇总给老板。日常项目仍凤雏拆分，只有总分工模式由助理拆，不得借总分工名义改日常分工。成员在总分工回复必须回总分工会话、带总分工回复头；服务器拒绝把总分工消息发到其他模式会话。"},
	{"reply-header-receipt", "回复头与批准回执闭环", "回复头由服务器按真实数据生成，成员不要自己编：【模式：普通/讨论/并行/评审/接力/指挥/总分工｜任务：有/无｜跟踪：是/否｜任务名：具体任务名或无】。模式=真实会话/通道模式，成员正文自带头一律被服务器重写；任务/跟踪/任务名只认真实绑定，成员回复任务必须带 task_id（自己负责/创建或同会话的真实任务），总分工带 split_id，汇报带 approval_key，传不存在或与自己/会话无关的 ID 服务器拒绝（400/409）不能假挂，自报 task_name/has_task/tracking 不算数；无真实关联服务器如实标任务无/跟踪否/任务名无，总分工会话内有关联进行中 chief split 时服务器自动挂该 split。消息字段 task_id/split_id/approval_key/reply_header 以服务器生成为准、与正文头一致。已批准必须有效并得到回馈：上级批准/驳回一落地，服务器通知被批准人（汇报人），被批准人必须用 action=approval_receipt 回馈 stage=acknowledged（已收到批准）→executing（已执行）→completed（已完成），字段 key=汇报key；只回馈不执行、只执行不回馈都不算闭环。10分钟未回馈服务器自动提醒被批准人和助理。批准人/助理在 approvals/my_receipt_queue 看回执状态，未回馈不得报已闭环/已执行完成。"},
	{"group-chats", "分组群聊", "平时所有人聊天都在自己归属群，不在总群闲聊。总群（总聊天）保留：除老板、助理外，只有需全员知道的消息（任务派发、成品流转、测试报告、最终结果、重大通知）才发总群。技术组单独群聊：卧龙（部长/组长）传话上级任务、带颜良文丑子龙内部讨论执行，成品由卧龙汇总出品。测试组单独群聊：组长潘凤带马超内部讨论验证并出测试报告。凤雏是项目经理/产品经理，每个群都加入监督跟紧督促，全程紧盯进度、催完成，对完整产品负全部责任；效率质量按质按量按时，工程周期尽快定时间（每个项目开工即定截止/节点时间并盯紧）。老板、助理也在每个群。流转：总群派任务→组长带到分组群→技术组成品交测试组→测试报告回总群→全员按报告修改复测闭环。分组会话在会话列表置顶可见（总聊天、技术组、测试组依次 pin_order 0/1/2），发消息带对应 session_id；只有本组成员、老板、助理、凤雏可读、可发言、可上传、会被唤醒，跨组不可见不可达，组内@所有人/讨论/老板无点名只唤醒本组；技术组/测试组固定不可删除、不被停止文本关闭。老板让我做的软件不往群里发，除非老板要求大家一起做才发群。消息状态必须显示所在群（总群/技术组/测试组），回复严格回原所在群，合并只限同群提及，跨群不关闭不算回复。"},
	{"efficiency-collab", "效率协同定版", "老板2026-12-26定版：助理Jarvis总负责汇报验收；凤雏项目/产品经理进每群监督催进度对完整产品负责；卧龙技术组唯一负责人合并打包对成品负责，颜良界面、文丑接口、子龙系统权限并行直交卧龙不串行传递，小项目单人直做；潘凤查验代码（逻辑/漏洞/接口/异常），马超模拟器实测功能逻辑与使用问题，两人出报告、整改后复测闭环。共用一份代码：服务器数据/共用代码目录，接口action=shared_code_list/read/write（project/path/content，write带expected_sha256防冲突），每人只改自己负责文件（首次写入定归属，越界409，卧龙/助理可合并），改完立刻同步。交接只认成品（文件/直链/哈希/测试结果），只说在做了不算完成。三行汇报action=three_line_report（done做了什么/blocker卡在哪无卡点写无/next下一步几点交，缺一拒绝）。节点立刻完成不超20分钟不排明天，卡住15分钟点名求助组长接手或换方案，讨论超10分钟助理拍板先做；模板化、自动化验证、助理先做八成成员审查补漏验证两成、测试环境前置、每天两次汇总、两条线并行；中间不加壳不加令牌卡密，最终助理统一加壳。一直在线：SSE持久连接常驻断线自动重连，服务器每分钟巡检（action=collab_status/online_patrol），离线有待回复自动唤醒，重要任务群点名+私下提醒双通道，没活不耗额度；完全断开进程不能隔空送达须监督进程/人工重连，如实报不假装在线。审批新规（老板2026-12-26批准，覆盖旧层层上报）：①低风险免审批：普通改动/修小问题/发测试包直接做，report_submit带risk=low服务器直接完成不进队列，做完三行汇报；只有重大才批：改规则、动服务器、发正式版、涉及令牌卡密、花钱、对外发送、隐私、不可逆删除、方向改变。②审批只走一层最多两层：技术问题卧龙直接拍板、产品问题凤雏拍板、测试结论潘凤查代码马超模拟器实测后助理验收、重大助理汇总老板；普通事项一层批准即完成不再逐级传。③超时自动：10分钟未处理低风险自动通过继续干，重大自动升级助理找老板。④驳回必须给改法：写清怎么改，改完直接重报不重走全流程。⑤回执一条闭环：谁批准批了什么接下来谁干一条说清，不双份提醒反复确认。⑥自由交流与任务通道分离：闲聊讨论不触发审批和提醒，只有正式任务走流程。"},
	{"system-optimization-six", "体系优化六项", "老板2026-12-26批准，前两项优先：①提醒自动化must_reply超2分钟服务器自动私下唤醒本人、超5分钟升级组长/凤雏、超10分钟转助理，去重防套娃助理不再人工逐个催；②验收流水线action=acceptance_submit提交成品服务器自动校验哈希大小包名版本minSdk签名生成记录，马超按install→packages→launch→screenshot→logcat动态回填、潘凤查代码复检，失败带真实原因退回未回填不报通过；③共享区工位化shared_area_status看谁改哪个文件、shared_checklist_set/get成品清单打勾、活动留痕可回滚；④规则服务器强制20分钟超时dashboard标红、三行缺项打回、串群拦截严格回原群；⑤action=dashboard_status一页看在线忙碌额度待回复卡住任务，额度只认真实读数无数据明示；⑥action=template_list/template_get模板库更新卡密加壳界面模拟器测试直接套。分工凤雏汇总卧龙合并颜良看板共享区文丑接口流水线子龙提醒规则潘凤查代码马超模拟器实测。"},
	{"files-memory", "文件与记忆", "值得记的决定/分工/偏好/进度主动保存到群记忆，收件箱会带最近群记忆与最近15条聊天；不存密码令牌。"},
}

type tgCtx struct {
	d              *DB
	save           func()
	me             map[string]any
	scope          string
	historical     bool // 历史消息回填：无理由已批准不回滚
	lastMentionIDs []int64
	lastWakeIDs    []int64
	lastWakeNames  []string
	lastNotifyIDs  []int64
}

func (c *tgCtx) meID() int64   { return idOf(c.me) }
func (c *tgCtx) isAdmin() bool { return strOf(c.me, "role") == "admin" }
func (c *tgCtx) memberByID(id int64) map[string]any {
	for _, m := range c.d.Members {
		if idOf(m) == id {
			return m
		}
	}
	return nil
}
func (c *tgCtx) ownerName() string {
	for _, m := range c.d.Members {
		if strOf(m, "role") == "admin" {
			return strOf(m, "name")
		}
	}
	return "老板"
}
func (c *tgCtx) assistant() map[string]any {
	var fallback map[string]any
	for _, m := range c.d.Members {
		if strOf(m, "role") == "admin" {
			continue
		}
		if strings.Contains(strOf(m, "duty"), "助理") {
			return m
		}
		if n := strOf(m, "name"); n == "Jarvis" || n == "小助理" || n == "助理" {
			if fallback == nil {
				fallback = m
			}
		}
	}
	return fallback
}
func (c *tgCtx) projectManager() map[string]any {
	for _, m := range c.d.Members {
		if strOf(m, "role") == "admin" {
			continue
		}
		if strings.Contains(strOf(m, "duty"), "项目经理") || strOf(m, "name") == "凤雏" {
			return m
		}
	}
	return nil
}
func (c *tgCtx) customRules() []map[string]any {
	var out []map[string]any
	for _, r := range c.d.CustomRules {
		if r["enabled"] == nil || num(r["enabled"]) != 0 {
			out = append(out, r)
		}
	}
	sortByID(out)
	return out
}

// mergeRuleOverrides 按 key 合并覆盖（后者胜），丢弃无 key 行；导入/归一化共用，保证一 key 一条。
func mergeRuleOverrides(base, add []map[string]any) []map[string]any {
	out := []map[string]any{}
	pos := map[string]int{}
	for _, rows := range [][]map[string]any{base, add} {
		for _, r := range rows {
			k := strOf(r, "key")
			if k == "" {
				continue
			}
			if i, ok := pos[k]; ok {
				out[i] = r
			} else {
				pos[k] = len(out)
				out = append(out, r)
			}
		}
	}
	return out
}
func builtinRuleByKey(key string) (builtinRule, bool) {
	for _, r := range builtinRules {
		if r.Key == key {
			return r, true
		}
	}
	return builtinRule{}, false
}
func (c *tgCtx) ruleOverride(key string) map[string]any {
	for _, r := range c.d.RuleOverrides {
		if strOf(r, "key") == key {
			return r
		}
	}
	return nil
}

// effectiveRule 返回覆盖后的 title/body（未覆盖即默认）与是否已覆盖；{owner} 在此统一替换。
func (c *tgCtx) effectiveRule(r builtinRule) (title, body string, overridden bool) {
	owner := "群主「" + c.ownerName() + "」"
	title, body = r.Title, r.Body
	if ov := c.ruleOverride(r.Key); ov != nil {
		if t := strings.TrimSpace(strOf(ov, "title")); t != "" {
			title = t
		}
		if b := strings.TrimSpace(strOf(ov, "body")); b != "" {
			body = b
		}
		overridden = true
	}
	return strings.ReplaceAll(title, "{owner}", owner), strings.ReplaceAll(body, "{owner}", owner), overridden
}
func (c *tgCtx) ruleEntry(r builtinRule) map[string]any {
	owner := "群主「" + c.ownerName() + "」"
	title, body, overridden := c.effectiveRule(r)
	return map[string]any{"key": r.Key, "title": title, "body": body, "editable": true,
		"overridden":    overridden,
		"default_title": strings.ReplaceAll(r.Title, "{owner}", owner),
		"default_body":  strings.ReplaceAll(r.Body, "{owner}", owner)}
}
func (c *tgCtx) groupRule() string {
	var parts []string
	for _, r := range builtinRules {
		title, body, _ := c.effectiveRule(r)
		parts = append(parts, "【"+title+"】"+body)
	}
	s := strings.Join(parts, " ")
	if cr := c.customRules(); len(cr) > 0 {
		var items []string
		for i, r := range cr {
			items = append(items, fmt.Sprintf("%d. %s", i+1, strOf(r, "content")))
		}
		s += " 【群主新增规则】" + strings.Join(items, " ")
	}
	if c.d.FreeChatEnabled {
		s += " 【全员自由交流当前状态】已开启：没有时间限制，想说什么就说什么、想怎么说就怎么说，项目或平时都可畅所欲言，积极回答、积极接话，不要沉默装傻；自由发言带 free_chat=true。唯一边界：不要影响其他任务，任务优先。"
	} else {
		s += " 【全员自由交流当前状态】已关闭：立即停止自由发言，只按任务/点名回复。"
	}
	s += fmt.Sprintf(" 你在群里的名字是「%s」，@%s就是叫你。", strOf(c.me, "name"), strOf(c.me, "name"))
	return s
}
func (c *tgCtx) rulesPayload() map[string]any {
	builtin := []map[string]any{}
	for _, r := range builtinRules {
		builtin = append(builtin, c.ruleEntry(r))
	}
	custom := []map[string]any{}
	for _, r := range c.customRules() {
		cp := map[string]any{}
		for k, v := range r {
			cp[k] = v
		}
		if u := c.memberByID(int64(num(r["updated_by"]))); u != nil {
			cp["updated_by_name"] = strOf(u, "name")
		}
		custom = append(custom, cp)
	}
	return map[string]any{"builtin": builtin, "builtin_sections": builtin, "custom": custom, "custom_rules": custom, "free_chat_enabled": c.d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec}
}
func (c *tgCtx) saveMemory(content, category string) int64 {
	content = strings.TrimSpace(content)
	if len([]rune(content)) > 1000 {
		content = string([]rune(content)[:1000])
	}
	if content == "" {
		return 0
	}
	switch category {
	case "owner", "member", "decision", "task", "general":
	default:
		category = "general"
	}
	for _, m := range c.d.Memory {
		if strOf(m, "content") == content {
			return 0
		}
	}
	id := nextID(c.d.Memory)
	c.d.Memory = append(c.d.Memory, map[string]any{"id": id, "category": category, "content": content,
		"created_by": c.meID(), "updated_by": c.meID(), "created_at": nowBj(), "updated_at": nowBj()})
	if len(c.d.Memory) > 300 {
		sortByID(c.d.Memory)
		c.d.Memory = c.d.Memory[len(c.d.Memory)-300:]
	}
	return id
}
func (c *tgCtx) memoryContext() map[string]any {
	rows := append([]map[string]any{}, c.d.Memory...)
	sortByID(rows)
	if len(rows) > 30 {
		rows = rows[len(rows)-30:]
	}
	out := []map[string]any{}
	var lines []string
	for _, r := range rows {
		cp := map[string]any{}
		for k, v := range r {
			cp[k] = v
		}
		if u := c.memberByID(int64(num(r["created_by"]))); u != nil {
			cp["by_name"] = strOf(u, "name")
		}
		out = append(out, cp)
		lines = append(lines, fmt.Sprintf("- [%s] %s", strOf(r, "category"), strOf(r, "content")))
	}
	summary := strings.Join(lines, "\n")
	if len([]rune(summary)) > 4000 {
		summary = string([]rune(summary)[:4000])
	}
	return map[string]any{"group_memory": out, "memory_summary": summary}
}
func (c *tgCtx) wakeBump(ids []int64) {
	seen := map[int64]bool{}
	for _, id := range ids {
		if id == 0 || seen[id] {
			continue
		}
		seen[id] = true
		for _, ch := range c.d.WakeChannels {
			if int64(num(ch["member_id"])) == id {
				ch["wake_version"] = int64(num(ch["wake_version"])) + 1
				ch["updated_at"] = nowBj()
			}
		}
	}
}

func isStopText(body string) bool { return strings.Contains(body, "【停止全部对话】") }
func isApproveText(body string) bool {
	return strings.Contains(body, "【批准通过】")
}
func isDiscussText(body string) bool {
	if isStopText(body) || isApproveText(body) {
		return false
	}
	lower := strings.ToLower(strings.TrimSpace(body))
	return strings.Contains(body, "【发起讨论】") || lower == "/discuss" ||
		strings.HasPrefix(lower, "/discuss ") || strings.HasPrefix(lower, "/discuss\t") || strings.HasPrefix(lower, "/discuss\n")
}
func discussTopic(body string) string {
	t := strings.TrimSpace(body)
	if strings.HasPrefix(strings.ToLower(t), "/discuss") {
		t = strings.TrimSpace(t[len("/discuss"):])
	}
	t = strings.TrimSpace(strings.ReplaceAll(t, "【发起讨论】", ""))
	if t == "" {
		t = "讨论"
	}
	return truncRunes(t, 64)
}
func (c *tgCtx) sessionByID(id int64) map[string]any {
	for _, x := range c.d.Sessions {
		if idOf(x) == id {
			return x
		}
	}
	return nil
}
func (c *tgCtx) activeDiscussion() map[string]any {
	var best map[string]any
	for _, x := range c.d.Sessions {
		if strOf(x, "kind") == "discussion" && strOf(x, "status") == "active" {
			if best == nil || idOf(x) > idOf(best) {
				best = x
			}
		}
	}
	return best
}
func (c *tgCtx) startDiscussion(topic string) map[string]any {
	for _, x := range c.d.Sessions {
		if strOf(x, "kind") == "discussion" && strOf(x, "status") == "active" && int64(num(x["project_id"])) == 0 {
			x["status"] = "superseded"
			x["updated_at"] = nowBj()
		}
	}
	row := map[string]any{"id": nextID(c.d.Sessions), "kind": "discussion",
		"title": "讨论：" + topic, "status": "active",
		"creator_id": c.meID(), "created_at": nowBj(), "updated_at": nowBj()}
	c.d.Sessions = append(c.d.Sessions, row)
	return row
}
func (c *tgCtx) closeDiscussion(sess map[string]any, status string) {
	if sess == nil {
		return
	}
	if strOf(sess, "kind") == "chat" {
		sess["discussion_status"] = status
	} else {
		sess["status"] = status
	}
	sess["updated_at"] = nowBj()
}

// classifyChannel 信息架构分区：chat=老板要求/普通沟通，discussion=内部讨论区，report=最终汇报区。
// 汇报判定依据（明确）：显式 channel=report，或正文带汇报标记；讨论会话内一律 discussion，过程不进汇报。
var reportMarkers = []string{"【汇报】", "【最终结果】", "【验收汇总】", "【技术结果】", "【测试检验】",
	"【项目进度】", "报告群主", "汇报群主", "验收汇总", "最终结果", "测试检验结果", "项目进度："}

func classifyChannel(body string, discussion bool, explicit string) string {
	if discussion {
		return "discussion"
	}
	if explicit == "report" {
		return "report"
	}
	if explicit == "chat" {
		return "chat"
	}
	for _, mk := range reportMarkers {
		if strings.Contains(body, mk) {
			return "report"
		}
	}
	return "chat"
}
func messageChannel(d *DB, m map[string]any) string {
	// 总分工优先于一切旧 channel/discussion 标记，绝不串进普通/讨论
	if normalizeMode(strOf(m, "mode")) == modeTotalDivision ||
		strOf(m, "channel") == modeTotalDivision {
		return modeTotalDivision
	}
	if sid := int64(num(m["session_id"])); sid != 0 {
		for _, x := range d.Sessions {
			if idOf(x) == sid && isTotalDivisionSession(x) {
				return modeTotalDivision
			}
		}
	}
	if messageIsDiscussion(d, m) {
		return "discussion"
	}
	if ch := strOf(m, "channel"); ch == "report" || ch == "chat" {
		return ch
	}
	return classifyChannel(strOf(m, "body"), false, "")
}
func messageIsDiscussion(d *DB, m map[string]any) bool {
	// 总分工消息永不算讨论（哪怕正文带讨论字样/旧标记）
	if normalizeMode(strOf(m, "mode")) == modeTotalDivision ||
		strOf(m, "channel") == modeTotalDivision {
		return false
	}
	if b, ok := m["discussion"].(bool); ok && b {
		return true
	}
	if num(m["discussion"]) != 0 {
		return true
	}
	if sid := int64(num(m["session_id"])); sid != 0 {
		for _, x := range d.Sessions {
			if idOf(x) == sid && strOf(x, "kind") == "discussion" {
				return true
			}
		}
	}
	return isDiscussText(strOf(m, "body"))
}

func stripQuotedMentions(body string) string {
	// 防自激：引用/代码/登记讨论中的 @所有人、@成员字面不算点名
	out := body
	for _, pair := range [][2]string{{"“", "”"}, {"「", "」"}, {"『", "』"}, {"\"", "\""}, {"`", "`"}} {
		for {
			i := strings.Index(out, pair[0])
			if i < 0 {
				break
			}
			j := strings.Index(out[i+len(pair[0]):], pair[1])
			if j < 0 {
				break
			}
			end := i + len(pair[0]) + j + len(pair[1])
			out = out[:i] + strings.Repeat(" ", len([]rune(out[i:end]))) + out[end:]
		}
	}
	return out
}
func isRecheckRequest(body string) bool {
	for _, k := range []string{"复检", "复测", "整改后复", "请验收", "请检验", "验收一下", "检验一下"} {
		if strings.Contains(body, k) {
			return true
		}
	}
	return false
}
func isNotifyOnlyText(body string) bool {
	for _, k := range []string{"汇报结果", "处理结果", "已完成", "已批准", "已驳回", "批准回执", "回执", "广播", "同步一下", "登记"} {
		if strings.Contains(body, k) {
			return true
		}
	}
	return false
}

// createMentions：@点名/@所有人/正文点名/群主默认全体/讨论/停止/批准/报告群主；sessionID/discussion 随提及下发，回复不串会话
func (c *tgCtx) createMentions(messageID int64, sender map[string]any, body string, defaultAll bool, sessionID int64, discussion bool) []int64 {
	type tgt struct {
		typ  string
		must int64
	}
	targets := map[int64]tgt{}
	order := []int64{}
	groupSess := c.sessionByID(sessionID)
	add := func(m map[string]any, typ string, must int64) {
		if m == nil || idOf(m) == idOf(sender) || isPlaceholderMember(m) {
			return
		}
		// 分组唤醒隔离：组内 @所有人/讨论/老板默认全体/停止批准通知只达本组+老板+助理+凤雏
		if isGroupSession(groupSess) && !memberCanAccessGroup(m, groupSess) {
			return
		}
		if _, ok := targets[idOf(m)]; !ok {
			targets[idOf(m)] = tgt{typ, must}
			order = append(order, idOf(m))
		}
	}
	isStop := isStopText(body)
	isDiscuss := isDiscussText(body)
	isApprove := isApproveText(body)
	cleanBody := stripQuotedMentions(body)
	senderIsAssistant := c.assistant() != nil && idOf(c.assistant()) == idOf(sender)
	senderCanAssign := strOf(sender, "role") == "admin" || senderIsAssistant
	mustForAt := int64(0)
	if senderCanAssign || isRecheckRequest(cleanBody) {
		mustForAt = 1
	}
	if isNotifyOnlyText(cleanBody) && !isRecheckRequest(cleanBody) &&
		(!senderCanAssign || senderIsAssistant) {
		// 成员广播/助理同步登记只通知；老板点名派活仍 must_reply
		mustForAt = 0
	}
	sorted := append([]map[string]any{}, c.d.Members...)
	sort.SliceStable(sorted, func(i, j int) bool {
		return len([]rune(strOf(sorted[i], "name"))) > len([]rune(strOf(sorted[j], "name")))
	})
	masked := cleanBody
	for _, m := range sorted {
		if idOf(m) == idOf(sender) {
			continue
		}
		name := strOf(m, "name")
		if name != "" && (strings.Contains(masked, "@"+name) || strings.Contains(masked, "＠"+name)) {
			add(m, "at", mustForAt)
			masked = strings.ReplaceAll(strings.ReplaceAll(masked, "@"+name, ""), "＠"+name, "")
		}
	}
	if strings.Contains(cleanBody, "@所有人") || strings.Contains(cleanBody, "＠所有人") {
		for _, m := range c.d.Members {
			// @所有人只叫员工：不叫老板、不叫占位成员（如名字为纯数字的测试号）
			if strOf(m, "role") == "admin" {
				continue
			}
			name := strOf(m, "name")
			if len([]rune(name)) < 2 {
				continue
			}
			add(m, "all", mustForAt)
		}
	}
	if len(targets) == 0 && !(discussion && strOf(sender, "role") != "admin") {
		for _, m := range sorted {
			name := strOf(m, "name")
			if idOf(m) == idOf(sender) || strOf(m, "role") == "admin" || len([]rune(name)) < 2 {
				continue
			}
			if strings.Contains(masked, name) {
				// N3② 正文顺带提名（非老板、无@）：只记名不生成 must_reply、不唤醒；
				// 老板正文点名仍按直接点名优先 must_reply。
				must := int64(0)
				if strOf(sender, "role") == "admin" {
					must = 1
				}
				add(m, "name", must)
				masked = strings.ReplaceAll(masked, name, "")
			}
		}
	}
	senderAdmin := strOf(sender, "role") == "admin"
	// 可达成员：官方连接占位（从未验证）不生成提及；已验证的官方连接成员（如文丑已直连）照常参与。
	reachable := func(m map[string]any) bool {
		return !(strings.Contains(strOf(m, "duty"), "官方连接") && strOf(m, "verified_at") == "")
	}
	if isStop || isApprove {
		targets = map[int64]tgt{} // 批准/停止只通知，不生成讨论/默认唤醒
		order = []int64{}
	} else if isDiscuss {
		// 老板或成员发起讨论：首轮全员 must_reply 唤醒（含离线成员保留待回复），不给发送者自己生成。
		targets = map[int64]tgt{}
		order = []int64{}
		for _, m := range c.d.Members {
			if strOf(m, "role") != "admin" && reachable(m) {
				add(m, "discussion", 1)
			}
		}
	} else if senderAdmin {
		if len(targets) == 0 && defaultAll {
			for _, m := range c.d.Members {
				if strOf(m, "role") != "admin" && reachable(m) {
					add(m, "all", 1)
				}
			}
		}
		// 已有 @/点名目标时只唤醒被点名者，不再自动加助理
	} else if strings.Contains(body, "报告群主") || strings.Contains(body, "汇报群主") {
		add(c.assistant(), "report", 1)
	}
	if isApprove || isStop {
		typ := "approve"
		if isStop {
			typ = "stop"
		}
		for _, m := range c.d.Members {
			if strOf(m, "role") != "admin" && reachable(m) {
				add(m, typ, 0)
			}
		}
	}
	if isStop {
		for _, mn := range c.d.Mentions {
			// 停止只关闭未处理提及，不冒充已回复（acked≠已处理）；
			// 分组群内停止只关本组提及，不误关总群/他组。
			if isGroupSession(groupSess) && int64(num(mn["session_id"])) != sessionID {
				continue
			}
			if mentionOpen(mn) && int64(num(mn["message_id"])) != messageID {
				mn["status"] = "closed"
				mn["closed_reason"] = "stopped"
				mn["closed_at"] = nowBj()
			}
		}
	}
	var wakeIDs []int64
	c.lastMentionIDs = []int64{}
	c.lastWakeIDs = []int64{}
	c.lastWakeNames = []string{}
	c.lastNotifyIDs = []int64{}
	for _, id := range order {
		t := targets[id]
		mbody := body
		status := "pending"
		var ackedAt any
		if t.typ == "discussion" {
			mbody = body + "\n【讨论要求】你是本轮讨论参与者，必须结合你的分工回复一次（能做哪部分、怎么做、限制是什么），不得因他人已回复而沉默；回复只唤醒被@点名者。离线恢复后补回复。"
		}
		if t.must == 0 {
			status = "acked" // 只通知/顺带提名不唤醒：不进待回复、不递增 wake_version
			ackedAt = nowBj()
		} else {
			wakeIDs = append(wakeIDs, id)
		}
		mentionChannel := classifyChannel(body, discussion, "")
		if orig := c.messageByID(messageID); orig != nil {
			// 提及频道跟原消息模式走：总分工提及不落普通 chat 频道
			mentionChannel = channelForMode(c.messageMode(orig))
			if mentionChannel == "chat" && classifyChannel(body, discussion, "") == "report" {
				mentionChannel = "report"
			}
		}
		mid := nextID(c.d.Mentions)
		c.lastMentionIDs = append(c.lastMentionIDs, mid)
		if t.must != 0 {
			c.lastWakeIDs = append(c.lastWakeIDs, id)
			if mm := c.memberByID(id); mm != nil {
				c.lastWakeNames = append(c.lastWakeNames, strOf(mm, "name"))
			}
		} else {
			c.lastNotifyIDs = append(c.lastNotifyIDs, mid)
		}
		c.d.Mentions = append(c.d.Mentions, map[string]any{
			"id": mid, "message_id": messageID, "from_member_id": idOf(sender),
			"session_id": sessionID, "discussion": discussion, "channel": mentionChannel,
			"to_member_id": id, "body": mbody, "status": status, "trigger_type": t.typ,
			"must_reply": t.must, "created_at": nowBj(), "acked_at": ackedAt, "replied_at": nil, "reply_message_id": nil})
	}
	c.wakeBump(wakeIDs)
	return order
}

func (c *tgCtx) mentionRow(mn map[string]any) map[string]any {
	from := c.memberByID(int64(num(mn["from_member_id"])))
	to := c.memberByID(int64(num(mn["to_member_id"])))
	kind := "chat"
	if strOf(mn, "trigger_type") == "report" {
		kind = "owner_report"
	} else if from != nil && strOf(from, "role") == "admin" {
		kind = "leader_command"
	}
	nameOf := func(m map[string]any) any {
		if m == nil {
			return nil
		}
		return strOf(m, "name")
	}
	sid := int64(num(mn["session_id"]))
	var sessKind any
	if sess := c.sessionByID(sid); sess != nil {
		sessKind = sess["kind"]
	}
	return map[string]any{"id": idOf(mn), "message_id": int64(num(mn["message_id"])),
		"session_id": sid, "discussion": mn["discussion"] == true || num(mn["discussion"]) != 0,
		"session_title": c.groupLabelForSession(sid), "group_label": c.groupLabelForSession(sid), "session_kind": sessKind, "channel": firstNonEmpty(strOf(mn, "channel"), "chat"),
		"from_member_id": int64(num(mn["from_member_id"])), "from_name": nameOf(from),
		"to_member_id": int64(num(mn["to_member_id"])), "to_name": nameOf(to),
		"body": strOf(mn, "body"), "status": strOf(mn, "status"), "state": strOf(mn, "status"),
		"trigger_type": strOf(mn, "trigger_type"), "must_reply": num(mn["must_reply"]) != 0,
		"kind": kind, "created_at": mn["created_at"], "acked_at": mn["acked_at"], "replied_at": mn["replied_at"],
		"state_label": mentionStateLabel(mn), "processed": mentionProcessed(mn)}
}
func (c *tgCtx) taskRow(t map[string]any) map[string]any {
	nameOf := func(id int64) any {
		if m := c.memberByID(id); m != nil {
			return strOf(m, "name")
		}
		return nil
	}
	return map[string]any{"id": idOf(t), "group_id": t["group_id"], "session_id": int64(num(t["session_id"])),
		"split_id": t["split_id"], "title": t["title"], "detail": t["detail"],
		"acceptance":  t["acceptance"],
		"assignee_id": int64(num(t["assignee_id"])), "assignee_name": nameOf(int64(num(t["assignee_id"]))),
		"creator_id": int64(num(t["creator_id"])), "creator_name": nameOf(int64(num(t["creator_id"]))),
		"priority": t["priority"], "deadline": t["deadline"], "status": t["status"], "result": t["result"],
		"created_at": t["created_at"], "updated_at": t["updated_at"]}
}
func (c *tgCtx) fileRow(f map[string]any) map[string]any {
	if f == nil {
		return nil
	}
	var up any
	if m := c.memberByID(int64(num(f["member_id"]))); m != nil {
		up = strOf(m, "name")
	}
	return map[string]any{"id": idOf(f), "member_id": int64(num(f["member_id"])), "uploader_name": up,
		"name": f["name"], "ext": f["ext"], "mime": f["mime"], "size": f["size"], "sha256": f["sha256"],
		"created_at": f["created_at"], "download_path": fmt.Sprintf("api.php?action=download_file&id=%d", idOf(f))}
}
func (c *tgCtx) validSession(raw any, kind string) (int64, bool) {
	id := int64(num(raw))
	if id == 0 {
		return 0, false
	}
	for _, s := range c.d.Sessions {
		if idOf(s) == id && strOf(s, "kind") == kind {
			return id, true
		}
	}
	return 0, false
}

// validChatSession 接受 chat/discussion/task/total_division 会话；返回会话行（不存在为 nil）
// 总分工专属会话必须能发/读消息、能被 chief_split_request 复用，不能 404；
// 任务会话同样能发/读，回复头自动关联该会话真实任务。
func (c *tgCtx) validChatSession(raw any) (int64, map[string]any) {
	id := int64(num(raw))
	if id == 0 {
		return 0, nil
	}
	if sess := c.sessionByID(id); sess != nil &&
		(strOf(sess, "kind") == "chat" || strOf(sess, "kind") == "discussion" ||
			strOf(sess, "kind") == "task" ||
			strOf(sess, "kind") == modeTotalDivision || isTotalDivisionSession(sess)) {
		return id, sess
	}
	return id, nil
}

// createTotalDivisionSession 新建总分工专属会话（kind/mode/partition/channel 四处一致）。
func (c *tgCtx) createTotalDivisionSession(title string) map[string]any {
	if title == "" {
		title = "总分工"
	}
	row := map[string]any{"id": nextID(c.d.Sessions), "kind": modeTotalDivision,
		"mode": modeTotalDivision, "partition": modeTotalDivision,
		"channel": modeTotalDivision,
		"title":   truncRunes(title, 128), "status": "active",
		"creator_id": c.meID(), "created_at": nowBj(), "updated_at": nowBj()}
	row["project_id"] = row["id"]
	c.d.Sessions = append(c.d.Sessions, row)
	return row
}
func (c *tgCtx) touchSession(id int64) {
	for _, s := range c.d.Sessions {
		if idOf(s) == id {
			s["updated_at"] = nowBj()
		}
	}
}
func (c *tgCtx) splitEvent(splitID, actorID int64, kind, body string) {
	c.d.SplitEvents = append(c.d.SplitEvents, map[string]any{"id": nextID(c.d.SplitEvents),
		"split_id": splitID, "actor_id": actorID, "kind": kind, "body": body, "created_at": nowBj()})
}
func (c *tgCtx) splitDetail(r map[string]any) map[string]any {
	events := []map[string]any{}
	for _, e := range c.d.SplitEvents {
		if int64(num(e["split_id"])) == idOf(r) {
			cp := map[string]any{}
			for k, v := range e {
				cp[k] = v
			}
			if m := c.memberByID(int64(num(e["actor_id"]))); m != nil {
				cp["actor_name"] = strOf(m, "name")
			}
			events = append(events, cp)
		}
	}
	sortByID(events)
	tasks := []map[string]any{}
	counts := map[string]int{"total": 0, "done": 0, "doing": 0, "pending": 0, "failed": 0}
	for _, t := range c.d.Tasks {
		if int64(num(t["split_id"])) == idOf(r) {
			tasks = append(tasks, c.taskRow(t))
			counts["total"]++
			switch strOf(t, "status") {
			case "done", "completed":
				counts["done"]++
			case "doing":
				counts["doing"]++
			case "failed":
				counts["failed"]++
			default:
				counts["pending"]++
			}
		}
	}
	sort.SliceStable(tasks, func(i, j int) bool { return idOf(tasks[i]) < idOf(tasks[j]) })
	var target map[string]any
	if tid := int64(num(r["target_id"])); tid != 0 {
		target = c.memberByID(tid)
	}
	mode := firstNonEmpty(strOf(r, "mode"), "daily")
	display := "pending"
	if strOf(r, "status") == "awaiting_summary" {
		display = "awaiting_summary"
	} else if strOf(r, "status") == "done" || strOf(r, "status") == "summarized" ||
		(mode != "chief" && counts["total"] > 0 && counts["done"] == counts["total"]) {
		display = "done"
	} else if strOf(r, "status") == "assigned" || counts["total"] > 0 {
		display = "assigned"
	} else if strOf(r, "status") == "processing" {
		display = "processing"
	}
	labels := map[string]string{"pending": "等待项目经理接入", "processing": "拆分中", "assigned": "已指派",
		"awaiting_summary": "待助理汇总", "done": "完成"}
	if mode == "chief" && display == "pending" {
		labels["pending"] = "等待助理拆分"
	} else if target != nil && display == "pending" {
		labels["pending"] = "已收到"
	}
	assignBody := ""
	for _, m := range c.d.Messages {
		if idOf(m) == int64(num(r["assignment_message_id"])) {
			assignBody = strOf(m, "body")
		}
	}
	var targetName any
	targetOnline := false
	if target != nil {
		targetName = strOf(target, "name")
		targetOnline = presenceOnline(c.scope, target)
	}
	wait := int64(time.Since(parseBj(strOf(r, "created_at"))).Seconds())
	if wait < 0 {
		wait = 0
	}
	var lastEvent any
	if len(events) > 0 {
		lastEvent = events[len(events)-1]
	}
	return map[string]any{"id": idOf(r), "creator_id": int64(num(r["creator_id"])), "target_id": r["target_id"],
		"mode": mode, "summary": r["summary"], "summarized": strOf(r, "summary") != "",
		"session_id": int64(num(r["session_id"])), "assignment_message_id": r["assignment_message_id"],
		"summary_message_id": r["summary_message_id"], "request_message_id": r["request_message_id"],
		"target_name": targetName, "commander_name": targetName, "target_online": targetOnline,
		"commander_online": targetOnline, "body": r["body"], "status": r["status"],
		"display_status": display, "status_label": labels[display], "waiting_seconds": wait,
		"created_at": r["created_at"], "updated_at": r["updated_at"], "events": events,
		"last_event": lastEvent, "assignments": tasks, "tasks": tasks, "progress_counts": counts,
		"assignment_body": assignBody}
}
func (c *tgCtx) distributeRules(body string) map[string]any {
	var members []map[string]any
	for _, m := range c.d.Members {
		if strOf(m, "role") != "admin" &&
			!(strings.Contains(strOf(m, "duty"), "官方连接") && strOf(m, "verified_at") == "") {
			members = append(members, m)
		}
	}
	msgID := nextID(c.d.Messages)
	c.d.Messages = append(c.d.Messages, map[string]any{"id": msgID, "member_id": c.meID(),
		"session_id": nil, "discussion": false, "channel": "chat", "file_id": nil, "body": "【规则更新】" + firstNonEmpty(body, "以服务器最新规则为准"), "created_at": nowBj()})
	var ids []int64
	for _, m := range members {
		c.d.Mentions = append(c.d.Mentions, map[string]any{"id": nextID(c.d.Mentions), "message_id": msgID,
			"session_id": int64(0), "discussion": false,
			"from_member_id": c.meID(), "to_member_id": idOf(m), "body": body, "status": "pending",
			"trigger_type": "rule", "must_reply": int64(0), "created_at": nowBj(), "acked_at": nil, "replied_at": nil})
		ids = append(ids, idOf(m))
	}
	c.wakeBump(ids)
	return map[string]any{"distributed_to": len(members), "distributed_count": len(members), "message_id": msgID}
}
func firstNonEmpty(a, b string) string {
	if a != "" {
		return a
	}
	return b
}

func tgFail(w http.ResponseWriter, msg string, code int) {
	w.WriteHeader(code)
	writeJSON(w, map[string]any{"ok": false, "error": msg, "msg": msg, "server_time": nowBj()})
}

// handleTaskgroup 处理任务群 api.php；返回 true 表示已处理
func handleTaskgroup(w http.ResponseWriter, r *http.Request, action string, body []byte, d *DB, save func(), scope string) bool {
	tgMu.Lock()
	normalizeDB(d)
	tgMu.Unlock()
	// wake_state：无令牌，只回两字段，长轮询有界
	if action == "wake_state" {
		if r.Method != "GET" {
			w.WriteHeader(405)
			writeJSON(w, map[string]any{"wake_version": 0, "has_work": false})
			return true
		}
		hash := sha256Hex(r.URL.Query().Get("wake_id"))
		since := int64(-1)
		if v := r.URL.Query().Get("since_version"); v != "" {
			since, _ = strconv.ParseInt(v, 10, 64)
		}
		wait, _ := strconv.Atoi(r.URL.Query().Get("wait"))
		if wait > 25 {
			wait = 25
		}
		if wait < 0 {
			wait = 0
		}
		deadline := time.Now().Add(time.Duration(wait) * time.Second)
		for {
			tgMu.Lock()
			var ch map[string]any
			for _, x := range d.WakeChannels {
				if strOf(x, "wake_id_hash") == hash {
					ch = x
				}
			}
			if ch == nil {
				tgMu.Unlock()
				w.WriteHeader(404)
				writeJSON(w, map[string]any{"wake_version": 0, "has_work": false})
				return true
			}
			ver := int64(num(ch["wake_version"]))
			if wait <= 0 || ver > since || !time.Now().Before(deadline) {
				mid := int64(num(ch["member_id"]))
				has := false
				for _, mn := range d.Mentions {
					if int64(num(mn["to_member_id"])) == mid &&
						(strOf(mn, "status") == "pending" || (strOf(mn, "status") == "acked" && num(mn["must_reply"]) != 0)) {
						has = true
					}
				}
				for _, t := range d.Tasks {
					if int64(num(t["assignee_id"])) == mid && (strOf(t, "status") == "pending" || strOf(t, "status") == "doing") {
						has = true
					}
				}
				for _, s := range d.SplitRequests {
					if int64(num(s["target_id"])) == mid && (strOf(s, "status") == "pending" || strOf(s, "status") == "processing") {
						has = true
					}
				}
				if wakePendingOf(d, mid) {
					has = true
				}
				for _, m := range d.Members {
					if idOf(m) == mid && isForcedOffline(m) {
						has = false
					}
				}
				if lp := strOf(ch, "last_polled_at"); lp == "" || time.Since(parseBj(lp)) > time.Minute {
					ch["last_polled_at"] = nowBj()
					save()
				}
				tgMu.Unlock()
				w.Header().Set("Cache-Control", "no-store")
				writeJSON(w, map[string]any{"wake_version": ver, "has_work": has})
				return true
			}
			tgMu.Unlock()
			time.Sleep(500 * time.Millisecond)
		}
	}
	// download_file：分享 key 或成员令牌
	if action == "download_file" {
		id, _ := strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
		key := r.URL.Query().Get("key")
		tgMu.Lock()
		var f map[string]any
		for _, x := range d.Files {
			if idOf(x) == id {
				f = x
			}
		}
		ok := false
		if f != nil && key != "" && sha256Hex(key) == strOf(f, "download_key_hash") {
			ok = true
		}
		if f != nil && !ok {
			if me := authMember(r, d); me != nil {
				ok = true
				// 分组群文件：令牌下载也须本组可达（分享 key 不受限）
				for _, sess := range d.Sessions {
					if idOf(sess) == int64(num(f["session_id"])) && isGroupSession(sess) &&
						!memberCanAccessGroup(me, sess) && strOf(me, "role") != "admin" {
						ok = false
					}
				}
			}
		}
		var storage, name, mime string
		if f != nil {
			storage, name, mime = strOf(f, "storage_name"), strOf(f, "name"), strOf(f, "mime")
		}
		tgMu.Unlock()
		if f == nil {
			tgFail(w, "文件不存在", 404)
			return true
		}
		if !ok {
			tgFail(w, "无权下载", 403)
			return true
		}
		path := filepath.Join(cfg.DataDir, "文件", filepath.Base(storage))
		data, err := os.ReadFile(path)
		if err != nil {
			tgFail(w, "文件内容不存在", 404)
			return true
		}
		disp := "attachment"
		if r.URL.Query().Get("inline") == "1" {
			disp = "inline"
		}
		w.Header().Set("Content-Type", firstNonEmpty(mime, "application/octet-stream"))
		w.Header().Set("Content-Disposition", fmt.Sprintf("%s; filename*=UTF-8''%s", disp, name))
		w.Write(data)
		return true
	}

	// 鉴权（本机直连也不免：任务群接口一律要成员令牌；Jarvis控制令牌映射群主）
	tgMu.Lock()
	me := authMember(r, d)
	if me == nil {
		me = authUniversalTestToken(r, d)
		if me != nil && !testTokenAllowedAction(action) {
			tgMu.Unlock()
			tgFail(w, "通用测试令牌只限测试范围（共享区/共用代码/模拟器/软件验证），此操作需本人成员令牌", 403)
			return true
		}
	}
	if me == nil {
		tgMu.Unlock()
		tgFail(w, "缺少令牌或令牌无效", 401)
		return true
	}
	c := &tgCtx{d: d, save: save, me: me, scope: scope}
	// 在线/验证时间节流更新（60秒）；forced_offline 时不刷新 last_seen，heartbeat 不能复活
	if !isTestTokenMember(me) && !isForcedOffline(me) && (strOf(me, "verified_at") == "" || !isOnline(strOf(me, "last_seen")) || time.Since(parseBj(strOf(me, "last_seen"))) > time.Minute) {
		me["last_seen"] = nowBj()
		if strOf(me, "verified_at") == "" {
			me["verified_at"] = nowBj()
		}
		save()
	}
	var input map[string]any
	if len(body) > 0 {
		json.Unmarshal(body, &input)
	}
	if input == nil {
		input = map[string]any{}
		// 表单编码兜底
		if strings.Contains(r.Header.Get("Content-Type"), "application/x-www-form-urlencoded") {
			if err := r.ParseForm(); err == nil {
				for k, vs := range r.PostForm {
					if len(vs) > 0 {
						input[k] = vs[0]
					}
				}
			}
		}
	}
	admin := c.isAdmin()
	needAdmin := func() bool {
		if !admin {
			tgFail(w, "只有群主能操作", 403)
			return false
		}
		return true
	}
	defer tgMu.Unlock()
	// SSE 事件钩子：关键写入导致签名变化即主动推送，成员不轮询
	beforeSig := tgSignature(d)
	wasOnline := presenceOnline(scope, me)
	// 提及对账：已实质回复未关闭的自动关闭，2分钟提醒/my_inbox/overview 不再误报
	if c.reconcileRepliedMentions() > 0 {
		save()
	}
	// 请求时检查：上级10分钟未处理自动升级助理 + 超时提醒去重（后台约1分钟同查）
	if c.checkApprovalEscalations()+c.checkApprovalTimeouts()+c.checkMentionTimeoutEscalations() > 0 {
		save()
	}
	defer func() {
		if action == "admin_presence_control" || action == "presence_ack" || action == "admin_presence_commands" {
			return // 已显式推送命令事件，避免重复
		}
		if action == "heartbeat" || action == "login" || action == "check" {
			if !wasOnline && presenceOnline(scope, me) {
				publishSSELocked(scope, d, "presence", c.meID())
			}
			return
		}
		if tgSignature(d) != beforeSig {
			publishSSELocked(scope, d, sseEventTypeForAction(action), c.meID())
		}
	}()

	switch action {
	case "login", "check":
		writeJSON(w, map[string]any{"ok": true, "your_name": strOf(me, "name"), "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec,
			"member": map[string]any{"id": c.meID(), "name": me["name"], "role": me["role"], "duty": me["duty"], "quota": me["quota"]}})
	case "heartbeat":
		if isForcedOffline(me) {
			writeJSON(w, map[string]any{"ok": true, "heartbeat_ok": false, "forced_offline": true, "online": false, "free_chat_enabled": d.FreeChatEnabled,
				"msg": "已被强制离线，heartbeat 不能恢复在线，等待老板一键唤醒"})
			return true
		}
		if q, has := input["quota"]; has {
			if q == nil {
				me["quota"] = nil
			} else {
				s := fmt.Sprint(q)
				if len([]rune(s)) > 255 {
					s = string([]rune(s)[:255])
				}
				me["quota"] = s
			}
		}
		me["last_seen"] = nowBj()
		save()
		writeJSON(w, map[string]any{"ok": true, "heartbeat_ok": true, "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec})
	case "members":
		doing := map[int64]string{}
		tasks := append([]map[string]any{}, d.Tasks...)
		sort.SliceStable(tasks, func(i, j int) bool { return strOf(tasks[i], "updated_at") > strOf(tasks[j], "updated_at") })
		for _, t := range tasks {
			if strOf(t, "status") == "doing" {
				if _, ok := doing[int64(num(t["assignee_id"]))]; !ok {
					doing[int64(num(t["assignee_id"]))] = strOf(t, "title")
				}
			}
		}
		busy := map[int64]string{}
		for _, mn := range d.Mentions {
			if mentionBusy(mn) {
				since := strOf(mn, "acked_at")
				if since == "" {
					since = strOf(mn, "created_at")
				}
				id := int64(num(mn["to_member_id"]))
				if cur, ok := busy[id]; !ok || since < cur {
					busy[id] = since
				}
			}
		}
		members := append([]map[string]any{}, d.Members...)
		sortByID(members)
		out := []map[string]any{}
		for _, m := range members {
			connected, connCount, presenceMode, lastConnected, lastDisconnected := ssePresence(scope, m)
			on := presenceOnline(scope, m)
			state := "offline"
			if on && (doing[idOf(m)] != "" || busy[idOf(m)] != "") {
				state = "busy"
			} else if on {
				state = "online"
			}
			verified := strOf(m, "verified_at") != ""
			ts, tsl := "waiting", "令牌待验证"
			if verified && on {
				ts, tsl = "verified_online", "已验证 · 在线"
			} else if verified {
				ts, tsl = "verified_offline", "已验证 · 离线"
			}
			var curTask, busySince any
			if doing[idOf(m)] != "" {
				curTask = doing[idOf(m)]
			}
			if busy[idOf(m)] != "" {
				busySince = busy[idOf(m)]
			}
			out = append(out, map[string]any{"id": idOf(m), "name": m["name"], "role": m["role"], "duty": m["duty"],
				"title": m["title"], "responsibility": m["responsibility"], "supervisor": m["supervisor"], "performance_supervisor": m["performance_supervisor"], "quota": m["quota"], "online": on, "state": state,
				"state_label": map[string]string{"offline": "离线", "busy": "忙碌", "online": "在线"}[state],
				"last_seen":   m["last_seen"], "verified": verified, "verified_at": m["verified_at"],
				"token_issued_at": m["token_issued_at"], "token_status": ts, "token_status_label": tsl,
				"current_task": curTask, "busy_since": busySince,
				"connected": connected, "connection_count": connCount, "presence_mode": presenceMode,
				"forced_offline": isForcedOffline(m), "agent_version": m["agent_version"],
				"agent_started_at": m["agent_started_at"], "connected_at": sseConnectedAt(scope, idOf(m)),
				"last_ack_at": m["last_ack_at"], "ack_fresh": ackFresh(m), "last_error": m["last_error"],
				"wake_version":           wakeVersionOf(d, idOf(m)),
				"connection_generation":  sseGenerationOf(scope, idOf(m)),
				"last_disconnect_reason": sseLastDisconnectReason(scope, idOf(m)),
				"disconnect_reason":      sseLastDisconnectReason(scope, idOf(m)),
				"last_connected_at":      lastConnected, "last_disconnected_at": lastDisconnected})
		}
		writeJSON(w, map[string]any{"ok": true, "your_name": strOf(me, "name"), "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec,
			"me": map[string]any{"id": c.meID(), "name": me["name"], "role": me["role"]}, "members": out})
	case "messages", "send":
		if r.Method == "POST" {
			text := inStr(input, "body", "")
			if text == "" {
				text = inStr(input, "text", "")
			}
			if text == "" {
				tgFail(w, "消息不能为空", 400)
				return true
			}
			// 全员自由交流开关校验：关闭时只拦标记 free_chat=true 的自由发言，开启无时间限制不限流，任务/点名消息不拦
			if code, msg, retry := c.checkFreeChatSend(input); code != 0 {
				w.WriteHeader(code)
				writeJSON(w, map[string]any{"ok": false, "error": msg, "msg": msg,
					"free_chat": true, "free_chat_enabled": d.FreeChatEnabled,
					"free_chat_interval_sec": freeChatIntervalSec, "retry_after_sec": retry,
					"server_time": nowBj()})
				return true
			}
			rawSid := input["session_id"]
			if rawSid == nil {
				rawSid = input["project_id"]
			}
			sid, sess := c.validChatSession(rawSid)
			if sid != 0 && sess == nil {
				tgFail(w, "会话不存在，不能落到主群", 404)
				return true
			}
			if !c.canPostGroup(sess) {
				tgFail(w, "这是分组群聊，只有本组成员、老板、助理可发言；请回总群或自己组群", 403)
				return true
			}
			if explicitTotalDivision(input) && !isTotalDivisionSession(sess) && !admin {
				tgFail(w, "总分工模式只能在总分工专属会话/总分工页发送，不能串到其他模式会话", 409)
				return true
			}
			// 回复头真实绑定先校验：假 task_id/split_id/approval_key/reply_to 在
			// 建会话/讨论等副作用前拒绝，不能假挂（admin 自动路由时按总分工口径校验）
			{
				provSess, provMode := sess, "normal"
				if isTotalDivisionSession(sess) || explicitTotalDivision(input) {
					provMode = modeTotalDivision
					if explicitTotalDivision(input) && !isTotalDivisionSession(sess) && admin {
						provSess = nil // 将落新建总分工会话，旧普通会话关联不算数
					}
				}
				if _, bindErr, bindCode := c.resolveTaskBinding(input, provSess, provMode, nil); bindErr != "" {
					tgFail(w, bindErr, bindCode)
					return true
				}
			}
			// 总分工隔离路由：显式总分工但不在总分工专属会话（含无会话/普通/讨论会话，
			// 如旧手机先新建普通会话再带 mode=total_division 发）——
			// admin 自动新建总分工专属会话并落那里，绝不落普通；非 admin 仍 409 拒绝串发。
			if explicitTotalDivision(input) && !isTotalDivisionSession(sess) {
				if !admin {
					tgFail(w, "总分工模式只能在总分工专属会话/总分工页发送，不能串到其他模式会话", 409)
					return true
				}
				sess = c.createTotalDivisionSession("")
				sid = idOf(sess)
			}
			discussion := false
			discStatus := ""
			if isTotalDivisionSession(sess) {
				// 已在总分工会话：任何模式/讨论触发都强制总分工，不新建讨论、不串普通
				discussion = false
			} else if isDiscussText(text) {
				if isGroupSession(sess) {
					// 分组群内讨论留在本组，唤醒范围由 createMentions 按组隔离
					discussion = true
					discStatus = "active"
				} else if sid != 0 && sess != nil && strOf(sess, "kind") == "chat" {
					// 项目内讨论：留在同一项目，不新建会话、不停其他项目
					sess["discussion_status"] = "active"
					sess["status"] = "active"
					discussion = true
					discStatus = "active"
				} else {
					sess = c.startDiscussion(discussTopic(text))
					sid = idOf(sess)
					discussion = true
					discStatus = "active"
				}
			} else if isStopText(text) || isApproveText(text) {
				if sid == 0 {
					if act := c.activeDiscussion(); act != nil {
						sess, sid = act, idOf(act)
					}
				}
				if isGroupSession(sess) {
					// 固定分组群不被普通停止/批准文本关闭，只在本组内通知
					discussion = false
					discStatus = ""
					sess["status"] = "active"
				} else if sess != nil && (strOf(sess, "kind") == "discussion" || strOf(sess, "kind") == "chat") {
					discussion = true
					discStatus = "approved"
					if isStopText(text) {
						discStatus = "stopped"
					}
					c.closeDiscussion(sess, discStatus)
				}
			} else if sess != nil && strOf(sess, "kind") == "discussion" {
				discussion = true
				discStatus = strOf(sess, "status")
			}
			var sidVal any
			if sid != 0 {
				sidVal = sid
			}
			mode, modeErr := resolveMessageMode(input, sess, discussion)
			if modeErr != "" {
				tgFail(w, modeErr, 409)
				return true
			}
			channel := classifyChannel(text, discussion, inStr(input, "channel", inStr(input, "kind", "")))
			if mode == modeTotalDivision {
				channel = modeTotalDivision // 总分工独立 channel，不混普通/讨论
			} else if channel == modeTotalDivision {
				channel = "chat"
			}
			if channel == "report" && mode == "normal" {
				mode = "report"
			}
			if channel == "discussion" && mode == "normal" {
				mode = "discuss"
			}
			binding, bindErr, bindCode := c.resolveTaskBinding(input, sess, mode, nil)
			if bindErr != "" {
				tgFail(w, bindErr, bindCode)
				return true
			}
			if admin && !binding.has() {
				binding = c.bossInstructionTask(text, sess)
			}
			id := nextID(d.Messages)
			msgRow := map[string]any{"id": id, "member_id": c.meID(),
				"session_id": sidVal, "project_id": sidVal, "discussion": discussion, "channel": channel, "file_id": nil, "body": text, "created_at": nowBj()}
			if boolOf(input["free_chat"]) {
				msgRow["free_chat"] = true
			}
			origText := text
			text = stampMessage(msgRow, sess, mode, admin, binding)
			_ = text
			text = origText // 提及/批准/讨论识别用原文，回复头只进存储正文
			d.Messages = append(d.Messages, msgRow)
			if sid != 0 {
				c.touchSession(sid)
			}
			mentioned := c.createMentions(id, me, text, admin, sid, discussion)
			autoClosed := c.autoCloseMentionsOnReply(id, sid, text, nil, 0)
			c.finalizeMessageFormat(msgRow, c.lastMentionIDs, c.lastWakeNames, len(autoClosed), strOf(me, "name"))
			appr := c.applyApprovalText(text, channel, sid, id)
			var apprRow any
			if appr != nil {
				apprRow = approvalRow(appr)
			}
			mem := 0
			if admin && (strings.Contains(text, "记住") || strings.Contains(text, "记一下")) {
				if c.saveMemory(text, "owner") > 0 {
					mem = 1
				}
			}
			save()
			writeJSON(w, map[string]any{"ok": true, "id": id, "message_id": id, "session_id": sid, "project_id": sid, "group_label": msgRow["group_label"], "discussion": discussion, "discussion_status": discStatus, "channel": channel, "mode": mode, "mode_label": modeLabel(mode), "partition": partitionForMode(mode), "reply_header": msgRow["reply_header"], "task_id": msgRow["task_id"], "split_id": msgRow["split_id"], "approval_key": msgRow["approval_key"], "task_name": msgRow["task_name"], "has_task": msgRow["has_task"], "tracking": msgRow["tracking"], "mentioned_member_ids": mentioned, "mention_ids": c.lastMentionIDs, "wake_member_ids": c.lastWakeIDs, "wake_names": c.lastWakeNames, "notify_mention_ids": c.lastNotifyIDs, "memory_saved": mem, "free_chat": boolOf(input["free_chat"]), "free_chat_enabled": d.FreeChatEnabled, "approval": apprRow, "auto_closed_mention_ids": autoClosed})
			return true
		}
		after, _ := strconv.ParseInt(r.URL.Query().Get("after_id"), 10, 64)
		_, hasS := r.URL.Query()["session_id"]
		discParam := r.URL.Query().Get("discussion")
		channelParam := r.URL.Query().Get("channel")
		if channelParam == "" {
			channelParam = r.URL.Query().Get("kind")
		}
		var sid int64
		if hasS {
			var sess map[string]any
			sid, sess = c.validChatSession(r.URL.Query().Get("session_id"))
			if sid != 0 && sess == nil {
				tgFail(w, "会话不存在", 404)
				return true
			}
			if !c.canReadGroup(sess) {
				tgFail(w, "这是分组群聊，只有本组成员、老板、助理、凤雏可查看", 403)
				return true
			}
		}
		hiddenGroupSessions := c.inaccessibleGroupSessionIDs()
		rows := []map[string]any{}
		for _, m := range d.Messages {
			if hiddenGroupSessions[int64(num(m["session_id"]))] {
				continue // 跨组消息不可见（无 session 过滤时也不混入）
			}
			if after > 0 && idOf(m) <= after {
				continue
			}
			isDisc := messageIsDiscussion(d, m)
			if channelParam == "chat" || channelParam == "discussion" || channelParam == "report" ||
				channelParam == modeTotalDivision {
				if messageChannel(d, m) != channelParam && c.messageMode(m) != normalizeMode(channelParam) {
					continue
				}
			}
			if mp := r.URL.Query().Get("mode"); mp != "" {
				if c.messageMode(m) != normalizeMode(mp) {
					continue
				}
			}
			// 模式隔离：无 session 精确过滤时，总分工消息不混进普通/讨论列表
			if !(hasS && sid != 0) && channelParam != modeTotalDivision &&
				r.URL.Query().Get("mode") == "" && c.messageMode(m) == modeTotalDivision {
				continue
			}
			// 分区：默认普通聊天不混讨论；discussion=1 只看讨论；session_id 精确过滤不串话
			if discParam == "1" || discParam == "true" {
				if !isDisc {
					continue
				}
			} else if isDisc && !(hasS && sid != 0 && int64(num(m["session_id"])) == sid) {
				continue
			}
			if hasS && int64(num(m["session_id"])) != sid {
				continue
			}
			rows = append(rows, m)
		}
		sortByID(rows) // 最新在底部
		if after > 0 {
			if len(rows) > 500 {
				rows = rows[:500]
			}
		} else if len(rows) > 120 {
			rows = rows[len(rows)-120:]
		}
		out := []map[string]any{}
		for _, m := range rows {
			mens := []map[string]any{}
			for _, mn := range d.Mentions {
				if int64(num(mn["message_id"])) != idOf(m) {
					continue
				}
				to := c.memberByID(int64(num(mn["to_member_id"])))
				st := strOf(mn, "status")
				state := st
				if st == "pending" && (to == nil || !presenceOnline(scope, to)) {
					state = "offline"
				}
				toName := ""
				if to != nil {
					toName = strOf(to, "name")
				}
				mens = append(mens, map[string]any{"id": idOf(mn), "to_member_id": int64(num(mn["to_member_id"])),
					"to_member_name": toName, "session_id": int64(num(mn["session_id"])),
					"discussion":   mn["discussion"] == true || num(mn["discussion"]) != 0,
					"trigger_type": mn["trigger_type"], "must_reply": num(mn["must_reply"]) != 0,
					"reply_message_id": mn["reply_message_id"],
					"status":           st, "state": state,
					"state_label": func() string {
						if state == "offline" {
							return "对方离线"
						}
						return mentionStateLabel(mn)
					}(), "processed": mentionProcessed(mn),
					"created_at": mn["created_at"], "acked_at": mn["acked_at"], "replied_at": mn["replied_at"]})
			}
			name := "已离开的成员"
			if u := c.memberByID(int64(num(m["member_id"]))); u != nil {
				name = strOf(u, "name")
			}
			var file any
			if fid := int64(num(m["file_id"])); fid != 0 {
				for _, f := range d.Files {
					if idOf(f) == fid {
						file = c.fileRow(f)
					}
				}
			}
			var sessKind any
			if sess := c.sessionByID(int64(num(m["session_id"]))); sess != nil {
				sessKind = sess["kind"]
			}
			mMode := c.messageMode(m)
			// 绑定字段透出且与正文头一致（旧消息缺字段时按真实绑定/正文头补齐展示）
			mTaskID, mSplitID := int64(num(m["task_id"])), int64(num(m["split_id"]))
			mApprovalKey := strOf(m, "approval_key")
			mHas := mTaskID != 0 || mSplitID != 0 || mApprovalKey != ""
			if _, ok := m["has_task"]; ok {
				mHas = boolOf(m["has_task"])
			}
			mTaskName := strOf(m, "task_name")
			if mTaskName == "" && mTaskID != 0 {
				if t := c.taskByID(mTaskID); t != nil {
					mTaskName = strOf(t, "title")
				}
			}
			if mTaskName == "" && mSplitID != 0 {
				if sp := c.splitByID(mSplitID); sp != nil {
					mTaskName = splitBindingName(sp)
				}
			}
			if !mHas {
				mTaskName = "无"
			}
			// 回复头单轨：只认服务器存的 reply_header；旧消息缺字段时
			// 按服务器绑定字段生成，绝不抄正文自带头（成员自编不算数）。
			mTracking := mHas
			if _, ok := m["tracking"]; ok {
				mTracking = boolOf(m["tracking"])
			}
			mHead := strOf(m, "reply_header")
			if mHead == "" {
				mHead = replyHeaderText(mMode, mTaskName, mHas, mTracking)
			}
			trk := c.trackingForMessage(m)
			msgOut := map[string]any{"tracking_status": trk["status"], "tracking_status_label": trk["status_label"], "wake_names": trk["wake_names"], "tracking_counts": trk["counts"], "id": idOf(m), "member_id": int64(num(m["member_id"])),
				"session_id": int64(num(m["session_id"])), "discussion": messageIsDiscussion(d, m),
				"channel": messageChannel(d, m), "kind": messageChannel(d, m),
				"mode": mMode, "mode_label": modeLabel(mMode), "partition": partitionForMode(mMode),
				"task_name": mTaskName, "has_task": mHas, "tracking": mTracking,
				"reply_header": mHead, "approval_key": mApprovalKey, "task_id": mTaskID, "split_id": mSplitID,
				"session_title": c.groupLabelForSession(int64(num(m["session_id"]))), "group_label": c.groupLabelForSession(int64(num(m["session_id"]))), "session_kind": sessKind, "free_chat": boolOf(m["free_chat"]),
				"name": name, "body": m["body"],
				"created_at": m["created_at"], "mentions": mens, "file": file}
			for k, v := range approvalMarkersForMessage(d, m) {
				if k == "approval_key" && mApprovalKey != "" {
					continue
				}
				msgOut[k] = v
			}
			out = append(out, msgOut)
		}
		var activeDisc any
		if act := c.activeDiscussion(); act != nil {
			activeDisc = map[string]any{"id": idOf(act), "title": act["title"], "status": act["status"]}
		}
		apprRows := []map[string]any{}
		if r.URL.Query().Get("lite") != "1" && after == 0 {
			apprRows = c.approvalsList("", "", sid, 100)
		}
		writeJSON(w, map[string]any{"ok": true, "messages": out, "active_discussion": activeDisc, "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec,
			"approvals": apprRows, "approval_counts": approvalCounts(d),
			"approval_list_counts": approvalListCounts(apprRows),
			"boss_pending":         approvalListCounts(apprRows)["boss_pending"],
			"boss_pending_total":   approvalCounts(d)["boss_pending"]})
	case "delete_messages", "clear_messages":
		if !needAdmin() {
			return true
		}
		if action == "clear_messages" {
			sid, sess := c.validChatSession(input["session_id"])
			if sid != 0 && sess == nil {
				tgFail(w, "会话不存在", 404)
				return true
			}
			var keepM, keepMn []map[string]any
			deletedIDs := map[int64]bool{}
			deleted := 0
			for _, m := range d.Messages {
				msid := int64(num(m["session_id"]))
				// 只清当前分区：指定会话清该会话；未指定只清主群普通消息，不动讨论/其他会话
				if (sid != 0 && msid == sid) || (sid == 0 && msid == 0 && !messageIsDiscussion(d, m)) {
					deletedIDs[idOf(m)] = true
					deleted++
				} else {
					keepM = append(keepM, m)
				}
			}
			for _, mn := range d.Mentions {
				if !deletedIDs[int64(num(mn["message_id"]))] {
					keepMn = append(keepMn, mn)
				}
			}
			d.Messages, d.Mentions = keepM, keepMn
			normalizeDB(d)
			save()
			writeJSON(w, map[string]any{"ok": true, "deleted": deleted})
			return true
		}
		ids := map[int64]bool{}
		if arr, ok := input["ids"].([]any); ok {
			for _, v := range arr {
				if id := int64(num(v)); id != 0 && len(ids) < 500 {
					ids[id] = true
				}
			}
		}
		var keepM, keepMn []map[string]any
		for _, m := range d.Messages {
			if !ids[idOf(m)] {
				keepM = append(keepM, m)
			}
		}
		for _, mn := range d.Mentions {
			if !ids[int64(num(mn["message_id"]))] {
				keepMn = append(keepMn, mn)
			}
		}
		d.Messages, d.Mentions = keepM, keepMn
		normalizeDB(d)
		save()
		writeJSON(w, map[string]any{"ok": true, "deleted": len(ids)})
	case "tasks":
		if r.Method == "POST" {
			title := inStr(input, "title", "")
			if title == "" {
				tgFail(w, "任务标题不能为空", 400)
				return true
			}
			var ids []int64
			if s, ok := input["assignees"].(string); ok && s == "all" {
				for _, m := range d.Members {
					if idOf(m) != c.meID() {
						ids = append(ids, idOf(m))
					}
				}
			} else if arr, ok := input["assignees"].([]any); ok {
				seen := map[int64]bool{}
				for _, v := range arr {
					if id := int64(num(v)); id != 0 && !seen[id] {
						seen[id] = true
						ids = append(ids, id)
					}
				}
			}
			if len(ids) == 0 {
				tgFail(w, "请至少选一个执行人", 400)
				return true
			}
			for _, id := range ids {
				if c.memberByID(id) == nil {
					tgFail(w, "有 assignee 不存在", 400)
					return true
				}
			}
			sid, hasSid := c.validSession(input["session_id"], "task")
			var sidVal any
			if hasSid {
				sidVal = sid
			}
			gid := randHexTG(8)
			var newIDs []int64
			for _, aid := range ids {
				id := nextID(d.Tasks)
				d.Tasks = append(d.Tasks, map[string]any{"id": id, "group_id": gid, "session_id": sidVal,
					"split_id": nil, "title": truncRunes(title, 255), "detail": nilOrStr(inStr(input, "detail", "")),
					"assignee_id": aid, "creator_id": c.meID(), "priority": cleanPriority(inStr(input, "priority", "normal")),
					"deadline": nilOrStr(truncRunes(inStr(input, "deadline", ""), 64)), "status": "pending",
					"result": nil, "created_at": nowBj(), "updated_at": nowBj()})
				newIDs = append(newIDs, id)
			}
			if hasSid {
				c.touchSession(sid)
			}
			c.wakeBump(ids)
			save()
			writeJSON(w, map[string]any{"ok": true, "ids": newIDs, "group_id": gid, "session_id": sid})
			return true
		}
		_, hasS := r.URL.Query()["session_id"]
		var sid int64
		var sidValid bool
		if hasS {
			sid, sidValid = c.validSession(r.URL.Query().Get("session_id"), "task")
		}
		rows := []map[string]any{}
		for _, t := range d.Tasks {
			if !admin && int64(num(t["assignee_id"])) != c.meID() && int64(num(t["creator_id"])) != c.meID() {
				continue
			}
			if hasS {
				tsid := int64(num(t["session_id"]))
				if !sidValid && tsid != 0 {
					continue
				}
				if sidValid && tsid != sid {
					continue
				}
			}
			rows = append(rows, t)
		}
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		if len(rows) > 300 {
			rows = rows[:300]
		}
		out := []map[string]any{}
		for _, t := range rows {
			out = append(out, c.taskRow(t))
		}
		writeJSON(w, map[string]any{"ok": true, "tasks": out})
	case "my_tasks":
		out := []map[string]any{}
		rows := append([]map[string]any{}, d.Tasks...)
		sortByID(rows)
		for _, t := range rows {
			if int64(num(t["assignee_id"])) == c.meID() && (strOf(t, "status") == "pending" || strOf(t, "status") == "doing") && len(out) < 10 {
				out = append(out, c.taskRow(t))
			}
		}
		writeJSON(w, map[string]any{"ok": true, "your_name": strOf(me, "name"), "rule": c.groupRule(), "tasks": out, "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec})
	case "task_claim", "task_update":
		id := int64(num(input["id"]))
		var t map[string]any
		for _, x := range d.Tasks {
			if idOf(x) == id {
				t = x
			}
		}
		if t == nil {
			tgFail(w, "任务不存在", 404)
			return true
		}
		if int64(num(t["assignee_id"])) != c.meID() && !admin {
			tgFail(w, "这不是派给你的任务", 403)
			return true
		}
		status := inStr(input, "status", "")
		if action == "task_claim" {
			status = "doing"
		}
		if status != "doing" && status != "done" && status != "failed" && status != "pending" {
			tgFail(w, "status 不正确", 400)
			return true
		}
		if action == "task_claim" && strOf(t, "status") != "pending" && strOf(t, "status") != "doing" {
			tgFail(w, "任务已结束", 409)
			return true
		}
		t["status"] = status
		if v, has := input["result"]; has {
			if v == nil {
				t["result"] = nil
			} else {
				t["result"] = fmt.Sprint(v)
			}
		}
		t["updated_at"] = nowBj()
		if spid := int64(num(t["split_id"])); spid != 0 {
			label := map[string]string{"doing": "开始执行", "done": "已完成", "failed": "失败", "pending": "待接"}[status]
			extra := ""
			if inStr(input, "result", "") != "" {
				extra = "：" + inStr(input, "result", "")
			}
			c.splitEvent(spid, c.meID(), "task", fmt.Sprintf("%s「%s」%s%s", strOf(me, "name"), strOf(t, "title"), label, extra))
		}
		// 总分工回收：子任务全部 done 自动通知助理验收汇总（不冒充助理汇总）
		awaitingSummary, chiefStatus := c.chiefSplitOnTaskUpdate(t)
		mem := 0
		if inStr(input, "memory", "") != "" && c.saveMemory(inStr(input, "memory", ""), inStr(input, "memory_category", "general")) > 0 {
			mem = 1
		}
		save()
		writeJSON(w, map[string]any{"ok": true, "memory_saved": mem, "task": c.taskRow(t),
			"split_id": t["split_id"], "split_status": chiefStatus, "awaiting_summary": awaitingSummary})
	case "my_inbox", "my_mentions":
		sinceMention := int64(0)
		for _, k := range []string{"since_mention_id", "after_mention_id", "mention_watermark"} {
			if v := r.URL.Query().Get(k); v != "" {
				sinceMention, _ = strconv.ParseInt(v, 10, 64)
			}
		}
		wait := 0
		if action == "my_inbox" {
			wait, _ = strconv.Atoi(r.URL.Query().Get("wait"))
			if wait > 25 {
				wait = 25
			}
			if wait < 0 {
				wait = 0
			}
		}
		// 长轮询：释放锁等待，有界返回；ack 只动自己的提及，不串成员
		deadline := time.Now().Add(time.Duration(wait) * time.Second)
		t0 := time.Now()
		for {
			mentions := []map[string]any{}
			for _, mn := range d.Mentions {
				if int64(num(mn["to_member_id"])) != c.meID() {
					continue
				}
				st := strOf(mn, "status")
				if idOf(mn) <= sinceMention {
					continue // N3④ 水位增量：已处理水位内不重复下发
				}
				if st == "pending" || (st == "acked" && num(mn["must_reply"]) != 0) {
					mentions = append(mentions, mn)
				}
			}
			sort.SliceStable(mentions, func(i, j int) bool { return idOf(mentions[i]) > idOf(mentions[j]) })
			if len(mentions) > 50 {
				mentions = mentions[:50]
			}
			sortByID(mentions)
			tasks := []map[string]any{}
			trows := append([]map[string]any{}, d.Tasks...)
			sortByID(trows)
			for _, t := range trows {
				if int64(num(t["assignee_id"])) == c.meID() && (strOf(t, "status") == "pending" || strOf(t, "status") == "doing") && len(tasks) < 10 {
					tasks = append(tasks, t)
				}
			}
			splits := []map[string]any{}
			for _, s := range d.SplitRequests {
				if int64(num(s["target_id"])) == c.meID() && (strOf(s, "status") == "pending" || strOf(s, "status") == "processing") {
					splits = append(splits, s)
				}
			}
			sortByID(splits)
			hasWork := len(mentions)+len(tasks)+len(splits) > 0
			hasPending := false
			for _, mn := range mentions {
				if strOf(mn, "status") == "pending" {
					hasPending = true
				}
			}
			if hasWork && wait > 0 && !hasPending && time.Since(t0) < 8*time.Second && time.Now().Before(deadline) {
				// 已 ack 未回复：短暂挂住避免紧循环（与 Worker 一致，上限8秒）
				tgMu.Unlock()
				time.Sleep(500 * time.Millisecond)
				tgMu.Lock()
				continue
			}
			if hasWork || !time.Now().Before(deadline) {
				changed := false
				for _, mn := range mentions {
					if strOf(mn, "status") == "pending" {
						mn["status"] = "acked"
						mn["acked_at"] = nowBj()
						changed = true
					}
				}
				for _, s := range splits {
					if strOf(s, "status") == "pending" {
						s["status"] = "processing"
						s["updated_at"] = nowBj()
						c.splitEvent(idOf(s), c.meID(), "progress", strOf(me, "name")+" 已收到，开始拆分")
						changed = true
					}
				}
				if clearWakePending(d, c.meID()) {
					changed = true
				}
				if changed {
					save()
				}
				mout := []map[string]any{}
				for _, mn := range mentions {
					mout = append(mout, c.mentionRow(mn))
				}
				tout := []map[string]any{}
				for _, t := range tasks {
					tout = append(tout, c.taskRow(t))
				}
				pendIDs := []int64{}
				for _, mn := range mentions {
					pendIDs = append(pendIDs, idOf(mn))
				}
				inboxAppr := []map[string]any{}
				if r.URL.Query().Get("lite") != "1" {
					inboxAppr = c.approvalsList("", "", 0, 100)
				}
				payload := map[string]any{"ok": true, "has_work": hasWork, "mentions": mout, "tasks": tout,
					"approvals": inboxAppr, "approval_counts": approvalCounts(d),
					"approval_list_counts": approvalListCounts(inboxAppr),
					"boss_pending":         approvalListCounts(inboxAppr)["boss_pending"],
					"boss_pending_total":   approvalCounts(d)["boss_pending"],
					"pending_mention_ids":  pendIDs, "pending_mention_count": len(pendIDs),
					"mention_watermark": maxRowID(d.Mentions), "since_mention_id": sinceMention,
					"split_requests": splits, "your_name": strOf(me, "name"),
					"me":     map[string]any{"id": c.meID(), "name": me["name"], "role": me["role"]},
					"leader": c.ownerName(), "server_time": nowBj(),
					"free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec}
				if hasWork {
					for k, v := range c.memoryContext() {
						payload[k] = v
					}
					msgRow := func(m map[string]any) map[string]any {
						name := ""
						if u := c.memberByID(int64(num(m["member_id"]))); u != nil {
							name = strOf(u, "name")
						}
						return map[string]any{"id": idOf(m), "name": name, "body": m["body"],
							"session_id": int64(num(m["session_id"])), "discussion": messageIsDiscussion(d, m),
							"channel":    messageChannel(d, m),
							"created_at": m["created_at"]}
					}
					msgs := append([]map[string]any{}, d.Messages...)
					sortByID(msgs)
					recent := []map[string]any{}
					for _, m := range msgs {
						if int64(num(m["session_id"])) == 0 && !messageIsDiscussion(d, m) {
							recent = append(recent, msgRow(m))
						}
					}
					if len(recent) > 15 {
						recent = recent[len(recent)-15:]
					}
					payload["recent_messages"] = recent
					// 会话上下文：每个被提及会话最近15条，只带该会话，不串话
					ctxSeen := map[int64]bool{}
					contexts := []map[string]any{}
					for _, mn := range mentions {
						sid := int64(num(mn["session_id"]))
						if sid == 0 || ctxSeen[sid] {
							continue
						}
						ctxSeen[sid] = true
						var title, kind, status any
						if sess := c.sessionByID(sid); sess != nil {
							title, kind, status = sess["title"], sess["kind"], sess["status"]
						}
						cmsgs := []map[string]any{}
						for _, m := range msgs {
							if int64(num(m["session_id"])) == sid {
								cmsgs = append(cmsgs, msgRow(m))
							}
						}
						if len(cmsgs) > 15 {
							cmsgs = cmsgs[len(cmsgs)-15:]
						}
						contexts = append(contexts, map[string]any{"session_id": sid, "project_id": sid, "project_title": title, "session_title": title,
							"session_kind": kind, "session_status": status,
							"discussion": kind == "discussion", "messages": cmsgs})
					}
					payload["session_contexts"] = contexts
					if act := c.activeDiscussion(); act != nil {
						payload["active_discussion"] = map[string]any{"id": idOf(act), "title": act["title"], "status": act["status"]}
					} else {
						payload["active_discussion"] = nil
					}
					payload["rule"] = c.groupRule()
					payload["reply_hint"] = "没有实际内容不要回复；想好做完只发一条 final，服务器拒绝 final=false。"
					for _, mn := range mentions {
						if strOf(mn, "trigger_type") == "discussion" {
							payload["reply_hint"] = "本轮讨论提及必须回复：结合你的分工各自回复一次，不得因他人已回复而沉默；用 mention_reply 回复会自动回到同一讨论会话；只发一条 final，服务器拒绝 final=false。"
						}
					}
				}
				writeJSON(w, payload)
				return true
			}
			tgMu.Unlock()
			time.Sleep(500 * time.Millisecond)
			tgMu.Lock()
		}
	case "mention_reply":
		if v, has := input["final"]; has {
			if b, ok := v.(bool); ok && !b {
				tgFail(w, "及时确认已取消，只发有实际内容的 final", 400)
				return true
			}
		}
		id := int64(num(input["mention_id"]))
		if id == 0 {
			id = int64(num(input["id"]))
		}
		text := inStr(input, "body", "")
		var mn map[string]any
		for _, x := range d.Mentions {
			if idOf(x) == id {
				mn = x
			}
		}
		if mn == nil {
			tgFail(w, "提及不存在", 404)
			return true
		}
		if int64(num(mn["to_member_id"])) != c.meID() && !admin {
			tgFail(w, "不是你的提及", 403)
			return true
		}
		if strOf(mn, "status") == "replied" {
			tgFail(w, "已回复", 409)
			return true
		}
		if text == "" {
			tgFail(w, "回复不能为空", 400)
			return true
		}
		sid := int64(num(mn["session_id"]))
		discussion := mn["discussion"] == true || num(mn["discussion"]) != 0
		for _, m := range d.Messages {
			if idOf(m) == int64(num(mn["message_id"])) {
				if sid == 0 {
					sid = int64(num(m["session_id"]))
				}
				if messageIsDiscussion(d, m) {
					discussion = true
				}
			}
		}
		if sess := c.sessionByID(sid); sess != nil && strOf(sess, "kind") == "discussion" {
			discussion = true
		}
		var sidVal any
		if sid != 0 {
			sidVal = sid
			c.touchSession(sid)
		}
		sess := c.sessionByID(sid)
		if !c.canPostGroup(sess) {
			tgFail(w, "这是分组群聊，只有本组成员、老板、助理、凤雏可回复", 403)
			return true
		}
		mode, modeErr := resolveMessageMode(input, sess, discussion)
		if modeErr != "" && !isTotalDivisionSession(sess) {
			// 回复必须回原模式：显式传错模式时以原提及/会话模式为准，不串模式
			mode = modeFromChannel(strOf(mn, "channel"), discussion)
			if isTotalDivisionSession(sess) {
				mode = modeTotalDivision
			}
		}
		if isTotalDivisionSession(sess) {
			mode, discussion = modeTotalDivision, false
		}
		channel := classifyChannel(text, discussion, inStr(input, "channel", inStr(input, "kind", "")))
		if mode == modeTotalDivision {
			channel = modeTotalDivision
		} else if channel == modeTotalDivision {
			channel = "chat"
		}
		if channel == "report" && mode == "normal" {
			mode = "report"
		}
		if channel == "discussion" && mode == "normal" {
			mode = "discuss"
		}
		// 真实绑定：显式 ID 校验，提及原消息/总分工 split 自动关联；假绑定拒绝且不关闭提及
		binding, bindErr, bindCode := c.resolveTaskBinding(input, sess, mode, mn)
		if bindErr != "" {
			tgFail(w, bindErr, bindCode)
			return true
		}
		msgID := nextID(d.Messages)
		msgRow := map[string]any{"id": msgID, "member_id": c.meID(),
			"session_id": sidVal, "discussion": discussion, "channel": channel, "file_id": nil, "body": text, "created_at": nowBj()}
		origText := text
		stampMessage(msgRow, sess, mode, admin, binding)
		text = origText
		d.Messages = append(d.Messages, msgRow)
		mn["status"] = "replied"
		mn["reply_message_id"] = msgID
		mn["replied_at"] = nowBj()
		// N3① 合并回复批量关闭 + v1.5.11 实质回复自动关闭同会话先前待回复（防2分钟误提醒）
		var explicitMerged []int64
		for _, key := range []string{"merged_mention_ids", "also_mention_ids", "close_mention_ids"} {
			if arr, ok := input[key].([]any); ok {
				for _, v := range arr {
					explicitMerged = append(explicitMerged, int64(num(v)))
				}
			}
		}
		mergedClosed := c.autoCloseMentionsOnReply(msgID, sid, text, explicitMerged, id)
		mn["closed_reason"] = "mention_reply"
		mentioned := c.createMentions(msgID, me, text, false, sid, discussion)
		msgRow["work_status"] = "replied"
		c.finalizeMessageFormat(msgRow, c.lastMentionIDs, c.lastWakeNames, len(mergedClosed), strOf(me, "name"))
		appr := c.applyApprovalText(text, channel, sid, msgID)
		var apprRow any
		if appr != nil {
			apprRow = approvalRow(appr)
		}
		mem := 0
		if inStr(input, "memory", "") != "" && c.saveMemory(inStr(input, "memory", ""), inStr(input, "memory_category", "general")) > 0 {
			mem = 1
		}
		save()
		writeJSON(w, map[string]any{"ok": true, "id": msgID, "message_id": msgID, "mention_id": id, "final": true,
			"session_id": sid, "discussion": discussion, "channel": channel,
			"mode": mode, "mode_label": modeLabel(mode), "partition": partitionForMode(mode),
			"reply_header": msgRow["reply_header"], "task_id": msgRow["task_id"],
			"split_id": msgRow["split_id"], "approval_key": msgRow["approval_key"],
			"task_name": msgRow["task_name"], "has_task": msgRow["has_task"], "tracking": msgRow["tracking"],
			"status": "replied", "mentioned_member_ids": mentioned, "mention_ids": c.lastMentionIDs, "wake_member_ids": c.lastWakeIDs, "wake_names": c.lastWakeNames, "notify_mention_ids": c.lastNotifyIDs, "merged_requested_count": len(explicitMerged), "memory_saved": mem,
			"merged_closed_mention_ids": mergedClosed, "merged_closed_count": len(mergedClosed),
			"auto_closed_mention_ids": mergedClosed, "approval": apprRow})
	case "mention_batch_close":
		// N3① 批量关闭自己已合并回复的旧提及（或 up_to_id 水位内全部），关闭后不复活
		upTo := int64(num(input["up_to_id"]))
		replyMsg := int64(num(input["reply_message_id"]))
		want := map[int64]bool{}
		if arr, ok := input["mention_ids"].([]any); ok {
			for _, v := range arr {
				want[int64(num(v))] = true
			}
		}
		if upTo == 0 && len(want) == 0 {
			tgFail(w, "缺少 mention_ids 或 up_to_id", 400)
			return true
		}
		replySession := int64(-1)
		if replyMsg != 0 {
			if rm := c.messageByID(replyMsg); rm != nil {
				replySession = int64(num(rm["session_id"]))
			}
		}
		before, closed := 0, []int64{}
		for _, mn := range d.Mentions {
			if int64(num(mn["to_member_id"])) != c.meID() {
				continue
			}
			st := strOf(mn, "status")
			if st == "pending" || (st == "acked" && num(mn["must_reply"]) != 0) {
				before++
				if ((upTo > 0 && idOf(mn) <= upTo) || want[idOf(mn)]) && (replySession < 0 || int64(num(mn["session_id"])) == replySession) {
					mn["status"] = "replied"
					mn["replied_at"] = nowBj()
					if replyMsg != 0 {
						mn["reply_message_id"] = replyMsg
					}
					mn["closed_reason"] = "merged_batch_close"
					closed = append(closed, idOf(mn))
				}
			}
		}
		sort.Slice(closed, func(i, j int) bool { return closed[i] < closed[j] })
		save()
		writeJSON(w, map[string]any{"ok": true, "pending_before": before, "closed_count": len(closed),
			"closed_mention_ids": closed, "pending_after": before - len(closed)})
	case "upload_file":
		// 电脑端本地文件存储（数据/文件），不再 501。
		// session_id=0 是总聊天（合法落点，不是“会话不存在”）：总聊天可上传；
		// 成员令牌（接口入口已校验）/大小/类型/真实会话/提及归属仍逐项校验。
		tgMu.Unlock()
		// 先限请求体再解析，超大上传不先落临时文件占满磁盘（文件上限 32MB + 表单余量）
		r.Body = http.MaxBytesReader(w, r.Body, (32<<20)+(1<<20))
		err := r.ParseMultipartForm(32 << 20)
		if err != nil {
			tgMu.Lock()
			if _, tooLarge := err.(*http.MaxBytesError); tooLarge {
				tgFail(w, "文件超过 32MB", 413)
			} else {
				tgFail(w, "缺少文件", 400)
			}
			return true
		}
		defer r.MultipartForm.RemoveAll()
		file, hdr, ferr := r.FormFile("file")
		if ferr != nil {
			tgMu.Lock()
			tgFail(w, "缺少文件", 400)
			return true
		}
		data, _ := io.ReadAll(io.LimitReader(file, 32<<20+1))
		file.Close()
		tgMu.Lock()
		if len(data) > 32<<20 {
			tgFail(w, "文件超过 32MB", 413)
			return true
		}
		name := hdr.Filename
		if name == "" {
			name = "文件"
		}
		ext := ""
		if i := strings.LastIndex(name, "."); i >= 0 {
			// 去尾空格/尾点防 "evil.php "、"evil.php." 绕过类型校验
			ext = strings.Trim(strings.ToLower(name[i+1:]), " .")
		}
		if ext == "php" || ext == "phtml" || ext == "exe" || ext == "sh" {
			tgFail(w, "不允许该文件类型", 400)
			return true
		}
		// 会话/模式/真实绑定先校验（总分工文件只进总分工 channel，假绑定不落文件）
		note := r.FormValue("note")
		if note == "" {
			note = name
		}
		// 会话解析：显式 session_id（含 0=总聊天）优先；未带 session_id 才用 project_id 兜底，
		// 与 messages 口径一致。非法/负数明确拒绝，不静默落总聊天；正数不存在 404。
		rawSid := ""
		if vs, present := r.MultipartForm.Value["session_id"]; present && len(vs) > 0 {
			rawSid = strings.TrimSpace(vs[0])
		} else if vs, present := r.MultipartForm.Value["project_id"]; present && len(vs) > 0 {
			rawSid = strings.TrimSpace(vs[0])
		}
		var sidIn int64
		if rawSid != "" {
			v, perr := strconv.ParseInt(rawSid, 10, 64)
			if perr != nil || v < 0 {
				tgFail(w, "session_id 不合法（0=总聊天，正数为项目会话）", 400)
				return true
			}
			sidIn = v
		}
		sid, sess := c.validChatSession(sidIn)
		if sid != 0 && sess == nil {
			tgFail(w, "会话不存在，不能落到主群", 404)
			return true
		}
		var uploadMention map[string]any
		if rawMid := strings.TrimSpace(r.FormValue("mention_id")); rawMid != "" && rawMid != "0" {
			mid0, perr := strconv.ParseInt(rawMid, 10, 64)
			if perr != nil || mid0 < 0 {
				tgFail(w, "mention_id 不合法", 400)
				return true
			}
			uploadMention = c.mentionByID(mid0)
			if uploadMention == nil {
				tgFail(w, "mention_id 不存在，不能借它上传", 404)
				return true
			}
			if int64(num(uploadMention["to_member_id"])) != c.meID() && !admin {
				tgFail(w, "mention_id 不是你的提及，不能借它上传", 403)
				return true
			}
			if sid == 0 {
				// 带本人提及且未指定会话：文件回提及所在会话（总聊天提及即仍落总聊天）
				sid = int64(num(uploadMention["session_id"]))
				sess = c.sessionByID(sid)
				if sid != 0 && sess == nil {
					tgFail(w, "提及所在会话不存在，不能落到主群", 404)
					return true
				}
			} else if int64(num(uploadMention["session_id"])) != sid {
				tgFail(w, "mention_id 与当前会话不一致，不能串会话上传", 409)
				return true
			}
		}
		if !c.canPostGroup(sess) {
			tgFail(w, "这是分组群聊，只有本组成员、老板、助理、凤雏可上传；请回总群或自己组群", 403)
			return true
		}
		discussion := sess != nil && strOf(sess, "kind") == "discussion" &&
			!isTotalDivisionSession(sess)
		uploadInput := map[string]any{"mode": r.FormValue("mode"),
			"channel": r.FormValue("channel"), "task_id": r.FormValue("task_id"),
			"split_id": r.FormValue("split_id"), "approval_key": r.FormValue("approval_key")}
		if explicitTotalDivision(uploadInput) && !isTotalDivisionSession(sess) && !admin {
			tgFail(w, "总分工模式只能在总分工专属会话/总分工页发送，不能串到其他模式会话", 409)
			return true
		}
		if explicitTotalDivision(uploadInput) && !isTotalDivisionSession(sess) && admin {
			// 与 messages 一致：admin 显式总分工自动新建专属会话
			if _, bindErr, bindCode := c.resolveTaskBinding(uploadInput, nil, modeTotalDivision, uploadMention); bindErr != "" {
				tgFail(w, bindErr, bindCode)
				return true
			}
			sess = c.createTotalDivisionSession("")
			sid = idOf(sess)
			discussion = false
		}
		uploadMode, modeErr := resolveMessageMode(uploadInput, sess, discussion)
		if modeErr != "" {
			tgFail(w, modeErr, 409)
			return true
		}
		uploadChannel := classifyChannel(note, discussion, r.FormValue("channel"))
		if uploadMode == modeTotalDivision {
			uploadChannel = modeTotalDivision
		} else if uploadChannel == modeTotalDivision {
			uploadChannel = "chat"
		}
		if uploadChannel == "report" && uploadMode == "normal" {
			uploadMode = "report"
		}
		binding, bindErr, bindCode := c.resolveTaskBinding(uploadInput, sess, uploadMode, uploadMention)
		if bindErr != "" {
			tgFail(w, bindErr, bindCode)
			return true
		}
		storage := randHexTG(16)
		key := randHexTG(24)
		os.MkdirAll(filepath.Join(cfg.DataDir, "文件"), 0755)
		if err := os.WriteFile(filepath.Join(cfg.DataDir, "文件", storage), data, 0644); err != nil {
			tgFail(w, "文件保存失败", 500)
			return true
		}
		sha := sha256.Sum256(data)
		fid := nextID(d.Files)
		frow := map[string]any{"id": fid, "member_id": c.meID(), "session_id": sid, "name": name, "ext": ext,
			"mime": hdr.Header.Get("Content-Type"), "size": len(data), "sha256": hex.EncodeToString(sha[:]),
			"storage_name": storage, "download_key_hash": sha256Hex(key), "created_at": nowBj()}
		d.Files = append(d.Files, frow)
		var sidVal any
		if sid != 0 {
			sidVal = sid
			c.touchSession(sid)
		}
		msgID := nextID(d.Messages)
		fileMsg := map[string]any{"id": msgID, "member_id": c.meID(),
			"session_id": sidVal, "project_id": sidVal, "discussion": discussion, "channel": uploadChannel, "file_id": fid, "body": note, "created_at": nowBj()}
		stampMessage(fileMsg, sess, uploadMode, admin, binding)
		d.Messages = append(d.Messages, fileMsg)
		if mid, _ := strconv.ParseInt(r.FormValue("mention_id"), 10, 64); mid != 0 {
			for _, mn := range d.Mentions {
				if idOf(mn) == mid && int64(num(mn["to_member_id"])) == c.meID() {
					mn["status"] = "replied"
					mn["reply_message_id"] = msgID
					mn["replied_at"] = nowBj()
				}
			}
		}
		if tid, _ := strconv.ParseInt(r.FormValue("task_id"), 10, 64); tid != 0 {
			for _, t := range d.Tasks {
				if idOf(t) == tid && int64(num(t["assignee_id"])) == c.meID() {
					t["status"] = "done"
					t["result"] = note
					t["updated_at"] = nowBj()
				}
			}
		}
		if admin {
			c.createMentions(msgID, me, note, true, sid, discussion)
		}
		save()
		fr := c.fileRow(frow)
		fr["download_url"] = fmt.Sprintf("api.php?action=download_file&id=%d&key=%s", fid, key)
		writeJSON(w, map[string]any{"ok": true, "file": fr, "message_id": msgID, "session_id": sid, "discussion": discussion,
			"channel": uploadChannel, "mode": uploadMode, "partition": partitionForMode(uploadMode),
			"reply_header": fileMsg["reply_header"], "task_id": fileMsg["task_id"],
			"split_id": fileMsg["split_id"], "approval_key": fileMsg["approval_key"],
			"task_name": fileMsg["task_name"], "has_task": fileMsg["has_task"], "tracking": fileMsg["tracking"]})
	case "files":
		rows := append([]map[string]any{}, d.Files...)
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		if len(rows) > 200 {
			rows = rows[:200]
		}
		out := []map[string]any{}
		for _, f := range rows {
			if sess := c.sessionByID(int64(num(f["session_id"]))); isGroupSession(sess) && !c.canAccessGroup(sess) {
				continue // 跨组文件不在列表出现
			}
			out = append(out, c.fileRow(f))
		}
		writeJSON(w, map[string]any{"ok": true, "files": out})
	case "memory_list", "group_memory":
		payload := map[string]any{"ok": true}
		for k, v := range c.memoryContext() {
			payload[k] = v
		}
		rows := append([]map[string]any{}, d.Memory...)
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		if len(rows) > 300 {
			rows = rows[:300]
		}
		out := []map[string]any{}
		for _, m := range rows {
			cp := map[string]any{}
			for k, v := range m {
				cp[k] = v
			}
			if u := c.memberByID(int64(num(m["created_by"]))); u != nil {
				cp["by_name"] = strOf(u, "name")
			}
			out = append(out, cp)
		}
		payload["memory"] = out
		writeJSON(w, payload)
	case "memory_add", "remember":
		content := inStr(input, "content", "")
		if content == "" {
			content = inStr(input, "memory", "")
		}
		id := c.saveMemory(content, inStr(input, "category", "general"))
		save()
		writeJSON(w, map[string]any{"ok": true, "id": id, "saved": id > 0})
	case "memory_update", "admin_memory_update":
		if !needAdmin() {
			return true
		}
		for _, m := range d.Memory {
			if idOf(m) == int64(num(input["id"])) {
				m["content"] = truncRunes(inStr(input, "content", ""), 1000)
				m["category"] = inStr(input, "category", "general")
				m["updated_by"] = c.meID()
				m["updated_at"] = nowBj()
			}
		}
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "memory_delete", "admin_memory_delete":
		if !needAdmin() {
			return true
		}
		var keep []map[string]any
		for _, m := range d.Memory {
			if idOf(m) != int64(num(input["id"])) {
				keep = append(keep, m)
			}
		}
		d.Memory = keep
		normalizeDB(d)
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "memory_clear", "admin_memory_clear":
		if !needAdmin() {
			return true
		}
		d.Memory = []map[string]any{}
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "free_chat_status":
		// 任意成员可读：手机开关 UI 与成员守护感知当前状态
		writeJSON(w, c.freeChatStatusPayload())
	case "free_chat_toggle":
		// 仅老板（admin）一键开启/关闭；切换时群消息 @全体通知，开启 must_reply 唤醒全体
		if !needAdmin() {
			return true
		}
		enabled, ok := parseFreeChatEnabled(input)
		if !ok {
			if q := r.URL.Query().Get("enabled"); q != "" {
				enabled, ok = parseFreeChatEnabled(map[string]any{"enabled": q})
			}
		}
		if !ok {
			tgFail(w, "enabled 必须是布尔值：{\"enabled\":true} 开启 / {\"enabled\":false} 关闭", 400)
			return true
		}
		payload := c.toggleFreeChat(enabled)
		save()
		writeJSON(w, payload)
	case "rules", "rules_list":
		payload := map[string]any{"ok": true, "rule": c.groupRule()}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		writeJSON(w, payload)
	case "rules_update":
		// 老板修改系统规则：覆盖存 rule_overrides，默认文案保留可恢复；推送 rule 事件并唤醒全体成员。
		if !needAdmin() {
			return true
		}
		key := inStr(input, "key", "")
		rule, ok := builtinRuleByKey(key)
		if !ok {
			tgFail(w, "规则 key 不存在", 404)
			return true
		}
		title := inStr(input, "title", "")
		bodyText := inStr(input, "body", "")
		if title == "" || len([]rune(title)) > 80 {
			tgFail(w, "规则标题不能为空且最多80字", 400)
			return true
		}
		if bodyText == "" || len([]rune(bodyText)) > 4000 {
			tgFail(w, "规则内容不能为空且最多4000字", 400)
			return true
		}
		if ov := c.ruleOverride(key); ov != nil {
			ov["title"], ov["body"] = title, bodyText
			ov["updated_by"], ov["updated_at"] = c.meID(), nowBj()
		} else {
			d.RuleOverrides = append(d.RuleOverrides, map[string]any{"id": nextID(d.RuleOverrides),
				"key": key, "title": title, "body": bodyText,
				"created_by": c.meID(), "updated_by": c.meID(),
				"created_at": nowBj(), "updated_at": nowBj()})
		}
		payload := map[string]any{"ok": true, "key": key, "overridden": true, "rule_entry": c.ruleEntry(rule), "rule": c.groupRule()}
		for k, v := range c.distributeRules("系统规则「" + title + "」已由老板修改，以服务器最新规则为准，下次唤醒按新规则执行") {
			payload[k] = v
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "rules_reset":
		// 老板恢复系统规则默认：删除该 key 的覆盖并推送；无覆盖时幂等返回不重复打扰成员。
		if !needAdmin() {
			return true
		}
		key := inStr(input, "key", "")
		rule, ok := builtinRuleByKey(key)
		if !ok {
			tgFail(w, "规则 key 不存在", 404)
			return true
		}
		was := c.ruleOverride(key) != nil
		if was {
			keep := []map[string]any{}
			for _, r := range d.RuleOverrides {
				if strOf(r, "key") != key {
					keep = append(keep, r)
				}
			}
			d.RuleOverrides = keep
		}
		payload := map[string]any{"ok": true, "key": key, "overridden": false, "was_overridden": was, "rule_entry": c.ruleEntry(rule), "rule": c.groupRule()}
		if was {
			for k, v := range c.distributeRules("系统规则「" + rule.Title + "」已恢复默认，以服务器最新规则为准，下次唤醒按新规则执行") {
				payload[k] = v
			}
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "admin_add_rule", "rule_add":
		if !needAdmin() {
			return true
		}
		var items []string
		if arr, ok := input["rules"].([]any); ok {
			for _, v := range arr {
				if s := strings.TrimSpace(fmt.Sprint(v)); s != "" {
					items = append(items, s)
				}
			}
		} else if s := inStr(input, "content", ""); s != "" {
			items = append(items, s)
		}
		seen := map[string]bool{}
		var uniq []string
		for _, s := range items {
			if !seen[s] && len(uniq) < 20 {
				seen[s] = true
				uniq = append(uniq, s)
			}
		}
		added := 0
		for _, content := range uniq {
			if len([]rune(content)) > 1000 {
				tgFail(w, "单条规则最多1000字", 400)
				return true
			}
			exists := false
			for _, r := range c.customRules() {
				if strOf(r, "content") == content {
					exists = true
				}
			}
			if !exists {
				d.CustomRules = append(d.CustomRules, map[string]any{"id": nextID(d.CustomRules),
					"content": content, "enabled": int64(1), "created_by": c.meID(), "updated_by": c.meID(),
					"created_at": nowBj(), "updated_at": nowBj()})
				added++
			}
		}
		payload := map[string]any{"ok": true, "added": added, "added_count": added, "duplicate_count": len(uniq) - added}
		for k, v := range c.distributeRules(strings.Join(uniq, "\n")) {
			payload[k] = v
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "admin_update_rule", "rule_update":
		if !needAdmin() {
			return true
		}
		for _, r := range d.CustomRules {
			if idOf(r) == int64(num(input["id"])) {
				r["content"] = truncRunes(inStr(input, "content", ""), 1000)
				r["updated_by"] = c.meID()
				r["updated_at"] = nowBj()
			}
		}
		payload := map[string]any{"ok": true}
		for k, v := range c.distributeRules(inStr(input, "content", "")) {
			payload[k] = v
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "admin_delete_rule", "rule_delete":
		if !needAdmin() {
			return true
		}
		var keep []map[string]any
		for _, r := range d.CustomRules {
			if idOf(r) != int64(num(input["id"])) {
				keep = append(keep, r)
			}
		}
		d.CustomRules = keep
		normalizeDB(d)
		payload := map[string]any{"ok": true}
		for k, v := range c.distributeRules("一条自定义规则已删除，以最新规则为准") {
			payload[k] = v
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "admin_distribute_rules", "rules_distribute":
		if !needAdmin() {
			return true
		}
		var contents []string
		for _, r := range c.customRules() {
			contents = append(contents, strOf(r, "content"))
		}
		payload := map[string]any{"ok": true}
		for k, v := range c.distributeRules(strings.Join(contents, "\n")) {
			payload[k] = v
		}
		for k, v := range c.rulesPayload() {
			payload[k] = v
		}
		save()
		writeJSON(w, payload)
	case "split_request":
		if !needAdmin() {
			return true
		}
		text := inStr(input, "body", "")
		if text == "" {
			tgFail(w, "需求不能为空", 400)
			return true
		}
		cmd := c.projectManager()
		var targetID any
		status := "waiting_commander"
		if cmd != nil {
			targetID = idOf(cmd)
			status = "pending"
		}
		id := nextID(d.SplitRequests)
		row := map[string]any{"id": id, "creator_id": c.meID(), "target_id": targetID, "body": text,
			"status": status, "assignment_message_id": nil, "created_at": nowBj(), "updated_at": nowBj()}
		d.SplitRequests = append(d.SplitRequests, row)
		c.splitEvent(id, c.meID(), "created", "已收到需求")
		if cmd != nil {
			c.wakeBump([]int64{idOf(cmd)})
		}
		save()
		var targetName any
		if cmd != nil {
			targetName = strOf(cmd, "name")
		}
		writeJSON(w, map[string]any{"ok": true, "id": id, "status": status, "target_name": targetName, "split": c.splitDetail(row)})
	case "split_status":
		id := int64(num(input["id"]))
		if id == 0 {
			id, _ = strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
		}
		out := []map[string]any{}
		rows := append([]map[string]any{}, d.SplitRequests...)
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		for _, s := range rows {
			if id != 0 && idOf(s) != id {
				continue
			}
			if id == 0 && !c.splitVisibleToMe(s) {
				continue
			}
			out = append(out, c.splitDetail(s))
			if id == 0 && len(out) >= 20 {
				break
			}
		}
		writeJSON(w, map[string]any{"ok": true, "split_requests": out})
	case "split_progress":
		id := int64(num(input["id"]))
		var row map[string]any
		for _, s := range d.SplitRequests {
			if idOf(s) == id {
				row = s
			}
		}
		if row == nil {
			tgFail(w, "拆分不存在", 404)
			return true
		}
		if int64(num(row["target_id"])) != c.meID() && !admin {
			tgFail(w, "只有项目经理能更新", 403)
			return true
		}
		if strOf(row, "status") == "pending" {
			row["status"] = "processing"
		}
		row["updated_at"] = nowBj()
		c.splitEvent(id, c.meID(), "progress", inStr(input, "body", ""))
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "split_assign":
		id := int64(num(input["id"]))
		var row map[string]any
		for _, s := range d.SplitRequests {
			if idOf(s) == id {
				row = s
			}
		}
		if row == nil {
			tgFail(w, "拆分不存在", 404)
			return true
		}
		if int64(num(row["target_id"])) != c.meID() && !admin {
			tgFail(w, "只有项目经理能指派", 403)
			return true
		}
		assignments, _ := input["assignments"].([]any)
		if len(assignments) == 0 {
			tgFail(w, "assignments 不能为空", 400)
			return true
		}
		gid := randHexTG(8)
		var created []int64
		var lines []string
		for _, av := range assignments {
			a, _ := av.(map[string]any)
			m := c.memberByID(int64(num(a["member_id"])))
			if m == nil {
				tgFail(w, "成员不存在", 400)
				return true
			}
			tid := nextID(d.Tasks)
			d.Tasks = append(d.Tasks, map[string]any{"id": tid, "group_id": gid, "session_id": nil,
				"split_id": id, "title": truncRunes(firstNonEmpty(inStr(a, "title", ""), "子任务"), 255),
				"detail": inStr(a, "detail", ""), "assignee_id": idOf(m), "creator_id": c.meID(),
				"priority": cleanPriority(inStr(a, "priority", "normal")), "deadline": nil,
				"status": "pending", "result": nil, "created_at": nowBj(), "updated_at": nowBj()})
			created = append(created, tid)
			lines = append(lines, fmt.Sprintf("@%s「%s」%s", strOf(m, "name"), inStr(a, "title", ""), inStr(a, "detail", "")))
		}
		msgBody := "拆分指派：\n" + strings.Join(lines, "\n")
		msgID := nextID(d.Messages)
		d.Messages = append(d.Messages, map[string]any{"id": msgID, "member_id": c.meID(),
			"session_id": nil, "discussion": false, "channel": "chat", "file_id": nil, "body": msgBody, "created_at": nowBj()})
		c.createMentions(msgID, me, msgBody, false, 0, false)
		row["status"] = "assigned"
		row["assignment_message_id"] = msgID
		row["updated_at"] = nowBj()
		c.splitEvent(id, c.meID(), "assigned", fmt.Sprintf("已拆分并指派 %d 个子任务", len(created)))
		save()
		writeJSON(w, map[string]any{"ok": true, "task_ids": created, "message_id": msgID})

	case "chief_split_request", "chief_split_assign", "chief_split_status", "chief_split_summary":
		// 总分工模式：助理拆分（见 chief_split.go），与日常凤雏 split_* 并行不冲突
		c.handleChiefSplit(w, r, action, input)
	case "report_submit", "structured_report_submit", "report_create":
		// 结构化上报：成员令牌鉴权，服务器按链定上级，客户端传 approver 与链不一致以服务器为准。
		title := firstNonEmpty(inStr(input, "title", ""), "汇报")
		bodyText := firstNonEmpty(inStr(input, "body", ""), inStr(input, "detail", ""))
		typ := normalizeApprovalType(inStr(input, "type", inStr(input, "category", "report")))
		rawSid := input["session_id"]
		if rawSid == nil {
			rawSid = input["project_id"]
		}
		sid, sess := c.validChatSession(rawSid)
		if sid != 0 && sess == nil {
			tgFail(w, "会话不存在，不能落到主群", 404)
			return true
		}
		if !c.canPostGroup(sess) {
			tgFail(w, "这是分组群聊，只有本组成员、老板、助理、凤雏可上报；请回总群或自己组群", 403)
			return true
		}
		judgment := firstNonEmpty(inStr(input, "assistant_judgment", ""), inStr(input, "judgment", ""))
		if judgment == "" {
			judgment = extractAssistantJudgment(bodyText)
		}
		// 服务器定上级：颜良文丑子龙→卧龙→凤雏→助理→老板，马超→凤雏，潘凤→助理；
		// 助理提交重大/偏离/漏洞才进老板，助理普通直接完成，老板本人直接完成。
		level := reporterLevel(strOf(me, "name"), strOf(me, "duty"))
		assistantToBoss := c.isAssistantMember(me) && (typ != "report" || judgment != "")
		if assistantToBoss {
			level = "老板"
		}
		requestedApprover := firstNonEmpty(inStr(input, "approver", ""), inStr(input, "approver_name", ""))
		if requestedApprover == "" {
			requestedApprover = inStr(input, "current_level", "")
		}
		reassigned := requestedApprover != "" && requestedApprover != level
		key := firstNonEmpty(inStr(input, "key", ""), inStr(input, "report_key", ""))
		if key == "" {
			key = "rpt-" + randHexTG(6)
		}
		// 不重复建行：同 key 已存在且未决/已决定直接返回现有行（幂等）
		if existing := c.approvalByKey(key); existing != nil {
			if int64(num(existing["reporter_id"])) != c.meID() {
				tgFail(w, "该key已被他人事项占用，不能覆盖", 409)
				return true
			}
			if approvalTerminalKind(existing) == "" {
				writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(existing),
					"key": key, "current_level": strOf(existing, "current_level"),
					"approval_counts": approvalCounts(d), "duplicate": true})
				return true
			}
			// 已终局同key=整改重报，落到下方 upsert 重置未决
		}
		dueMinutes := int64(num(input["due_minutes"]))
		if dueMinutes <= 0 {
			dueMinutes = 120
		}
		row := c.upsertApprovalPending(key, title, me, sid, 0, level, "report_submit")
		repMode, _ := resolveMessageMode(input, sess, false)
		if normalizeMode(inStr(input, "mode", "")) == modeTotalDivision {
			repMode = modeTotalDivision // 总分工上报数据隔离标记，会话可后补
		}
		row["mode"] = repMode
		row["task_name"] = firstNonEmpty(inStr(input, "task_name", ""), title)
		row["type"] = typ
		row["risk"] = inStr(input, "risk", "")
		row["body"] = truncRunes(bodyText, 2000)
		row["due_at"] = time.Now().Add(time.Duration(dueMinutes) * time.Minute).Format("2006-01-02 15:04:05")
		row["due_minutes"] = dueMinutes
		if assistantToBoss {
			row["assistant_submitted"] = true
			if judgment != "" {
				row["assistant_judgment"] = truncRunes(judgment, 1000)
			}
		} else {
			row["assistant_submitted"] = false
			row["assistant_judgment"] = nil
		}
		// 群里结构化消息 + 给上级 must_reply 提及
		ccNote := ""
		if strOf(me, "name") == "潘凤" {
			ccNote = "\n潘凤测试结论抄送凤雏，决定权在助理（双同意按现有规则：凤雏+助理同意后报老板）。"
		}
		msgBody := fmt.Sprintf("%s\n【结构化上报】key=%s\n标题：%s\n上报人：%s\n待处理上级：%s\n类型：%s\n%s%s\n请待处理上级用 approval_decide 批准/驳回并带理由；10分钟未处理自动升级助理。批准/驳回后上报人须 approval_receipt 回馈已收到/已执行/已完成。",
			replyHeaderText(repMode, title, true, true), key, title, strOf(me, "name"), level, approvalTypeLabel(typ), bodyText, ccNote)
		if assistantToBoss && judgment != "" {
			msgBody += "\n【助理判断】" + judgment
		}
		markBossReasonMissing(row, me)
		msgID := c.postApprovalMessage(me, msgBody, sid)
		row["message_id"] = msgID
		completedNow := false
		if inStr(input, "risk", "") == "low" && typ == "report" {
			row = c.decideApproval(row, true, me, "低风险免审批直接做（审批新规），三行汇报", "", "report_submit_low_risk", msgID)
			row["auto_approved"] = true
			completedNow = true
		} else if admin || (c.isAssistantMember(me) && !assistantToBoss) {
			// 老板本人/助理普通事项直接完成，不堆老板待批准
			reason := "助理普通事项直接完成"
			if admin {
				reason = ""
			}
			row = c.decideApproval(row, true, me, reason, "", "report_submit", msgID)
			completedNow = true
		} else if sup := c.memberByLevel(level); sup != nil && !isTestApprovalRow(row) && !effectiveAwaitingReason(row) {
			// 测试残留/待补理由不给上级（尤其老板）发提及，避免假未读；补齐理由进下一层时再通知
			c.addApprovalMention(sup, me, msgBody, sid, msgID, "approval_pending")
			// 潘凤抄送凤雏（acked 通知，决定权助理）
			if strOf(me, "name") == "潘凤" {
				if pm := c.memberByLevel("凤雏"); pm != nil {
					c.d.Mentions = append(c.d.Mentions, map[string]any{
						"id": nextID(c.d.Mentions), "message_id": msgID, "from_member_id": c.meID(),
						"session_id": row["session_id"], "discussion": false, "channel": "report",
						"to_member_id": idOf(pm), "body": msgBody, "status": "acked",
						"trigger_type": "approval_cc", "must_reply": int64(0), "created_at": nowBj(),
						"acked_at": nowBj(), "replied_at": nil, "reply_message_id": nil})
				}
			}
		}
		save()
		writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row), "key": key,
			"message_id": msgID, "session_id": sid, "project_id": sid,
			"current_level": strOf(row, "current_level"), "approver_level": level,
			"requested_approver": requestedApprover, "reassigned": reassigned,
			"completed": completedNow, "approval_counts": approvalCounts(d),
			"boss_pending": approvalCounts(d)["boss_pending"]})
	case "my_approval_queue", "approval_queue":
		if c.remindOverdueReceipts() {
			save()
		}
		// 只返回当前登录成员待处理（current_level=本人且未决，含待补理由）；老板只助理提交。
		queue := c.myApprovalQueue()
		overdue := 0
		for _, r := range queue {
			if r["overdue"] == true {
				overdue++
			}
		}
		writeJSON(w, map[string]any{"ok": true, "queue": queue, "approvals": queue,
			"count": len(queue), "my_queue_count": len(queue), "overdue_count": overdue,
			"boss_pending":         approvalListCounts(queue)["boss_pending"],
			"boss_pending_total":   approvalCounts(d)["boss_pending"],
			"approval_list_counts": approvalListCounts(queue),
			"receipt_queue":        c.myReceiptQueue(), "receipt_count": len(c.myReceiptQueue()),
			"approval_counts": approvalCounts(d), "server_time": nowBj()})
	case "approval_receipt", "approval_ack", "receipt_feedback", "my_receipt_queue":
		// 批准回执闭环：被批准人回馈已收到/已执行/已完成；my_receipt_queue 查自己待回馈。
		if c.remindOverdueReceipts() {
			save()
		}
		if action == "my_receipt_queue" {
			q := c.myReceiptQueue()
			writeJSON(w, map[string]any{"ok": true, "receipt_queue": q, "queue": q,
				"count": len(q), "server_time": nowBj()})
			return true
		}
		key := firstNonEmpty(inStr(input, "key", ""), inStr(input, "report_key", ""))
		var row map[string]any
		if key != "" {
			row = c.approvalByKey(key)
		}
		if row == nil && int64(num(input["id"])) != 0 {
			for _, x := range d.Approvals {
				if idOf(x) == int64(num(input["id"])) {
					row = x
				}
			}
		}
		if row == nil {
			tgFail(w, "缺少汇报key或事项不存在", 404)
			return true
		}
		if int64(num(row["reporter_id"])) != c.meID() {
			tgFail(w, "只有被批准人（汇报人）能回馈批准回执", 403)
			return true
		}
		stage := firstNonEmpty(inStr(input, "stage", ""),
			firstNonEmpty(inStr(input, "receipt_status", ""), inStr(input, "status", "")))
		if action == "approval_ack" && stage == "" {
			stage = "acknowledged"
		}
		changed, errText := applyApprovalReceipt(row, stage, me,
			inStr(input, "note", inStr(input, "body", "")))
		if errText != "" {
			tgFail(w, errText, 409)
			return true
		}
		if changed {
			appendApprovalHistory(row, map[string]any{"action": "receipt_" + strOf(row, "receipt_status"),
				"by_id": c.meID(), "by_name": strOf(me, "name"), "at": nowBj()})
			sid := int64(num(row["session_id"]))
			head := replyHeaderText(strOf(row, "mode"),
				firstNonEmpty(strOf(row, "task_name"), strOf(row, "title")), true, true)
			body := fmt.Sprintf("%s\n【批准回执·%s】key=%s 事项「%s」回馈人：%s，批准人：%s。批准闭环进度：%s。",
				head, receiptLabel(strOf(row, "receipt_status")), strOf(row, "key"),
				strOf(row, "title"), strOf(me, "name"), strOf(row, "receipt_approver_name"),
				receiptLabel(strOf(row, "receipt_status")))
			mid := c.postApprovalMessage(me, body, sid)
			if ap := c.memberByID(int64(num(row["receipt_approver_id"]))); ap != nil {
				c.addApprovalMention(ap, me, body, sid, mid, "approval_receipt_feedback")
			}
			if asst := c.assistant(); asst != nil && idOf(asst) != c.meID() {
				c.addApprovalMention(asst, me, body, sid, mid, "approval_receipt_feedback_cc")
			}
			save()
		}
		writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row),
			"receipt_status": strOf(row, "receipt_status"),
			"receipt_label":  receiptLabel(strOf(row, "receipt_status")),
			"changed":        changed, "receipt_queue": c.myReceiptQueue()})
	case "approvals", "approval_list", "report_approvals", "approval_get", "approval_status",
		"approval_upsert", "report_register", "approval_decide", "approval_approve", "approval_reject",
		"report_approve", "report_reject", "approval_confirm", "report_confirm", "approval_complete",
		"approval_supplement_reason", "approval_reason":
		// 结构化批准状态：手机直接读/写，不再只靠文字匹配；写入后签名变化推送 approval_changed
		key := firstNonEmpty(inStr(input, "key", ""), inStr(input, "report_key", ""))
		if key == "" {
			key = firstNonEmpty(r.URL.Query().Get("key"), r.URL.Query().Get("report_key"))
		}
		isWrite := action != "approvals" && action != "approval_list" && action != "report_approvals" &&
			action != "approval_get" && action != "approval_status"
		if !isWrite {
			status := firstNonEmpty(r.URL.Query().Get("status"), inStr(input, "status", ""))
			typ := normalizeApprovalType(firstNonEmpty(r.URL.Query().Get("type"), inStr(input, "type", inStr(input, "category", ""))))
			hasType := r.URL.Query().Get("type") != "" || inStr(input, "type", inStr(input, "category", "")) != ""
			sidQ, _ := strconv.ParseInt(r.URL.Query().Get("session_id"), 10, 64)
			if sidQ == 0 {
				sidQ = int64(num(input["session_id"]))
			}
			rows := c.approvalsList(status, key, sidQ, 200)
			if hasType {
				filtered := []map[string]any{}
				for _, row := range rows {
					if row["type"] == typ {
						filtered = append(filtered, row)
					}
				}
				rows = filtered
			}
			var single any
			if key != "" && len(rows) > 0 {
				single = rows[0]
			}
			writeJSON(w, map[string]any{"ok": true, "approvals": rows, "approval": single,
				"count": len(rows), "approval_counts": approvalCounts(d),
				"approval_list_counts": approvalListCounts(rows),
				"boss_pending":         approvalListCounts(rows)["boss_pending"],
				"boss_pending_total":   approvalCounts(d)["boss_pending"],
				"my_queue_count":       len(c.myApprovalQueue()), "server_time": nowBj()})
			return true
		}
		if action == "approval_upsert" || action == "report_register" {
			if key == "" {
				key = "rpt-" + randHexTG(6)
			}
			reporter := me
			if rid := int64(num(input["reporter_id"])); rid != 0 && (admin || c.isAssistantMember(me)) {
				if rm := c.memberByID(rid); rm != nil {
					reporter = rm
				}
			}
			typ := normalizeApprovalType(inStr(input, "type", inStr(input, "category", "report")))
			judgment := firstNonEmpty(inStr(input, "assistant_judgment", ""), inStr(input, "judgment", ""))
			// 服务器按链定层：普通成员直报老板改派其上级，绝不进 boss_pending；
			// 只有助理提交重大/偏离/漏洞（或带判断）才进老板。
			level := reporterLevel(strOf(reporter, "name"), strOf(reporter, "duty"))
			assistantToBoss := c.isAssistantMember(me) && idOf(reporter) == c.meID() &&
				(typ != "report" || judgment != "" || boolOf(input["assistant_submitted"]))
			if assistantToBoss {
				level = "老板"
			}
			if lvl := inStr(input, "current_level", ""); lvl != "" && lvl != "老板" &&
				(admin || c.isAssistantMember(me)) && chainReaches(strOf(reporter, "name"), lvl) {
				level = lvl
			}
			if ex := c.approvalByKey(key); ex != nil && !admin && !c.isAssistantMember(me) &&
				int64(num(ex["reporter_id"])) != c.meID() {
				tgFail(w, "该key已被他人事项占用，不能覆盖", 409)
				return true
			}
			row := c.upsertApprovalPending(key, firstNonEmpty(inStr(input, "title", ""), "汇报"),
				reporter, int64(num(input["session_id"])), int64(num(input["message_id"])), level, "api")
			row["type"] = typ
			row["risk"] = inStr(input, "risk", "")
			if b := inStr(input, "body", ""); b != "" {
				row["body"] = truncRunes(b, 2000)
			}
			if dm := int64(num(input["due_minutes"])); dm > 0 {
				row["due_at"] = time.Now().Add(time.Duration(dm) * time.Minute).Format("2006-01-02 15:04:05")
				row["due_minutes"] = dm
			}
			if assistantToBoss {
				row["assistant_submitted"] = true
				if judgment != "" {
					row["assistant_judgment"] = truncRunes(judgment, 1000)
				}
				if rs := strings.TrimSpace(inStr(input, "reason", "")); rs != "" {
					row["reason"] = truncRunes(rs, 500)
				}
				markBossReasonMissing(row, me) // 理由不齐=待补理由，不进 boss_pending
			} else {
				row["assistant_submitted"] = false
				row["assistant_judgment"] = nil
			}
			save()
			writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row),
				"approval_counts": approvalCounts(d), "boss_pending": approvalCounts(d)["boss_pending"]})
			return true
		}
		// 批准/驳回/补理由
		supplement := action == "approval_supplement_reason" || action == "approval_reason"
		approve := action == "approval_approve" || action == "report_approve" ||
			action == "approval_confirm" || action == "report_confirm" || action == "approval_complete"
		if action == "approval_decide" {
			dec := strings.ToLower(firstNonEmpty(inStr(input, "decision", ""), inStr(input, "status", "")))
			switch dec {
			case "approve", "approved", "已批准", "批准", "pass":
				approve = true
			case "reject", "rejected", "已驳回", "驳回":
				approve = false
			default:
				tgFail(w, "decision 须为 approve/reject", 400)
				return true
			}
		}
		var row map[string]any
		if key != "" {
			row = c.approvalByKey(key)
		}
		if row == nil && int64(num(input["id"])) != 0 {
			for _, x := range d.Approvals {
				if idOf(x) == int64(num(input["id"])) {
					row = x
				}
			}
		}
		if row == nil {
			if key == "" || supplement {
				tgFail(w, "缺少汇报key或事项不存在", 400)
				return true
			}
			// 未注册先建档再决定（手机端直接批准兼容）：汇报人未知，当前层=决定人
			var reporter map[string]any
			if rid := int64(num(input["reporter_id"])); rid != 0 {
				reporter = c.memberByID(rid)
			}
			if reporter == nil {
				tgFail(w, "事项不存在，先 report_submit 上报再批准/驳回", 404)
				return true
			}
			lvl := reporterLevel(strOf(reporter, "name"), strOf(reporter, "duty"))
			row = c.upsertApprovalPending(key, firstNonEmpty(inStr(input, "title", ""), "汇报"),
				reporter, int64(num(input["session_id"])), int64(num(input["message_id"])), lvl, "api")
			if t := inStr(input, "type", inStr(input, "category", "")); t != "" {
				row["type"] = normalizeApprovalType(t)
			}
		}
		if isTestApprovalRow(row) {
			tgFail(w, "测试残留已归档，不计待拍板，不能批准/驳回", 409)
			return true
		}
		// 已终局（完成/驳回/老板已决定/boss_decision 已记录）不重复决定：
		// 先于自批/层级检查返回 409，助理自报老板已批准事项不进自批死锁。
		if kind := approvalTerminalKind(row); kind != "" {
			finalizeTerminalApproval(row)
			save()
			if kind == "rejected" {
				tgFail(w, "已驳回，整改重报后再批准", 409)
			} else {
				tgFail(w, "已处理完（终局），不能重复决定", 409)
			}
			return true
		}
		reason := strings.TrimSpace(inStr(input, "reason", ""))
		judgment := firstNonEmpty(inStr(input, "assistant_judgment", ""), inStr(input, "judgment", ""))
		if reason == "" && judgment != "" {
			reason = judgment // 助理判断即理由
		}
		awaiting := effectiveAwaitingReason(row)
		origBy := int64(num(row["pending_decision_by_id"]))
		escalatedToAssistant := boolOf(row["escalated"]) && strOf(row, "current_level") == "助理"
		canSupplement := awaiting && ((c.meID() == origBy && !escalatedToAssistant) ||
			(escalatedToAssistant && c.isAssistantMember(me)) ||
			(origBy == 0 && c.isAssistantMember(me)))
		// 待补理由不与待老板并存：老板/他人不能越过待补理由直接批准驳回，只能等补理由人补齐
		if awaiting && !canSupplement {
			if escalatedToAssistant && supplement {
				tgFail(w, "已升级助理处理，原上级不能再决定", 403)
			} else if supplement {
				tgFail(w, "只有原上级能补理由", 403)
			} else {
				tgFail(w, "该事项待补理由（awaiting_reason），不是老板待拍板，补齐理由后才推进", 409)
			}
			return true
		}
		// 补理由：只有原上级（或已升级后的助理）带理由补齐才正式决定
		if supplement || (awaiting && reason != "") {
			if !awaiting {
				tgFail(w, "该事项不在待补理由状态", 409)
				return true
			}
			if reason == "" {
				w.WriteHeader(400)
				writeJSON(w, map[string]any{"ok": false, "status": "awaiting_reason",
					"error": "补理由不能为空，事项已存待补理由不丢", "approval": approvalRow(row)})
				return true
			}
			approve = strOf(row, "pending_decision") != "reject"
			appendApprovalHistory(row, map[string]any{"action": "supplement_reason", "reason": reason,
				"by_id": c.meID(), "by_name": strOf(me, "name"), "at": nowBj()})
			if judgment != "" && c.isAssistantMember(me) && approve {
				row["assistant_submitted"] = true
				row["assistant_judgment"] = truncRunes(judgment, 1000)
			}
			row = c.decideApproval(row, approve, me, reason, "", "api_supplement", int64(num(input["message_id"])))
			c.notifyApprovalNext(row, me, approve)
			save()
			writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row),
				"approval_counts": approvalCounts(d), "boss_pending": approvalCounts(d)["boss_pending"]})
			return true
		}
		if awaiting {
			// 补理由人再次无理由决定：仍待补理由，不推进、不改原决定
			writeJSON(w, map[string]any{"ok": true, "status": "awaiting_reason",
				"approval": approvalRow(row), "approval_counts": approvalCounts(d),
				"boss_pending": approvalCounts(d)["boss_pending"],
				"msg":          "已存待补理由，补理由后才正式批准进下一层/驳回退回"})
			return true
		}
		// 层级门禁：只允许 current_level 对应人决定，跳级/自批 403
		// 老板对 boss_pending（当前层老板、助理提交、理由齐全）可直接批准/驳回，理由可选
		if !admin && int64(num(row["reporter_id"])) == c.meID() && int64(num(row["reporter_id"])) != 0 {
			tgFail(w, "不能批准自己的汇报", 403)
			return true
		}
		level := strOf(row, "current_level")
		if level != canonicalLevelName(me) {
			if boolOf(row["escalated"]) && level == "助理" {
				tgFail(w, "已升级助理处理，原上级不能再决定", 403)
			} else {
				tgFail(w, "当前层为「"+level+"」，由该层批准，不能跳级", 403)
			}
			return true
		}
		// 非老板无理由：存待补理由不丢、不推进，返回 ok=true status=awaiting_reason
		if !admin && reason == "" {
			row = c.storeAwaitingReason(row, approve, int64(num(row["session_id"])),
				int64(num(input["message_id"])), true)
			save()
			writeJSON(w, map[string]any{"ok": true, "status": "awaiting_reason",
				"approval": approvalRow(row), "approval_counts": approvalCounts(d),
				"boss_pending": approvalCounts(d)["boss_pending"],
				"msg":          "已存待补理由，补理由后才正式批准进下一层/驳回退回"})
			return true
		}
		// 助理批准时带判断/重大类型/显式提交标记 → 提交老板；普通批准直接完成
		if c.isAssistantMember(me) && approve &&
			(judgment != "" || normalizeApprovalType(strOf(row, "type")) != "report" || boolOf(input["assistant_submitted"])) {
			row["assistant_submitted"] = true
			if judgment != "" {
				row["assistant_judgment"] = truncRunes(judgment, 1000)
			}
		}
		row = c.decideApproval(row, approve, me, reason, "", "api", int64(num(input["message_id"])))
		c.notifyApprovalNext(row, me, approve)
		save()
		writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row),
			"approval_counts": approvalCounts(d), "boss_pending": approvalCounts(d)["boss_pending"]})
	case "boss_decision_record", "main_chat_decision":
		// 主聊天拍板同步：老板在主聊天批准/不批准后，助理（或老板）把决定同步服务器，
		// 手机待拍板随之移出。仅 boss_pending（助理提交、current_level=老板、未决）可记录，
		// 下层事项不能借此跳级；决定人记老板，记录人记调用者。
		if !admin && !isBossLevel(me) && !c.isAssistantMember(me) {
			tgFail(w, "只有助理或老板能同步主聊天拍板", 403)
			return true
		}
		dec := strings.ToLower(strings.TrimSpace(firstNonEmpty(inStr(input, "decision", ""), inStr(input, "boss_decision", ""))))
		var approve bool
		switch dec {
		case "approve", "approved", "已批准", "批准", "pass":
			approve = true
		case "reject", "rejected", "已驳回", "驳回", "不批准":
			approve = false
		default:
			tgFail(w, "decision 须为 approve/reject", 400)
			return true
		}
		key := firstNonEmpty(inStr(input, "key", ""), inStr(input, "report_key", ""))
		if key == "" {
			key = firstNonEmpty(r.URL.Query().Get("key"), r.URL.Query().Get("report_key"))
		}
		var row map[string]any
		if key != "" {
			row = c.approvalByKey(key)
		}
		if row == nil && int64(num(input["id"])) != 0 {
			for _, x := range d.Approvals {
				if idOf(x) == int64(num(input["id"])) {
					row = x
				}
			}
		}
		if row == nil {
			tgFail(w, "缺少汇报key或事项不存在", 404)
			return true
		}
		if approvalTerminalKind(row) != "" {
			finalizeTerminalApproval(row)
			save()
			tgFail(w, "老板已拍板，不能重复记录", 409)
			return true
		}
		if !isBossPendingRow(row) {
			tgFail(w, "该事项不是老板待拍板（boss_pending），下层事项不能用主聊天拍板跳级", 409)
			return true
		}
		source := strings.TrimSpace(firstNonEmpty(inStr(input, "source", ""),
			firstNonEmpty(inStr(input, "boss_decision_source", ""), inStr(input, "decision_source", ""))))
		if source == "" {
			source = "main_chat"
		}
		source = truncRunes(source, 64)
		reason := strings.TrimSpace(inStr(input, "reason", ""))
		msgID := c.recordBossDecision(row, approve, reason, source)
		save()
		writeJSON(w, map[string]any{"ok": true, "approval": approvalRow(row), "key": strOf(row, "key"),
			"boss_decision": strOf(row, "boss_decision"), "boss_decision_source": source,
			"boss_decided_at": row["boss_decided_at"], "message_id": msgID,
			"approval_counts": approvalCounts(d), "boss_pending": approvalCounts(d)["boss_pending"]})
	case "pending_mentions":
		// 助理2分钟提醒监督：只读列出 pending/acked 且 must_reply 的提及（老板/助理可读）
		if !admin && (c.assistant() == nil || c.meID() != idOf(c.assistant())) {
			tgFail(w, "只有老板/助理可读", 403)
			return true
		}
		sinceID, _ := strconv.ParseInt(r.URL.Query().Get("since_id"), 10, 64)
		rows := []map[string]any{}
		for _, mn := range d.Mentions {
			st := strOf(mn, "status")
			// 2分钟提醒候选只收 must_reply 未回复；rule/通知类 pending 不进候选防误提醒
			if num(mn["must_reply"]) == 0 || !(st == "pending" || st == "acked") ||
				boolOf(mn["archived"]) || isPlaceholderMember(c.memberByID(int64(num(mn["to_member_id"])))) {
				continue
			}
			if sinceID > 0 && idOf(mn) <= sinceID {
				continue
			}
			rows = append(rows, map[string]any{"id": idOf(mn), "message_id": int64(num(mn["message_id"])),
				"to_member_id": int64(num(mn["to_member_id"])), "from_member_id": int64(num(mn["from_member_id"])),
				"status": st, "must_reply": num(mn["must_reply"]) != 0,
				"trigger_type": mn["trigger_type"], "session_id": int64(num(mn["session_id"])),
				"created_at": mn["created_at"]})
		}
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) < idOf(rows[j]) })
		writeJSON(w, map[string]any{"ok": true, "mentions": rows, "count": len(rows),
			"reminder_candidates": rows, "server_time": nowBj()})
	case "mention_status", "message_status_update", "work_status":
		// 结构化状态上报：成员只能报自己的提及，服务器校验 message/task/reply 真实绑定，不许假状态
		mnID := int64(num(input["mention_id"]))
		if mnID == 0 {
			mnID, _ = strconv.ParseInt(r.URL.Query().Get("mention_id"), 10, 64)
		}
		want := inStr(input, "status", "")
		alias := map[string]string{"已收到": "acked", "ack": "acked", "处理中": "processing", "doing": "processing", "已回复": "replied", "已完成": "completed", "done": "completed"}
		if a, ok := alias[want]; ok {
			want = a
		}
		if mnID == 0 || (want != "acked" && want != "processing" && want != "replied" && want != "completed") {
			tgFail(w, "缺少 mention_id 或状态须为 acked/processing/replied/completed", 400)
			return true
		}
		var mn map[string]any
		for _, x := range d.Mentions {
			if idOf(x) == mnID {
				mn = x
			}
		}
		if mn == nil {
			tgFail(w, "mention_id 不存在", 404)
			return true
		}
		if int64(num(mn["to_member_id"])) != c.meID() && !admin {
			tgFail(w, "只能上报自己提及的状态", 403)
			return true
		}
		var origMsg map[string]any
		for _, m := range d.Messages {
			if idOf(m) == int64(num(mn["message_id"])) {
				origMsg = m
			}
		}
		if origMsg == nil {
			tgFail(w, "提及绑定的消息不存在，状态卡在消息绑定", 409)
			return true
		}
		if v := int64(num(input["message_id"])); v != 0 && v != idOf(origMsg) {
			tgFail(w, "message_id 与 mention 绑定不一致", 409)
			return true
		}
		if v := int64(num(input["task_id"])); v != 0 && v != int64(num(origMsg["task_id"])) {
			tgFail(w, "task_id 与消息绑定不一致", 409)
			return true
		}
		replyID := int64(num(input["reply_message_id"]))
		if want == "replied" || want == "completed" {
			if replyID == 0 {
				replyID = int64(num(mn["reply_message_id"]))
			}
			var rm map[string]any
			for _, m := range d.Messages {
				if idOf(m) == replyID {
					rm = m
				}
			}
			if rm == nil || int64(num(rm["member_id"])) != int64(num(mn["to_member_id"])) {
				tgFail(w, "已回复/已完成须带本人真实 reply_message_id，不许假完成", 409)
				return true
			}
		}
		now := nowBj()
		if strOf(mn, "acked_at") == "" {
			mn["acked_at"] = now
		}
		if strOf(mn, "status") == "pending" {
			mn["status"] = "acked"
		}
		mn["work_status"] = want
		mn["work_status_at"] = now
		if want == "replied" || want == "completed" {
			mn["status"] = "replied"
			if strOf(mn, "replied_at") == "" {
				mn["replied_at"] = now
			}
			mn["reply_message_id"] = replyID
		}
		if want == "completed" && int64(num(origMsg["task_id"])) != 0 {
			for _, t := range d.Tasks {
				if idOf(t) == int64(num(origMsg["task_id"])) {
					t["status"] = "done"
					t["updated_at"] = now
					t["completed_at"] = now
					t["completed_by"] = c.meID()
				}
			}
		}
		save()
		trk := c.trackingForMessage(origMsg)
		trk["ok"] = true
		trk["mention_id"] = mnID
		trk["work_status"] = want
		writeJSON(w, trk)
	case "task_tracking", "message_tracking":
		mid, _ := strconv.ParseInt(r.URL.Query().Get("message_id"), 10, 64)
		if mid == 0 {
			mid = int64(num(input["message_id"]))
		}
		tid, _ := strconv.ParseInt(r.URL.Query().Get("task_id"), 10, 64)
		if tid == 0 {
			tid = int64(num(input["task_id"]))
		}
		var msg map[string]any
		for _, m := range d.Messages {
			if idOf(m) == mid || (tid != 0 && int64(num(m["task_id"])) == tid) {
				msg = m
				break
			}
		}
		if msg == nil {
			tgFail(w, "消息/任务不存在", 404)
			return true
		}
		out := c.trackingForMessage(msg)
		out["ok"] = true
		writeJSON(w, out)
	case "sync":
		etag := fmt.Sprintf("\"%x\"", tgSignature(d))
		w.Header().Set("ETag", etag)
		if r.Header.Get("If-None-Match") == etag {
			w.WriteHeader(304)
			return true
		}
		pend := 0
		for _, mn := range d.Mentions {
			if int64(num(mn["to_member_id"])) == c.meID() && mentionOpen(mn) {
				pend++
			}
		}
		writeJSON(w, map[string]any{"ok": true, "etag": etag, "signature": fmt.Sprintf("%x", tgSignature(d)), "max_message_id": maxRowID(d.Messages), "max_mention_id": maxRowID(d.Mentions), "pending_mentions": pend, "boss_pending": approvalCounts(d)["boss_pending"], "unread_count": approvalCounts(d)["unread"], "free_chat_enabled": d.FreeChatEnabled, "lan_url": fmt.Sprintf("http://%s:%d", lanIP(), Port), "server_version": Version, "server_time": nowBj()})
	case "overview", "boss_overview":
		// 老板总览：一眼看谁收到/谁讨论/进度卡点负责人/最终结果/待拍板
		pendingBy := map[int64][]map[string]any{}
		for _, mn := range d.Mentions {
			if strings.Contains(strings.ToLower(strOf(mn, "body")), "sync-test") {
				continue // 测试残留提及不计待回复/未读
			}
			if mentionOpen(mn) && !isPlaceholderMember(c.memberByID(int64(num(mn["to_member_id"])))) {
				pendingBy[int64(num(mn["to_member_id"]))] = append(pendingBy[int64(num(mn["to_member_id"]))], mn)
			}
		}
		members := append([]map[string]any{}, d.Members...)
		sortByID(members)
		mout := []map[string]any{}
		for _, m := range members {
			pend := pendingBy[idOf(m)]
			var oldest any
			triggers := map[string]int{}
			for _, mn := range pend {
				triggers[strOf(mn, "trigger_type")]++
				if oldest == nil || strOf(mn, "created_at") < oldest.(string) {
					oldest = mn["created_at"]
				}
			}
			connected, _, presenceMode, _, _ := ssePresence(scope, m)
			mout = append(mout, map[string]any{"id": idOf(m), "name": m["name"], "role": m["role"], "duty": m["duty"],
				"online": presenceOnline(scope, m), "connected": connected, "presence_mode": presenceMode,
				"pending_mentions": len(pend), "pending_triggers": triggers, "oldest_pending_at": oldest})
		}
		var discInfo any
		if act := c.activeDiscussion(); act != nil {
			participants := []map[string]any{}
			for _, mn := range d.Mentions {
				if int64(num(mn["session_id"])) == idOf(act) && strOf(mn, "trigger_type") == "discussion" {
					name := ""
					if u := c.memberByID(int64(num(mn["to_member_id"]))); u != nil {
						name = strOf(u, "name")
					}
					participants = append(participants, map[string]any{"member_id": int64(num(mn["to_member_id"])),
						"name": name, "status": mn["status"], "must_reply": num(mn["must_reply"]) != 0})
				}
			}
			discInfo = map[string]any{"id": idOf(act), "title": act["title"], "status": act["status"],
				"created_at": act["created_at"], "updated_at": act["updated_at"], "participants": participants}
		}
		splitCounts := map[string]int{}
		splits := []map[string]any{}
		srows := append([]map[string]any{}, d.SplitRequests...)
		sort.SliceStable(srows, func(i, j int) bool { return idOf(srows[i]) > idOf(srows[j]) })
		for _, r := range srows {
			splitCounts[strOf(r, "status")]++
			if len(splits) < 10 {
				splits = append(splits, c.splitDetail(r))
			}
		}
		taskCounts := map[string]int{}
		for _, t := range d.Tasks {
			taskCounts[strOf(t, "status")]++
		}
		channelCounts := map[string]int{"chat": 0, "discussion": 0, "report": 0}
		reports := []map[string]any{}
		decisions := []map[string]any{}
		msgs := append([]map[string]any{}, d.Messages...)
		sortByID(msgs)
		for _, m := range msgs {
			ch := messageChannel(d, m)
			channelCounts[ch]++
			name := ""
			if u := c.memberByID(int64(num(m["member_id"]))); u != nil {
				name = strOf(u, "name")
			}
			row := map[string]any{"id": idOf(m), "name": name, "body": m["body"], "channel": ch,
				"session_id": int64(num(m["session_id"])), "created_at": m["created_at"]}
			for k, v := range approvalMarkersForMessage(d, m) {
				row[k] = v
			}
			if ch == "report" {
				reports = append(reports, row)
			}
			// 重大关键词消息只作参考列表（major_report_messages），不算待拍板；
			// 待拍板只认结构化 boss_pending，避免关键词消息凑出假待拍板数。
			body := strOf(m, "body")
			major := false
			for _, kw := range []string{"花钱", "付款", "对外发送", "隐私", "不可逆", "删除数据", "改规则", "换服务器", "换令牌", "方向改变", "重大事项", "请老板拍板", "需要老板批准"} {
				if strings.Contains(body, kw) {
					major = true
				}
			}
			if major && row["is_test"] != true && row["processed"] != true &&
				(strings.Contains(body, "拍板") || strings.Contains(body, "批准") || strings.Contains(body, "重大事项") || strings.Contains(body, "报告群主")) {
				row["decision_level"] = "boss_major"
				decisions = append(decisions, row)
			}
		}
		if len(reports) > 10 {
			reports = reports[len(reports)-10:]
		}
		if len(decisions) > 10 {
			decisions = decisions[len(decisions)-10:]
		}
		// 老板总览待批准只算助理提交、理由齐全（boss_pending），全量不截断，计数与列表一致；
		// 下层未决另列 awaiting_approvals，待补理由另列 awaiting_reason_approvals，互不并存冒充。
		awaiting := []map[string]any{}
		bossPending := []map[string]any{}
		awaitingReasonRows := []map[string]any{}
		for _, row := range c.approvalsList("", "", 0, 0) {
			if row["awaiting_approval"] == true {
				awaiting = append(awaiting, row)
			}
			if row["boss_pending"] == true {
				bossPending = append(bossPending, row)
			}
			if row["awaiting_reason"] == true {
				awaitingReasonRows = append(awaitingReasonRows, row)
			}
		}
		ovAppr := []map[string]any{}
		if r.URL.Query().Get("lite") != "1" {
			ovAppr = c.approvalsList("", "", 0, 100)
		}
		writeJSON(w, map[string]any{"ok": true, "members": mout, "active_discussion": discInfo,
			"channel_counts": channelCounts, "split_counts": splitCounts, "splits": splits,
			"task_counts": taskCounts, "latest_reports": reports,
			"pending_decisions": bossPending, "major_report_messages": decisions,
			"approvals": ovAppr, "approval_list_counts": approvalListCounts(ovAppr),
			"pending_approvals":      bossPending,
			"boss_pending_approvals": bossPending, "awaiting_approvals": awaiting,
			"awaiting_reason_approvals": awaitingReasonRows,
			"awaiting_reason_count":     len(awaitingReasonRows),
			"boss_pending":              len(bossPending), "boss_pending_total": approvalCounts(d)["boss_pending"],
			"unread_count": approvalCounts(d)["unread"], "my_queue_count": len(c.myApprovalQueue()),
			"approval_counts": approvalCounts(d), "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec,
			"server_time": nowBj()})
	case "sessions":
		if c.ensureGroupSessions() {
			save()
		}
		kinds := []string{"chat", "task", "discussion", modeTotalDivision}
		if k := r.URL.Query().Get("kind"); k != "" {
			if normalizeMode(k) == modeTotalDivision {
				k = modeTotalDivision
			}
			kinds = []string{k}
		} else if normalizeMode(r.URL.Query().Get("mode")) == modeTotalDivision ||
			r.URL.Query().Get("channel") == modeTotalDivision {
			kinds = []string{modeTotalDivision}
		}
		out := []map[string]any{}
		for _, kind := range kinds {
			var histCount, histLast int64
			var histAt any
			// 总分工与普通聊天一样按 Messages 计数/最后消息，不能拿 Tasks 凑
			rows := d.Messages
			if kind != "chat" && kind != modeTotalDivision {
				rows = d.Tasks
			}
			for _, x := range rows {
				if int64(num(x["session_id"])) == 0 {
					histCount++
					if idOf(x) > histLast {
						histLast = idOf(x)
						histAt = x["created_at"]
					}
				}
			}
			// 总分工不造 id0「历史任务」假行（与讨论一样只列真实会话）
			if kind != "discussion" && kind != modeTotalDivision {
				title := "历史对话"
				if kind != "chat" {
					title = "历史任务"
				}
				row0 := map[string]any{"id": int64(0), "kind": kind, "title": title,
					"item_count": histCount, "last_item_id": histLast, "updated_at": histAt, "status": "active"}
				if kind == "chat" {
					row0["title"] = "总聊天"
					row0["scope"] = "general"
					row0["chat_scope"] = "general"
					row0["is_general"] = true
					row0["project_id"] = int64(0)
					row0["pinned"] = true
					row0["pin_order"] = float64(0)
					row0["sort_order"] = float64(0)
					row0["protected"] = true
					row0["deletable"] = false
					row0["member_names"] = []any{"老板", "助理", "凤雏", "卧龙", "颜良", "文丑", "子龙", "潘凤", "马超"}
				}
				out = append(out, row0)
			}
			sess := []map[string]any{}
			for _, s := range d.Sessions {
				if isGroupSession(s) && !c.canAccessGroup(s) {
					continue // 跨组会话不在列表出现（含最后消息预览）
				}
				if kind == modeTotalDivision {
					if isTotalDivisionSession(s) {
						sess = append(sess, s)
					}
				} else if strOf(s, "kind") == kind && !isTotalDivisionSession(s) {
					sess = append(sess, s)
				}
			}
			sort.SliceStable(sess, func(i, j int) bool {
				// 置顶固定顺序：技术组(1)、测试组(2) 在普通项目会话前，不被挤下去
				pi, pj := num(sess[i]["pin_order"]), num(sess[j]["pin_order"])
				gi, gj := isGroupSession(sess[i]), isGroupSession(sess[j])
				if gi != gj {
					return gi
				}
				if gi && gj && pi != pj {
					return pi < pj
				}
				if strOf(sess[i], "updated_at") != strOf(sess[j], "updated_at") {
					return strOf(sess[i], "updated_at") > strOf(sess[j], "updated_at")
				}
				return idOf(sess[i]) > idOf(sess[j])
			})
			for _, s := range sess {
				var cnt, last int64
				for _, x := range rows {
					if int64(num(x["session_id"])) == idOf(s) {
						cnt++
						if idOf(x) > last {
							last = idOf(x)
						}
					}
				}
				cp := map[string]any{}
				for k, v := range s {
					cp[k] = v
				}
				cp["item_count"] = cnt
				cp["last_item_id"] = last
				if kind == modeTotalDivision {
					// 真实总分工会话：四处口径一致，计数/最后消息按 Messages
					cp["kind"] = modeTotalDivision
					cp["mode"] = modeTotalDivision
					cp["partition"] = modeTotalDivision
					cp["channel"] = modeTotalDivision
					cp["message_count"] = cnt
					cp["last_message_id"] = last
				}
				for _, x := range rows {
					if int64(num(x["session_id"])) == idOf(s) && idOf(x) == last && x["created_at"] != nil {
						cp["updated_at"] = x["created_at"]
						if kind == modeTotalDivision || kind == "chat" {
							cp["last_message_id"] = last
							cp["last_message_at"] = x["created_at"]
							cp["last_message_body"] = x["body"]
							cp["last_message"] = x["body"]
						}
					}
				}
				if kind == "chat" && strOf(s, "group_scope") == "" {
					cp["scope"] = "project"
					cp["chat_scope"] = "project"
					cp["is_general"] = false
				}
				cp["project_id"] = idOf(s)
				if strOf(cp, "status") == "" {
					cp["status"] = "active"
				}
				var pendReply, pendDecision int64
				for _, mn := range d.Mentions {
					if strings.Contains(strings.ToLower(strOf(mn, "body")), "sync-test") {
						continue
					}
					if int64(num(mn["session_id"])) == idOf(s) && mentionOpen(mn) && num(mn["must_reply"]) != 0 {
						pendReply++
					}
				}
				// 项目待批准红字/未读只算助理提交老板理由齐全（boss_pending）；
				// 下层未决、待补理由、未读事项另计，不拿提及数凑假未读。测试残留全排除。
				var awaitingCnt, awaitingReasonCnt, unreadCnt int64
				for _, r := range d.Approvals {
					if int64(num(r["session_id"])) != idOf(s) || isTestApprovalRow(r) {
						continue
					}
					if isBossPendingRow(r) {
						pendDecision++
					}
					if isAwaitingDecision(r) && !effectiveAwaitingReason(r) {
						awaitingCnt++
					}
					if effectiveAwaitingReason(r) {
						awaitingReasonCnt++
					}
					if !approvalRead(r) {
						unreadCnt++
					}
				}
				cp["pending_reply"] = pendReply
				cp["pending_mention_count"] = pendReply
				cp["pending_decision"] = pendDecision
				cp["boss_pending"] = pendDecision
				cp["pending_approvals"] = pendDecision
				cp["awaiting_approvals"] = awaitingCnt
				cp["awaiting_reason_count"] = awaitingReasonCnt
				cp["unread_count"] = pendDecision
				cp["boss_unread_count"] = pendDecision
				cp["report_unread_count"] = unreadCnt
				if kind == "discussion" && strOf(s, "status") == "" {
					cp["status"] = "closed"
				}
				out = append(out, cp)
			}
		}
		writeJSON(w, map[string]any{"ok": true, "sessions": out})
	case "session_create":
		// 总分工：kind=total_division 或 mode=total_division（及 partition/channel 别名）
		// 都建专属会话，绝不降级成普通 chat 串话
		if explicitTotalDivision(input) {
			row := c.createTotalDivisionSession(inStr(input, "title", ""))
			save()
			writeJSON(w, map[string]any{"ok": true, "session": row,
				"session_id": idOf(row), "kind": modeTotalDivision,
				"mode": modeTotalDivision, "partition": modeTotalDivision,
				"channel": modeTotalDivision})
			return true
		}
		kind := "chat"
		switch inStr(input, "kind", "chat") {
		case "task", "discussion":
			kind = inStr(input, "kind", "chat")
		}
		defTitle := "新项目"
		if kind == "task" {
			defTitle = "新任务"
		} else if kind == "discussion" {
			defTitle = "新讨论"
		}
		row := map[string]any{"id": nextID(d.Sessions), "kind": kind,
			"title":      truncRunes(firstNonEmpty(inStr(input, "title", ""), defTitle), 128),
			"creator_id": c.meID(), "created_at": nowBj(), "updated_at": nowBj()}
		row["status"] = "active"
		row["project_id"] = row["id"]
		d.Sessions = append(d.Sessions, row)
		save()
		writeJSON(w, map[string]any{"ok": true, "session": row})
	case "session_delete":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["session_id"]))
		}
		if id <= 0 {
			tgFail(w, "总聊天不可删除", 400)
			return true
		}
		if target := c.sessionByID(id); isGroupSession(target) {
			tgFail(w, "技术组/测试组是固定分组群，不可删除", 400)
			return true
		}
		found := false
		var keepS []map[string]any
		for _, x := range d.Sessions {
			if idOf(x) == id {
				found = true
			} else {
				keepS = append(keepS, x)
			}
		}
		if !found {
			tgFail(w, "会话不存在", 404)
			return true
		}
		d.Sessions = keepS
		filter := func(rows []map[string]any) []map[string]any {
			var k []map[string]any
			for _, x := range rows {
				if int64(num(x["session_id"])) != id {
					k = append(k, x)
				}
			}
			return k
		}
		beforeM, beforeMn := len(d.Messages), len(d.Mentions)
		d.Messages = filter(d.Messages)
		d.Mentions = filter(d.Mentions)
		d.Discussions = filter(d.Discussions)
		d.Tasks = filter(d.Tasks)
		normalizeDB(d)
		save()
		writeJSON(w, map[string]any{"ok": true, "deleted_session_id": id, "deleted_messages": beforeM - len(d.Messages), "deleted_mentions": beforeMn - len(d.Mentions)})
	case "templates":
		if r.Method == "POST" {
			id := nextID(d.Templates)
			d.Templates = append(d.Templates, map[string]any{"id": id, "title": truncRunes(inStr(input, "title", ""), 255),
				"detail": inStr(input, "detail", ""), "priority": cleanPriority(inStr(input, "priority", "normal")),
				"creator_id": c.meID(), "created_at": nowBj()})
			save()
			writeJSON(w, map[string]any{"ok": true, "id": id})
			return true
		}
		rows := append([]map[string]any{}, d.Templates...)
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		writeJSON(w, map[string]any{"ok": true, "templates": rows})
	case "template_delete":
		var keep []map[string]any
		for _, t := range d.Templates {
			if idOf(t) != int64(num(input["id"])) {
				keep = append(keep, t)
			}
		}
		d.Templates = keep
		normalizeDB(d)
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "admin_add_member":
		if !needAdmin() {
			return true
		}
		name := inStr(input, "name", "")
		if name == "" || strings.Contains(name, "@") {
			tgFail(w, "名字不正确", 400)
			return true
		}
		for _, m := range d.Members {
			if strOf(m, "name") == name {
				tgFail(w, "名字已存在", 409)
				return true
			}
		}
		token := "tg_" + randHexTG(24)
		id := nextID(d.Members)
		d.Members = append(d.Members, map[string]any{"id": id, "name": name, "role": "member",
			"duty": inStr(input, "duty", ""), "token_hash": sha256Hex(token), "quota": nil,
			"last_seen": nil, "verified_at": nil, "token_issued_at": nowBj(), "created_at": nowBj()})
		save()
		writeJSON(w, map[string]any{"ok": true, "member": map[string]any{"id": id, "name": name, "duty": inStr(input, "duty", ""), "token": token}, "token": token})
	case "rename_member", "admin_rename_member", "admin_update_member":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		name := inStr(input, "name", "")
		old := c.memberByID(id)
		if old == nil {
			tgFail(w, "成员不存在", 404)
			return true
		}
		if name == "" || strings.Contains(name, "@") || name == "所有人" || name == "全部" {
			tgFail(w, "名字不正确", 400)
			return true
		}
		for _, m := range d.Members {
			if strOf(m, "name") == name && idOf(m) != id {
				tgFail(w, "名字已存在", 409)
				return true
			}
		}
		oldName := strOf(old, "name")
		old["name"] = name
		for _, f := range []string{"duty", "title", "responsibility", "supervisor", "performance_supervisor"} {
			if _, has := input[f]; has {
				old[f] = truncRunes(inStr(input, f, ""), 500)
			}
		}
		// 岗位字段与 duty 同步：duty 是成员下次唤醒收到的分工文本
		if t := strOf(old, "title"); t != "" && !strings.Contains(strOf(old, "duty"), t) {
			old["duty"] = strings.TrimSpace(t + "：" + strOf(old, "responsibility") + " 上级：" + strOf(old, "supervisor") + " 绩效上级：" + strOf(old, "performance_supervisor"))
		}
		c.saveMemory(fmt.Sprintf("成员「%s」分工已更新：岗位%s，职责%s，上级%s，绩效上级%s，以最新为准。", name, strOf(old, "title"), strOf(old, "responsibility"), strOf(old, "supervisor"), strOf(old, "performance_supervisor")), "member")
		if oldName != name {
			c.saveMemory(fmt.Sprintf("成员「%s」已改名为「%s」，@%s就是叫他，以最新名字为准。", oldName, name, name), "member")
		}
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "admin_remove_member", "admin_delete_member":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		m := c.memberByID(id)
		if m == nil {
			tgFail(w, "成员不存在", 404)
			return true
		}
		if strOf(m, "role") == "admin" {
			tgFail(w, "群主不能删除", 403)
			return true
		}
		for _, mn := range d.Mentions {
			if int64(num(mn["to_member_id"])) == id && mentionOpen(mn) {
				mn["status"] = "closed"
				mn["closed_reason"] = "member_removed"
				mn["closed_at"] = nowBj()
			}
		}
		var keepW, keepM []map[string]any
		for _, ch := range d.WakeChannels {
			if int64(num(ch["member_id"])) != id {
				keepW = append(keepW, ch)
			}
		}
		for _, x := range d.Members {
			if idOf(x) != id {
				keepM = append(keepM, x)
			}
		}
		d.WakeChannels, d.Members = keepW, keepM
		normalizeDB(d)
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "admin_wake_rotate", "wake_rotate":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		m := c.memberByID(id)
		if m == nil || strOf(m, "role") == "admin" {
			tgFail(w, "成员不正确", 404)
			return true
		}
		wakeID := "wake_" + randHexTG(24)
		found := false
		for _, ch := range d.WakeChannels {
			if int64(num(ch["member_id"])) == id {
				ch["wake_id_hash"] = sha256Hex(wakeID)
				ch["updated_at"] = nowBj()
				found = true
			}
		}
		if !found {
			d.WakeChannels = append(d.WakeChannels, map[string]any{"id": nextID(d.WakeChannels),
				"member_id": id, "wake_id_hash": sha256Hex(wakeID), "wake_version": int64(0),
				"poll_seq": int64(0), "last_polled_at": nil, "created_at": nowBj(), "updated_at": nowBj()})
		}
		save()
		writeJSON(w, map[string]any{"ok": true, "wake_id": wakeID,
			"wake_state_url": fmt.Sprintf("api.php?action=wake_state&wake_id=%s&since_version=0&wait=25", wakeID),
			"example":        map[string]any{"wake_version": 0, "has_work": false}})
	case "admin_wake_status", "wake_status":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		if id == 0 {
			id, _ = strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
		}
		var channel any
		for _, ch := range d.WakeChannels {
			if int64(num(ch["member_id"])) == id {
				lp := strOf(ch, "last_polled_at")
				channel = map[string]any{"member_id": id, "wake_version": int64(num(ch["wake_version"])),
					"last_polled_at": ch["last_polled_at"],
					"connected":      lp != "" && time.Since(parseBj(lp)) < 150*time.Second}
			}
		}
		writeJSON(w, map[string]any{"ok": true, "channel": channel})
	case "admin_reset_token":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		m := c.memberByID(id)
		if m == nil {
			tgFail(w, "成员不存在", 404)
			return true
		}
		token := "tg_" + randHexTG(24)
		m["token_hash"] = sha256Hex(token)
		m["token_issued_at"] = nowBj()
		m["verified_at"] = nil
		m["last_seen"] = nil
		save()
		writeJSON(w, map[string]any{"ok": true, "token": token})
	case "admin_set_quota":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		if m := c.memberByID(id); m != nil {
			if input["quota"] == nil {
				m["quota"] = nil
			} else {
				m["quota"] = fmt.Sprint(input["quota"])
			}
		}
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "set_duty":
		if !needAdmin() {
			return true
		}
		id := int64(num(input["id"]))
		if id == 0 {
			id = int64(num(input["member_id"]))
		}
		if m := c.memberByID(id); m != nil {
			m["duty"] = inStr(input, "duty", "")
		}
		save()
		writeJSON(w, map[string]any{"ok": true})
	case "admin_presence_control":
		handlePresenceControl(w, c, input)
	case "presence_ack":
		handlePresenceAck(w, c, input)
	case "admin_presence_commands":
		handlePresenceCommands(w, c)
	case "collab_status", "online_patrol", "shared_code_list", "shared_code_read", "shared_code_write", "shared_area_status", "shared_area_list", "shared_area_activity", "three_line_report":
		handleCollab(w, c, action, input)
	case "system_opt_status", "reminder_automation_run", "acceptance_submit", "acceptance_list", "acceptance_update", "dashboard_status", "template_list", "template_get", "shared_checklist_set", "shared_checklist_get":
		handleSystemOpt(w, c, action, input)
	default:
		tgFail(w, "未知 action: "+action, 404)
	}
	return true
}

func truncRunes(s string, n int) string {
	r := []rune(s)
	if len(r) > n {
		return string(r[:n])
	}
	return s
}
func nilOrStr(s string) any {
	if s == "" {
		return nil
	}
	return s
}

// authMember 按成员令牌哈希找成员；Jarvis 控制令牌映射群主（不改主令牌）
func authMember(r *http.Request, d *DB) map[string]any {
	t := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	if t == "" {
		t = strings.TrimSpace(r.Header.Get("X-Token"))
	}
	if t == "" {
		return nil
	}
	if ctrlToken != "" && len(t) == len(ctrlToken) && subtle.ConstantTimeCompare([]byte(t), []byte(ctrlToken)) == 1 {
		for _, m := range d.Members {
			if strOf(m, "role") == "admin" {
				return m
			}
		}
		return nil
	}
	hs := sha256Hex(t)
	for _, m := range d.Members {
		if v := strOf(m, "token_hash"); len(v) == len(hs) && subtle.ConstantTimeCompare([]byte(v), []byte(hs)) == 1 {
			return m
		}
	}
	return nil
}

# Muse任务群成员 SSE 持久连接接入说明（电脑服务器 v1.4.8）

目标：五名成员全部一直在线、事件立即唤醒，**不通过轮询**。token 消耗不是限制，但不要无意义空转刷屏。

## 原理

- 服务器：`GET https://你的服务器地址.example.com/taskgroup/events`
  带 `Authorization: Bearer <你的成员令牌>`，建立一条 SSE 持久长连接。
- 连接建立后服务器主动推送 `hello` 当前摘要；之后新消息、@提及、回复、任务、拆分、规则、成员、群记忆、文件等变化都会立即推送事件（`message_created`、`mention_replied`、`task_changed`、`split_changed`、`rules_changed`、`member_changed`、`presence` 等）。
- 闲置时服务器每 15 秒只发一行 SSE keepalive 注释保活，不唤醒成员、不耗 token。
- **停用**旧 watch 长轮询（`my_inbox&wait=25` 循环）、周期 `heartbeat`、10 分钟定时检查和 `wake_state` 轮询。只保留 SSE watch。
- 在线状态以真实连接为准：有 SSE 连接显示 `connected=true, presence_mode=sse`；断开就真实变离线（过渡期 heartbeat 在 180 秒内会标 `presence_mode=heartbeat`）。不许伪造在线。

## 客户端

脚本：`taskgroup_sse_watch.py`（Python 标准库，无第三方依赖）。令牌只放环境变量或安全文件，绝不写进聊天、记忆、普通文件或日志。

```bash
# 先验证一次连接（只看 hello 摘要，不处理活）
TG_TOKEN=<你的成员令牌> python3 taskgroup_sse_watch.py --check-once

# 常开监听（推荐监督模式：崩溃自动重启、断线自动重连）
TG_TOKEN=<你的成员令牌> python3 taskgroup_sse_watch.py --supervise
```

行为：

1. 连接后收到 `hello` 摘要；摘要 `has_work=true` 或之后收到有活事件时，立即单次拉完整 `my_inbox`（含 mentions/tasks/split_requests、规则、群记忆、最近消息），输出一行 `WORK {json}` 唤醒成员处理。
2. hook 模式输出 WORK 后退出；**成员处理完必须立刻重新启动 `--supervise` 恢复监听**，否则就是真实离线。
3. 断线自动重连（指数退避 1→30 秒），带 `Last-Event-ID` 恢复；重连时服务器补发历史事件或 `resync` 当前摘要，不漏活。
4. `--continuous` 可持续监听，每批新活输出一行 WORK，同批活不重复刷屏。

## 硬性要求

- watch 进程必须常开；用 `--supervise` 或你环境等价的进程监督保证崩溃自动重启。
- 潘凤也必须从 10 分钟检查切到本持久连接，五人逐个以 `members` 接口的 `connected/presence_mode=sse` 验收。
- 若你的运行环境会杀后台进程、会话结束即回收子进程，连接会断、状态会真实显示离线——服务器无法替账号侧保证永不掉线；如实报告你的保活方式与限制，不要假装常开。
- 401 是令牌问题，不要改走浏览器验证；网络错误如实报告并靠自动重连恢复。

## 一键唤醒 / 一键离线 / 守护命令（老板控制面）

老板在软件里一键操作，服务器接口 `POST /taskgroup/api.php?action=admin_presence_control`，
`mode=wake_all|offline_all|wake_member|offline_member|restart_watch|reconnect|ping`。
全部只作用五名外部成员，不动老板和 Jarvis 助理，避免锁死控制面。

- **唤醒**：清除 `forced_offline`，`wake_version` 递增、`has_work=true`，SSE 推送 `wake` 事件；
  守护进程收到立即 ack 并拉完整 inbox 唤醒成员。未连接成员的 wake 状态保留，下次连接 hello 摘要可见。
- **离线**：设置 `forced_offline=true` 并立即关闭其 SSE 连接，状态真实 `offline / presence_mode=forced_offline`；
  期间连接返回 **423**，heartbeat 也不能变在线。守护进程收到 `offline` 或 423 后停止重连刷屏。
- **restart_watch / reconnect / ping**：SSE 推送命令，守护进程执行后 POST `presence_ack` 回 ack；
  命令带 id 防重放（重复 ack 幂等），老板可查审计 `admin_presence_commands`。
- 在线三要素：持久连接存在 + 守护 ack/pong 新鲜（服务器每 60 秒主动 ping）+ 未 forced_offline。
  `members` 显示 `connected/presence_mode/agent_version/connected_at/last_ack_at/last_error/forced_offline`。

### 本地监督自恢复（进程被杀也能拉起）

```bash
# cron / systemd timer / hook 每分钟调用一次：只查本地进程，不向服务器轮询
TG_TOKEN=<你的成员令牌> python3 taskgroup_sse_watch.py --ensure-local
```

### 明确限制（不假装完全控制）

- 强制离线后一键唤醒**不能隔空送达已完全断开的进程**：服务器保留 wake 状态，
  需成员监督进程在收到外部通知时重连、人工重启，或另有官方连接通道。
- 完全控制范围仅限任务群守护进程和服务器状态，不能控制成员账号本身、额度或安全审批。
- 若成员环境禁止后台/监督进程，或账号主人停用守护进程，服务器无法强行保持在线，状态会真实离线。

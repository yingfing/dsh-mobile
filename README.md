# DSH Mobile — Native Android Client for DeepSeek Harness

A native Android client for [DeepSeek Harness (DSH)](https://github.com/deepseek-ai/deepseek-harness), built with **Kotlin + Jetpack Compose + Material Design 3**.

**中文说明在下方 / Chinese documentation below.**

## Why this project? / 为什么写这个

DeepSeek Harness ships a great browser UI — but on a phone, a desktop web page is awkward. DSH Mobile ports the **exact same protocol the web UI uses** into a real native app. Distinguishing points compared to other DSH clients:

- **Zero server-side changes.** No plugins, no extra services. Your existing `npx @deepseek-ai/dsh web` stays untouched — the app talks to the very same HTTP/WebSocket endpoints your browser already uses.
- **Fully native.** Kotlin + Jetpack Compose + Material Design 3 (light/dark themes). No WebView wrapper, no cross-platform shell — the same stack and look-and-feel as [LibChecker](https://github.com/zhaobozhen/LibChecker).
- **True streaming.** Live token-by-token output via the mux WebSocket (`/api/events.mux`), handling `assistant/live-chunk` transient events (`text-delta` / `reasoning-delta`) exactly like the official frontend.
- **Protocol-complete, source-derived.** Every wire format below was reverse-engineered from the official `@deepseek-ai/dsh` npm package and the `deepseek-harness` source tree — not guessed.

## Features / 功能

- One-step connection: paste the full URL printed by `dsh web` (address + token auto-parsed); config persisted locally
- Session list with running / completed / blank status
- Chat with real streaming output, reasoning ("thinking") display, tool call & result rows
- Approval cards (allow-once / reject) and question cards (option buttons or custom text) via `/api/respond`
- Cancel a running turn

## Quick start / 快速开始

1. Start DSH on your computer (default `127.0.0.1:3080`). To let your phone reach it over LAN, either:
   - bind your LAN IP: `npx @deepseek-ai/dsh web --host 192.168.x.x` (wildcard `0.0.0.0` is rejected by DSH by design), **or**
   - keep the default bind and add a Windows port proxy:
     ```
     netsh interface portproxy add v4tov4 listenaddress=<LAN-IP> listenport=3080 connectaddress=127.0.0.1 connectport=3080
     ```
2. Copy the full URL DSH prints (`http://.../?token=...`).
3. Install the APK (`app/build/outputs/apk/debug/`), paste the URL in the app, connect. Done.

> 🔐 The token grants full agent access (remote code execution) — LAN use only. DSH deliberately refuses to bind `0.0.0.0` for this reason.

## Wire protocol / 协议要点

| Channel | Format |
|---|---|
| Auth | `GET /?token=<launchToken>` → `303` + `Set-Cookie: dsh-auth-*` (HttpOnly, SameSite=Strict, Host-bound). All later calls ride the cookie. |
| Unary RPC | `POST /api/{method}` — envelope `{type:"client-request",rpcId,method,payload}` → `{type:"server-response",rpcId,result:{ok,value}}` |
| Event stream | WebSocket `/api/events.mux` (session frames) & `/api/events.host` (host frames); text frame = `{type:"server-request",rpcId,payload}` |
| Respond | `POST /api/respond` `{type:"client-response",rpcId,result:{ok,value}}` — approvals: `{sessionId,approvalId,outcome:"allowed-once"\|"rejected"}`; questions: `{answers:[{id,selected:[label…],custom?}]}` |
| Key methods | `session.{list,create,history,prompt,cancel,rename,fork,models,selectModel}` · `workspace.{list,create,delete}` · `settings.*` · `llm.{models,providers}` · `subagent.*` · `skill.list` · `command.*` |
| Session events | `turn/start` `turn/end` `step/start` `step/end` `user/message` `assistant/message` `assistant/attempt` `developer/message` `system/message` `tool/call` `tool/result` `request/context` `request/header` `session/end-seed` |
| Live streaming | transient `assistant/live-chunk` — chunk types: `block-start` `text-delta` `reasoning-delta` `tool-call-delta` `block-end` `usage` `finish` |
| Content blocks | `text` `reasoning` `image` `file` `tool-call` `tool-addition` `tool-removal` |

## Building / 构建

```
./gradlew assembleDebug   # requires Android SDK 34
```

## Roadmap / 路线图

- [ ] Full Markdown rendering
- [ ] Session titles (projections)
- [ ] Model switching (`session.models` / `selectModel`)
- [ ] Host-frame live session list
- [ ] File / image upload

---

# DSH Mobile — DeepSeek Harness 原生安卓客户端

用 **Kotlin + Jetpack Compose + Material Design 3** 为 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 写的原生手机客户端。

## 与其他方案的不同

- **DSH 电脑端零改动、零插件。** 不装任何东西，App 直接调用网页端浏览器正在用的同一套 HTTP/WebSocket 接口——相当于把网页端"移植"成原生 App。
- **纯原生，不是套壳。** 没有 WebView、没有跨平台框架，和 [LibChecker](https://github.com/zhaobozhen/LibChecker) 同款技术栈（Kotlin + Compose + M3），深浅色主题跟随系统。
- **真·逐字流式。** 走 mux WebSocket，处理 `assistant/live-chunk` 瞬态事件（text-delta / reasoning-delta），与官方前端行为一致。
- **协议来自源码，不是猜测。** 所有报文格式逆向自官方 npm 包 `@deepseek-ai/dsh` 与 `deepseek-harness` 源码树。

## 功能

- 一步连接：直接粘贴 `dsh web` 启动打印的完整网址（自动拆地址 + token），配置本地持久化
- 会话列表：运行中 / 已完成 / 新会话状态
- 对话：逐字流式、思考过程折叠展示、工具调用与结果行、简易 Markdown 代码块
- 审批卡片（允许一次 / 拒绝）与提问卡片（选项按钮 / 自定义回答）
- 取消运行中的回合

## 快速开始

1. 电脑启动 DSH 后，让手机能访问：绑定局域网 IP（`--host 192.168.x.x`，DSH 出于安全拒绝 `0.0.0.0`），或用 Windows 端口映射（`netsh interface portproxy`，见上文英文说明）。
2. 复制 DSH 打印的完整网址（含 `?token=...`）。
3. 手机安装 APK，粘贴网址 → 连接 → 用。

## 安全提醒

Token 等于完整的 agent 执行权限（可远程执行代码），仅限局域网使用，不要暴露到公网。

## License

MIT

# W2API（Android 网关）

把一台 Android 手机变成只对接 **workbuddy2api** 的 AI 网关：账号池里加号，局域网里的任何客户端用 OpenAI / Anthropic / Responses 三种协议都能直接用。

界面是标准的 Material 3 控制台：跟随系统深浅色与动态取色，四个页面（总览 / 账号 / 日志 / 设置），没有聊天窗口。

后端完全对齐 [workbuddy2api](https://github.com/3304711297/workbuddy2api)（commit `98debf8`，`converter.py` 7811 行）的对外契约，**不依赖 workbuddy-manager 面板**。

## 功能

- **账号池**：粘贴 `accounts.json` 片段或逐项填 `uid / enterpriseId / accessToken / refreshToken / domain`；单账号启停、刷新 token、看状态与到期时间、请求/失败计数。
- **四种路由**：`round_robin`（默认）、`failover`、`expire_priority`、`direct`；请求头 `X-WorkBuddy-Strategy` 可临时覆盖。
- **指定账号**：请求头 `X-WorkBuddy-Account` 传 uid 或昵称；命中歧义或账号冷却时按上游口径 Fail-Open。响应头 `X-WorkBuddy-Active-Account` 回报实际使用的账号。
- **三套协议**：`/v1/chat/completions`、`/v1/messages`、`/v1/responses`，恒以 `stream=true` 打上游，SSE 逐块转成对应协议的事件。
- **风控照抄上游**：账号级 30 分钟冷却（uid+model）、`6004` 按模型记 `resetAtMs`、`11140` 按 cn/global 分桶 30s 起 2 倍退避到 600s、全域暂停才落全池闸。
- **管理接口**：`/health`、`/api/usage_summary`、`/api/rate_limit`、`/api/snapshots`、`/api/desensitize_check`、`/api/checkin/status`、`/api/checkin/claim`。
- **模型目录**：37 个正式模型 + 别名映射（`hy4→hy4-preview`、`hy3→hy3-x`、`kimi-k3→kimi-k3-1`、`gpt-4o→gpt-5.6-luna`、`gpt-4o-mini→fast-model`、`hunyuan-4→hy4-preview`）。
- **前台服务**：通知栏常驻，显示监听地址，可一键停止。

## 平台与签到限制

账号池支持 WorkBuddy（国内/国际）、Qoder（国内/国际）、TRAE、OpenCode 六类账号，但各平台能力不同，不要指望它们一致：

| 平台 | 入池 | 对话转发 | 每日签到 | 同设备多账号 |
| --- | --- | --- | --- | --- |
| WorkBuddy 国内 | 粘贴 token / 网页登录 | 支持 | `POST /v2/billing/meter/daily-checkin` | 每号都能签 |
| WorkBuddy 国际 | 粘贴 token / 网页登录 | 支持 | 同上 | 每号都能签 |
| Qoder 国内 | 设备码登录 | 暂不转发 | `/sash/api/v1/me/campaigns` + claim | 每号都能领 |
| Qoder 国际 | 设备码登录 + UMID | 暂不转发 | 同上，但必须带机器身份 | 需真实 UMID |
| TRAE | 手填 JWT + 设备号 | 暂不转发 | `/trae/api/v2/ug/checkin_credits/*` | **每台设备每天仅 1 个号** |
| OpenCode | 手填 token | 暂不转发 | 无签到机制 | 不适用 |


### 已接入对话的平台

| 平台 | 对话通道 | 模型命名 | 免费档 |
| --- | --- | --- | --- |
| WorkBuddy 国内 / 国际 | `/v2/chat/completions`，原样透传 | 直接用模型名 | `free`（落到 auto） |
| Qoder 国内 | `gateway.qoder.com.cn` 的 COSY 信封 + `agent_chat_generation` | `qoder/ultimate` `qoder/performance` `qoder/efficient` `qoder/lite` | `qoder/lite`、`qoder/efficient` |
| TRAE 国内 | `api.trae.cn` `/api/ide/v1/chat_completion`，`Cloud-IDE-JWT` + `x-device-id` | `trae/...` | `trae/auto` |
| 火山方舟 | `/api/v3/chat/completions` | `ark/...` | `ark/doubao-seed-1-6-flash` |
| 智谱 GLM | `/v1/chat/completions` | `zhipu/...` | `zhipu/glm-4.6-flash`、`zhipu/glm-4.5-air` |
| Kimi | `/v1/chat/completions` | `kimi/...` | — |
| MiniMax | `/v1/chat/completions` | `minimax/...` | — |
| 阶跃星辰 | `/v1/chat/completions` | `stepfun/...` | `stepfun/step-2-mini` |
| 阿里百炼 | `/compatible-mode/v1/chat/completions` | `bailian/...` | `bailian/qwen-flash` |
| 腾讯混元 | `/v1/chat/completions` | `hunyuan/...` | `hunyuan/hunyuan-lite` |

图片与文件：平台收就原样透传（`Platform.img` / `Platform.file` 两个能力位），不收的直接报错，不做静默丢弃。

### 豆包为什么不在这里

豆包 / 豆包工作没有开放给第三方的账号接口，网关不逆向它的 App 私有接口、也不做每日自动签到。豆包系列模型的官方入口是火山方舟，就是上表的 `ark/*`，官方免费额度照常可用。

### TRAE 的限制（重要）

- 签到**只有国内版**有（`api.trae.cn`），国际版没有签到页。
- 额度按**设备**计：每台设备每天一次，换账号不会重置当天名额，官方设计如此。
- 领取必须带 `x-device-id`，缺了返回 `9004`；设备不被该账号接受返回 `9074`；本机今日已签返回 `9095`。
- 因此同一台手机上放多个 TRAE 账号时，一键签到**只会有一个成功**，其余如实显示 `9095` / `9074`，不会被伪装成成功。
- 本项目**不提供伪造设备号的实现**。云主机、云手机的出口 IP 与硬件指纹雷同，反而更容易触发风控并连累整个账号池。
- 一键签到按账号池顺序遍历，建议把主号排在前面。

### Qoder 的两点差异

- 国内版（`openapi.qoder.com.cn`）用设备令牌就能领，不校验机器身份。
- 国际版（`openapi.qoder.sh`）必须带 `Cosy-MachineToken` / `Cosy-MachineType`，缺失时活动列表为空，表现为「今日无可领活动」。这两个值由 Qoder 桌面端自带的 UMID 助手（`resources/umid/runtime-info`，环境号 3 为国际、0 为国内）生成，可在账号里手动填。
- 领取接口幂等，重复领返回 `replayed`，不会重复发放；国内每天 00:00 重置，国际每天 10:00 开窗。

### OpenCode

没有每日签到机制，签到适配器直接跳过并如实标注，不伪造结果。

## 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/health` | 健康检查，返回账号就绪数 |
| GET | `/v1/models` | 模型列表（只出正式名） |
| POST | `/v1/chat/completions` | OpenAI Chat Completions |
| POST | `/v1/messages` | Anthropic Messages |
| POST | `/v1/responses` | OpenAI Responses |
| GET | `/api/usage_summary` | 上游额度汇总 |
| POST | `/api/desensitize_check` | 内容安全预检 |
| GET | `/api/rate_limit` | 当前冷却 / 退避状态 |
| GET | `/api/snapshots` | 账号池快照 |
| GET | `/api/checkin/status` | 签到状态 |
| POST | `/api/checkin/claim` | 领取签到 |

鉴权：配置了本地密钥才校验，`Authorization: Bearer <key>` 或 `X-Api-Key: <key>`；留空则对局域网完全开放。

## 构建

签名证书的 base64 就在 `keystore/workbuddy-release.jks.b64`，口令在 `keystore.properties`：

```
base64 -d keystore/workbuddy-release.jks.b64 > keystore/workbuddy-release.jks
gradle assembleRelease
```

CI（`.github/workflows/build-release.yml`）在每次 push 到 `main` 时用 JDK 21 + Gradle 8.11.1 编译，覆盖唯一的 `latest` 发布；推 `v*` 标签则建正式版本。

版本号格式固定为 `年.月份.当月第几次发布`，例如 `26.12.1` 表示 2026 年 12 月第 1 次发布。**只有正式版本（tag）才加固**：`latest` 是未加固包，正式版用爱加密加固后跑 `tools/resign-hardened.sh` 重签并覆盖资产。

版本矩阵：AGP 8.7.3 / Gradle 8.11.1 / Kotlin 2.0.21 / JDK 21 / compileSdk 35 / minSdk 26 / Compose BOM 2024.12.01 / MMKV 2.4.3。

## 与 workbuddy2api 的已知差异

请求与响应都按 `anthropic_compat.py` / `responses_compat.py` 的口径逐字段翻译，剩下这几处是环境差异：

1. **流式响应头不会重写**。上游用 `DeferredHeaderStreamingResponse` 保证首包前确定账号，`X-WorkBuddy-Active-Account` 一定准确；Android 端起流后才换号时，响应头里仍是首个账号。
2. **`previous_response_id` 不缓存历史**。Responses 客户端做多轮时需要把完整 `input` 带回来；只给 id 不带历史会丢上下文。
3. **图片走本机中继**：`base64`、`url`、远程 `http(s)` 三种都支持，远程图会下载成 data URI（上限 8MB、必须是 `image/*`），BMP 自动转 PNG。内网地址不做代理，直接交上游。

## 许可

GPL-3.0，见 [LICENSE](LICENSE)。签名证书与其口令一并公开在仓库里，只为让任何人能复现出可安装、可升级的包——它保护不了什么，也不打算保护什么。

# WorkBuddy 网关（Android）

把一台 Android 手机变成只对接 **workbuddy2api** 的 AI 网关：账号池里加号，局域网里的任何客户端用 OpenAI / Anthropic / Responses 三种协议都能直接用。

界面用 Jetpack Compose 手写，故意做成"设备控制台"的样子：等宽数字、细线分隔、没有渐变、没有圆角气泡、没有欢迎语。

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

CI（`.github/workflows/build-release.yml`）在每次 push 到 `main` 时用 JDK 21 + Gradle 8.11.1 编译，产物发布到 Releases，tag 为 `build-<run_number>`。

版本矩阵：AGP 8.7.3 / Gradle 8.11.1 / Kotlin 2.0.21 / JDK 21 / compileSdk 35 / minSdk 26 / Compose BOM 2024.12.01 / MMKV 2.4.3。

## 与 workbuddy2api 的已知差异

不吹"完全一致"，这三处目前是妥协：

1. **流式响应头不会重写**。上游用 `DeferredHeaderStreamingResponse` 保证在首包前确定账号，所以 `X-WorkBuddy-Active-Account` 一定准确；Android 端是直接发头，若首个账号失败后中途换号，响应头里仍是第一个账号。
2. **`/v1/messages` 与 `/v1/responses` 是够用级适配**：文本、工具调用、思考块已通，图片等其余内容块类型未做完整映射。
3. **`inlineImages` 为空实现**，不会像上游那样把图片转成 data URL 塞进内容块。

## 许可

GPL-3.0，见 [LICENSE](LICENSE)。签名证书与其口令一并公开在仓库里，只为让任何人能复现出可安装、可升级的包——它保护不了什么，也不打算保护什么。

# WorkBuddy Chat

一个只对接 workbuddy2api 的安卓客户端。Kotlin + Jetpack Compose，单 Activity，没有多余的东西。

## 它做什么

- 走 OpenAI 兼容协议直连网关：`GET /v1/models`、`POST /v1/chat/completions`（stream）
- 流式输出，推理内容（`reasoning_content`）单独弱化显示
- 多会话本地保存，抽屉里可以翻、可以删
- 设置项：接口地址、API Key、模型、温度、system 提示词

界面刻意不用 Material 默认观感：纸墨配色（炭底 / 宣纸 / 朱红）、2dp 直角、1dp 分割线，消息不做气泡堆叠。

## 构建

不用本地折腾环境，GitHub Actions 会自动出包：

- 推送到 `main` → 构建并发布 Release（tag `build-<运行号>`）
- 推 `v*` tag → 用该 tag 发布
- 也可以到 Actions 页面手动 `Run workflow`

产物：`workbuddy-chat-<运行号>.apk`，在 Releases 里下载。

本地构建（可选，需要 JDK 21 + Android SDK 35）：

```bash
gradle assembleRelease
# 产物 app/build/outputs/apk/release/app-release.apk
```

## 配置

首次启动进右上角设置：

1. `BASE URL` 填网关地址，例如 `http://192.168.1.10:8787`（填到 `/v1` 也认）
2. `API KEY` 填启动网关时 `--api-key` 的值
3. 点「拉取」拿模型列表，再选一个

模拟器访问宿主机用默认的 `http://10.0.2.2:8787`。

## 网关这边

本项目只负责客户端，服务端用 [workbuddy2api](https://github.com/3304711297/workbuddy2api)：

```bash
python converter.py --host 0.0.0.0 --port 8787 --api-key 换成你自己的
```

非回环地址必须带 api-key，否则网关拒绝启动。账号池为空时 `/v1/models` 会返回空列表，先去网页面板把账号登进去。

## 签名

Release 使用仓库内的 `keystore/workbuddy-release.jks`（base64 形式提交，CI 里解码），口令写在 `keystore.properties`。

> 证书口令是公开的，只是为了出可安装的包，不适合上架应用商店。要上架请换成自己的私钥并删掉这两个文件。

## 许可

GPL-3.0，见 [LICENSE](LICENSE)。

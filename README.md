# MhyLiveScanner

面向 Android 的**米哈游官服直播流扫码抢码工具**，采用纯原生 Kotlin + Jetpack Compose 编写，协议参考自 [DSVVA/MHY_Scanner](https://github.com/DSVVA/MHY_Scanner)。

专注**直播间低延迟硬件解码直扫**（不含屏幕监控），适合在手机前台或后台静默监听 B 站、抖音或自定义 FLV 直播间，捕获游戏登录二维码后一键或自动完成确认。

---

## 核心特性

- **官服四游戏支持**：兼容 崩坏3（`bh3_cn`）、原神（`hk4e_cn`）、崩坏：星穹铁道（`hkrpg_cn`）、绝区零（`nap_cn`）官服扫码协议。
- **多平台低延迟取流**：原生支持 **B 站直播**、**抖音直播** 与 **HTTP-FLV 直链**，支持在设置页填入网页端 Cookie 应对风控或清晰度限制。
- **零缓冲硬件解码直扫**：纯 Kotlin HTTP-FLV 解封装（兼容 H.264 / H.265 及 Enhanced FLV），通过 `MediaCodec` 硬件解码器以 `YUV420Flexible` 线性内存直出，ZXing 直接扫描亮度 `Y` 平面，避免厂商压缩纹理与多余色彩转换开销。
- **自定义扫码延迟**：支持 `0–10000 ms` 扫码延迟（捕获二维码后按设定等待再发起抢码），监听过程中修改实时生效。
- **收藏直播间管理**：支持一键收藏常用直播间、自定义主播备注名、首页快捷切换与集中管理。
- **双登录确认模式**：支持「自动确认登录（零弹窗极速抢码）」与「锁码后弹窗/通知手动二次确认」两种模式，捕获或登录成功时震动并发送高优先级通知。
- **可选画面预览**：默认关闭以保持最低耗电与延迟；需要核对画面时可随时开启约 `2 FPS` 的灰度预览帧。
- **多账号管理**：支持通过 **米游社 App 扫码** 或 **粘贴 SToken Cookie** 添加官服账号，支持账号备注、一键校验 `stoken` 与快速切换。
- **前台服务保活**：内置 `ForegroundService` 与局部 `WakeLock`，减少后台监听被系统中断的概率。

---

## 项目结构

```text
app/src/main/java/com/separ/mhyscanner/
├── data/
│   └── AccountStore.kt            # 账号、收藏直播间与配置持久化 (config.json)
├── model/
│   └── Models.kt                  # 游戏枚举、直播平台、状态机与数据模型
├── network/
│   ├── MhyApiClient.kt            # 米哈游官服扫码/登录/SToken 校验接口
│   └── LiveStreamResolver.kt      # B 站 / 抖音 / FLV 直链解析
├── scanner/
│   ├── FlvDemuxer.kt              # 纯 Kotlin HTTP-FLV 解封装 (AVC/HEVC)
│   ├── LiveStreamScannerEngine.kt # MediaCodec 线性内存硬件解帧 + 抽帧调度
│   └── QrCodeScanner.kt           # ZXing Y 平面直扫与可选灰度预览生成
├── service/
│   ├── ScannerController.kt       # 抢码状态机、延迟控制与二次确认流程
│   └── ScannerForegroundService.kt# 前台保活服务与高优先级通知
└── ui/
    ├── MainScreen.kt              # 直播抢码主页、收藏栏、实时日志与确认弹窗
    ├── AccountsScreen.kt          # 多账号管理页
    ├── AddAccountDialog.kt        # 扫码 / Cookie 添加账号弹窗
    ├── SettingsScreen.kt          # 扫码频率、延迟、Cookie 与关于页
    └── Theme.kt                   # Material 3 主题
```

---

## 使用说明

1. **安装与权限**：要求 **Android 8.0+ (API 26+)**。首次打开请授予**通知权限**，以便前台服务常驻和锁码提醒；若需长时间熄屏后台蹲码，建议在系统电池设置中将本应用设为「允许后台运行 / 不优化」。
2. **添加账号**：切到「账号」页，选择 **米游社扫码** 或 **粘贴包含 `stuid`、`stoken`、`mid` 的 Cookie** 添加官服账号。
3. **开始监听**：在「直播抢码」页选择平台并填入直播间 RID（可点输入框右侧书签按钮收藏），按需调整「自动确认登录」「扫码延迟」与「画面预览」，点击 **「开始监听抢码」** 即可。
4. **防风控建议**：若 B 站或抖音匿名取流遇到风控或清晰度受限，可在「设置」页填入浏览器网页端 Cookie（如 B 站 `SESSDATA=...`、抖音 `ttwid=...`）。

---

## 云端编译与固定签名发版

本项目通过 `.github/workflows/build.yml` 使用 GitHub Actions 自动构建已签名的 Release APK：

- **推送至 `main` 分支**：自动编译并上传固定签名的 Release APK 产物（Artifacts）。
- **推送 `v*` 标签**（如 `v1.0.4`）：自动编译签名 APK，校验签名与 SHA-256，并创建对应的 **GitHub Release** 附件。

### 仓库 Secrets 配置

在仓库 `Settings -> Secrets and variables -> Actions` 中配置以下 4 项即可启用固定签名（使用同一套密钥后，后续版本可直接覆盖安装，保留账号与配置数据）：

| Secret 名称 | 说明 |
| :--- | :--- |
| `KEYSTORE_BASE64` | `.jks` / `.keystore` 文件的 Base64 编码字符串 |
| `KEYSTORE_PASSWORD` | Keystore 密码 |
| `KEY_ALIAS` | 密钥别名 (`alias`) |
| `KEY_PASSWORD` | 密钥密码 |

### 本地构建

```bash
# 未配置签名环境变量时可构建调试包
gradle assembleDebug

# 配置签名环境变量后构建固定签名 Release 包
KEYSTORE_FILE=/path/to/mhyscanner.jks \
KEYSTORE_PASSWORD=... \
KEY_ALIAS=mhyscanner \
KEY_PASSWORD=... \
gradle assembleRelease
```

---

## 致谢与免责声明

- 协议与业务流程参考自开源项目 [DSVVA/MHY_Scanner](https://github.com/DSVVA/MHY_Scanner)。
- 本项目仅供个人学习 Android 原生硬件解码与自用体验，请遵守相关平台与游戏服务条款，勿用于违规用途。

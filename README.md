# 文件传输协议服务器免费版 / FTP Server (Free) — Haoke Edition

> **中文下载与详情页（正式版统一入口）：** https://haoke.org/software/098e9b5c8f965dce  
> **Upstream Project / 上游原项目：** [ppareit/swiftp](https://github.com/ppareit/swiftp) (v3.9.2, commit `cbaba5c1a5217719b47063699b08cdff68f29676`, `GPL-3.0-or-later`)

本仓库为基于开源项目 **FTP Server (SwiFTP) v3.9.2** 二次优化的 **浩科优化版（`3.9.2-haoke.1`）** 对应完整可构建 Android 源码（非上游官方发布）。完整保留上游版权与 `GPL-3.0-or-later` 许可证。

---

## 本版核心特性 / Highlights (`3.9.2-haoke.1`)

- **中英文与系统首选语言严格跟随**：仅按系统首选语言列表第一项判断（`zh*` 含简繁地区变体 → 简体中文；`en` 及其他语言 → 英文），应用名（`文件传输协议服务器免费版` / `FTP Server (Free)`）、主界面、通知、对话框、小组件与关于页全量同步。
- **冰川磨砂（Glacial Frosted）全量界面与同风格自适应图标**：
  - 全新原生态主页仪表盘、双色浅/深色 Material 3 冰川主题、圆角弹窗与溢出菜单全量覆盖；
  - 原创冰川青蓝双箭头自适应图标（符合 `108dp` 安全区规范，含 Android 13+ Monochrome 单色主题图标与全密度传统 `mipmap`）；
  - 同风格桌面快捷小组件与可交互动效（尊重系统减少动效设置）。
- **21 项实用能力增强**：
  - **连接与展示**：实时流量/速度/活跃会话仪表盘、多模式二维码（纯 FTP / 含账号 / Web 端）与一键复制 CLI / FileZilla XML、多网卡 IP 自动列表、Android 14+ 热启动 Quick Settings 磁贴、开机自启与空闲/切网自动停服；
  - **浏览器伴侣与剪贴板**：内置轻量级局域网 HTTP 伴侣页（手机/电脑免装客户端直接浏览、上传、打包 ZIP 下载及双向文本剪贴板，严格遵循用户权限与只读/仅上传边界，启用 `nosniff` 与安全沙箱预览）；
  - **账号与安全**：账户细粒度权限（读写 / 只读 / 仅上传）、一次性/限时访客凭证、防暴力破解临时封禁、新设备接入提醒与人工放行审批、隐藏点文件/`Android` 目录与自定义排除规则、自签名 FTPS 证书一键生成、局域网/公网被动端口与 PASV 外网地址配置、UTF-8/GBK 文件名编码切换；
  - **文件与运维**：防误删回收站（支持单条还原与清空）、传输历史记录与安全分享、一键环境健康体检、多场景配置预设切换、配置导出/导入备份、上传自动媒体扫描。
- **浩科 Ed25519 签名版本更新检查（v2）**：内置纯 Kotlin RFC 8032 Ed25519 验签更新客户端（固定公钥 `haoke-updates-000ef7a45a5a58d5`，无后台轮询、无遥测、无广告弹窗，仅在前台检查并在用户主动点击后通过外部浏览器打开详情页）。

---

## 正式版产物与校验信息 / Release Artifact (`3.9.2-haoke.1`)

- **安装包下载入口（Official Haoke Download Page）：** https://haoke.org/software/098e9b5c8f965dce
- **Application ID：** `be.ppareit.swiftp_free.haoke`（独立包名，可与官方原版共存）
- **版本：** `3.9.2-haoke.1` (`versionCode = 3090210`)
- **最低 / 目标系统：** Android 6.0 (`minSdk 23`) / Android 16 (`targetSdk 36`)
- **正式包大小：** `2,227,687` 字节（`2.12 MB`）
- **正式包 SHA-256：** `14a0b9f5e9a77b9687a3fa4cc1d6b23344f4ef3bb806f9b994b2479de397bc3c`
- **签名证书 SHA-256：** `2634cbd6f8e2b791b666fef1cde457f95662387ea292320c69f9a56dfc33dc01`（`CN=Haoke Tools Android Release`, RSA-4096, APK Signature Scheme v1 + v2）

---

## 构建与验证 / Build & Verification

### 本地构建 / Local Build

需要 JDK 21 与 Android SDK（`compileSdk 36`, `build-tools 36.0.0`）：

```bash
# 运行 JVM 单元测试与 Release Lint
./gradlew :app:testFdroid_freeDebugUnitTest :app:lintFdroid_freeRelease --no-daemon

# 构建签名正式版（通过环境变量提供本地 PKCS12/JKS 密钥库，不写入仓库）
HAOKE_STORE_FILE=/path/to/release.p12 \
HAOKE_STORE_PASS=... \
HAOKE_KEY_ALIAS=... \
HAOKE_KEY_PASS=... \
./gradlew :app:assembleFdroid_freeRelease --no-daemon
```

### 本版验证状态 / Verification Status

- **JVM 单元测试（`:app:testFdroid_freeDebugUnitTest`）：** 9/9 PASS（覆盖 Ed25519 v2 官方 Android `none`/`published`/`withdrawn` 签名信封验签、篡改拒签、未信任密钥、身份/证书绑定、过期/未来时间、回滚/修订变更、minOS/ABI 兼容性及系统首选语言映射）。
- **Release 静态检查（`:app:lintFdroid_freeRelease`）：** 0 Errors / 0 Fatal。
- **签名与包体静态验收：** `apksigner` v1+v2 验签通过、`aapt2` 双语标签与 15 项权限核验通过、DEX 内置更新器标识核验通过、无敏感文件/凭据残留。
- **物理真机实测 / 流畅度采样：** 本轮构建环境未连接 USB 安卓真机，物理真机 UI 视觉验收与 `dumpsys gfxinfo` 流畅度采样标记为 **NOT TESTED**（未用模拟器替代真机）。

---

## 许可证与版权归属 / License & Attribution

- **代码许可证：** [GNU General Public License v3.0 or later (COPYING)](COPYING)
- **上游归属：** FTP Server (SwiFTP) 原作者 Pieter Pareit 及社区贡献者，上游项目地址：https://github.com/ppareit/swiftp 。上游自 2012 年起的原创美术资源版权归 Pieter Pareit 所有；本浩科优化版的应用图标为独立重绘的冰川磨砂矢量图形。
- **主要第三方依赖：** AndroidX / Material Components (`Apache-2.0`)、Google Gson (`Apache-2.0`)、ZXing Core (`Apache-2.0`)、Tasker Plugin (`Apache-2.0`)。
- **无担保声明：** 本软件按“原样（AS IS）”提供，不附带任何明示或默示担保，详情请参阅 [COPYING](COPYING)。

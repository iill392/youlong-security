# 游龙安全护盾（YouLong Security Shield）

**面向 Android 的安全防护与恶意应用治理工具**

当前源码版本：**10.5.41**

游龙安全护盾是一个独立 Android 应用，采用 WebView 前端 + Java/Kotlin 原生层 + C/C++ 原生层，并在工程内源码级集成 Stellar 特权框架（基于 Stellar 修改，内含 Shizuku 兼容代码）。

> 本项目不是 Stellar、Shizuku 官方产品；相关商标与版权归各自权利人所有。许可与第三方声明见 `LICENSE`、`COPYRIGHT.md`、`THIRD_PARTY_NOTICES.md`、`NOTICE`、`LICENSES/`。

## 一、主要功能

- **实时守护**：前台服务、无障碍前台识别、风险应用拦截与多档处置策略。
- **安全检测**：本地规则与运行时配置联合检测，支持自动处置与手动扫描。
- **锁机样本处置**：命中后每 5 秒循环尝试强停，每 10 秒独立弹窗告警；内置特权不可用时使用本地回桌面与后台清理兜底。
- **紧急逃生**：摇一摇（自定义力度 5–41）与连续音量键触发。
- **内置特权与 Root 兼容**：无线 ADB 配对、受控 shell、命令审批、脚本审查、Root Broker 与删除监护。
- **自保能力**：双进程守护、自愈服务、无障碍/权限恢复与运行日志。
- **环境检测**：Root、模拟器、调试/Frida、虚拟多开、私有 ADB 等环境识别。

## 二、目录结构

```text
app/                 Android 宿主应用、前端资源、原生代码与测试
embedded/            内置 Stellar 管理器/服务端/API/Provider/兼容层源码
gradle/              Gradle Wrapper
scripts/             构建与校验辅助脚本
tools/               exec hook、root broker、原生守护源码
LICENSES/            AGPL-3.0、Apache-2.0 与 MPL-2.0 许可证全文
build.gradle         根构建脚本
settings.gradle      模块配置
```

## 三、构建说明

- JDK 21、Android SDK 37、NDK（工程配置版本 29.0.13113456）、Gradle 8.14 系列。
- 本仓库不提供签名材料、密钥库、证书、签名口令或发布 APK。
- 工程构建期如需加密资源，可自行配置环境变量 `YOULONG_CERT_SHA256`（证书 SHA-256 指纹的 64 位十六进制）。
- 首次构建前请根据本机环境配置 Android SDK/NDK 路径；不要提交 `local.properties`、密钥库、密码、签名证书或构建产物。

## 四、开源许可

- 本项目自有代码、界面与文档：**GNU Affero General Public License v3.0（AGPL-3.0）**。全文及依据第 7 条追加的英文附加条款见 `LICENSE`；原始 AGPL-3.0 全文见 `LICENSES/AGPL-3.0.txt`。
- Stellar 修改部分：Mozilla Public License 2.0，见 `LICENSES/MPL-2.0.txt`。
- 经 Stellar 内含的 Shizuku / Shizuku-API：Apache License 2.0，版权归 RikkaApps。
- 其他第三方组件：见 `THIRD_PARTY_NOTICES.md` 与 `NOTICE`。

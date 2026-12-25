# 游龙安全护盾（YouLong Security Shield）

**面向 Android 的安全防护与恶意应用治理工具**

当前源码版本：**10.5.41**

游龙安全护盾是一个独立 Android 应用，采用 WebView 前端 + Java/Kotlin 原生层 + C/C++ 原生层，并在工程内源码级集成 Stellar 特权框架（基于 Stellar 修改，内含 Shizuku 兼容代码）。

> 本项目不是 Stellar、Shizuku 官方产品；相关商标与版权归各自权利人所有。许可与第三方声明见 `COPYRIGHT.md`、`THIRD_PARTY_NOTICES.md`、`NOTICE`、`LICENSES/`。

## 一、主要功能

- **实时守护**：前台服务、无障碍前台识别、风险应用拦截与多档处置策略。
- **安全检测**：本地规则与运行时数据联合检测，支持自动处置、手动扫描与白名单豁免。
- **锁机样本处置**：命中后每 5 秒循环尝试强停，每 10 秒独立弹窗告警；内置特权不可用时使用本地回桌面与后台清理兜底。
- **白名单优先**：加入白名单的应用不再被拦截、强停或弹出处置窗口。
- **紧急逃生**：摇一摇（自定义力度 5–41）与连续音量键触发。
- **内置特权与 Root 兼容**：无线 ADB 配对、受控 shell、命令审批、脚本审查、Root Broker 与删除监护。
- **自保能力**：双进程守护、自愈服务、无障碍/权限恢复与运行日志。
- **环境检测**：Root、模拟器、调试/Frida、虚拟多开、私有 ADB 等环境识别。

## 二、安全检测说明

- 检测能力由应用本地规则与运行时配置共同提供。
- 本仓库不公开具体检测数据源、服务地址、接口路径、列表名称、样本清单及特征明细。
- 远程数据相关配置由构建者或部署者自行提供；仓库默认不包含可用数据源。
- 白名单应用始终跳过检测与处置。
- 日志与诊断信息仅用于本地排障，不向仓库提交运行记录。

## 三、目录结构

```text
app/                 Android 宿主应用、前端资源、原生代码与测试
embedded/            内置 Stellar 管理器/服务端/API/Provider/兼容层源码
gradle/              Gradle Wrapper
scripts/             构建与校验辅助脚本
tools/               exec hook、root broker、原生守护源码
LICENSES/            Apache-2.0 与 MPL-2.0 许可证全文
build.gradle         根构建脚本
settings.gradle      模块配置
```

## 四、构建说明

- JDK 21、Android SDK 37、NDK（工程配置版本 29.0.13113456）、Gradle 8.14 系列。
- 本仓库不提供签名材料、密钥库、证书、签名口令或发布 APK。
- 工程构建期如需加密资源，可自行配置环境变量 `YOULONG_CERT_SHA256`（证书 SHA-256 指纹的 64 位十六进制）。
- 首次构建前请根据本机环境配置 Android SDK/NDK 路径；不要提交 `local.properties`、密钥库、密码、签名证书或构建产物。

## 五、安全边界

- 无特权/Root 时系统可能限制后台停止前台进程；应用会先尝试回桌面与本地后台清理，并在特权可用时执行系统级强制停止。
- 请仅在合法授权的设备与场景中使用本软件。

## 六、开源许可

- 本项目自有代码、界面与文档：Apache License 2.0，见 `LICENSE` 与 `LICENSES/Apache-2.0.txt`。
- Stellar 修改部分：Mozilla Public License 2.0，见 `LICENSES/MPL-2.0.txt`。
- 经 Stellar 内含的 Shizuku / Shizuku-API：Apache License 2.0，版权归 RikkaApps。
- 其他第三方组件：见 `THIRD_PARTY_NOTICES.md` 与 `NOTICE`。

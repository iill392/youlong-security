# 游龙安全护盾（YouLong Security Shield）

**面向 Android 的安全防护与恶意应用治理工具**

当前源码版本：**10.5.41**

游龙安全护盾是一个独立 Android 应用，采用 WebView 前端 + Java/Kotlin 原生层 + C/C++ 原生层，并在工程内源码级集成 Stellar 特权框架（基于 Stellar 修改，内含 Shizuku 兼容代码）。本仓库只提交源码与必要资源，**不包含任何签名密钥库、签名证书、私钥、签名口令或发布用 APK**。

> 本项目不是 Stellar、Shizuku 官方产品；相关商标与版权归各自权利人所有。许可与第三方声明见 `COPYRIGHT.md`、`THIRD_PARTY_NOTICES.md`、`NOTICE`、`LICENSES/`。

## 一、主要功能

- **实时守护**：前台服务、无障碍前台识别、黑名单应用拦截与多档处置策略。
- **病毒库自动拦截**：远程包名库、应用名库、关键字库与 APK 内容特征库联合检测。
- **锁机样本处置**：命中后每 **5 秒**循环尝试强停，每 **10 秒**独立弹窗告警；内置特权不可用时使用本地回桌面 + `killBackgroundProcesses` 兜底。
- **白名单优先**：加入白名单后不再拦截该应用的指令、停止进程或弹出处置窗口。
- **紧急逃生**：摇一摇（自定义力度 5–41）与连续音量键触发。
- **内置特权与 Root 兼容**：无线 ADB 配对、受控 shell、命令审批、脚本审查、Root Broker 与删除监护。
- **自保能力**：双进程守护、自愈服务、无障碍/权限恢复与运行日志。
- **环境检测**：Root、模拟器、调试/Frida、虚拟多开、私有 ADB、PHOENIX 等环境识别。

## 二、针对的病毒与高风险特征

> 以下为截至 2026-12-25 从公开病毒库服务获取并整理的当前特征概览。远程名单会持续更新，实际检测以应用运行时拉取的最新数据为准。白名单应用始终跳过检测与处置。

### 2.1 远程包名库

- 100% 病毒包名：**95** 个唯一包名
- 可能病毒包名：**23** 个唯一包名
- 两类合计（去重）：**115** 个
- 主要针对：终末神明 / TerminalDeity 系列、Mio 锁机系列、各类锁机/勒索/恶搞样本、锁机生成器、外挂直装、注入/框架/防封工具、查询/盗号/引流类工具、仿冒或对抗游龙的样本。

<details>
<summary>100% 病毒包名（95 个）</summary>

- `mio.terminaldeity.plus`
- `mio.terminaldeity.pro`
- `com.com.91`
- `com.youlong.pvyxzufr`
- `com.lemon.lock`
- `com.Carol.nb`
- `com.Mixo.XiaoBao`
- `com.harmoxidev2`
- `mio.terminal.deity`
- `com.Tong.nb`
- `com.stardrop.nova`
- `com.example.apq`
- `example.xfc.pro`
- `example.neicun.baozha`
- `com.catloving.lock`
- `io.github.dogguard`
- `io.github.birdkill`
- `io.github.dogdev`
- `com.optimizer.x`
- `com.my.newprodns`
- `com.examjdgjshvsjsjbwbjshple.lock`
- `Fuck.Gao`
- `com.iednq.cange.tfebc`
- `com.tinyufuzhu.tinyu`
- `com.cange.wd`
- `com.rainbowcat`
- `cqsgk.com`
- `com.optimizer.y`
- `com.ultimate.virus.simulator`
- `xiaote.demo.kill.youlong`
- `com.synb666`
- `com.cibie.superhudun`
- `com.agift`
- `com.nm.Eiy`
- `com.xielunyan.xlynb`
- `com.Mixo.xb`
- `com.mycompany.myapp`
- `xiaote.demo.kill.safe`
- `com.qixi.ZheGeNB666`
- `com.WBKHNB`
- `com.luadecai.tool`
- `com.xd.androi`
- `com.heikekaaikaa.app`
- `duola.t`
- `com.xiaisuzuiniubio`
- `com.mf.xb`
- `tl.cnmb666`
- `com.zidongdianjiqi`
- `com.cange.vutyd.gcvix`
- `dadongbei.shi.wodejiaxiang`
- `com.mofsdfdsffdedswewrile.myapp1121447`
- `dclnb.ylk`
- `com.b`
- `com.klshijie.cs`
- `com.runaway.pluing`
- `com.kaigui.applocker`
- `com.qq2973357235.wzasj`
- `com.servers.ozzbzk`
- `com.cange.kbzxg.waosv`
- `com.primatelabs.geekbench11451427403`
- `com.vivo.tws.vivotws`
- `com.tikttok.a11y`
- `com.umhkmqa.a11y`
- `jp.npmjf.akgsfp`
- `com.example.mynative.xuemei`
- `mio.Anohana`
- `com.tg.minvy54.memz`
- `com.xiaoshannb.lock`
- `com.service.device.android.app`
- `com.sssp`
- `com.prank.bsod`
- `hztesyhffsxtjryqv.klptnrsblerooiyes.kwbmnbaocvow`
- `com.system.update`
- `mio.android.shell`
- `com.liruiwznb`
- `com.io.mrafy.home.gh.io.mrafy.home.gh`
- `com.wtu.cgc`
- `com.ontvjxxm.ihzrfws`
- `io.urban.life`
- `net.prism.board`
- `mio.TerminalDeity.Ultra`
- `com.xiaonan.phoenix`
- `com.vt.launcher`
- `com.awu.toolbox`
- `xiaote.demo.kill.god`
- `com.phoenix.nshell`
- `com.phoenix.host`
- `com.youlongtoos`
- `com.nightjar.core`
- `com.nightjars.helix`
- `com.yanshensu.app.debug`
- `mio.lock.zhi6`
- mio.lock.zhi 6
- `com.son.lock`
- `com.lalala.guard`

</details>

<details>
<summary>可能病毒包名（23 个）</summary>

- `com.mycompany.myapp`
- `com.example.apq`
- `com.example.wzalock.jqb`
- `hxr.qt.dqmutyfkhy80`
- `com.example.testapp`
- `com.example.lock`
- `com.doubao.hackbox`
- `com.my.newproject7`
- `com.example.cmlock`
- `com.example.guard`
- `com.chuimou.myapp`
- `com.zipext.app`
- `com.horrorAngela3`
- `jp.npmjf.akgsfp`
- `com.snrjc.app`
- `com.lockgen.template.app`
- `hou.waitao`
- `com.lingke.suo`
- `com.exjdbrhdydgdhudhdheudhfufufhfhfhhehdhmple.lock`
- `cn.lingdun.overlay`
- `com.prank.rootmaster`
- `com.wodapp`
- `com.mx.lz`

</details>


### 2.2 远程应用名称库与关键字

- 100% 病毒应用名：**162** 个
- 可能病毒应用名：**28** 个
- 可疑关键字：**7** 个

**当前可疑关键字**：`辞别`、`大狗叫`、`直装`、`锁机生成器`、`锁机生成`、`锁机`、`张豪`

名称库覆盖锁机、锁机生成器、外挂/直装/自瞄/破解、注入框架、ROOT/免 Root 工具箱、查询与盗号工具、色情引流应用，以及带“游龙/护盾”字样的仿冒或对抗版本。

<details>
<summary>100% 病毒应用名（162 个）</summary>

- `终末神明plus`
- `终末神明Pro`
- `反派`
- `锁机`
- `午夜福利`
- `QQ装逼代码`
- `辞别超级护盾`
- `天眼查询`
- `未知.sapk`
- `传说之巅`
- `AK直装`
- `安全杀手`
- `最强锁机`
- `眼泪笑了`
- `斯大林病毒`
- `一份礼物`
- `ZeroPosed`
- `卡巴吉斯锁`
- `锁机病毒`
- `深城锁机`
- `JK和平防封3.0直装`
- `病毒`
- `柏停1666`
- `我的世界制裁盒子公益`
- `终末神明`
- my 中国是杀死你
- `DY直装`
- `大狗叫免root工具箱`
- `大狗叫牛逼杀毒`
- `全自动思维扣字`
- `染验定制框架`
- 小史 破解
- `大狗提权助手`
- `Carol公安查询系统`
- `YH创新`
- `无障碍闪电博士`
- `最新盗Q软件35`
- `无障碍锁机`
- `免费应用后台`
- `腾龙十层锁机生成器`
- `深成黄片获取(正版无毒)`
- `阿物生成器`
- `辞别最强锁机2.0`
- `辞别锁机2.0`
- `辞别2.0`
- `辞别`
- `網锦龍艾刀关`
- `安全锁机测试`
- `伊尔潘直装科技5.2`
- `屿沫之神`
- `雨雾之神`
- `大狗叫生成器`
- `大狗叫病毒`
- `大狗叫锁机病毒`
- `NBT刷物`
- `系统病毒`
- `打开直接手机变黑砖`
- `破Q最新软件9`
- `7891`
- `防游龙`
- `小黄鸭科技（免root）`
- `JS科技`
- `天眼查询系统`
- `听语辅助9.0`
- `哀愈盒子6.0`
- `SuierkuTemp`
- `Myeggsmallpowder3`
- `李龙有面`
- `李龙有面1.0`
- `李龙有面2.0`
- `OMeuMundoEstáLáFora`
- `鹤鹤之神`
- `简单的普通锁机`
- `Runaway[破解版]`
- `开柜软件`
- DY 直装
- `czr高参免费参数`
- `天眼巡查`
- `世界盒子工具`
- `跑路科技`
- `寻光公益容器`
- `远离手机`
- `Ultra悬浮插件`
- `游龙护盾专业版`
- `游龙安全护盾专业版`
- `哲哥`
- `哲哥有面`
- `游龙没面`
- `自动滑屏`
- `神龙开户`
- My coolkid Tom（复刻版）
- `开户助手`
- `liuyang空间站`
- `不知名锁机生成器`
- `夜神锁机生成2.0`
- `腾讯过人脸`
- `凉辰辅助`
- `后世`
- `守护宝`
- `51吃瓜`
- `作业帮二代`
- `苏尔克病毒`
- `游龙`
- `金砖弱网`
- `少羽直装科技`
- `直装科技`
- `R4NS0M`
- `R4NSOM`
- `小满公益直装`
- `反锁机(纯无障碍版)`
- `锁机病毒生成器`
- `锁机助手`
- `DT科技`
- `野生狗奶·永恒之力`
- `女鬼科技3.5.29.4`
- `DOBROTA`
- `手机版彩虹猫病毒`
- `1000个方块牛不牛逼？`
- `小善外挂修改[公益版]`
- My horror Android 56
- `教育帮管控`
- `Monoxide.exe`
- `嘎子卖酸奶`
- `极御毁灭者`
- `极御测试`
- `极御安全测试`
- `极御毁灭测试`
- `极御毁灭`
- `Dclt辅助`
- `专业root工具AAA`
- `91免费看`
- `LMK击杀测试`
- دوودواڭاكد؟ د8د8دﻻسجوس؟ ۋ¥كدڭۋۆ خۋۆدۇ
- `大狗叫反安全软件`
- `360危险卫士`
- `全网超级查询库`
- `张豪全防2.0`
- `TerminalDeityUltra`
- `张豪全防`
- `二代张豪`
- `终末神明5.0`
- `毁神者`
- `ShaoJiCore`
- `游龙杀毒安全版`
- `飞天有害锁机`
- my horror张豪1
- `吊打游龙`
- `碾压游龙`
- `游龙安全护盾豪华版`
- `寻星辅助`
- `凌盾`
- `游龙工具内测版`
- `游龙安全护盾内测版`
- `豆干自动注入`
- `楚雨荨AI自瞄(全游戏通用)`
- `衍神速`
- `TerminalDeity`
- `TerminalDeityPlus`
- `TerminalDeityPro`
- `皆成守护孩子端`
- `啦啦啦防毒`
- `皆成守护`

</details>

<details>
<summary>可能病毒应用名（28 个）</summary>

- `锁机生成器`
- `外挂`
- `1`
- `机生成器`
- `黑曼巴启动器`
- `辞别`
- `大狗叫`
- `生成器`
- `李龙`
- `爱你老己`
- `守护宝`
- `皆成守护`
- `AcFan`
- 九 五
- `JMComic2`
- `JMComic3`
- `家长守护`
- `阳光守护`
- `白菜对我笑`
- `恶搞`
- `CA科技`
- CA 科技
- `synb`
- `少羽NB`
- `少羽牛逼`
- `少羽牛b`
- `52社区`
- `泠科锁`

</details>


### 2.3 APK 内容特征家族

内容特征库通过证书哈希、包名、整包哈希、DEX 哈希、资产哈希、高/低特异字符串、结构指纹、行为规则与 IOC 识别换壳、随机包名和重新签名样本。

| 家族标识 | 显示名 | 明确包名 | 当前特征规模 |
|---|---|---|---|
| `TerminalDeityUltra` | 终末神明Ultra | `mio.TerminalDeity.Ultra` | 9 个 DEX 哈希 / 2 个资产哈希 / 7 个高特异 token / 12 条行为规则 |
| `StudioFamily` | 阿物生成器 | `com.lockgen.studio` | 1 个 DEX 哈希 / 0 个资产哈希 / 0 个高特异 token / 0 条行为规则 |
| `ProFamily` | 终末神明Pro | `mio.Anohana` | 4 个 DEX 哈希 / 0 个资产哈希 / 0 个高特异 token / 0 条行为规则 |

### 2.4 内置兜底特征

**Mio / 锁机木马内置 token**：

`miozhi_ball`, `mio.lock.zhi`, `mio/lock/zhi`, `mio/lock/kill`, `ZhiAccessibilityService`, `PasswordRequestReceiver`, `mio.lock.kill.randomizer`

**锁机家族 APK 资产特征**：

`assets/bin/kill_fast`、`assets/bin/sweep`、`assets/bin/a11y_block`、`assets/bin/hunt`、`assets/bin/hunt_keeper`、`assets/bin/suppress`

### 2.5 本地硬编码高危包名

以下 16 个包名在应用本地常量中，用于危险应用扫描的高危标记：

- `com.cange.wd`
- `com.mycompany.application`
- `com.liangcheng.mini`
- `c18.dhmgbup.pgmt.tnecnet.moc.abef971.m0`
- `com.huge.p34366425`
- `com.i6b401775ea8ced552`
- `com.i9236f23a6f538c44`
- `com.i838d322f2a6b750a`
- `com.Tsc`
- `com.my.evil.tim`
- `com.zz166666556`
- `com.Qinjian`
- `com.qq2973357235.wzasj`
- `com.nancisancongsuoji`
- `com.Mixo.XiaoBao`
- `com.Tong.nb`

### 2.6 私有 ADB 与内置特权壳特征

- 原生库/文件名：`libphoenix`、`libadbd`、`libshizuku`、`libadb`
- DEX 字符串：`com.phoenix.host.bridge.IPrivileged`、`phoenix.bridge`、`com.phoenix.nshell.bridge`、`NshellBridgeProvider`、`rikka.shizuku`、`adb shell`、`CNXN`
- 行为：普通应用 UID 监听本机 ADB 端口，或拉起 `adbd`、`libadb`、`phoenix_bridge`、`app_process` 子进程

该扫描仅记录环境特征；命中锁机家族资产特征时才进入锁机样本隔离与处置流程。

### 2.7 Root / 虚拟化环境识别对象

- Root 管理器：Magisk、KernelSU、KSU Next、APatch、SuperSU、Superuser、KingRoot、Kingo、Dhizuku
- 多开/虚拟容器：LBE 平行空间、Parallel Space、360 分身、DualSpace、VirtualApp、VA Exposed、VPhone、PirateKing Hook、ZeroOne Fake 等
- 特权/ADB 生态：Shizuku、PHOENIX、Nightjar 及 Stellar 管理器

这些主要用于环境识别、兼容与自保，不等同于全部自动卸载。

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
- 本仓库不提供签名材料。需要生成可安装 Release 包时，请自行提供签名证书并配置本地签名环境。
- 工程构建期会读取环境变量 `YOULONG_CERT_SHA256`（证书 SHA-256 指纹的 64 位十六进制）用于资源加密绑定；该值由构建者自己的签名证书生成，不随仓库分发。
- 首次构建前请根据本机环境配置 Android SDK/NDK 路径；不要提交 `local.properties`、密钥库、密码、签名证书或构建产物。

## 五、白名单与安全边界

- 用户白名单为最高优先级：命中病毒库、命中内容特征或包含敏感关键词的白名单应用均不拦截、不强停、不弹窗。
- 锁机样本周期处置为尽力防护：无特权/Root 时系统可能限制后台停止前台进程，应用会先尝试无障碍回桌面与本地后台清理，并在特权可用时执行 `am force-stop`。
- 请仅在合法授权的设备与场景中使用本软件。

## 六、开源许可

- 本项目自有代码、界面与文档：Apache License 2.0，见 `LICENSE` 与 `LICENSES/Apache-2.0.txt`。
- Stellar 修改部分：Mozilla Public License 2.0，见 `LICENSES/MPL-2.0.txt`。
- 经 Stellar 内含的 Shizuku / Shizuku-API：Apache License 2.0，版权归 RikkaApps。
- 其他第三方组件：见 `THIRD_PARTY_NOTICES.md` 与 `NOTICE`。

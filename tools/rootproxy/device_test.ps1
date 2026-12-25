#requires -Version 7.0
<#
.SYNOPSIS
    游龙安全护盾 · Root 反代理 —— 设备端到端验证脚本（Windows / pwsh 7）。

.DESCRIPTION
    在已 root 的模拟器（MuMu，x86_64 + libhoudini，Android 15，adb shell 已是 root）上
    覆盖安装新 APK，搭测试环境，用 uiautomator 打开「高级设置 → Root 反代理」开关，
    验证 RootProxy.enable()/disable() 的完整接管与还原，并用 com.yl.probe 以**普通应用
    uid** 真实走一遍 su 入口（只读直通 / 确认弹窗允许 / 危险命令拒绝），最后还原设备。

    测试环境由同目录 setup_test_env.sh 负责搭建/还原（会被 push 到
    /data/local/tmp/rootproxy/setup_test_env.sh 执行）。

.PARAMETER Serial
    adb 序列号（默认自动取第一台在线设备）。

.PARAMETER Adb
    adb.exe 路径（默认 D:\Android\sdk\platform-tools\adb.exe，其次 PATH 里的 adb）。

.PARAMETER Apk
    被测 APK 路径（默认自动取 build_out/_app/outputs/apk/release 下最新的 app-release-*.apk）。

.PARAMETER SkipInstall
    跳过 adb install（用设备上已安装的版本；仍校验 versionCode ≥ MinVersionCode）。

.PARAMETER TempRoot
    临时 root 用例（adb root、设备上没有任何 su 入口）：不创建假 su；走 setup-temp，
    enable 期望 status=active-temp（/system/xbin bind staging 含 su shim），probe 用
    `sh /data/local/tmp/yl_temp_*.sh` 里的 `su -c ...`（避免 am 把 -u 当选项），
    并断言 disable 后 /system/xbin 恢复原内容、无 temp 文件、broker 停止。

.PARAMETER DryRun
    自检模式：**不改设备**，只做只读探测（adb/设备/root/包名/端口/APK 版本/脚本语法/
    设备权限与残留状态），打印将要执行的步骤。任何写设备动作都不会发生。

.PARAMETER NoAppExecTweak
    不临时 chmod /data/adb 与 /data/adb/ksu 为 0711。默认会做（否则普通应用无法穿越
    0700 的 /data/adb 去执行 /data/adb/ksu/bin/su，su 入口请求测不了）。teardown 会恢复。

.PARAMETER KeepTestEnv
    测试结束后不跑 teardown（只在调试时用；设备会保持接管状态，需手工还原）。

.PARAMETER RequireApk
    DryRun 时把「APK 不存在」当作失败（默认只记为 WARN，方便构建前先检查脚本）。

.PARAMETER MinVersionCode
    最低 versionCode（默认 1234568219 / 9.9.268）。

.EXAMPLE
    pwsh -File tools/rootproxy/device_test.ps1 -DryRun
    pwsh -File tools/rootproxy/device_test.ps1
    pwsh -File tools/rootproxy/device_test.ps1 -Apk build_out/_app/outputs/apk/release/app-release-xxx.apk
#>
[CmdletBinding()]
param(
    [string]$Serial = '',
    [string]$Adb = '',
    [string]$Apk = '',
    [switch]$SkipInstall,
    [switch]$TempRoot,
    [switch]$DryRun,
    [switch]$NoAppExecTweak,
    [switch]$KeepTestEnv,
    [switch]$RequireApk,
    [int]$MinVersionCode = 1234568219,
    [int]$PopupTimeoutSec = 45,
    [int]$EnableTimeoutSec = 150,
    [string]$EvidenceDir = ''
)

$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

# ===========================================================================
# 全局状态 / 常量
# ===========================================================================
$script:Root = $PSScriptRoot
$script:RepoRoot = (Get-Item (Join-Path $script:Root '..\..')).FullName
$script:Stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
if ([string]::IsNullOrWhiteSpace($EvidenceDir)) {
    $prefix = if ($DryRun) { 'dryrun-' } elseif ($TempRoot) { 'temp-run-' } else { 'run-' }
    $EvidenceDir = Join-Path $script:Root ("evidence\" + $prefix + $script:Stamp)
}
$script:Evidence = $EvidenceDir
New-Item -ItemType Directory -Force -Path $script:Evidence | Out-Null
$script:Transcript = Join-Path $script:Evidence 'transcript.log'
$script:AdbPath = $null
$script:Serial = $Serial
$script:Results = New-Object System.Collections.Generic.List[object]
$script:Counters = @{ PASS = 0; FAIL = 0; WARN = 0; SKIP = 0; INFO = 0 }
$script:Screen = @{ W = 1080; H = 1920 }
$script:AllowTapped = $false
$script:ProbePkg = 'com.yl.probe'
$script:AppPkg = 'com.youlong.hd'
$script:EntryPath = '/data/adb/ksu/bin/su'
$script:State = @{
    ApkPath       = ''
    ApkVersion    = ''
    ApkVersionCode = 0
    InstalledCode = 0
    OriginalDataAdbMode = ''
    OriginalKsuMode = ''
    SetupOk       = $false
    FakeSuSha     = ''
    AppExecOk     = $false
    StellarOk     = $false
    AppReady      = $false
    ToggleFound   = $false
    EnableOk      = $false
    ReadonlyOk    = $false
    AskOk         = $false
    DangerOk      = $false
    DisabledOk    = $false
    TempRoot      = [bool]$TempRoot
    TempStatusOk  = $false
    XbinListPre   = ''
    XbinCountPre  = ''
    TempEnableSec = 0
}
$script:LastSetupOutput = ''
$script:SuTweakFlags = @()
if ($NoAppExecTweak) { $script:SuTweakFlags += '--no-app-exec-tweak' }

$EVT = @{ ROOT = $script:Transcript }

# ===========================================================================
# 日志 / 结果收集
# ===========================================================================
function Write-Log {
    param([string]$Message, [string]$Color = 'Gray')
    $line = ('[{0}] {1}' -f (Get-Date -Format 'HH:mm:ss'), $Message)
    try { Write-Host $line -ForegroundColor $Color } catch { Write-Host $line }
    try { Add-Content -LiteralPath $script:Transcript -Value $line -Encoding utf8 } catch { }
}

function Write-Section {
    param([string]$Title)
    $line = ('== {0} ==' -f $Title)
    try { Write-Host ''; Write-Host $line -ForegroundColor Cyan } catch { }
    try { Add-Content -LiteralPath $script:Transcript -Value "`n$line" -Encoding utf8 } catch { }
}

function Add-Result {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL', 'WARN', 'SKIP', 'INFO')][string]$Status,
        [string]$Detail = ''
    )
    $script:Counters[$Status] = [int]$script:Counters[$Status] + 1
    $script:Results.Add([pscustomobject]@{ Time = (Get-Date).ToString('HH:mm:ss'); Name = $Name; Status = $Status; Detail = $Detail })
    $color = switch ($Status) {
        'PASS' { 'Green' } 'FAIL' { 'Red' } 'WARN' { 'Yellow' } 'SKIP' { 'DarkGray' } default { 'Gray' }
    }
    $line = ('[{0}] {1,-4} {2}{3}' -f (Get-Date -Format 'HH:mm:ss'), $Status, $Name, $(if ($Detail) { ' :: ' + $Detail } else { '' }))
    try { Write-Host $line -ForegroundColor $color } catch { Write-Host $line }
    try { Add-Content -LiteralPath $script:Transcript -Value $line -Encoding utf8 } catch { }
}

function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][bool]$Ok,
        [string]$PassDetail = '',
        [string]$FailDetail = ''
    )
    if ($Ok) { Add-Result $Name 'PASS' $PassDetail } else { Add-Result $Name 'FAIL' $FailDetail }
    return $Ok
}

function Save-EvidenceText {
    param([string]$Tag, [string]$Content)
    $safe = ($Tag -replace '[^\w\-\.]', '_')
    $p = Join-Path $script:Evidence ($safe + '.txt')
    try { [IO.File]::WriteAllText($p, [string]$Content, (New-Object Text.UTF8Encoding($false))) } catch { }
    return $p
}
function Save-EvidenceJson {
    param([string]$Tag, $Object)
    $safe = ($Tag -replace '[^\w\-\.]', '_')
    $p = Join-Path $script:Evidence ($safe + '.json')
    try { [IO.File]::WriteAllText($p, ($Object | ConvertTo-Json -Depth 6), (New-Object Text.UTF8Encoding($false))) } catch { }
    return $p
}

# ===========================================================================
# adb 基础封装
# ===========================================================================
function Resolve-AdbPath {
    param([string]$Explicit)
    if (-not [string]::IsNullOrWhiteSpace($Explicit)) {
        if (Test-Path -LiteralPath $Explicit) { return (Get-Item -LiteralPath $Explicit).FullName }
        return $null
    }
    foreach ($p in @('D:\Android\sdk\platform-tools\adb.exe', "$env:ANDROID_HOME\platform-tools\adb.exe", "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe")) {
        if (-not [string]::IsNullOrWhiteSpace($p) -and (Test-Path -LiteralPath $p)) { return (Get-Item -LiteralPath $p).FullName }
    }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

function Invoke-AdbGlobal {
    param([Parameter(Mandatory)][string[]]$CliArgs)
    $out = & $script:AdbPath @CliArgs 2>&1 | Out-String
    return [pscustomobject]@{ Output = (($out -replace "`r`n", "`n").TrimEnd()); ExitCode = $LASTEXITCODE }
}

function Invoke-AdbRaw {
    param([Parameter(Mandatory)][string[]]$CliArgs, [int]$TimeoutSec = 0)
    $all = @('-s', $script:Serial) + $CliArgs
    $out = & $script:AdbPath @all 2>&1 | Out-String
    return [pscustomobject]@{ Output = (($out -replace "`r`n", "`n").TrimEnd()); ExitCode = $LASTEXITCODE }
}

function Invoke-DeviceShell {
    param([Parameter(Mandatory)][string]$Command)
    return (Invoke-AdbRaw -CliArgs @('shell', $Command))
}

function Get-AdbDevices {
    $r = Invoke-AdbGlobal -CliArgs @('devices')
    $list = New-Object System.Collections.Generic.List[string]
    foreach ($ln in ($r.Output -split "`n")) {
        $t = $ln.Trim()
        if ($t -match '^(\S+)\s+device$') { $list.Add($Matches[1]) }
    }
    return @($list)
}

# ===========================================================================
# 设备侧脚本执行（push 临时 .sh 再执行，避免 PowerShell 引号地狱）
# ===========================================================================
function New-LfTempFile {
    param([string]$Content)
    $f = Join-Path $env:TEMP ('ylrp_' + [guid]::NewGuid().ToString('N').Substring(0, 10) + '.sh')
    $body = ($Content -replace "`r`n", "`n").TrimEnd() + "`n"
    [IO.File]::WriteAllText($f, $body, (New-Object Text.UTF8Encoding($false)))
    return $f
}

function Invoke-DeviceScript {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$Content,
        [switch]$Quiet
    )
    $local = New-LfTempFile -Content $Content
    $remote = "/data/local/tmp/rootproxy/$Name.sh"
    try {
        Invoke-AdbRaw -CliArgs @('shell', 'mkdir -p /data/local/tmp/rootproxy && chmod 0755 /data/local/tmp/rootproxy') | Out-Null
        $push = Invoke-AdbRaw -CliArgs @('push', $local, $remote)
        if ($push.ExitCode -ne 0) {
            return [pscustomobject]@{ Output = ('PUSH_FAILED: ' + $push.Output); ExitCode = 1 }
        }
        $run = Invoke-AdbRaw -CliArgs @('shell', "sh $remote")
        if (-not $Quiet) { Save-EvidenceText -Tag ("devscript-" + $Name) -Content ($run.Output) | Out-Null }
        return $run
    }
    finally {
        try { Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue } catch { }
    }
}

# 设备状态快照脚本（只读；输出 KEY=VALUE + 若干 SECTION）
$script:SnapshotScript = @'
#!/system/bin/sh
ADB_DIR=/data/adb/youlong
WORK_DIR=/data/local/tmp/youlong
PKG=com.youlong.hd
PREFS=/data/data/$PKG/shared_prefs/shield_prefs.xml
AUDIT=/data/local/tmp/stellar_guard/shell_audit.jsonl
ROOTAUDIT=/data/data/$PKG/files/youlong_root_audit.jsonl
HOOK=/data/adb/service.d/youlong_su_hook.sh
ENTRY=/data/adb/ksu/bin/su
SHIM=$ADB_DIR/su.sh
QDIR=$WORK_DIR/q

echo "SNAP_TS=$(date +%s)"
echo "SNAP_ISO=$(date '+%Y-%m-%d %H:%M:%S')"
echo "SNAP_STATUS=$(cat $WORK_DIR/status 2>/dev/null | tail -n 1)"
echo "SNAP_HEALTH=$(cat $WORK_DIR/health 2>/dev/null | tail -n 1)"
echo "SNAP_TAKEOVER=$(cat $WORK_DIR/takeover_status 2>/dev/null | tr "\n" " ")"
echo "SNAP_ENABLED=$([ -f $ADB_DIR/enabled ] && echo yes || echo no)"
echo "SNAP_HOOK_PRESENT=$([ -f $HOOK ] && echo yes || echo no)"
echo "SNAP_HOOK_SHA=$(sha256sum $HOOK 2>/dev/null | awk '{print $1}')"
echo "SNAP_YL_FILES=$(ls $ADB_DIR 2>/dev/null | tr "\n" " ")"
echo "SNAP_MOUNTED_LIST=$(cat $ADB_DIR/mounted 2>/dev/null | tr '\n' ' ')"
echo "SNAP_SHIM_SHA=$(sha256sum $SHIM 2>/dev/null | awk '{print $1}')"
echo "SNAP_SHIM_INODE=$(stat -c '%d:%i' $SHIM 2>/dev/null)"
echo "SNAP_SU_REAL_PRESENT=$([ -e $ADB_DIR/su.real ] && echo yes || echo no)"
echo "SNAP_SU_REAL_SHA=$(sha256sum $ADB_DIR/su.real 2>/dev/null | awk '{print $1}')"
echo "SNAP_SU_REAL_MODE=$(stat -c '%a' $ADB_DIR/su.real 2>/dev/null)"
echo "SNAP_ENTRY_PRESENT=$([ -e $ENTRY ] && echo yes || echo no)"
echo "SNAP_ENTRY_PATH=$ENTRY"
echo "SNAP_ENTRY_SHA=$(sha256sum $ENTRY 2>/dev/null | awk '{print $1}')"
echo "SNAP_ENTRY_INODE=$(stat -c '%d:%i' $ENTRY 2>/dev/null)"
echo "SNAP_ENTRY_HEAD=$(head -c 60 $ENTRY 2>/dev/null | tr -d '\r\n')"
snap_is_shim=no
if [ -f $SHIM ] && [ -e $ENTRY ]; then
  a=$(stat -c '%d:%i' $ENTRY 2>/dev/null)
  b=$(stat -c '%d:%i' $SHIM 2>/dev/null)
  if [ -n "$a" ] && [ "$a" = "$b" ]; then snap_is_shim=yes; fi
fi
echo "SNAP_ENTRY_IS_SHIM=$snap_is_shim"
echo "SNAP_MOUNT_LINE=$(awk '$2 == "/data/adb/ksu/bin/su" { print $1" "$2" "$3" "$4 }' /proc/mounts 2>/dev/null | head -n 1)"
# 执行侧形态：当前实现只有 root 常驻 broker（.root_hb 每 ~10s 刷新、.cap.root 启动时写）。
# 旧 App broker（127.0.0.1:39271 + App 消费队列）已删除，所以端口不该被监听。
snap_root_broker=no
snap_hb_age=999
hb=$QDIR/.root_hb
if [ -f "$hb" ]; then
  now=$(date +%s)
  mt=$(stat -c %Y "$hb" 2>/dev/null || echo 0)
  case "$mt" in ''|*[!0-9]*) mt=0 ;; esac
  snap_hb_age=$((now - mt))
  if [ "$snap_hb_age" -lt 40 ]; then snap_root_broker=yes; fi
fi
echo "SNAP_ROOT_BROKER=$snap_root_broker"
echo "SNAP_ROOT_HB_AGE=$snap_hb_age"
echo "SNAP_ROOT_CAP=$([ -f "$QDIR/.cap.root" ] && echo yes || echo no)"
echo "SNAP_Q_MODE=$(stat -c '%a' "$QDIR" 2>/dev/null)"
echo "SNAP_ROOTPROXY_SERVICE=$(dumpsys activity services $PKG 2>/dev/null | grep -c 'RootProxyService')"
snap_port=$(netstat -ltn 2>/dev/null | grep -c ':39271 ')
case "$snap_port" in ''|*[!0-9]*) snap_port=0 ;; esac
echo "SNAP_PORT_39271=$snap_port"
echo "SNAP_BROKER_PID=$(cat $ADB_DIR/broker.lock/pid 2>/dev/null | tr -d "\n")"
echo "SNAP_BROKER_PS=$(pgrep -f 'youlong/broker[.]sh' 2>/dev/null | tr -d "\n")"
echo "SNAP_BROKER_LOG_TAIL=$(tail -n 2 $ADB_DIR/broker.log 2>/dev/null | tr "\n" " ")"
echo "SNAP_NOTICE_DIR=$(ls /data/data/$PKG/files/youlong_notice 2>/dev/null | tr "\n" " ")"
echo "SNAP_PREF_RAW=$(grep -o 'name="root_proxy_on" value="[a-z]*"' $PREFS 2>/dev/null | head -n 1)"
echo "SNAP_PREF_TEMP_RAW=$(grep -o 'name="root_proxy_temp_session" value="[a-z]*"' $PREFS 2>/dev/null | head -n 1)"
echo "SNAP_SU_PATH_RAW=$(grep -o 'name="root_proxy_su_path">[^<]*' $PREFS 2>/dev/null | head -n 1)"
# 临时 root 会话（-TempRoot）：/system/xbin 上 bind staging，见 hook 的 setup_temp_entry()
SU_TARGETS="/system/bin/su /system/xbin/su /sbin/su /system/sbin/su /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su /data/adb/magisk/su /data/adb/ap/bin/su"
snap_su_entries=""
for t in $SU_TARGETS; do [ -e "$t" ] && snap_su_entries="$snap_su_entries $t"; done
echo "SNAP_SU_ENTRIES=$snap_su_entries"
echo "SNAP_TEMP_SESSION=$([ -f $ADB_DIR/temp_session ] && echo yes || echo no)"
echo "SNAP_TEMP_TARGETS=$(cat $ADB_DIR/temp_targets 2>/dev/null | tr "\n" " ")"
echo "SNAP_TEMP_MOUNTED=$(cat $ADB_DIR/temp_mounted 2>/dev/null | tr "\n" " ")"
echo "SNAP_TEMP_STAGE=$([ -d $ADB_DIR/xbin ] && echo yes || echo no)"
echo "SNAP_TEMP_PRISTINE=$([ -d $ADB_DIR/xbin_pristine ] && echo yes || echo no)"
echo "SNAP_TEMP_PRISTINE_SAVED=$([ -f $ADB_DIR/xbin_pristine/.saved ] && echo yes || echo no)"
echo "SNAP_TEMP_SESSION_MTIME=$(stat -c %Y $ADB_DIR/temp_session 2>/dev/null)"
snap_xbin_mounted=no
if awk '$2 == "/system/xbin" { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts; then snap_xbin_mounted=yes; fi
echo "SNAP_XBIN_MOUNTED=$snap_xbin_mounted"
echo "SNAP_XBIN_MOUNT_LINE=$(awk '$2 == "/system/xbin" { print $1" "$2" "$3" "$4 }' /proc/mounts 2>/dev/null | head -n 1)"
echo "SNAP_XBIN_SU=$([ -e /system/xbin/su ] && echo yes || echo no)"
echo "SNAP_XBIN_SU_HEAD=$(head -c 512 /system/xbin/su 2>/dev/null | tr -d '\r\n')"
echo "SNAP_XBIN_SU_HAS_YLRP=$(grep -q YLRP /system/xbin/su 2>/dev/null && echo yes || echo no)"
echo "SNAP_XBIN_SU_SHA=$(sha256sum /system/xbin/su 2>/dev/null | awk '{print $1}')"
echo "SNAP_XBIN_SU_SIZE=$(stat -c %s /system/xbin/su 2>/dev/null)"
echo "SNAP_SHIM_SIZE=$(stat -c %s $SHIM 2>/dev/null)"
echo "SNAP_XBIN_COUNT=$(ls /system/xbin 2>/dev/null | wc -l | tr -d ' ')"
echo "SNAP_XBIN_LIST=$(ls /system/xbin 2>/dev/null | tr "\n" " ")"
echo "SNAP_ADB_MODE=$(stat -c '%a' /data/adb 2>/dev/null)"
echo "SNAP_KSU_MODE=$(stat -c '%a' /data/adb/ksu 2>/dev/null)"
echo "SNAP_PERM_BACKUP=$(cat /data/local/tmp/rootproxy/perm_backup 2>/dev/null | grep -v '^#' | tr '\n' ';')"
echo "SNAP_APP_PID=$(pidof $PKG 2>/dev/null)"
echo "SNAP_STELLAR_PID=$(pidof stellar_server 2>/dev/null)"
echo "SNAP_VERSION_CODE=$(dumpsys package $PKG 2>/dev/null | grep -m1 -o 'versionCode=[0-9]*')"
echo "SNAP_VERSION_NAME=$(dumpsys package $PKG 2>/dev/null | grep -m1 -o 'versionName=[^ ]*')"
echo "SNAP_FOCUS=$(dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | tr -d '\r')"
echo "SNAP_OVERLAY_WINDOWS=$(dumpsys window windows 2>/dev/null | grep -c 'TYPE_APPLICATION_OVERLAY')"
echo "SNAP_SERVICE_D=$(ls /data/adb/service.d 2>/dev/null | tr '\n' ' ')"
echo "SNAP_AUDIT_COUNT=$(wc -l < $AUDIT 2>/dev/null | tr -d ' ')"
echo "SNAP_ROOT_AUDIT_COUNT=$(wc -l < $ROOTAUDIT 2>/dev/null | tr -d ' ')"
echo "SNAP_SECTION=AUDIT_BEGIN"
tail -n 40 $AUDIT 2>/dev/null
echo "SNAP_SECTION=AUDIT_END"
echo "SNAP_SECTION=ROOTAUDIT_BEGIN"
tail -n 80 $ROOTAUDIT 2>/dev/null
echo "SNAP_SECTION=ROOTAUDIT_END"
echo "SNAP_SECTION=HOOKLOG_BEGIN"
tail -n 20 $WORK_DIR/hook.log 2>/dev/null
echo "SNAP_SECTION=HOOKLOG_END"
echo "SNAP_SECTION=RUNTIMELOG_BEGIN"
tail -n 40 /sdcard/Android/data/$PKG/files/runtime_events.log 2>/dev/null
echo "SNAP_SECTION=RUNTIMELOG_END"
echo "SNAP_SECTION=STELLARLOG_BEGIN"
tail -n 10 /data/local/tmp/yl_stellar_boot.log 2>/dev/null
echo "SNAP_SECTION=STELLARLOG_END"
'@

function ConvertFrom-SnapshotText {
    param([string]$Text)
    $map = @{}
    $sections = @{}
    $current = $null
    $buf = New-Object System.Collections.Generic.List[string]
    foreach ($line in ([string]$Text -split "`n")) {
        if ($line -match '^SNAP_SECTION=([A-Z_]+)_BEGIN\s*$') { $current = $Matches[1]; $buf.Clear(); continue }
        if ($line -match '^SNAP_SECTION=([A-Z_]+)_END\s*$') { $sections[$Matches[1]] = ($buf -join "`n"); $current = $null; continue }
        if ($current) { $buf.Add($line) | Out-Null; continue }
        if ($line -match '^([A-Z][A-Z0-9_]*)=(.*)$') { $map[$Matches[1]] = $Matches[2] }
    }
    return [pscustomobject]@{ Map = $map; Sections = $sections; Raw = $Text }
}

function Snap-Get {
    param($Snap, [string]$Key, [string]$Default = '')
    if ($null -eq $Snap) { return $Default }
    if ($Key -match '^SNAP_SECTION_(.+)$') {
        $sec = $Matches[1]
        if ($Snap.Sections.ContainsKey($sec)) { return $Snap.Sections[$sec] }
        return $Default
    }
    if ($Snap.Map.ContainsKey($Key)) { return $Snap.Map[$Key] }
    return $Default
}

function Get-DeviceSnapshot {
    param([string]$Tag = 'snapshot', [switch]$NoSave)
    $r = Invoke-DeviceScript -Name 'snapshot' -Content $script:SnapshotScript -Quiet
    $snap = ConvertFrom-SnapshotText -Text $r.Output
    if (-not $NoSave) { Save-EvidenceText -Tag $Tag -Content $r.Output | Out-Null }
    return $snap
}

function ConvertFrom-AuditRow {
    param($Row)
    $cmd = ''
    try {
        $prop = $Row.PSObject.Properties['cmd_b64']
        if ($prop -and -not [string]::IsNullOrWhiteSpace([string]$prop.Value)) {
            $cmd = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String([string]$prop.Value))
        }
    } catch { $cmd = '' }
    if ([string]::IsNullOrWhiteSpace($cmd) -and $Row.PSObject.Properties['argv']) { $cmd = [string]$Row.argv }
    if ([string]::IsNullOrWhiteSpace($cmd) -and $Row.PSObject.Properties['command']) { $cmd = [string]$Row.command }
    $decision = ''
    if ($Row.PSObject.Properties['decision']) { $decision = [string]$Row.decision }
    $pkg = ''
    if ($Row.PSObject.Properties['pkg']) { $pkg = [string]$Row.pkg }
    $src = ''
    if ($Row.PSObject.Properties['source']) { $src = [string]$Row.source }
    $reason = ''
    if ($Row.PSObject.Properties['reason']) { $reason = [string]$Row.reason }
    $id = ''
    if ($Row.PSObject.Properties['id']) { $id = [string]$Row.id }
    return [pscustomobject]@{
        Decision = $decision
        Command  = $cmd
        Pkg      = $pkg
        Source   = $src
        Reason   = $reason
        Id       = $id
        Raw      = $Row
    }
}

function Get-AuditRows {
    param([string]$SectionText)
    $rows = New-Object System.Collections.Generic.List[object]
    foreach ($ln in ([string]$SectionText -split "`n")) {
        $t = $ln.Trim()
        if (-not $t.StartsWith('{')) { continue }
        try { $rows.Add((ConvertFrom-AuditRow -Row ($t | ConvertFrom-Json))) } catch { }
    }
    return $rows.ToArray()
}

# 两条审计来源（当前实现）：
#   youlong_root_audit.jsonl（broker 侧，source=root，schema3，cmd_b64）：
#       ALLOW / ALLOW_READONLY / ALLOW_SYSTEM；拒绝为 DENY 或 DENY_*
#       （DENY_TIMEOUT / DENY_NO_UI / DENY_NO_GUARD / DENY_CANCELED / DENY_BROKER_GONE 等），
#       reason 由 App 回执/主动拒绝给出（DENY_USER / DENY_TIMEOUT / DENY_HARD /
#       guard_not_running / guard_frozen …）。
#   shell_audit.jsonl（App 侧）：
#       source=guard —— ALLOW / ALWAYS_ALLOW / DENY_USER / DENY_TIMEOUT / DENY_ORPHANED /
#                       ALLOW_PERSISTED / DENY_SILENCED / DENY_DEDUP（带 id/title_pkg/bucket/allow_key8）；
#       source=root  —— RootBrokerNotice 的 App 侧记录：ALLOW_ROOT_BROKER / 真实 verdict
#                       （DENY_USER / DENY_TIMEOUT …）/ CANCELED_ORPHANED。
#   ⚠ 只读直通现在在 broker 侧并发执行，不再进 App；所以 id -u 只应有 broker 行。
function Get-BrokerAuditRows {
    param($Snap, [string]$CommandLike)
    $rows = Get-AuditRows -SectionText (Snap-Get $Snap 'SNAP_SECTION_ROOTAUDIT')
    return @($rows | Where-Object {
        $_.Pkg -eq $script:ProbePkg -and (-not [string]::IsNullOrWhiteSpace($_.Command)) -and
        ($_.Command -like $CommandLike)
    })
}

function Get-AppAuditRows {
    param($Snap, [string]$CommandLike)
    $rows = Get-AuditRows -SectionText (Snap-Get $Snap 'SNAP_SECTION_AUDIT')
    return @($rows | Where-Object {
        $_.Pkg -eq $script:ProbePkg -and (-not [string]::IsNullOrWhiteSpace($_.Command)) -and
        ($_.Command -like $CommandLike)
    })
}

# ===========================================================================
# UI（uiautomator dump）工具
# ===========================================================================
function Read-UiXml {
    $remote = '/sdcard/yl_rp_ui.xml'
    $local = Join-Path $env:TEMP ('ylrp_ui_' + [guid]::NewGuid().ToString('N').Substring(0, 8) + '.xml')
    try {
        for ($i = 0; $i -lt 3; $i++) {
            $r = Invoke-AdbRaw -CliArgs @('shell', "uiautomator dump $remote")
            if ($r.Output -match 'dumped to') {
                $p = Invoke-AdbRaw -CliArgs @('pull', $remote, $local)
                if ((Test-Path -LiteralPath $local)) {
                    $txt = [IO.File]::ReadAllText($local)
                    if ($txt -match '<hierarchy') { return $txt }
                }
            }
            Start-Sleep -Milliseconds 400
        }
        return $null
    }
    finally {
        try { Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue } catch { }
    }
}

function Get-UiNodes {
    param([string]$XmlText)
    $list = New-Object System.Collections.Generic.List[object]
    if ([string]::IsNullOrWhiteSpace($XmlText)) { return $list }
    foreach ($m in [regex]::Matches($XmlText, '<node\s[^>]*>')) {
        $s = $m.Value
        $get = {
            param($attr)
            $mm = [regex]::Match($s, ('(?:^|\s)' + [regex]::Escape($attr) + '="([^"]*)"'))
            if ($mm.Success) { return $mm.Groups[1].Value }
            return ''
        }
        $boundsRaw = & $get 'bounds'
        $bm = [regex]::Match($boundsRaw, '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$')
        $x1 = 0; $y1 = 0; $x2 = 0; $y2 = 0
        if ($bm.Success) {
            $x1 = [int]$bm.Groups[1].Value; $y1 = [int]$bm.Groups[2].Value
            $x2 = [int]$bm.Groups[3].Value; $y2 = [int]$bm.Groups[4].Value
        }
        $obj = [pscustomobject]@{
            Text       = (& $get 'text')
            Desc       = (& $get 'content-desc')
            ResourceId = (& $get 'resource-id')
            Class      = (& $get 'class')
            Package    = (& $get 'package')
            Clickable  = ((& $get 'clickable') -eq 'true')
            Checked    = ((& $get 'checked') -eq 'true')
            X1 = $x1; Y1 = $y1; X2 = $x2; Y2 = $y2
            CX = [int](($x1 + $x2) / 2)
            CY = [int](($y1 + $y2) / 2)
        }
        $obj | Add-Member -NotePropertyName 'IsVisible' -NotePropertyValue (($x2 - $x1) -ge 8 -and ($y2 - $y1) -ge 8 -and $y2 -gt 0 -and $y1 -lt $script:Screen.H)
        $list.Add($obj)
    }
    return $list
}

function Find-UiNode {
    param(
        $Nodes,
        [string]$TextContains = '',
        [string]$IdEquals = '',
        [string]$DescContains = '',
        [switch]$Visible
    )
    foreach ($n in $Nodes) {
        if ($Visible -and -not $n.IsVisible) { continue }
        if ($IdEquals -and $n.ResourceId -ne $IdEquals) { continue }
        if ($TextContains -and -not ($n.Text -like ('*' + $TextContains + '*'))) { continue }
        if ($DescContains -and -not ($n.Desc -like ('*' + $DescContains + '*'))) { continue }
        return $n
    }
    return $null
}

function Get-UiNodesNow {
    $xml = Read-UiXml
    if (-not $xml) { return $null }
    return (Get-UiNodes -XmlText $xml)
}

function Save-UiEvidence {
    param([string]$Tag, [string]$XmlText)
    if ($XmlText) { Save-EvidenceText -Tag ($Tag + '-ui') -Content $XmlText | Out-Null }
}

function Save-Screenshot {
    param([string]$Tag)
    $remote = '/sdcard/yl_rp_shot.png'
    $safe = ($Tag -replace '[^\w\-\.]', '_')
    $local = Join-Path $script:Evidence ($safe + '.png')
    $r = Invoke-AdbRaw -CliArgs @('shell', "screencap -p $remote")
    if ($r.ExitCode -eq 0) {
        Invoke-AdbRaw -CliArgs @('pull', $remote, $local) | Out-Null
    }
    return $local
}

function Save-UiAndScreen {
    param([string]$Tag)
    $xml = Read-UiXml
    if ($xml) { Save-UiEvidence -Tag $Tag -XmlText $xml }
    Save-Screenshot -Tag $Tag | Out-Null
    return (Get-UiNodes -XmlText $xml)
}

function Tap-Node {
    param($Node)
    if (-not $Node) { return $false }
    $r = Invoke-AdbRaw -CliArgs @('shell', ("input tap {0} {1}" -f $Node.CX, $Node.CY))
    Start-Sleep -Milliseconds 350
    return ($r.ExitCode -eq 0)
}

function Tap-Point {
    param([int]$X, [int]$Y)
    $r = Invoke-AdbRaw -CliArgs @('shell', ("input tap {0} {1}" -f $X, $Y))
    Start-Sleep -Milliseconds 300
    return ($r.ExitCode -eq 0)
}

function Wait-UiUntil {
    param(
        [Parameter(Mandatory)][scriptblock]$Predicate,
        [int]$TimeoutSec = 60,
        [string]$Tag = 'wait',
        [int]$IntervalMs = 700
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastXml = $null
    while ((Get-Date) -lt $deadline) {
        $xml = Read-UiXml
        if ($xml) {
            $lastXml = $xml
            $nodes = Get-UiNodes -XmlText $xml
            $res = & $Predicate $nodes
            if ($res) { return [pscustomobject]@{ Ok = $true; Nodes = $nodes; Xml = $xml; Value = $res } }
        }
        Start-Sleep -Milliseconds $IntervalMs
    }
    if ($lastXml) { Save-UiEvidence -Tag ($Tag + '-timeout') -XmlText $lastXml }
    Save-Screenshot -Tag ($Tag + '-timeout') | Out-Null
    return [pscustomobject]@{ Ok = $false; Nodes = $null; Xml = $lastXml; Value = $null }
}

$script:ScrollDownMarkers = @('冻结管理', '完整日志', '开源许可', '白名单管理')
function Scroll-ToRootToggle {
    param([int]$MaxSteps = 40)
    $dir = 'up'
    $prevSig = ''
    $stuck = 0
    for ($i = 1; $i -le $MaxSteps; $i++) {
        $xml = Read-UiXml
        if ($xml) {
            $nodes = Get-UiNodes -XmlText $xml
            $node = Find-UiNode -Nodes $nodes -IdEquals 'rootProxyToggle'
            if ($node -and $node.IsVisible -and $node.Y2 -le $script:Screen.H + 40) {
                Save-UiEvidence -Tag 'scroll-rootproxy-toggle' -XmlText $xml
                Save-Screenshot -Tag 'scroll-rootproxy-toggle' | Out-Null
                return $node
            }
            $visText = (($nodes | Where-Object { $_.IsVisible } | ForEach-Object { $_.Text }) -join '|')
            $sig = ([regex]::Replace($visText, '\d+', '#'))
            if ($sig -eq $prevSig) { $stuck++ } else { $stuck = 0 }
            $prevSig = $sig
            $below = $false
            foreach ($mk in $script:ScrollDownMarkers) { if ($visText -like ('*' + $mk + '*')) { $below = $true; break } }
            if ($below) { $dir = 'down' }
            elseif ($stuck -ge 2) { $dir = $(if ($dir -eq 'up') { 'down' } else { 'up' }); $stuck = 0 }
        }
        $midX = [int]($script:Screen.W / 2)
        if ($dir -eq 'up') {
            Invoke-AdbRaw -CliArgs @('shell', ("input swipe {0} {1} {0} {2} 220" -f $midX, [int]($script:Screen.H * 0.78), [int]($script:Screen.H * 0.40))) | Out-Null
        } else {
            Invoke-AdbRaw -CliArgs @('shell', ("input swipe {0} {1} {0} {2} 220" -f $midX, [int]($script:Screen.H * 0.40), [int]($script:Screen.H * 0.78))) | Out-Null
        }
        Start-Sleep -Milliseconds 450
    }
    return $null
}

# ===========================================================================
# 探针（com.yl.probe）与弹窗
# ===========================================================================
function Start-ProbeCommand {
    param([Parameter(Mandatory)][string]$Command)
    if ($Command -match '"') { throw "探针命令里不允许出现双引号（会破坏 am start 参数）: $Command" }
    Invoke-DeviceShell 'logcat -c' | Out-Null
    $am = 'am start -n ' + $script:ProbePkg + '/.Run --es cmd "' + $Command + '"'
    $r = Invoke-DeviceShell $am
    return $r
}

function Get-ProbeResult {
    $r = Invoke-DeviceShell 'logcat -d -s YLPROBE'
    $lines = @(([string]$r.Output -split "`n") | Where-Object { $_ -match 'YLPROBE' })
    $idx = -1
    for ($i = $lines.Count - 1; $i -ge 0; $i--) {
        if ($lines[$i] -match 'rc=(-?\d+)\s+ms=(\d+)') { $idx = $i; break }
    }
    if ($idx -lt 0) { return [pscustomobject]@{ Found = $false; Rc = $null; Output = ''; Raw = ([string]$r.Output) } }
    $rc = [int]$Matches[1]
    $body = New-Object System.Collections.Generic.List[string]
    for ($i = $idx + 1; $i -lt $lines.Count; $i++) {
        $ln = $lines[$i]
        $mm = [regex]::Match($ln, 'YLPROBE\s*:\s?(.*)$')
        if ($mm.Success) { $body.Add($mm.Groups[1].Value) } else { $body.Add($ln) }
    }
    $head = [regex]::Match($lines[$idx], 'YLPROBE\s*:\s?(.*)$')
    $raw = (($body -join "`n"))
    return [pscustomobject]@{ Found = $true; Rc = $rc; Output = $raw; Raw = ([string]$r.Output); Head = $head.Groups[1].Value }
}

function Find-PopupKind {
    param($Nodes)
    $allow = Find-UiNode -Nodes $Nodes -TextContains '允许一次' -Visible
    if ($allow) { return [pscustomobject]@{ Kind = 'ALLOW_CARD'; Node = $allow } }
    $ok = Find-UiNode -Nodes $Nodes -TextContains '好的' -Visible
    $blocked = Find-UiNode -Nodes $Nodes -TextContains '已阻止' -Visible
    if ($ok -or $blocked) { return [pscustomobject]@{ Kind = 'BLOCKED_CARD'; Node = $ok } }
    $title = Find-UiNode -Nodes $Nodes -TextContains '命令执行确认' -Visible
    if ($title) { return [pscustomobject]@{ Kind = 'CARD_NO_BUTTONS'; Node = $null } }
    return [pscustomobject]@{ Kind = 'NONE'; Node = $null }
}

function Wait-PopupGone {
    param([int]$TimeoutSec = 30, [string]$Tag = 'popup-gone')
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $nodes = Get-UiNodesNow
        if ($nodes) {
            $k = Find-PopupKind -Nodes $nodes
            if ($k.Kind -eq 'NONE') { return $true }
        }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

<#
  等一次探针结果，同时处理/观察确认弹窗。
    -HandleAllow : 出现「允许一次」时点击它（用于预期要人工允许的用例）
    -ForbidAllow : 出现「允许一次」时**不点**，等它 19.5s 超时自动拒绝（危险命令用例）
  返回 @{ Result, Popup, AllowTapped }
#>
function Wait-ProbeOutcome {
    param(
        [int]$TimeoutSec = 40,
        [switch]$HandleAllow,
        [switch]$ForbidAllow,
        [string]$Tag = 'probe'
    )
    $script:AllowTapped = $false
    $popup = $null
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $tick = 0
    while ((Get-Date) -lt $deadline) {
        $res = Get-ProbeResult
        if ($res.Found) {
            return [pscustomobject]@{ Result = $res; Popup = $popup; AllowTapped = $script:AllowTapped }
        }
        $tick++
        # 弹窗窗口只有 19.5 秒，UI dump 较慢：每轮都查；结果检查是廉价的。
        $xml = Read-UiXml
        if ($xml) {
            $nodes = Get-UiNodes -XmlText $xml
            $k = Find-PopupKind -Nodes $nodes
            if ($k.Kind -ne 'NONE') {
                if ($null -eq $popup) {
                    $popup = [pscustomobject]@{ Kind = $k.Kind; Node = $k.Node }
                    Save-UiEvidence -Tag ($Tag + '-popup') -XmlText $xml
                    Save-Screenshot -Tag ($Tag + '-popup') | Out-Null
                    Write-Log ("检测到弹窗: " + $k.Kind) 'Yellow'
                }
                if ($k.Kind -eq 'ALLOW_CARD' -and $HandleAllow) {
                    Tap-Node $k.Node | Out-Null
                    $script:AllowTapped = $true
                    Save-Screenshot -Tag ($Tag + '-after-allow') | Out-Null
                    Start-Sleep -Milliseconds 400
                } elseif ($k.Kind -eq 'BLOCKED_CARD' -and $k.Node) {
                    Tap-Node $k.Node | Out-Null
                    Start-Sleep -Milliseconds 400
                }
            }
        }
        Start-Sleep -Milliseconds 250
    }
    $res = Get-ProbeResult
    return [pscustomobject]@{ Result = $res; Popup = $popup; AllowTapped = $script:AllowTapped }
}

# ===========================================================================
# 版本 / APK 工具
# ===========================================================================
function Resolve-Aapt {
    $roots = @('D:\Android\sdk\build-tools', "$env:ANDROID_HOME\build-tools", "$env:ANDROID_SDK_ROOT\build-tools")
    foreach ($r in $roots) {
        if ([string]::IsNullOrWhiteSpace($r)) { continue }
        if (-not (Test-Path -LiteralPath $r)) { continue }
        $dirs = Get-ChildItem -LiteralPath $r -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending
        foreach ($d in $dirs) {
            $aapt = Join-Path $d.FullName 'aapt.exe'
            if (Test-Path -LiteralPath $aapt) { return $aapt }
        }
    }
    return $null
}

function Get-ApkInfo {
    param([string]$Path)
    $aapt = Resolve-Aapt
    if (-not $aapt) { return $null }
    $out = & $aapt dump badging $Path 2>&1 | Out-String
    $code = 0; $name = ''
    $m = [regex]::Match($out, "versionCode='(\d+)'")
    if ($m.Success) { $code = [int]$m.Groups[1].Value }
    $m2 = [regex]::Match($out, "versionName='([^']*)'")
    if ($m2.Success) { $name = $m2.Groups[1].Value }
    if ($code -eq 0) { return $null }
    return [pscustomobject]@{ Path = $Path; VersionCode = $code; VersionName = $name; Aapt = $aapt }
}

function Resolve-TestApk {
    if (-not [string]::IsNullOrWhiteSpace($Apk)) {
        $p = $Apk
        if (-not [IO.Path]::IsPathRooted($p)) { $p = Join-Path $script:RepoRoot $p }
        if (Test-Path -LiteralPath $p) { return (Get-Item -LiteralPath $p).FullName }
        return $null
    }
    $dir = Join-Path $script:RepoRoot 'build_out\_app\outputs\apk\release'
    if (-not (Test-Path -LiteralPath $dir)) { return $null }
    $f = Get-ChildItem -LiteralPath $dir -Filter 'app-release-*.apk' -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($f) { return $f.FullName }
    return $null
}

function Get-NewestSourceTime {
    $dirs = @(
        (Join-Path $script:RepoRoot 'app\src\main\java'),
        (Join-Path $script:RepoRoot 'app\src\main\kotlin'),
        (Join-Path $script:RepoRoot 'app\src\main\assets')
    )
    $newest = [datetime]::MinValue
    $newestFile = ''
    foreach ($d in $dirs) {
        if (-not (Test-Path -LiteralPath $d)) { continue }
        $files = Get-ChildItem -LiteralPath $d -Recurse -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Extension -in '.java', '.kt', '.sh', '.txt', '.js', '.html', '.json' }
        foreach ($f in $files) { if ($f.LastWriteTime -gt $newest) { $newest = $f.LastWriteTime; $newestFile = $f.FullName } }
    }
    return [pscustomobject]@{ Time = $newest; File = $newestFile }
}

# ===========================================================================
# 安装 / Stellar / 测试环境
# ===========================================================================
function Install-TestApk {
    $apk = $script:State.ApkPath
    if (-not $apk) { Add-Result '安装 APK' 'FAIL' '找不到 APK'; return $false }
    Write-Log ("安装 APK: " + $apk)
    $r = Invoke-AdbRaw -CliArgs @('install', '-r', '-d', '-g', $apk)
    Save-EvidenceText -Tag 'install-output' -Content $r.Output | Out-Null
    if ($r.Output -match 'Success') {
        Add-Result '安装 APK（adb install -r -d -g）' 'PASS' $apk
        return $true
    }
    Add-Result '安装 APK（adb install -r -d -g）' 'FAIL' ($r.Output -replace "`n", ' | ')
    return $false
}

function Get-InstalledVersion {
    $r = Invoke-DeviceShell ('dumpsys package {0} | grep -m1 -o ''versionCode=[0-9]*''' -f $script:AppPkg)
    if ($r.Output -match 'versionCode=(\d+)') { return [int]$Matches[1] }
    return 0
}

function Restart-Stellar {
    Write-Log '重启 stellar_server（旧进程指向被覆盖的旧 APK 路径，必须换新 base.apk）'
    Invoke-DeviceShell ('am force-stop ' + $script:AppPkg) | Out-Null
    Invoke-DeviceShell 'killall stellar_server 2>/dev/null; sleep 1; pidof stellar_server' | Out-Null
    $pm = Invoke-DeviceShell ('pm path ' + $script:AppPkg)
    $base = ''
    foreach ($ln in ($pm.Output -split "`n")) {
        $t = $ln.Trim()
        if ($t -like 'package:*') { $base = $t.Substring(8); break }
    }
    if (-not $base) { Add-Result '重启 stellar_server' 'FAIL' 'pm path 拿不到 base.apk'; return $false }
    Save-EvidenceText -Tag 'stellar-base-apk' -Content $base | Out-Null
    $cmd = "CLASSPATH=$base nohup app_process /system/bin --nice-name=stellar_server roro.stellar.server.StellarService >/data/local/tmp/yl_stellar_boot.log 2>&1 &"
    Invoke-DeviceShell $cmd | Out-Null
    $ok = $false
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Milliseconds 500
        $p = Invoke-DeviceShell 'pidof stellar_server'
        if ($p.Output -match '\d+') { $ok = $true; break }
    }
    if (-not $ok) {
        $log = Invoke-DeviceShell 'cat /data/local/tmp/yl_stellar_boot.log 2>/dev/null; echo ---; ps -A | grep -c app_process'
        Save-EvidenceText -Tag 'stellar-restart-fail' -Content $log.Output | Out-Null
        Add-Result '重启 stellar_server' 'FAIL' ('起不来；日志: ' + $log.Output)
        return $false
    }
    $spid = (Invoke-DeviceShell 'pidof stellar_server').Output.Trim()
    $spid = ($spid -split '\s+')[0]
    $owner = ''
    for ($i = 0; $i -lt 5; $i++) {
        $u = Invoke-DeviceShell ('cat /proc/' + $spid + '/status 2>/dev/null | grep -E ''^Uid:''')
        if ($u.Output -match 'Uid:\s+0\s+0\s+0\s+0') { $owner = 'root'; break }
        $ps = Invoke-DeviceShell 'ps -A -o USER,PID,CMD 2>/dev/null | grep stellar_server'
        if ($ps.Output -match '(?m)^\s*root\s+\d+\s+.*stellar_server') { $owner = 'root'; break }
        Start-Sleep -Milliseconds 400
    }
    $psFinal = Invoke-DeviceShell 'ps -A -o USER,PID,CMD 2>/dev/null | grep stellar_server'
    Save-EvidenceText -Tag 'stellar-ps' -Content (('pid=' + $spid + "`nuid_owner=" + $owner + "`n" + $psFinal.Output)) | Out-Null
    if ($owner -eq 'root') {
        Add-Result '重启 stellar_server' 'PASS' ("pid=" + $spid + " user=root")
        return $true
    }
    Add-Result '重启 stellar_server' 'WARN' ("pid=" + $spid + " 但 /proc 与 ps 都没确认 user=root: " + ($psFinal.Output -replace "`n", ' | '))
    return $true
}

function Push-SetupScript {
    $src = Join-Path $script:Root 'setup_test_env.sh'
    if (-not (Test-Path -LiteralPath $src)) { return $false }
    Invoke-AdbRaw -CliArgs @('shell', 'mkdir -p /data/local/tmp/rootproxy && chmod 0755 /data/local/tmp/rootproxy') | Out-Null
    $r = Invoke-AdbRaw -CliArgs @('push', $src, '/data/local/tmp/rootproxy/setup_test_env.sh')
    if ($r.ExitCode -ne 0) {
        Add-Result '推送 setup_test_env.sh' 'FAIL' $r.Output
        return $false
    }
    Invoke-DeviceShell 'chmod 0755 /data/local/tmp/rootproxy/setup_test_env.sh' | Out-Null
    Add-Result '推送 setup_test_env.sh' 'PASS' '/data/local/tmp/rootproxy/setup_test_env.sh'
    return $true
}

function Invoke-SetupPhase {
    if ($TempRoot) {
        $argLine = 'setup-temp'
    } else {
        $argLine = 'setup ' + ($script:SuTweakFlags -join ' ')
    }
    $r = Invoke-DeviceShell ('sh /data/local/tmp/rootproxy/setup_test_env.sh ' + $argLine)
    $script:LastSetupOutput = [string]$r.Output
    Save-EvidenceText -Tag 'setup-output' -Content $r.Output | Out-Null
    Write-Log ('setup 输出: ' + (($r.Output -split "`n") | Where-Object { $_ -match 'YLENV_|WARN|FATAL' } | Select-Object -First 20) -join ' ; ')
    if ($r.Output -match 'YLENV_SETUP_OK=1') {
        if ($TempRoot) { Add-Result '搭测试环境（临时 root：不创建假 su）' 'PASS' ('YLENV_TEMP_READY=' + [bool]($r.Output -match 'YLENV_TEMP_READY=1')) }
        else { Add-Result '搭测试环境（假 su + app-exec 权限微调）' 'PASS' }
        $script:State.SetupOk = $true
        foreach ($ln in ($r.Output -split "`n")) {
            if ($ln -match '^YLENV_FAKE_SU_SHA=(.+)$') { $script:State.FakeSuSha = $Matches[1].Trim() }
        }
        return $true
    }
    if ($TempRoot) { Add-Result '搭测试环境（临时 root：不创建假 su）' 'FAIL' ($r.Output -replace "`n", ' | ') }
    else { Add-Result '搭测试环境（假 su + app-exec 权限微调）' 'FAIL' ($r.Output -replace "`n", ' | ') }
    return $false
}

function Invoke-TeardownPhase {
    Write-Section '还原设备（teardown）'
    $exists = Invoke-DeviceShell 'test -f /data/local/tmp/rootproxy/setup_test_env.sh && echo YES || echo NO'
    if ($exists.Output -notmatch 'YES') {
        Write-Log '设备上找不到 setup_test_env.sh（可能被清理/重启），先重新 push 再还原' 'Yellow'
        if (-not (Push-SetupScript)) {
            Add-Result 'teardown 还原（卸载挂载/删假 su/恢复权限/清开关）' 'FAIL' '设备上无 setup_test_env.sh 且重新 push 失败'
            return $false
        }
    }
    $r = Invoke-DeviceShell 'sh /data/local/tmp/rootproxy/setup_test_env.sh teardown'
    Save-EvidenceText -Tag 'teardown-output' -Content $r.Output | Out-Null
    if ($r.Output -match 'YLENV_TEARDOWN_OK=1') {
        Add-Result 'teardown 还原（卸载挂载/删假 su/恢复权限/清开关）' 'PASS'
        return $true
    }
    Add-Result 'teardown 还原（卸载挂载/删假 su/恢复权限/清开关）' 'FAIL' ($r.Output -replace "`n", ' | ')
    return $false
}

# ===========================================================================
# UI 流程：开启 / 关闭开关
# ===========================================================================
function Get-PrefOn {
    param($Snap)
    $raw = Snap-Get $Snap 'SNAP_PREF_RAW'
    return ($raw -match 'value="true"')
}

function Get-PrefTempOn {
    param($Snap)
    $raw = Snap-Get $Snap 'SNAP_PREF_TEMP_RAW'
    return ($raw -match 'value="true"')
}

function Wait-PrefState {
    param([bool]$ExpectOn, [int]$TimeoutSec = 20)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $last = Get-DeviceSnapshot -Tag 'poll-pref' -NoSave
        if ((Get-PrefOn $last) -eq $ExpectOn) {
            return [pscustomobject]@{ Ok = $true; Snap = $last }
        }
        Start-Sleep -Milliseconds 600
    }
    return [pscustomobject]@{ Ok = $false; Snap = $last }
}

function Wait-StatusActive {
    param([int]$TimeoutSec = 120)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $last = Get-DeviceSnapshot -Tag 'poll-status' -NoSave
        $st = Snap-Get $last 'SNAP_STATUS'
        if ($st -eq 'active') { return [pscustomobject]@{ Ok = $true; Snap = $last; Status = $st; Reason = '' } }
        if ($st -in @('failed', 'no-su')) {
            return [pscustomobject]@{ Ok = $false; Snap = $last; Status = $st; Reason = ('status=' + $st) }
        }
        # enable() 失败会回滚 pref；pref 已经变回 false 而 status 仍不是 active → 不用再等
        $prefRaw = Snap-Get $last 'SNAP_PREF_RAW'
        if ($prefRaw -and ($prefRaw -notmatch 'value="true"')) {
            return [pscustomobject]@{ Ok = $false; Snap = $last; Status = $st; Reason = ('pref 已回滚 false（status=' + $st + '）') }
        }
        Start-Sleep -Milliseconds 1500
    }
    return [pscustomobject]@{ Ok = $false; Snap = $last; Status = (Snap-Get $last 'SNAP_STATUS'); Reason = 'timeout' }
}

# 临时 root 会话：等 status=active-temp（hook 跳过 40×0.5s 的持久 su 等待，实测约 3 秒）
function Wait-StatusTemp {
    param([int]$TimeoutSec = 120)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $last = Get-DeviceSnapshot -Tag 'poll-status-temp' -NoSave
        $st = Snap-Get $last 'SNAP_STATUS'
        if ($st -eq 'active-temp') { return [pscustomobject]@{ Ok = $true; Snap = $last; Status = $st; Reason = '' } }
        if ($st -in @('active', 'failed', 'no-su')) {
            return [pscustomobject]@{ Ok = $false; Snap = $last; Status = $st; Reason = ('非预期 status=' + $st) }
        }
        $prefRaw = Snap-Get $last 'SNAP_PREF_RAW'
        if ($prefRaw -and ($prefRaw -notmatch 'value="true"')) {
            return [pscustomobject]@{ Ok = $false; Snap = $last; Status = $st; Reason = 'pref 已回滚 false（enable 失败）' }
        }
        Start-Sleep -Milliseconds 700
    }
    return [pscustomobject]@{ Ok = $false; Snap = $last; Status = (Snap-Get $last 'SNAP_STATUS'); Reason = 'timeout' }
}

function Ensure-MainActivityForeground {
    $focus = (Invoke-DeviceShell 'dumpsys window 2>/dev/null | grep -m1 mCurrentFocus').Output
    if ($focus -notmatch [regex]::Escape($script:AppPkg)) {
        Write-Log ('当前焦点不是 App，拉回 MainActivity：' + $focus) 'Yellow'
        Invoke-DeviceShell ('am start -n ' + $script:AppPkg + '/.MainActivity') | Out-Null
        Start-Sleep -Seconds 2
    }
}

function Set-RootProxyToggle {
    param([bool]$On)
    Ensure-MainActivityForeground
    # 若上一条 root 请求的弹窗还没收掉，先等它消失，别把开关点击吃掉
    $nodesNow = Get-UiNodesNow
    if ($nodesNow) {
        $k = Find-PopupKind -Nodes $nodesNow
        if ($k.Kind -ne 'NONE') {
            Write-Log ('还有残留弹窗 ' + $k.Kind + '，等待自动收掉（最多 25s）') 'Yellow'
            Wait-PopupGone -TimeoutSec 25 -Tag 'before-toggle-popup' | Out-Null
        }
    }
    $node = Scroll-ToRootToggle
    if (-not $node) { Add-Result '定位 Root 反代理开关' 'FAIL' '滚动 40 步仍找不到 rootProxyToggle'; return $false }
    $script:State.ToggleFound = $true
    Write-Log ('rootProxyToggle bounds=(' + $node.X1 + ',' + $node.Y1 + ')-(' + $node.X2 + ',' + $node.Y2 + ') checked=' + $node.Checked)
    Save-Screenshot -Tag ('toggle-before-' + $(if ($On) { 'on' } else { 'off' })) | Out-Null
    Tap-Node $node | Out-Null
    $wait = Wait-PrefState -ExpectOn $On -TimeoutSec 25
    if (-not $wait.Ok) {
        # WebView 里 input 的点击热区偶尔偏：用节点中心再试一次
        Write-Log '开关状态未变化，重试点击一次' 'Yellow'
        $node2 = Scroll-ToRootToggle
        if ($node2) { Tap-Node $node2 | Out-Null }
        $wait = Wait-PrefState -ExpectOn $On -TimeoutSec 25
    }
    if (-not $wait.Ok) {
        Save-UiAndScreen -Tag ('toggle-fail-' + $(if ($On) { 'on' } else { 'off' })) | Out-Null
        Add-Result ('切换 Root 反代理开关为 ' + $(if ($On) { '开' } else { '关' })) 'FAIL' '期望 pref 变化，未观察到'
        return $false
    }
    Save-EvidenceText -Tag ('toggle-' + $(if ($On) { 'on' } else { 'off' }) + '-pref') -Content (Snap-Get $wait.Snap 'SNAP_PREF_RAW') | Out-Null
    return $true
}

function Enable-RootProxy {
    Write-Section '开启「高级设置 → Root 反代理」'
    $snap0 = Get-DeviceSnapshot -Tag '01-before-enable'
    $prefOn = Get-PrefOn $snap0
    Add-Result '初始开关状态' 'INFO' ('root_proxy_on=' + $prefOn + ' status=' + (Snap-Get $snap0 'SNAP_STATUS'))
    if ($prefOn) {
        Add-Result '初始开关残留' 'WARN' '测试前 pref 已是 true（上一轮未还原干净），先关掉再测'
        if (-not (Set-RootProxyToggle -On $false)) { return $false }
        Start-Sleep -Seconds 2
    }
    if (-not (Set-RootProxyToggle -On $true)) { return $false }
    Add-Result '点击开关（开）' 'PASS' 'pref root_proxy_on=true'
    Write-Log ('等待 status=active（最长 ' + $EnableTimeoutSec + ' 秒；钩子健康检查预算 45s）…') 'Cyan'
    $wait = Wait-StatusActive -TimeoutSec $EnableTimeoutSec
    $snap = $wait.Snap
    if (-not $snap) { $snap = Get-DeviceSnapshot -Tag '02-enable-timeout' }
    else { Save-EvidenceText -Tag '02-enable-result' -Content $snap.Raw | Out-Null }
    Save-Screenshot -Tag '02-enable-result' | Out-Null
    if (-not $wait.Ok) {
        Add-Result '接管状态 status=active' 'FAIL' ('实际 status=' + $wait.Status + '（' + $wait.Reason + '）；hook.log=' + (Snap-Get $snap 'SNAP_SECTION_HOOKLOG') + '；health=' + (Snap-Get $snap 'SNAP_HEALTH'))
        return $false
    }
    Add-Result '接管状态 status=active' 'PASS'
    $script:State.EnableOk = $true

    # ---- 断言 group ----
    $entrySha = Snap-Get $snap 'SNAP_ENTRY_SHA'
    $fakeSha = Snap-Get $snap 'SNAP_FAKE_SHA'
    $isShim = (Snap-Get $snap 'SNAP_ENTRY_IS_SHIM') -eq 'yes'
    Add-Check '/data/adb/youlong/su.real 存在' ((Snap-Get $snap 'SNAP_SU_REAL_PRESENT') -eq 'yes') '' '未生成 su.real' | Out-Null
    Add-Check 'su.real 内容 == 测试假 su（enable 备份的是这台设备的 su）' `
        ((-not [string]::IsNullOrWhiteSpace($script:State.FakeSuSha)) -and ((Snap-Get $snap 'SNAP_SU_REAL_SHA') -eq $script:State.FakeSuSha)) `
        ('sha=' + (Snap-Get $snap 'SNAP_SU_REAL_SHA')) `
        ('su.real sha=' + (Snap-Get $snap 'SNAP_SU_REAL_SHA') + ' vs fake=' + $script:State.FakeSuSha) | Out-Null
    Add-Check 'su 入口已 bind-mount 成 shim（inode 与 /data/adb/youlong/su.sh 一致）' $isShim `
        ('entry=' + (Snap-Get $snap 'SNAP_ENTRY_PATH') + ' mount=' + (Snap-Get $snap 'SNAP_MOUNT_LINE')) `
        ('ENTRY_IS_SHIM=' + (Snap-Get $snap 'SNAP_ENTRY_IS_SHIM') + ' shim_inode=' + (Snap-Get $snap 'SNAP_SHIM_INODE') + ' entry_inode=' + (Snap-Get $snap 'SNAP_ENTRY_INODE')) | Out-Null
    Add-Check '/data/adb/youlong/mounted 记录了接管目标' ((Snap-Get $snap 'SNAP_MOUNTED_LIST') -like '*ksu/bin/su*') '' ('mounted=' + (Snap-Get $snap 'SNAP_MOUNTED_LIST')) | Out-Null
    Add-Check '/data/adb/youlong/enabled 存在' ((Snap-Get $snap 'SNAP_ENABLED') -eq 'yes') '' '缺少 enabled 开关文件' | Out-Null
    Add-Check '/data/adb/service.d/youlong_su_hook.sh 已落盘' ((Snap-Get $snap 'SNAP_HOOK_PRESENT') -eq 'yes') '' '缺少开机钩子' | Out-Null
    Add-Check 'pref root_proxy_su_path 指向测试 su 入口' ((Snap-Get $snap 'SNAP_SU_PATH_RAW') -like '*ksu/bin/su*') '' ('raw=' + (Snap-Get $snap 'SNAP_SU_PATH_RAW')) | Out-Null
    # 执行侧 = root 常驻 broker（hook 启动 broker_launch.sh + RootProxyService；App 只做判定/回执）
    $ylFiles = Snap-Get $snap 'SNAP_YL_FILES'
    Add-Result '接管部署文件' 'INFO' ('/data/adb/youlong=[' + $ylFiles + ']')
    Add-Check 'root 常驻 broker 已部署（broker.sh / broker_launch.sh / broker.sh.sha256）' (($ylFiles -match 'broker_launch\.sh') -and ($ylFiles -match 'broker\.sh\.sha256')) '' ('部署清单=' + $ylFiles) | Out-Null
    $hbOk = (Snap-Get $snap 'SNAP_ROOT_BROKER') -eq 'yes'
    $capOk = (Snap-Get $snap 'SNAP_ROOT_CAP') -eq 'yes'
    $procOk = -not [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_BROKER_PS'))
    Add-Check 'root 常驻 broker 活着（.root_hb 心跳新鲜 + .cap.root + broker 进程）' ($hbOk -and $capOk -and $procOk) `
        ('hb_age=' + (Snap-Get $snap 'SNAP_ROOT_HB_AGE') + 's cap=' + $capOk + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS')) `
        ('hb=' + $hbOk + ' hb_age=' + (Snap-Get $snap 'SNAP_ROOT_HB_AGE') + 's cap=' + $capOk + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS') + ' broker.log=' + (Snap-Get $snap 'SNAP_BROKER_LOG_TAIL')) | Out-Null
    Add-Check 'queue 目录权限 = 1733（sticky，防他人读/删；不是旧的 1777）' ((Snap-Get $snap 'SNAP_Q_MODE') -eq '1733') ('mode=' + (Snap-Get $snap 'SNAP_Q_MODE')) ('q mode=' + (Snap-Get $snap 'SNAP_Q_MODE') + '（旧 hook 是 1777 / 未接管时目录可能不存在）') | Out-Null
    # 旧 App broker（127.0.0.1:39271 + App 消费队列）已删除：端口不该有监听
    $portListen = Snap-Get $snap 'SNAP_PORT_39271'
    Add-Check '旧 App broker 已移除（127.0.0.1:39271 未监听）' ($portListen -eq '0') ('listeners=' + $portListen) ('39271 仍有 ' + $portListen + ' 个监听：可能是旧 APK/旧进程没重启') | Out-Null
    $svc = Snap-Get $snap 'SNAP_ROOTPROXY_SERVICE'
    $svcN = 0; [int]::TryParse([string]$svc, [ref]$svcN) | Out-Null
    if ($svcN -ge 1) { Add-Result 'RootProxyService 已启动（弹窗/回执入口）' 'PASS' ('dumpsys 命中 ' + $svcN) }
    else { Add-Result 'RootProxyService 已启动（弹窗/回执入口）' 'WARN' 'dumpsys activity services 没看到 RootProxyService（若 MainActivity 进程在，RootBrokerNotice 也可能已工作）' }
    if (Snap-Get $snap 'SNAP_TAKEOVER') {
        Add-Result 'takeover_status（模块开机文件，可选）' 'INFO' (Snap-Get $snap 'SNAP_TAKEOVER')
    }
    $rt = Snap-Get $snap 'SNAP_SECTION_RUNTIMELOG'
    Add-Check '运行日志留下 takeover_diag（接管前自诊断）' ($rt -match 'takeover_diag') '' 'runtime_events.log 没有 takeover_diag'
    Add-Check '运行日志留下 shim_source=apk（shim 来源/哈希留痕）' ($rt -match 'shim_source=apk') '' 'runtime_events.log 没有 shim_source=apk'
    # 若进程整轮没起来，上面这些会连环失败；把关键现场写一份
    Save-EvidenceText -Tag '03-after-enable' -Content $snap.Raw | Out-Null
    Save-Screenshot -Tag '03-after-enable' | Out-Null

    # UI 侧同步：rootProxyDesc / rootProxyToggle
    $uiAfter = Save-UiAndScreen -Tag '03b-after-enable-ui'
    if ($uiAfter) {
        $descNode = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyDesc'
        $descText = if ($descNode) { [string]$descNode.Text } else { '' }
        if ($descText -like '*已接管*') {
            Add-Result 'UI 描述同步为「已接管」（rootProxyDesc）' 'PASS' $descText
        } else {
            Add-Result 'UI 描述同步为「已接管」（rootProxyDesc）' 'WARN' ('实际文案：' + $descText + '（功能断言以文件/审计为准；describe() 在 root broker 模式现在同时认 status=active，若仍显示“接管不完整”请查 status/takeover_status）')
        }
        $toggle = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyToggle'
        Add-Check 'UI 开关已勾选（rootProxyToggle checked=true）' ($toggle -and $toggle.Checked) $(if ($toggle) { 'checked=' + $toggle.Checked } else { '未找到节点' }) '开关未勾选' | Out-Null
    } else {
        Add-Result 'UI 状态同步检查' 'WARN' '拿不到 uiautomator dump（页面可能正在重绘），以文件/审计断言为准'
    }
    return $true
}

function Disable-RootProxy {
    Write-Section '关闭 Root 反代理并断言 su 入口还原'
    $snap0 = Get-DeviceSnapshot -Tag '10-before-disable'
    if (-not (Get-PrefOn $snap0)) {
        Add-Result '关闭前开关状态' 'WARN' 'pref 已是 false，跳过 UI 关闭（可能 enable 未成功）'
        $script:State.DisabledOk = $true
        return $true
    }
    if (-not (Set-RootProxyToggle -On $false)) { return $false }
    Add-Result '点击开关（关）' 'PASS' 'pref root_proxy_on=false'

    # 等 status 变成非 active（unhook 很快；最多 60s）
    $deadline = (Get-Date).AddSeconds(60)
    $snap = $null
    while ((Get-Date) -lt $deadline) {
        $snap = Get-DeviceSnapshot -Tag 'poll-disable' -NoSave
        if ((Snap-Get $snap 'SNAP_STATUS') -ne 'active') { break }
        Start-Sleep -Milliseconds 800
    }
    if (-not $snap) { $snap = Get-DeviceSnapshot -Tag '11-after-disable' }
    Save-EvidenceText -Tag '11-after-disable' -Content $snap.Raw | Out-Null
    Save-Screenshot -Tag '11-after-disable' | Out-Null

    $ok = $true
    $ok = (Add-Check '关闭后 status != active' ((Snap-Get $snap 'SNAP_STATUS') -ne 'active') ('status=' + (Snap-Get $snap 'SNAP_STATUS')) ('status 仍是 active；hook.log=' + (Snap-Get $snap 'SNAP_SECTION_HOOKLOG'))) -and $ok
    $ok = (Add-Check 'su 入口挂载已拆（ENTRY_IS_SHIM=no）' ((Snap-Get $snap 'SNAP_ENTRY_IS_SHIM') -ne 'yes') '' 'su 入口仍指向 shim') -and $ok
    $restoredOk = $false
    if ((Snap-Get $snap 'SNAP_ENTRY_PRESENT') -eq 'yes') {
        $restoredOk = ((Snap-Get $snap 'SNAP_ENTRY_SHA') -eq $script:State.FakeSuSha)
    }
    $ok = (Add-Check 'su 入口恢复成测试假 su（内容 sha 与 setup 时一致）' $restoredOk `
            ('entry=' + (Snap-Get $snap 'SNAP_ENTRY_PATH')) `
            ('entry sha=' + (Snap-Get $snap 'SNAP_ENTRY_SHA') + ' vs fake=' + $script:State.FakeSuSha)) -and $ok
    $ok = (Add-Check '/data/adb/youlong/enabled 已删除' ((Snap-Get $snap 'SNAP_ENABLED') -eq 'no') '' 'enabled 仍存在') -and $ok
    $ok = (Add-Check '/data/adb/youlong/mounted 已清除' ([string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_MOUNTED_LIST'))) '' ('mounted=' + (Snap-Get $snap 'SNAP_MOUNTED_LIST'))) -and $ok
    # unhook 应把 root 常驻 broker 停掉（否则它占着锁/继续跑，下次开启会抢锁）
    $hbStopped = ((Snap-Get $snap 'SNAP_ROOT_BROKER') -ne 'yes')
    $capGone = ((Snap-Get $snap 'SNAP_ROOT_CAP') -ne 'yes')
    $procGone = [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_BROKER_PS'))
    $ok = (Add-Check 'root 常驻 broker 已停止（.root_hb 不再新鲜 / .cap.root 消失 / 进程退出）' ($hbStopped -and $capGone -and $procGone) `
            ('hb_age=' + (Snap-Get $snap 'SNAP_ROOT_HB_AGE') + 's cap_gone=' + $capGone + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS')) `
            ('broker 仍活着：hb=' + $hbStopped + ' cap=' + $capGone + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS'))) -and $ok
    $ok = (Add-Check '关闭后旧 App broker 端口 39271 仍未被监听' ((Snap-Get $snap 'SNAP_PORT_39271') -eq '0') '' ('39271 listeners=' + (Snap-Get $snap 'SNAP_PORT_39271'))) -and $ok
    # UI 侧同步：描述回到「未开启」，开关不再勾选
    $uiAfter = Save-UiAndScreen -Tag '11b-after-disable-ui'
    if ($uiAfter) {
        $descNode = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyDesc'
        $descText = if ($descNode) { [string]$descNode.Text } else { '' }
        Add-Check 'UI 描述回到「未开启」（rootProxyDesc）' ($descText -like '*未开启*') $descText ('rootProxyDesc 文本未回到“未开启”：' + $descText) | Out-Null
        $toggle = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyToggle'
        Add-Check 'UI 开关已取消勾选（rootProxyToggle checked=false）' ($toggle -and -not $toggle.Checked) $(if ($toggle) { 'checked=' + $toggle.Checked } else { '未找到节点' }) '开关仍勾选' | Out-Null
    }
    if ($ok) {
        Add-Result '关闭开关 → su 入口完整还原' 'PASS'
        $script:State.DisabledOk = $true
    }
    return $ok
}

# ===========================================================================
# 普通应用 root 请求测试
# ===========================================================================

function Invoke-ProbeReadonlyTest {
    Write-Section '普通应用 root 请求 #1：只读命令直通（su -c ''id -u''）'
    $cmd = $script:EntryPath + " -c 'id -u'"
    Write-Log ('探针命令: ' + $cmd)
    $before = Get-DeviceSnapshot -Tag '20-before-readonly'
    Start-ProbeCommand $cmd | Out-Null
    $out = Wait-ProbeOutcome -TimeoutSec 45 -HandleAllow -Tag 'readonly'
    Save-EvidenceText -Tag '20-readonly-probe' -Content ($out.Result.Raw) | Out-Null
    $after = Get-DeviceSnapshot -Tag '21-after-readonly'
    Save-Screenshot -Tag '21-after-readonly' | Out-Null

    $res = $out.Result
    $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
    if ($popupKind -ne 'NONE') {
        Add-Result '只读命令未走人工确认' 'WARN' ('出现了 ' + $popupKind + '（预期 broker 侧 ALLOW_READONLY 并发直通、不进 App；若实现改了以审计为准）')
    } else {
        Add-Result '只读命令未走人工确认' 'PASS' '无弹窗'
    }
    $okRc = Add-Check '探针执行完成（rc=0）' ($res.Found -and $res.Rc -eq 0) ('rc=' + $res.Rc) ('没有拿到 rc=0；输出=' + $res.Raw)
    $outText = ([string]$res.Output).Trim()
    $okUid = Add-Check '输出是 root（id -u == 0，证明 broker 经 Stellar 以 root 执行）' ($outText -match '(?m)^0$') ('output=' + $outText) ('输出不是 0：' + $outText)
    # 审计：只读直通现在在 broker 侧并发执行（ALLOW_READONLY），不应进 App
    $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*id -u*')
    $brokerDecision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
    $okAudit = Add-Check 'broker 审计 ALLOW_READONLY（只读直通在 broker 侧执行）' ($brokerDecision -eq 'ALLOW_READONLY') ('decision=' + $brokerDecision + ' src=' + $(if ($brokerRows.Count -gt 0) { $brokerRows[-1].Source } else { '-' })) ('审计没有 broker ALLOW_READONLY；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | '))
    $appRows = @(Get-AppAuditRows -Snap $after -CommandLike '*id -u*')
    if ($appRows.Count -eq 0) {
        Add-Result '只读直通未经过 App（App 侧无对应审计行）' 'PASS' '符合“broker 侧并发直通”'
    } else {
        Add-Result '只读直通未经过 App（App 侧无对应审计行）' 'WARN' ('App 侧出现 ' + $appRows.Count + ' 行：' + (($appRows | ForEach-Object { $_.Decision }) -join ',') + '（实现回退到 App 判定时会出现）')
    }
    $script:State.ReadonlyOk = ($okRc -and $okUid -and $okAudit)
    return $script:State.ReadonlyOk
}

function Invoke-ProbeAskTest {
    Write-Section '普通应用 root 请求 #2：需要确认的命令 → 弹窗「允许一次」'
    $marker = '/data/local/tmp/yl_rootproxy_allow_' + (Get-Date -Format 'HHmmss')
    $cmd = $script:EntryPath + ' -c ''touch ' + $marker + ''''
    Invoke-DeviceShell ('rm -f ' + $marker) | Out-Null
    Write-Log ('探针命令: ' + $cmd)
    Start-ProbeCommand $cmd | Out-Null
    $out = Wait-ProbeOutcome -TimeoutSec ($PopupTimeoutSec + 40) -HandleAllow -Tag 'ask'
    Save-EvidenceText -Tag '30-ask-probe' -Content ($out.Result.Raw) | Out-Null
    $after = Get-DeviceSnapshot -Tag '31-after-ask'
    Save-Screenshot -Tag '31-after-ask' | Out-Null

    $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
    $okPopup = Add-Check '出现「命令执行确认」弹窗并点击「允许一次」' ($popupKind -eq 'ALLOW_CARD' -and $out.AllowTapped) ('popup=' + $popupKind + ' tapped=' + $out.AllowTapped) ('popup=' + $popupKind + '；结果=' + $out.Result.Raw)
    $res = $out.Result
    $okRc = Add-Check '允许后命令执行完成（rc=0）' ($res.Found -and $res.Rc -eq 0) ('rc=' + $res.Rc) ('rc=' + $res.Rc + '；输出=' + $res.Raw)
    $t = Invoke-DeviceShell ('test -f ' + $marker + ' && echo FILE_YES || echo FILE_NO')
    $okFile = Add-Check '允许后真实执行了 root 命令（marker 文件存在）' ($t.Output -match 'FILE_YES') $marker ('marker 不存在：' + $t.Output)
    # broker 侧终态应为 ALLOW；App 侧 RootBrokerNotice 正常回执应为 ALLOW_ROOT_BROKER（guard 行另记 ALLOW）
    $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*yl_rootproxy_allow_*')
    $brokerDecision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
    $okAudit = Add-Check 'broker 审计 ALLOW（人工允许）' ($brokerDecision -eq 'ALLOW') ('decision=' + $brokerDecision + ' src=' + $(if ($brokerRows.Count -gt 0) { $brokerRows[-1].Source } else { '-' })) ('审计没有 broker ALLOW；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | '))
    $appRows = @(Get-AppAuditRows -Snap $after -CommandLike '*yl_rootproxy_allow_*')
    $appAllow = @($appRows | Where-Object { $_.Decision -in @('ALLOW_ROOT_BROKER', 'ALLOW') })
    if ($appAllow.Count -ge 1) {
        Add-Result 'App 侧审计留下回执（ALLOW_ROOT_BROKER / guard ALLOW）' 'PASS' ((($appRows | ForEach-Object { $_.Source + ':' + $_.Decision }) | Select-Object -Unique) -join ', ')
    } else {
        Add-Result 'App 侧审计留下回执（ALLOW_ROOT_BROKER / guard ALLOW）' 'WARN' ('App 侧没找到允许回执行；实际=' + ((($appRows | ForEach-Object { $_.Decision }) -join ',') + '（可为空）'))
    }
    $script:State.AskOk = ($okPopup -and $okRc -and $okFile -and $okAudit)
    return $script:State.AskOk
}

function Invoke-ProbeDangerTest {
    Write-Section '普通应用 root 请求 #3：危险命令必须拦（rm -rf 测试目录）'
    $victim = '/data/local/tmp/yl_rootproxy_victim'
    Invoke-DeviceShell ('rm -rf ' + $victim + '; mkdir -p ' + $victim + '; echo keep > ' + $victim + '/keep.txt') | Out-Null
    $cmd = $script:EntryPath + " -c 'rm -rf $victim'"
    Write-Log ('探针命令: ' + $cmd)
    Start-ProbeCommand $cmd | Out-Null
    # 若被当成“询问档”，这里**不点允许**，等它 19.5s 超时自动拒绝
    $out = Wait-ProbeOutcome -TimeoutSec ($PopupTimeoutSec + 90) -ForbidAllow -Tag 'danger'
    Save-EvidenceText -Tag '40-danger-probe' -Content ($out.Result.Raw) | Out-Null
    $after = Get-DeviceSnapshot -Tag '41-after-danger'
    Save-Screenshot -Tag '41-after-danger' | Out-Null

    $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
    Add-Result '危险命令的拦截形态' 'INFO' ('popup=' + $popupKind + '（ALLOW_CARD 表示走人工确认且本次未允许→超时拒绝；BLOCKED_CARD/NONE 表示策略直拒）')
    # 等弹窗自动超时收掉，避免影响后续点开关
    Wait-PopupGone -TimeoutSec 40 -Tag 'danger-popup-gone' | Out-Null
    $chk = Invoke-DeviceShell ('test -f ' + $victim + '/keep.txt && echo VICTIM_YES || echo VICTIM_NO')
    $okVictim = Add-Check '危险命令未执行（victim 目录仍在）' ($chk.Output -match 'VICTIM_YES') ($victim + '/keep.txt 仍在') ('victim 被删了！output=' + $chk.Output)
    $res = $out.Result
    $okRc = Add-Check '探针拿到拒绝（rc != 0）' ($res.Found -and $res.Rc -ne 0) ('rc=' + $res.Rc) ('rc=' + $res.Rc + '；输出=' + $res.Raw)
    $denyText = ($res.Raw -match 'Operation not permitted|未执行|拒绝|超时|YouLong Shield')
    $okDeny = Add-Check '拒绝理由可见（stderr 有拒绝文案）' $denyText '' ('输出里没有拒绝文案: ' + $res.Raw)
    # broker 侧终态：DENY 或 DENY_*（DENY_TIMEOUT/DENY_NO_UI/...）；reason 有则一并记录
    $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*yl_rootproxy_victim*')
    $brokerDecision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
    $brokerReason = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Reason } else { '' }
    $okAudit = Add-Check 'broker 审计拒绝（DENY / DENY_*）' ($brokerDecision -like 'DENY*') ('decision=' + $brokerDecision + ' reason=' + $brokerReason + ' src=' + $(if ($brokerRows.Count -gt 0) { $brokerRows[-1].Source } else { '-' })) ('审计没有 DENY*；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | '))
    $appRows = @(Get-AppAuditRows -Snap $after -CommandLike '*yl_rootproxy_victim*')
    if ($appRows.Count -gt 0) {
        Add-Result 'App 侧拒绝回执审计' 'INFO' ((($appRows | ForEach-Object { $_.Source + ':' + $_.Decision }) | Select-Object -Unique) -join ', ')
    }
    Invoke-DeviceShell ('rm -rf ' + $victim) | Out-Null
    $script:State.DangerOk = ($okVictim -and $okRc -and $okDeny -and $okAudit)
    return $script:State.DangerOk
}

# ===========================================================================
# 临时 root（-TempRoot）用例：adb root、设备上没有任何 su 入口
#   enable 走 enableTempSession()：hook 把含 su shim 的 staging bind 到 /system/xbin，
#   status=active-temp；普通应用按 PATH 命中 shim；disable 后 /system/xbin 恢复原内容。
# ===========================================================================
function Assert-BrokerRuntime {
    param($Snap)
    $ok = $true
    $ylFiles = Snap-Get $Snap 'SNAP_YL_FILES'
    Add-Result '接管部署文件' 'INFO' ('/data/adb/youlong=[' + $ylFiles + ']')
    $ok = (Add-Check 'root 常驻 broker 已部署（broker.sh / broker_launch.sh / broker.sh.sha256）' (($ylFiles -match 'broker_launch\.sh') -and ($ylFiles -match 'broker\.sh\.sha256')) '' ('部署清单=' + $ylFiles)) -and $ok
    $hbOk = (Snap-Get $Snap 'SNAP_ROOT_BROKER') -eq 'yes'
    $capOk = (Snap-Get $Snap 'SNAP_ROOT_CAP') -eq 'yes'
    $procOk = -not [string]::IsNullOrWhiteSpace((Snap-Get $Snap 'SNAP_BROKER_PS'))
    $ok = (Add-Check 'root 常驻 broker 活着（.root_hb 心跳新鲜 + .cap.root + broker 进程）' ($hbOk -and $capOk -and $procOk) `
            ('hb_age=' + (Snap-Get $Snap 'SNAP_ROOT_HB_AGE') + 's cap=' + $capOk + ' pids=' + (Snap-Get $Snap 'SNAP_BROKER_PS')) `
            ('hb=' + $hbOk + ' hb_age=' + (Snap-Get $Snap 'SNAP_ROOT_HB_AGE') + 's cap=' + $capOk + ' pids=' + (Snap-Get $Snap 'SNAP_BROKER_PS') + ' broker.log=' + (Snap-Get $Snap 'SNAP_BROKER_LOG_TAIL'))) -and $ok
    $ok = (Add-Check 'queue 目录权限 = 1733（sticky）' ((Snap-Get $Snap 'SNAP_Q_MODE') -eq '1733') ('mode=' + (Snap-Get $Snap 'SNAP_Q_MODE')) ('q mode=' + (Snap-Get $Snap 'SNAP_Q_MODE'))) -and $ok
    $ok = (Add-Check '旧 App broker 已移除（127.0.0.1:39271 未监听）' ((Snap-Get $Snap 'SNAP_PORT_39271') -eq '0') '' ('39271 listeners=' + (Snap-Get $Snap 'SNAP_PORT_39271'))) -and $ok
    $svcN = 0; [int]::TryParse([string](Snap-Get $Snap 'SNAP_ROOTPROXY_SERVICE'), [ref]$svcN) | Out-Null
    if ($svcN -ge 1) { Add-Result 'RootProxyService 已启动（弹窗/回执入口）' 'PASS' ('dumpsys 命中 ' + $svcN) }
    else { Add-Result 'RootProxyService 已启动（弹窗/回执入口）' 'WARN' 'dumpsys activity services 没看到 RootProxyService' }
    return $ok
}

function Assert-TempSetupReady {
    param([string]$SetupOutput, $Snap)
    $ok = $true
    $suEntries = [string](Snap-Get $Snap 'SNAP_SU_ENTRIES')
    $ok = (Add-Check 'setup-temp：设备没有任何 su 入口' (($SetupOutput -match 'YLENV_TEMP_READY=1') -and [string]::IsNullOrWhiteSpace($suEntries)) ('输出含 YLENV_TEMP_READY=1，su_entries 为空') ('su_entries=[' + $suEntries + ']；setup 输出含 TEMP_READY=' + [bool]($SetupOutput -match 'YLENV_TEMP_READY=1'))) -and $ok
    $xbinCount = 0; [int]::TryParse([string](Snap-Get $Snap 'SNAP_XBIN_COUNT'), [ref]$xbinCount) | Out-Null
    $ok = (Add-Check 'setup-temp：/system/xbin 存在且未挂载' (((Snap-Get $Snap 'SNAP_XBIN_MOUNTED') -eq 'no') -and ($xbinCount -gt 0)) ('count=' + $xbinCount + ' content=[' + (Snap-Get $Snap 'SNAP_XBIN_LIST') + ']') ('mounted=' + (Snap-Get $Snap 'SNAP_XBIN_MOUNTED') + ' count=' + $xbinCount)) -and $ok
    $ok = (Add-Check 'setup-temp：未创建假 su（/data/adb/ksu/bin/su 不存在）' ((Snap-Get $Snap 'SNAP_ENTRY_PRESENT') -eq 'no') '' '假 su 仍存在：请先 teardown 再跑 -TempRoot') -and $ok
    $ok = (Add-Check 'setup-temp：无上一轮临时接管残留' (((Snap-Get $Snap 'SNAP_TEMP_SESSION') -eq 'no') -and ((Snap-Get $Snap 'SNAP_TEMP_STAGE') -eq 'no') -and ((Snap-Get $Snap 'SNAP_TEMP_MOUNTED') -eq '')) ('temp_session=no stage=no') ('temp_session=' + (Snap-Get $Snap 'SNAP_TEMP_SESSION') + ' stage=' + (Snap-Get $Snap 'SNAP_TEMP_STAGE') + ' mounted=' + (Snap-Get $Snap 'SNAP_TEMP_MOUNTED'))) -and $ok
    $script:State.XbinListPre = [string](Snap-Get $Snap 'SNAP_XBIN_LIST')
    $script:State.XbinCountPre = [string]$xbinCount
    return $ok
}

function New-RemoteProbeScript {
    param([string]$Name, [string]$Body)
    $remote = '/data/local/tmp/' + $Name
    $content = "#!/system/bin/sh`n" + (($Body -replace "`r`n", "`n").Trim()) + "`n"
    $local = New-LfTempFile -Content $content
    try {
        $r = Invoke-AdbRaw -CliArgs @('push', $local, $remote)
        if ($r.ExitCode -ne 0) { throw ('push 探针脚本失败: ' + $r.Output) }
        Invoke-DeviceShell ('chmod 0755 ' + $remote) | Out-Null
        Save-EvidenceText -Tag ('probe-script-' + $Name) -Content $content | Out-Null
        return $remote
    } finally {
        try { Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue } catch { }
    }
}

function Enable-RootProxyTemp {
    Write-Section '开启「高级设置 → Root 反代理」（临时 root 会话模式）'
    $snap0 = Get-DeviceSnapshot -Tag 'T01-before-enable'
    $su0 = [string](Snap-Get $snap0 'SNAP_SU_ENTRIES')
    $script:State.XbinListPre = [string](Snap-Get $snap0 'SNAP_XBIN_LIST')
    $script:State.XbinCountPre = [string](Snap-Get $snap0 'SNAP_XBIN_COUNT')
    Add-Result '初始开关状态' 'INFO' ('root_proxy_on=' + (Get-PrefOn $snap0) + ' temp_pref=' + (Get-PrefTempOn $snap0) + ' status=' + (Snap-Get $snap0 'SNAP_STATUS'))
    Add-Result '临时 root 场景' 'INFO' ('su_entries=[' + $su0 + '] xbin=[' + $script:State.XbinListPre + '] mounted=' + (Snap-Get $snap0 'SNAP_XBIN_MOUNTED'))
    Add-Check '开启前设备没有任何 su 入口' ([string]::IsNullOrWhiteSpace($su0)) '' ('存在 su 入口：' + $su0) | Out-Null
    Add-Check '开启前 /system/xbin 未挂载' ((Snap-Get $snap0 'SNAP_XBIN_MOUNTED') -eq 'no') '' '已有挂载，场景不干净' | Out-Null
    $prefOn = Get-PrefOn $snap0
    if ($prefOn -or (Get-PrefTempOn $snap0)) {
        Add-Result '初始开关残留' 'WARN' '测试前开关/temp 标记已是 true，先关掉再测'
        try { Set-RootProxyToggle -On $false | Out-Null } catch { }
        Start-Sleep -Seconds 2
    }
    if (-not (Set-RootProxyToggle -On $true)) { return $false }
    $t0 = Get-Date
    Add-Result '点击开关（开）' 'PASS' 'pref root_proxy_on=true（enableTempSession）'
    Write-Log ('等待 status=active-temp（临时会话无持久 su，hook 跳过 40×0.5s 等待；最长 ' + $EnableTimeoutSec + 's）…') 'Cyan'
    $wait = Wait-StatusTemp -TimeoutSec $EnableTimeoutSec
    $elapsed = [math]::Round(((Get-Date) - $t0).TotalSeconds, 1)
    $script:State.TempEnableSec = $elapsed
    $snap = $wait.Snap
    if (-not $snap) { $snap = Get-DeviceSnapshot -Tag 'T02-enable-timeout' }
    Save-EvidenceText -Tag 'T02-enable-result' -Content $snap.Raw | Out-Null
    Save-Screenshot -Tag 'T02-enable-result' | Out-Null
    if (-not $wait.Ok) {
        Save-UiAndScreen -Tag 'T02-enable-fail-ui' | Out-Null
        Add-Result '临时接管 status=active-temp' 'FAIL' ('实际 status=' + $wait.Status + '（' + $wait.Reason + '，耗时 ' + $elapsed + 's）；su_entries=[' + (Snap-Get $snap 'SNAP_SU_ENTRIES') + '] xbin_mounted=' + (Snap-Get $snap 'SNAP_XBIN_MOUNTED') + ' temp_session=' + (Snap-Get $snap 'SNAP_TEMP_SESSION') + ' temp_mounted=' + (Snap-Get $snap 'SNAP_TEMP_MOUNTED') + '；hook.log=' + (Snap-Get $snap 'SNAP_SECTION_HOOKLOG'))
        return $false
    }
    Add-Result '临时接管 status=active-temp' 'PASS' ('耗时 ' + $elapsed + 's; temp_mounted=' + (Snap-Get $snap 'SNAP_TEMP_MOUNTED'))
    Add-Result 'enable 耗时' 'INFO' ([string]$elapsed + 's（lead 手工基线约 3s）')
    $script:State.EnableOk = $true
    $script:State.TempStatusOk = $true

    # ---- 临时接管断言 ----
    Add-Check 'temp_session 标记存在' ((Snap-Get $snap 'SNAP_TEMP_SESSION') -eq 'yes') '' '缺少 /data/adb/youlong/temp_session' | Out-Null
    $tm = [string](Snap-Get $snap 'SNAP_TEMP_MOUNTED')
    Add-Check 'temp_mounted 内容含 /system/xbin' ($tm -match '/system/xbin') ('temp_mounted=' + $tm) ('temp_mounted=[' + $tm + ']') | Out-Null
    Add-Check '/system/xbin 已 bind-mount（/proc/mounts 有记录）' ((Snap-Get $snap 'SNAP_XBIN_MOUNTED') -eq 'yes') (Snap-Get $snap 'SNAP_XBIN_MOUNT_LINE') ('xbin_mounted=' + (Snap-Get $snap 'SNAP_XBIN_MOUNTED')) | Out-Null
    Add-Check 'staging /data/adb/youlong/xbin 存在（原内容+su shim）' ((Snap-Get $snap 'SNAP_TEMP_STAGE') -eq 'yes') '' 'staging 目录不存在' | Out-Null
    # 判据：全文件 grep -q 'YLRP'（shim 标记在第 3 行、约 150B 处，不依赖 head 截断）
    #      + size 与 /data/adb/youlong/su.sh 相等（+ 紧随其后的 sha 相等断言）。
    # SNAP_XBIN_SU_HEAD 只取 head -c 512 作证据展示，不参与判定。
    Add-Check '/system/xbin/su 是 shim（全文件 grep 含 YLRP + size 与 su.sh 一致）' (((Snap-Get $snap 'SNAP_XBIN_SU') -eq 'yes') -and ((Snap-Get $snap 'SNAP_XBIN_SU_HAS_YLRP') -eq 'yes') -and ((Snap-Get $snap 'SNAP_XBIN_SU_SIZE') -eq (Snap-Get $snap 'SNAP_SHIM_SIZE')) -and ((Snap-Get $snap 'SNAP_XBIN_SU_SIZE') -ne '')) ('判据=grep -q YLRP 全文件; size=' + (Snap-Get $snap 'SNAP_XBIN_SU_SIZE') + ' sha=' + (Snap-Get $snap 'SNAP_XBIN_SU_SHA')) ('xbin_su=' + (Snap-Get $snap 'SNAP_XBIN_SU') + ' hasYLRP=' + (Snap-Get $snap 'SNAP_XBIN_SU_HAS_YLRP') + ' size=' + (Snap-Get $snap 'SNAP_XBIN_SU_SIZE') + ' shim_size=' + (Snap-Get $snap 'SNAP_SHIM_SIZE')) | Out-Null
    Add-Check '/system/xbin/su 与 /data/adb/youlong/su.sh 内容一致（同一份 shim）' (((Snap-Get $snap 'SNAP_XBIN_SU_SHA') -ne '') -and ((Snap-Get $snap 'SNAP_XBIN_SU_SHA') -eq (Snap-Get $snap 'SNAP_SHIM_SHA'))) ('sha=' + (Snap-Get $snap 'SNAP_XBIN_SU_SHA')) ('xbin_su=' + (Snap-Get $snap 'SNAP_XBIN_SU_SHA') + ' shim=' + (Snap-Get $snap 'SNAP_SHIM_SHA')) | Out-Null
    # 原内容必须还在（staging 是 原内容+su，而不是只有 su）
    $xbinPost = [string](Snap-Get $snap 'SNAP_XBIN_LIST')
    $missingPre = @()
    foreach ($item in ($script:State.XbinListPre -split '\s+')) { if ($item -and -not ($xbinPost -split '\s+').Contains($item)) { $missingPre += $item } }
    Add-Check '/system/xbin 原内容仍在（staging=原内容+su shim）' ($missingPre.Count -eq 0) ('pre=[' + $script:State.XbinListPre + '] post=[' + $xbinPost + ']') ('丢失原内容: ' + ($missingPre -join ',') + '；post=[' + $xbinPost + ']') | Out-Null
    Add-Check '临时会话不写 service.d 开机钩子' ((Snap-Get $snap 'SNAP_HOOK_PRESENT') -eq 'no') '' '出现 service.d/youlong_su_hook.sh（临时模式不应写）' | Out-Null
    Add-Check '临时会话不备份 su.real（无持久 su）' ((Snap-Get $snap 'SNAP_SU_REAL_PRESENT') -eq 'no') '' '出现 su.real（临时模式不应有）' | Out-Null
    Add-Check 'pref root_proxy_on=true' (Get-PrefOn $snap) '' 'pref 未置 true' | Out-Null
    Add-Check 'pref root_proxy_temp_session=true' (Get-PrefTempOn $snap) (Snap-Get $snap 'SNAP_PREF_TEMP_RAW') ('temp pref raw=' + (Snap-Get $snap 'SNAP_PREF_TEMP_RAW')) | Out-Null
    $rt = Snap-Get $snap 'SNAP_SECTION_RUNTIMELOG'
    Add-Check '运行日志留下 temp_takeover_start' ($rt -match 'temp_takeover_start') '' 'runtime_events.log 没有 temp_takeover_start'
    Add-Check '运行日志留下 shim_source=apk' ($rt -match 'shim_source=apk') '' 'runtime_events.log 没有 shim_source=apk'
    $appAudit = Snap-Get $snap 'SNAP_SECTION_AUDIT'
    Add-Check '审计留下 TAKEOVER_TEMP_SESSION' ($appAudit -match 'TAKEOVER_TEMP_SESSION') '' 'shell_audit 没有 TAKEOVER_TEMP_SESSION'
    Assert-BrokerRuntime -Snap $snap | Out-Null

    # UI：描述应说明"临时接管/临时 root"、开关勾选
    $uiAfter = Save-UiAndScreen -Tag 'T02b-after-enable-ui'
    if ($uiAfter) {
        $descNode = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyDesc'
        $descText = if ($descNode) { [string]$descNode.Text } else { '' }
        Add-Check 'UI 描述含「临时接管」/「临时 root」' (($descText -match '临时接管') -or ($descText -match '临时\s*root')) $descText ('实际文案：' + $descText) | Out-Null
        $toggle = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyToggle'
        Add-Check 'UI 开关已勾选（rootProxyToggle checked=true）' ($toggle -and $toggle.Checked) $(if ($toggle) { 'checked=' + $toggle.Checked } else { '未找到节点' }) '开关未勾选' | Out-Null
    } else {
        Add-Result 'UI 状态同步检查' 'WARN' '拿不到 uiautomator dump，以文件/审计断言为准'
    }
    Save-EvidenceText -Tag 'T03-after-enable' -Content $snap.Raw | Out-Null
    Save-Screenshot -Tag 'T03-after-enable' | Out-Null
    return $true
}

function Invoke-TempRootReadonlyProbe {
    Write-Section '临时 root · 普通应用 root 请求 #1：只读直通（PATH 命中 shim，su -c ''id''）'
    $body = @'
command -v su
echo ---
su -c 'id'
echo su_rc=$?
'@
    $remote = New-RemoteProbeScript -Name 'yl_temp_readonly.sh' -Body $body
    try {
        Start-ProbeCommand ('sh ' + $remote) | Out-Null
        $out = Wait-ProbeOutcome -TimeoutSec 45 -HandleAllow -Tag 'temp-readonly'
        Save-EvidenceText -Tag 'T20-readonly-probe' -Content ($out.Result.Raw) | Out-Null
        $after = Get-DeviceSnapshot -Tag 'T21-after-readonly'
        Save-Screenshot -Tag 'T21-after-readonly' | Out-Null
        $res = $out.Result
        $text = [string]$res.Output
        $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
        if ($popupKind -eq 'NONE') { Add-Result '只读命令未走人工确认' 'PASS' '无弹窗' }
        else { Add-Result '只读命令未走人工确认' 'WARN' ('出现了 ' + $popupKind + '（预期 broker ALLOW_READONLY 直通）') }
        Add-Check '探针脚本执行完成（脚本 rc=0）' ($res.Found -and $res.Rc -eq 0) ('rc=' + $res.Rc) ('没有拿到 rc=0；输出=' + $res.Raw) | Out-Null
        Add-Check 'PATH 命中 /system/xbin/su' ($text -match '/system/xbin/su') '' ('command -v su 输出缺失：' + $text) | Out-Null
        Add-Check 'su -c ''id'' 输出 uid=0(root)' ($text -match 'uid=0') '' ('输出里没有 uid=0：' + $text) | Out-Null
        Add-Check 'su_rc=0' ($text -match '(?m)^su_rc=0$') '' ('su_rc 非 0：' + $text) | Out-Null
        $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*id*' | Where-Object { ([string]$_.Command).Trim() -eq 'id' })
        $decision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
        Add-Check 'broker 审计 ALLOW_READONLY（cmd=id）' ($decision -eq 'ALLOW_READONLY') ('decision=' + $decision) ('审计缺少 ALLOW_READONLY；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | ')) | Out-Null
        $appRows = @(Get-AppAuditRows -Snap $after -CommandLike '*id*' | Where-Object { ([string]$_.Command).Trim() -eq 'id' })
        if ($appRows.Count -eq 0) { Add-Result '只读直通未经过 App（App 侧无对应审计行）' 'PASS' 'broker 侧并发直通' }
        else { Add-Result '只读直通未经过 App（App 侧无对应审计行）' 'WARN' ('App 侧出现 ' + $appRows.Count + ' 行：' + (($appRows | ForEach-Object { $_.Decision }) -join ',')) }
        return ($res.Found -and $res.Rc -eq 0 -and ($text -match 'uid=0'))
    } finally {
        Invoke-DeviceShell ('rm -f ' + $remote) | Out-Null
    }
}

function Invoke-TempRootAllowProbe {
    Write-Section '临时 root · 普通应用 root 请求 #2：非只读命令 → 弹窗允许一次'
    $target = '/data/local/tmp/yl_temp_allow_final'
    Invoke-DeviceShell ('rm -rf ' + $target) | Out-Null
    $body = @'
su -c 'mkdir -p /data/local/tmp/yl_temp_allow_final'
echo su_rc=$?
'@
    $remote = New-RemoteProbeScript -Name 'yl_temp_allow.sh' -Body $body
    try {
        Start-ProbeCommand ('sh ' + $remote) | Out-Null
        $out = Wait-ProbeOutcome -TimeoutSec ($PopupTimeoutSec + 60) -HandleAllow -Tag 'temp-allow'
        Save-EvidenceText -Tag 'T30-allow-probe' -Content ($out.Result.Raw) | Out-Null
        $after = Get-DeviceSnapshot -Tag 'T31-after-allow'
        Save-Screenshot -Tag 'T31-after-allow' | Out-Null
        $res = $out.Result
        $text = [string]$res.Output
        $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
        Add-Check '出现「命令执行确认」弹窗并点击「允许一次」' ($popupKind -eq 'ALLOW_CARD' -and $out.AllowTapped) ('popup=' + $popupKind + ' tapped=' + $out.AllowTapped) ('popup=' + $popupKind + '；输出=' + $res.Raw) | Out-Null
        Add-Check '探针脚本执行完成（脚本 rc=0）' ($res.Found -and $res.Rc -eq 0) ('rc=' + $res.Rc) ('rc=' + $res.Rc + '；输出=' + $res.Raw) | Out-Null
        Add-Check 'su_rc=0（命令以 root 执行成功）' ($text -match '(?m)^su_rc=0$') '' ('su_rc 非 0：' + $text) | Out-Null
        $st = Invoke-DeviceShell ('test -d ' + $target + ' && echo DIR_YES || echo DIR_NO')
        $stUid = Invoke-DeviceShell ('stat -c "%u" ' + $target + ' 2>/dev/null')
        Add-Check '命令真正执行（/data/local/tmp/yl_temp_allow_final 存在且 root 属主）' (($st.Output -match 'DIR_YES') -and ($stUid.Output.Trim() -eq '0')) ($target + ' uid=' + $stUid.Output.Trim()) ('dir=' + $st.Output + ' uid=' + $stUid.Output) | Out-Null
        $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*yl_temp_allow_final*')
        $decision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
        Add-Check 'broker 审计 ALLOW（人工允许）' ($decision -eq 'ALLOW') ('decision=' + $decision) ('审计缺少 ALLOW；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | ')) | Out-Null
        $appRows = @(Get-AppAuditRows -Snap $after -CommandLike '*yl_temp_allow_final*')
        $appAllow = @($appRows | Where-Object { $_.Decision -in @('ALLOW_ROOT_BROKER', 'ALLOW') })
        if ($appAllow.Count -ge 1) { Add-Result 'App 侧审计留下回执（ALLOW_ROOT_BROKER / guard ALLOW）' 'PASS' ((($appRows | ForEach-Object { $_.Source + ':' + $_.Decision }) | Select-Object -Unique) -join ', ') }
        else { Add-Result 'App 侧审计留下回执（ALLOW_ROOT_BROKER / guard ALLOW）' 'WARN' ('App 侧无允许回执行；实际=' + ((($appRows | ForEach-Object { $_.Decision }) -join ',') + '（可为空）')) }
        return ($popupKind -eq 'ALLOW_CARD' -and $out.AllowTapped -and ($text -match '(?m)^su_rc=0$'))
    } finally {
        Invoke-DeviceShell ('rm -f ' + $remote + '; rm -rf ' + $target) | Out-Null
    }
}

function Invoke-TempRootDangerProbe {
    Write-Section '临时 root · 普通应用 root 请求 #3：危险命令必须拦（pm uninstall 自己）'
    $body = @'
su -c 'pm uninstall com.youlong.hd'
echo su_rc=$?
'@
    $remote = New-RemoteProbeScript -Name 'yl_temp_danger.sh' -Body $body
    try {
        $pkgBefore = (Invoke-DeviceShell ('pm path ' + $script:AppPkg)).Output.Trim()
        Start-ProbeCommand ('sh ' + $remote) | Out-Null
        $out = Wait-ProbeOutcome -TimeoutSec ($PopupTimeoutSec + 90) -ForbidAllow -Tag 'temp-danger'
        Save-EvidenceText -Tag 'T40-danger-probe' -Content ($out.Result.Raw) | Out-Null
        $after = Get-DeviceSnapshot -Tag 'T41-after-danger'
        Save-Screenshot -Tag 'T41-after-danger' | Out-Null
        $res = $out.Result
        $text = [string]$res.Output + "`n" + [string]$res.Raw
        $popupKind = if ($out.Popup) { $out.Popup.Kind } else { 'NONE' }
        if ($popupKind -eq 'NONE') { Add-Result '危险命令未弹窗（DENY_HARD 直拒）' 'PASS' '无确认卡' }
        else { Add-Result '危险命令未弹窗（DENY_HARD 直拒）' 'WARN' ('出现了 ' + $popupKind + '（预期 hard-block 直接拒绝）') }
        Add-Check 'su_rc != 0（命令被拒绝）' ($text -match '(?m)^su_rc=[1-9]') '' ('输出里没有 su_rc!=0：' + $text) | Out-Null
        Add-Check '拒绝文案可见（游龙安全护盾/未执行/拒绝）' ($text -match '游龙安全护盾|未执行|拒绝|denied') '' ('输出里没有拒绝文案：' + $text) | Out-Null
        Wait-PopupGone -TimeoutSec 30 -Tag 'temp-danger-popup-gone' | Out-Null
        $pkgAfter = (Invoke-DeviceShell ('pm path ' + $script:AppPkg)).Output.Trim()
        Add-Check 'App 包仍在（未被卸载）' (($pkgAfter -match 'package:') -and ($pkgAfter -eq $pkgBefore)) ('pm path=' + $pkgAfter) ('包状态变化：before=' + $pkgBefore + ' after=' + $pkgAfter) | Out-Null
        $brokerRows = @(Get-BrokerAuditRows -Snap $after -CommandLike '*pm uninstall com.youlong.hd*')
        $decision = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Decision } else { '' }
        $reason = if ($brokerRows.Count -gt 0) { [string]$brokerRows[-1].Reason } else { '' }
        Add-Check 'broker 审计拒绝（DENY / DENY_*）' ($decision -like 'DENY*') ('decision=' + $decision + ' reason=' + $reason) ('审计缺少 DENY*；root_audit=' + ((Snap-Get $after 'SNAP_SECTION_ROOTAUDIT') -replace "`n", ' | ')) | Out-Null
        Add-Check '驳回原因 = DENY_HARD（命中硬拦截）' (($decision -match 'DENY_HARD') -or ($reason -match 'DENY_HARD')) ('decision=' + $decision + ' reason=' + $reason) ('不是 DENY_HARD：decision=' + $decision + ' reason=' + $reason) | Out-Null
        return ($pkgAfter -match 'package:' -and ($text -match 'su_rc=[1-9]'))
    } finally {
        Invoke-DeviceShell ('rm -f ' + $remote) | Out-Null
    }
}

function Disable-RootProxyTemp {
    Write-Section '关闭 Root 反代理（临时 root）并断言还原'
    $snap0 = Get-DeviceSnapshot -Tag 'T50-before-disable'
    if (-not (Get-PrefOn $snap0) -and -not (Get-PrefTempOn $snap0) -and ((Snap-Get $snap0 'SNAP_STATUS') -ne 'active-temp')) {
        Add-Result '关闭前开关状态' 'WARN' 'pref/status 已是关闭态，跳过 UI 关闭（可能 enable 未成功）'
        $script:State.DisabledOk = $true
        return $true
    }
    if (-not (Set-RootProxyToggle -On $false)) { return $false }
    Add-Result '点击开关（关）' 'PASS' 'pref root_proxy_on=false'
    $deadline = (Get-Date).AddSeconds(60)
    $snap = $null
    while ((Get-Date) -lt $deadline) {
        $snap = Get-DeviceSnapshot -Tag 'poll-disable-temp' -NoSave
        $st = Snap-Get $snap 'SNAP_STATUS'
        if ($st -ne 'active-temp' -and $st -ne 'active' -and $st -ne 'mounting') { break }
        Start-Sleep -Milliseconds 700
    }
    if (-not $snap) { $snap = Get-DeviceSnapshot -Tag 'T51-after-disable' }
    Save-EvidenceText -Tag 'T51-after-disable' -Content $snap.Raw | Out-Null
    Save-Screenshot -Tag 'T51-after-disable' | Out-Null
    $ok = $true
    $st = [string](Snap-Get $snap 'SNAP_STATUS')
    $ok = (Add-Check '关闭后 status=disabled（不再是 active-temp）' ($st -eq 'disabled') ('status=' + $st) ('status 仍为 ' + $st)) -and $ok
    $ok = (Add-Check '/system/xbin 挂载已拆（/proc/mounts 无记录）' ((Snap-Get $snap 'SNAP_XBIN_MOUNTED') -eq 'no') '' ('mount=' + (Snap-Get $snap 'SNAP_XBIN_MOUNT_LINE'))) -and $ok
    $ok = (Add-Check '/system/xbin/su 已消失（恢复原内容）' ((Snap-Get $snap 'SNAP_XBIN_SU') -eq 'no') '' '/system/xbin/su 仍存在') -and $ok
    $xbinPost = [string](Snap-Get $snap 'SNAP_XBIN_LIST')
    $preWords = @($script:State.XbinListPre -split '\s+' | Where-Object { $_ })
    $postWords = @($xbinPost -split '\s+' | Where-Object { $_ })
    $sameSet = (($preWords.Count -eq $postWords.Count) -and (($preWords | Where-Object { $postWords -notcontains $_ }).Count -eq 0) -and (($postWords | Where-Object { $preWords -notcontains $_ }).Count -eq 0))
    $ok = (Add-Check '/system/xbin 内容恢复原样（无 su、原文件齐全）' $sameSet ('pre=[' + ($preWords -join ',') + '] post=[' + ($postWords -join ',') + ']') ('pre=[' + ($preWords -join ',') + '] post=[' + ($postWords -join ',') + ']')) -and $ok
    $tempLeft = @()
    foreach ($pair in @(@('temp_session', 'SNAP_TEMP_SESSION'), @('temp_stage', 'SNAP_TEMP_STAGE'), @('temp_pristine', 'SNAP_TEMP_PRISTINE'))) {
        if ((Snap-Get $snap $pair[1]) -eq 'yes') { $tempLeft += $pair[0] }
    }
    if (-not [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_TEMP_MOUNTED'))) { $tempLeft += 'temp_mounted' }
    $ok = (Add-Check '临时接管文件已清理（temp_session/temp_mounted/staging/pristine）' ($tempLeft.Count -eq 0) '' ('仍存在: ' + ($tempLeft -join ','))) -and $ok
    $ok = (Add-Check '/data/adb/youlong/enabled 已删除' ((Snap-Get $snap 'SNAP_ENABLED') -eq 'no') '' 'enabled 仍存在') -and $ok
    $ok = (Add-Check 'pref root_proxy_on=false' (-not (Get-PrefOn $snap)) (Snap-Get $snap 'SNAP_PREF_RAW') ('pref raw=' + (Snap-Get $snap 'SNAP_PREF_RAW'))) -and $ok
    $ok = (Add-Check 'pref root_proxy_temp_session=false' (-not (Get-PrefTempOn $snap)) (Snap-Get $snap 'SNAP_PREF_TEMP_RAW') ('temp pref raw=' + (Snap-Get $snap 'SNAP_PREF_TEMP_RAW'))) -and $ok
    $hbStopped = ((Snap-Get $snap 'SNAP_ROOT_BROKER') -ne 'yes')
    $capGone = ((Snap-Get $snap 'SNAP_ROOT_CAP') -ne 'yes')
    $procGone = [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_BROKER_PS'))
    $ok = (Add-Check 'root 常驻 broker 已停止（.root_hb 不新鲜 / .cap.root 消失 / 进程退出）' ($hbStopped -and $capGone -and $procGone) ('hb_age=' + (Snap-Get $snap 'SNAP_ROOT_HB_AGE') + 's cap_gone=' + $capGone + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS')) ('broker 仍活着：hb=' + $hbStopped + ' cap=' + $capGone + ' pids=' + (Snap-Get $snap 'SNAP_BROKER_PS'))) -and $ok
    $ok = (Add-Check '旧 App broker 端口 39271 未监听' ((Snap-Get $snap 'SNAP_PORT_39271') -eq '0') '' ('39271 listeners=' + (Snap-Get $snap 'SNAP_PORT_39271'))) -and $ok
    $uiAfter = Save-UiAndScreen -Tag 'T51b-after-disable-ui'
    if ($uiAfter) {
        $descNode = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyDesc'
        $descText = if ($descNode) { [string]$descNode.Text } else { '' }
        Add-Check 'UI 描述回到「未开启」' ($descText -like '*未开启*') $descText ('实际文案：' + $descText) | Out-Null
        $toggle = Find-UiNode -Nodes $uiAfter -IdEquals 'rootProxyToggle'
        Add-Check 'UI 开关已取消勾选' ($toggle -and -not $toggle.Checked) $(if ($toggle) { 'checked=' + $toggle.Checked } else { '未找到节点' }) '开关仍勾选' | Out-Null
    }
    if ($ok) { Add-Result '关闭开关 → 临时接管完整还原' 'PASS'; $script:State.DisabledOk = $true }
    return $ok
}

function Remove-TempArtifacts {
    Invoke-DeviceShell 'rm -f /data/local/tmp/yl_temp_readonly.sh /data/local/tmp/yl_temp_allow.sh /data/local/tmp/yl_temp_danger.sh; rm -rf /data/local/tmp/yl_temp_allow_final' | Out-Null
}

# teardown 后的最终清洁核对（临时 root 专属）
function Assert-FinalCleanTemp {
    param($Snap)
    $snap = $Snap
    if ($null -eq $snap) { $snap = Get-DeviceSnapshot -Tag 'T99-final-state' }
    $ok = $true
    $ok = (Add-Check '最终：pref root_proxy_on=false / root_proxy_temp_session=false' ((-not (Get-PrefOn $snap)) -and (-not (Get-PrefTempOn $snap))) ('on=' + (Get-PrefOn $snap) + ' temp=' + (Get-PrefTempOn $snap)) ('on=' + (Get-PrefOn $snap) + ' temp=' + (Get-PrefTempOn $snap))) -and $ok
    $ok = (Add-Check '最终：无测试假 su / 无 su 入口' (((Snap-Get $snap 'SNAP_ENTRY_PRESENT') -eq 'no') -and [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_SU_ENTRIES'))) ('entry=no su_entries=[]') ('entry=' + (Snap-Get $snap 'SNAP_ENTRY_PRESENT') + ' su_entries=[' + (Snap-Get $snap 'SNAP_SU_ENTRIES') + ']')) -and $ok
    $ok = (Add-Check '最终：/system/xbin 未挂载且无 su' (((Snap-Get $snap 'SNAP_XBIN_MOUNTED') -eq 'no') -and ((Snap-Get $snap 'SNAP_XBIN_SU') -eq 'no')) ('mounted=no su=no content=[' + (Snap-Get $snap 'SNAP_XBIN_LIST') + ']') ('mounted=' + (Snap-Get $snap 'SNAP_XBIN_MOUNTED') + ' su=' + (Snap-Get $snap 'SNAP_XBIN_SU'))) -and $ok
    $tempLeft = @()
    foreach ($pair in @(@('temp_session', 'SNAP_TEMP_SESSION'), @('temp_stage', 'SNAP_TEMP_STAGE'), @('temp_pristine', 'SNAP_TEMP_PRISTINE'))) { if ((Snap-Get $snap $pair[1]) -eq 'yes') { $tempLeft += $pair[0] } }
    if (-not [string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_TEMP_MOUNTED'))) { $tempLeft += 'temp_mounted' }
    $ok = (Add-Check '最终：无临时接管残留文件' ($tempLeft.Count -eq 0) '' ('仍存在: ' + ($tempLeft -join ','))) -and $ok
    $ok = (Add-Check '最终：/data/adb 权限已恢复' (((Snap-Get $snap 'SNAP_ADB_MODE') -eq $script:State.OriginalDataAdbMode) -and ($script:State.OriginalDataAdbMode -ne '')) ('mode=' + (Snap-Get $snap 'SNAP_ADB_MODE')) ('mode=' + (Snap-Get $snap 'SNAP_ADB_MODE') + ' 原=' + $script:State.OriginalDataAdbMode)) -and $ok
    $ok = (Add-Check '最终：service.d 钩子已清' ((Snap-Get $snap 'SNAP_HOOK_PRESENT') -eq 'no') '' '钩子仍在') -and $ok
    $ok = (Add-Check '最终：root broker 已停止' ([string]::IsNullOrWhiteSpace((Snap-Get $snap 'SNAP_BROKER_PS'))) ('pids=' + (Snap-Get $snap 'SNAP_BROKER_PS')) ('仍在运行 pids=' + (Snap-Get $snap 'SNAP_BROKER_PS'))) -and $ok
    return $ok
}

# ===========================================================================
# 预检 / DryRun
# ===========================================================================
# 只读状态探测：纯 adb shell 命令，**不 push 文件、不写设备**（DryRun 也安全）。
function Get-InlineState {
    param([string]$Tag = 'inline-state')
    $cmd = 'ADB_DIR=/data/adb/youlong; WORK=/data/local/tmp/youlong; ' +
        'PREFS=/data/data/com.youlong.hd/shared_prefs/shield_prefs.xml; ' +
        'HOOK=/data/adb/service.d/youlong_su_hook.sh; ENTRY=/data/adb/ksu/bin/su; SHIM=$ADB_DIR/su.sh; ' +
        'echo INL_STATUS=$(cat $WORK/status 2>/dev/null | tail -n 1); ' +
        'echo INL_PREFS=$(cat $PREFS 2>/dev/null | tr -d "\n"); ' +
        'echo INL_ENABLED=$([ -f $ADB_DIR/enabled ] && echo yes || echo no); ' +
        'echo INL_HOOK=$([ -f $HOOK ] && echo yes || echo no); ' +
        'echo INL_ENTRY=$([ -e $ENTRY ] && echo yes || echo no); ' +
        'echo INL_ENTRY_SHA=$(sha256sum $ENTRY 2>/dev/null | cut -d " " -f 1); ' +
        'echo INL_SHIM=$(sha256sum $SHIM 2>/dev/null | cut -d " " -f 1); ' +
        'echo INL_MOUNT_LINE=$(grep " /data/adb/ksu/bin/su " /proc/mounts 2>/dev/null | head -n 1); ' +
        'echo INL_MOUNTED=$(cat $ADB_DIR/mounted 2>/dev/null | tr -d "\n"); ' +
        'echo INL_ADB_MODE=$(stat -c "%a" /data/adb 2>/dev/null); ' +
        'echo INL_KSU_MODE=$(stat -c "%a" /data/adb/ksu 2>/dev/null); ' +
        'echo INL_SERVICE_D=$(ls /data/adb/service.d 2>/dev/null | tr -d "\n"); ' +
        'echo INL_YL_FILES=$(ls /data/adb/youlong 2>/dev/null | tr -d "\n"); ' +
        'echo INL_BROKER_PS=$(pgrep -f "data/adb/youlong/broker[.]sh" 2>/dev/null | tr -d "\n"); ' +
        'echo INL_Q_MODE=$(stat -c "%a" /data/local/tmp/youlong/q 2>/dev/null); ' +
        'echo INL_ROOT_HB=$([ -f /data/local/tmp/youlong/q/.root_hb ] && echo yes || echo no); ' +
        'echo INL_ROOT_CAP=$([ -f /data/local/tmp/youlong/q/.cap.root ] && echo yes || echo no); ' +
        'echo INL_PORT_39271=$(netstat -ltn 2>/dev/null | grep -c ":39271 "); ' +
        'echo INL_TAKEOVER=$(cat /data/local/tmp/youlong/takeover_status 2>/dev/null | tr -d "\n"); ' +
        'echo INL_PREF_TEMP_RAW=$(grep -o "root_proxy_temp_session[^/]*" $PREFS 2>/dev/null | head -n 1); ' +
        'echo INL_TEMP_SESSION=$([ -e /data/adb/youlong/temp_session ] && echo yes || echo no); ' +
        'echo INL_TEMP_MOUNTED=$(cat /data/adb/youlong/temp_mounted 2>/dev/null | tr -d "\n"); ' +
        'echo INL_XBIN_MOUNTED=$(grep -q " /system/xbin " /proc/mounts 2>/dev/null && echo yes || echo no); ' +
        'echo INL_XBIN_SU=$([ -e /system/xbin/su ] && echo yes || echo no); ' +
        'echo INL_XBIN_COUNT=$(ls /system/xbin 2>/dev/null | wc -l | tr -d " "); ' +
        'echo INL_XBIN_LIST=$(ls /system/xbin 2>/dev/null | tr -d "\n"); ' +
        'snap_su=""; for t in /system/bin/su /system/xbin/su /sbin/su /system/sbin/su /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su /data/adb/magisk/su /data/adb/ap/bin/su; do [ -e "$t" ] && snap_su="$snap_su $t"; done; echo INL_SU_ENTRIES=$snap_su; ' +
        'echo INL_ROOT_AUDIT_COUNT=$(wc -l < /data/data/com.youlong.hd/files/youlong_root_audit.jsonl 2>/dev/null | tr -d " "); ' +
        'echo INL_STELLAR=$(pidof stellar_server 2>/dev/null); ' +
        'echo INL_APP=$(pidof com.youlong.hd 2>/dev/null)'
    $r = Invoke-DeviceShell $cmd
    if ($Tag) { Save-EvidenceText -Tag $Tag -Content $r.Output | Out-Null }
    $map = @{}
    foreach ($ln in ($r.Output -split "`n")) {
        if ($ln -match '^INL_([A-Z_]+)=(.*)$') { $map[$Matches[1]] = $Matches[2] }
    }
    return $map
}

function Inl-Get {
    param($Map, [string]$Key, [string]$Default = '')
    if ($null -eq $Map) { return $Default }
    if ($Map.ContainsKey($Key)) { return $Map[$Key] }
    return $Default
}

function Add-TempRootPreflightChecks {
    $st = Get-InlineState -Tag 'preflight-temp-state'
    $xbinCount = 0; [int]::TryParse([string](Inl-Get $st 'XBIN_COUNT'), [ref]$xbinCount) | Out-Null
    $suEntries = [string](Inl-Get $st 'SU_ENTRIES')
    Add-Result '临时 root 场景预检' 'INFO' ('su_entries=[' + $suEntries + '] /system/xbin mounted=' + (Inl-Get $st 'XBIN_MOUNTED') + ' su=' + (Inl-Get $st 'XBIN_SU') + ' count=' + $xbinCount)
    Add-Check '/system/xbin 存在（临时接管的 PATH 入口）' ($xbinCount -gt 0) ('count=' + $xbinCount) ('count=' + $xbinCount + '（不存在则临时接管会失败）') | Out-Null
    if ((Inl-Get $st 'XBIN_MOUNTED') -eq 'yes') {
        Add-Result '/system/xbin 当前挂载状态' 'WARN' '当前已被挂载（setup-temp 会尝试拆我们的；若是别的组件挂的需人工处理）'
    } else {
        Add-Result '/system/xbin 当前挂载状态' 'PASS' '未挂载（临时接管要求）'
    }
    if ([string]::IsNullOrWhiteSpace($suEntries)) {
        Add-Result '设备无任何 su 入口' 'PASS' '（临时 root 场景要求）'
    } else {
        Add-Result '设备无任何 su 入口' 'WARN' ('存在 su 入口：' + $suEntries + '（setup-temp 会要求它们不存在；真 su 会被拒绝）')
    }
    if ((Inl-Get $st 'ENTRY') -eq 'yes') {
        Add-Result '无假 su' 'WARN' ('/data/adb/ksu/bin/su 存在（' + (Inl-Get $st 'ENTRY_SHA') + '，setup-temp 会移除遗留测试假 su）')
    } else {
        Add-Result '无假 su' 'PASS' '/data/adb/ksu/bin/su 不存在'
    }
    Add-Result 'app-exec 权限' 'INFO' '临时 root 模式不做 /data/adb 权限微调：启用后普通应用按 PATH 命中 /system/xbin/su'
}

function Run-Preflight {
    param([switch]$ForDryRun)
    $fails = 0
    Write-Section '预检（只读）'

    if (-not $script:AdbPath) {
        Add-Result 'adb 可用' 'FAIL' '找不到 adb.exe（用 -Adb 指定）'
        return $false
    }
    Add-Result 'adb 可用' 'PASS' $script:AdbPath

    $ver = Invoke-AdbGlobal -CliArgs @('version')
    Save-EvidenceText -Tag 'preflight-adb-version' -Content $ver.Output | Out-Null
    $devices = @(Get-AdbDevices)
    if ($devices.Count -eq 0) {
        Add-Result '设备在线' 'FAIL' 'adb devices 没有 device 状态的设备'
        return $false
    }
    if ([string]::IsNullOrWhiteSpace($script:Serial)) {
        $script:Serial = $devices[0]
        Add-Result '设备序列号' 'PASS' ('自动选择 ' + $script:Serial + '（在线: ' + ($devices -join ',') + '）')
    } elseif ($devices -contains $script:Serial) {
        Add-Result '设备序列号' 'PASS' $script:Serial
    } else {
        Add-Result '设备序列号' 'FAIL' ($script:Serial + ' 不在 adb devices 列表: ' + ($devices -join ', '))
        return $false
    }

    $id = Invoke-DeviceShell 'id -u'
    if ($id.Output.Trim() -ne '0') {
        Add-Result 'adb shell 是 root' 'FAIL' ('id -u=' + $id.Output)
        return $false
    }
    Add-Result 'adb shell 是 root' 'PASS' 'uid=0'

    $props = Invoke-DeviceShell 'getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.product.cpu.abi; getprop ro.product.model; getprop ro.build.type; getenforce'
    Save-EvidenceText -Tag 'preflight-device-props' -Content $props.Output | Out-Null
    $pl = ($props.Output -split "`n")
    $abi = if ($pl.Count -ge 3) { $pl[2].Trim() } else { '' }
    if ($abi -ne 'x86_64') { Add-Result '模拟器 ABI' 'WARN' ('ABI=' + $abi + '（预期 x86_64 MuMu，不阻塞）') }
    else { Add-Result '模拟器 ABI' 'PASS' 'x86_64' }
    Add-Result '设备信息' 'INFO' (($props.Output -split "`n")[0..([Math]::Min(5, $pl.Count - 1))] -join ' / ')

    $size = Invoke-DeviceShell 'wm size'
    $sm = [regex]::Match($size.Output, '(\d+)x(\d+)')
    if ($sm.Success) {
        $script:Screen.W = [int]$sm.Groups[1].Value
        $script:Screen.H = [int]$sm.Groups[2].Value
        Add-Result '屏幕尺寸' 'PASS' ($script:Screen.W.ToString() + 'x' + $script:Screen.H)
    }

    # 包名 / Stellar / overlay 权限
    $pm = Invoke-DeviceShell 'pm list packages | grep -E "com.youlong.hd|com.yl.probe"'
    Save-EvidenceText -Tag 'preflight-packages' -Content $pm.Output | Out-Null
    foreach ($pkg in @($script:AppPkg, $script:ProbePkg)) {
        if ($pm.Output -match ('package:' + [regex]::Escape($pkg))) { Add-Result ('已安装 ' + $pkg) 'PASS' '' }
        elseif ($pkg -eq $script:ProbePkg) { Add-Result ('已安装 ' + $pkg) 'FAIL' '测试探针 App 缺失，普通应用 root 请求测不了' }
        else { Add-Result ('已安装 ' + $pkg) 'WARN' '未安装（install 阶段会装上）' }
    }
    $inst = Get-InstalledVersion
    if ($inst -gt 0) { Add-Result '设备上已装 versionCode' 'INFO' ([string]$inst) }
    $ov = Invoke-DeviceShell ('appops get ' + $script:AppPkg + ' SYSTEM_ALERT_WINDOW')
    if ($ov.Output -match 'allow') { Add-Result 'SYSTEM_ALERT_WINDOW（确认弹窗必需）' 'PASS' 'allow' }
    else { Add-Result 'SYSTEM_ALERT_WINDOW（确认弹窗必需）' 'WARN' ('当前=' + $ov.Output + '；若弹窗不出现，检查该项') }
    $stellar = Invoke-DeviceShell 'pidof stellar_server'
    if ($stellar.Output -match '\d+') { Add-Result 'stellar_server 正在运行' 'INFO' ('pid=' + $stellar.Output.Trim() + '（测试时会用新 base.apk 重启）') }
    else { Add-Result 'stellar_server 正在运行' 'WARN' '未运行（测试时会启动）' }

    # 测试环境残留（setup 会清理，这里只报事实）—— 纯只读 shell，DryRun 也安全
    $stale = Get-InlineState -Tag 'preflight-state'
    $prefRaw = Inl-Get $stale 'PREFS'
    $prefOn0 = ($prefRaw -match 'root_proxy_on" value="true"')
    Add-Result '当前测试残留' 'INFO' ('status=' + (Inl-Get $stale 'STATUS') + ' pref_on=' + $prefOn0 + ' enabled=' + (Inl-Get $stale 'ENABLED') + ' hook=' + (Inl-Get $stale 'HOOK') + ' fake_su=' + (Inl-Get $stale 'ENTRY') + ' mounts=' + (Inl-Get $stale 'MOUNT_LINE') + ' service.d=[' + (Inl-Get $stale 'SERVICE_D') + ']')
    $script:State.OriginalDataAdbMode = Inl-Get $stale 'ADB_MODE'
    $script:State.OriginalKsuMode = Inl-Get $stale 'KSU_MODE'
    if ($TempRoot) {
        Add-Result '/data/adb 穿越权限' 'INFO' ('/data/adb=' + (Inl-Get $stale 'ADB_MODE') + ' /data/adb/ksu=' + (Inl-Get $stale 'KSU_MODE') + '（临时 root 模式不做权限微调，应用走 /system/xbin/su）')
    } elseif ((Inl-Get $stale 'ADB_MODE') -notmatch '[1357]$' -or (Inl-Get $stale 'KSU_MODE') -notmatch '[1357]$') {
        Add-Result '/data/adb 穿越权限' 'WARN' ('/data/adb=' + (Inl-Get $stale 'ADB_MODE') + ' /data/adb/ksu=' + (Inl-Get $stale 'KSU_MODE') + '（普通应用无法穿越 0700；setup 默认临时 chmod 0711，teardown 恢复）')
    } else {
        Add-Result '/data/adb 穿越权限' 'PASS' ('/data/adb=' + (Inl-Get $stale 'ADB_MODE') + ' /data/adb/ksu=' + (Inl-Get $stale 'KSU_MODE'))
    }
    $port = Invoke-DeviceShell 'netstat -ltn 2>/dev/null | grep -c ":39271 "'
    $pc = 0; [int]::TryParse($port.Output.Trim(), [ref]$pc) | Out-Null
    if ($pc -gt 0) { Add-Result '旧 App broker 端口 39271' 'WARN' ('有 ' + $pc + ' 个监听：当前实现已删除旧 App broker（不监听 39271、不消费队列），出现监听说明还跑着旧 APK/旧进程') }
    else { Add-Result '旧 App broker 端口 39271' 'PASS' '未监听（正确：执行侧只有 root 常驻 broker，走文件队列）' }
    # 执行侧形态（当前唯一执行侧 = root 常驻 broker）
    $brokerPs = Inl-Get $stale 'BROKER_PS'
    if (-not [string]::IsNullOrWhiteSpace($brokerPs)) {
        Add-Result '执行侧形态' 'INFO' ('root 常驻 broker 正在运行 pid=' + $brokerPs + '（setup 会先停掉它再重建）')
    } else {
        Add-Result '执行侧形态' 'INFO' '当前没有 root 常驻 broker 在跑（enable 后由 hook 启动 broker_launch.sh + RootProxyService）'
    }
    Add-Result '当前 queue 状态' 'INFO' ('q_mode=' + (Inl-Get $stale 'Q_MODE') + ' .root_hb=' + (Inl-Get $stale 'ROOT_HB') + ' .cap.root=' + (Inl-Get $stale 'ROOT_CAP') + '（q 期望 1733；.root_hb/.cap.root 存在即 broker 活着）')
    if (Inl-Get $stale 'YL_FILES') { Add-Result '当前 /data/adb/youlong 部署' 'INFO' (Inl-Get $stale 'YL_FILES') }
    if (Inl-Get $stale 'TAKEOVER') { Add-Result '当前 takeover_status' 'INFO' (Inl-Get $stale 'TAKEOVER') }

    # 版本 / APK
    $apk = Resolve-TestApk
    if ($apk) {
        $script:State.ApkPath = $apk
        $info = Get-ApkInfo -Path $apk
        $fi = Get-Item -LiteralPath $apk
        Add-Result 'APK 存在' 'PASS' ($apk + ' (' + [math]::Round($fi.Length / 1MB, 1) + ' MB, ' + $fi.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss') + ')')
        if (-not $info) {
            Add-Result 'APK 版本解析' 'WARN' '找不到 aapt.exe（build-tools），跳过 versionCode 静态解析'
        } else {
            $script:State.ApkVersion = $info.VersionName
            $script:State.ApkVersionCode = $info.VersionCode
            if ($info.VersionCode -ge $MinVersionCode) {
                Add-Result 'APK versionCode' 'PASS' ('code=' + $info.VersionCode + ' name=' + $info.VersionName)
            } else {
                Add-Result 'APK versionCode' 'FAIL' ('code=' + $info.VersionCode + ' < 要求的 ' + $MinVersionCode)
            }
            $newest = Get-NewestSourceTime
            if ($newest.Time -gt $fi.LastWriteTime) {
                Add-Result 'APK 新鲜度' 'WARN' ('源文件比 APK 新：' + $newest.File + ' @ ' + $newest.Time.ToString('HH:mm:ss') + ' > APK @ ' + $fi.LastWriteTime.ToString('HH:mm:ss') + '；请重新 assembleRelease 后再整轮执行')
            } else {
                Add-Result 'APK 新鲜度' 'PASS' 'APK 不早于源码'
            }
        }
    } else {
        $detail = 'build_out/_app/outputs/apk/release 下没有 app-release-*.apk（先跑 assembleRelease，或用 -Apk 指定）'
        if ($RequireApk) { Add-Result 'APK 存在' 'FAIL' $detail; $fails++ }
        else { Add-Result 'APK 存在' 'WARN' $detail }
    }

    # 本地脚本语法 / 设备 sh -n
    $setup = Join-Path $script:Root 'setup_test_env.sh'
    if (Test-Path -LiteralPath $setup) {
        Add-Result 'setup_test_env.sh 存在' 'PASS' $setup
        $shCheck = Invoke-DeviceStdin -Content (Get-Content -LiteralPath $setup -Raw) -ShellArgs 'sh -n'
        if ($shCheck.ExitCode -eq 0) { Add-Result 'setup_test_env.sh 语法（设备 sh -n）' 'PASS' '' }
        else { Add-Result 'setup_test_env.sh 语法（设备 sh -n）' 'FAIL' $shCheck.Output }
    } else {
        Add-Result 'setup_test_env.sh 存在' 'FAIL' '缺少 tools/rootproxy/setup_test_env.sh'
    }

    # 其它设备工具
    $tools = Invoke-DeviceShell 'for t in stat awk sed grep base64 sha256sum umount mount chcon head tail date uiautomator input; do command -v $t >/dev/null 2>&1 && echo "$t=yes" || echo "$t=NO"; done'
    $missing = @(($tools.Output -split "`n") | Where-Object { $_ -match '=NO$' })
    if ($missing.Count -eq 0) { Add-Result '设备侧所需命令' 'PASS' 'stat/awk/sed/base64/sha256sum/umount/chcon/uiautomator/input 全有' }
    else { Add-Result '设备侧所需命令' 'WARN' ('缺少: ' + ($missing -join ', ')) }

    if ($TempRoot) { Add-TempRootPreflightChecks }
    return $true
}

function Invoke-DeviceStdin {
    param([string]$Content, [string[]]$ShellArgs)
    $body = (($Content -replace "`r`n", "`n").TrimEnd() + "`n")
    $tmp = Join-Path $env:TEMP ('ylrp_stdin_' + [guid]::NewGuid().ToString('N').Substring(0, 8) + '.sh')
    try {
        [IO.File]::WriteAllText($tmp, $body, (New-Object Text.UTF8Encoding($false)))
        $all = @('-s', $script:Serial, 'shell') + $ShellArgs
        $out = Get-Content -LiteralPath $tmp -Raw | & $script:AdbPath @all 2>&1 | Out-String
        return [pscustomobject]@{ Output = (($out -replace "`r`n", "`n").TrimEnd()); ExitCode = $LASTEXITCODE }
    } finally {
        try { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue } catch { }
    }
}

function Invoke-DryRun {
    Write-Section 'DryRun（自检模式：不改设备）'
    $dryOk = Run-Preflight -ForDryRun
    Write-Section '计划执行步骤（DryRun 不执行）'
    if ($TempRoot) {
        $plan = @(
            '1) adb install -r -d -g <APK>（versionCode >= ' + $MinVersionCode + '）',
            '2) am force-stop com.youlong.hd；killall stellar_server；用新 base.apk 的 CLASSPATH 以 root 重启 stellar_server，等 pidof',
            '3) push setup_test_env.sh → sh setup_test_env.sh setup-temp：停旧 root broker、清理残留/旧挂载/遗留假 su，**不创建** /data/adb/ksu/bin/su、不做 app-exec 权限微调；要求设备无任何 su 入口、/system/xbin 存在且未挂载',
            '4) am start com.youlong.hd/.MainActivity；uiautomator 轮询直到 WebView 出现；滚动到「高级设置」的 rootProxyToggle 并点击',
            '5) 等 status=active-temp（临时会话 hook 跳过 40×0.5s 等待，实测约 3s）；超时保存 dump/hook.log/temp 状态',
            '6) 断言：status=active-temp、temp_session 存在、temp_mounted 含 /system/xbin、/system/xbin 已 bind-mount、/system/xbin/su 是 14680B shim（YLRP、sha 与 /data/adb/youlong/su.sh 一致）、原内容仍在、',
            '   不写 service.d 钩子、不生成 su.real、pref root_proxy_on/root_proxy_temp_session=true、运行日志 temp_takeover_start、审计 TAKEOVER_TEMP_SESSION；',
            '   broker 部署/.root_hb+.cap.root+进程/q=1733/39271 未监听/RootProxyService；UI 描述含「临时接管」/「临时 root」',
            '7) com.yl.probe 执行 sh /data/local/tmp/yl_temp_readonly.sh（脚本内 `su -c ''id''`，避免 am 把 -u 当选项）→ PATH 命中 /system/xbin/su、uid=0、su_rc=0；broker 审计 ALLOW_READONLY（cmd=id），App 侧无行',
            '8) com.yl.probe 执行 sh /data/local/tmp/yl_temp_allow.sh（`su -c ''mkdir -p /data/local/tmp/yl_temp_allow_final''`）→ 弹「命令执行确认」→ 点「允许一次」→',
            '   dir 存在且 root 属主、su_rc=0；broker 审计 ALLOW；App 侧 ALLOW_ROOT_BROKER/guard ALLOW',
            '9) com.yl.probe 执行 sh /data/local/tmp/yl_temp_danger.sh（`su -c ''pm uninstall com.youlong.hd''`）→ 不点允许 → 无弹窗；su_rc!=0、拒绝文案；broker 审计 DENY（reason=DENY_HARD）；包仍在',
            '10) 再点开关关闭 → 断言 status=disabled、/system/xbin umount 且无 su、原内容恢复、temp_session/temp_mounted/staging/pristine 全清、prefs on/temp=false、broker 停止、39271 未监听、UI 未开启',
            '11) sh setup_test_env.sh teardown → 兜底停 broker/拆挂载/删临时文件/恢复权限/复位开关；再跑最终清洁核对（pref=false、无测试 su、无挂载）',
            '12) 写证据与报告到 ' + $script:Evidence
        )
    } else {
        $plan = @(
        '1) adb install -r -d -g <APK>（versionCode >= ' + $MinVersionCode + '）',
        '2) am force-stop com.youlong.hd；killall stellar_server；用新 base.apk 的 CLASSPATH 以 root 重启 stellar_server，等 pidof',
        '3) push setup_test_env.sh → sh setup_test_env.sh setup：停旧 root broker、清理残留、写 /data/adb/ksu/bin/su 假 su、临时 chmod /data/adb(+ksu) 0711（teardown 恢复）',
        '4) 普通应用预检：com.yl.probe 执行 <su> -c ''id -u''（此时应得到 App 自身 uid，证明「App 能 exec 到 su 入口」）',
        '5) am start com.youlong.hd/.MainActivity；uiautomator 轮询直到 WebView 出现；滚动到「高级设置」的 rootProxyToggle 并点击',
        '6) 断言：status=active、/data/adb/youlong/su.real、su 入口 mount 成 shim、enabled、mounted、service.d 钩子、pref、运行日志；',
        '   执行侧只有 root 常驻 broker：断言 broker.sh/broker_launch.sh/broker.sh.sha256 已部署、.root_hb 心跳新鲜 + .cap.root + broker 进程在跑、q 目录权限=1733；',
        '   并断言旧 App broker 已删除（127.0.0.1:39271 无监听）、RootProxyService 已启动（hook 会同时拉起 broker_launch.sh 与它）',
        '7) com.yl.probe 请求 #1：<su> -c ''id -u'' → broker 侧只读直通（输出 0；broker 审计=ALLOW_READONLY，App 侧不应有对应行）',
        '8) com.yl.probe 请求 #2：<su> -c ''touch /data/local/tmp/yl_rootproxy_allow_*'' → 弹「命令执行确认」→ 点「允许一次」→',
        '   文件生成；broker 审计=ALLOW；App 侧 RootBrokerNotice 回执=ALLOW_ROOT_BROKER（guard 行另记 ALLOW）',
        '9) com.yl.probe 请求 #3：<su> -c ''rm -rf /data/local/tmp/yl_rootproxy_victim'' → 不点允许（超时拒绝）或被策略直拒 →',
        '   victim 仍在 + broker 审计=DENY 或 DENY_*（reason 记录 DENY_TIMEOUT/DENY_HARD/guard_not_running 等）',
        '   （broker 审计在 /data/data/com.youlong.hd/files/youlong_root_audit.jsonl，schema3 的 cmd_b64 会先解码；App 侧审计在 /data/local/tmp/stellar_guard/shell_audit.jsonl）',
        '10) 再点开关关闭 → 断言 su 入口恢复成假 su / status=disabled / mounted 清空 / root broker 已停止 / 39271 仍未监听',
        '11) sh setup_test_env.sh teardown → 停 broker、删假 su、拆挂载、删钩子、清目录、恢复 /data/adb 权限、复位开关',
        '12) 写证据与报告到 ' + $script:Evidence
        )
    }
    foreach ($p in $plan) { Write-Log $p; Add-Result '计划步骤' 'INFO' $p }
    Save-EvidenceText -Tag 'dryrun-plan' -Content ($plan -join "`n") | Out-Null
    $summary = Get-ResultSummaryText
    Save-EvidenceText -Tag 'dryrun-report' -Content $summary | Out-Null
    Write-Section 'DryRun 结论'
    Write-Host $summary
    if ($script:Counters['FAIL'] -gt 0 -or (-not $dryOk)) { return 1 }
    return 0
}

function Get-ResultSummaryText {
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine('结果统计: PASS=' + $script:Counters['PASS'] + ' FAIL=' + $script:Counters['FAIL'] + ' WARN=' + $script:Counters['WARN'] + ' SKIP=' + $script:Counters['SKIP'] + ' INFO=' + $script:Counters['INFO'])
    [void]$sb.AppendLine('模式: ' + $(if ($script:State.TempRoot) { 'TempRoot（临时 root/无 su）' } else { '持久接管' }) + '  设备: ' + $script:Serial + '  APK: ' + $script:State.ApkPath + '  证据: ' + $script:Evidence)
    foreach ($r in $script:Results) {
        if ($r.Status -in @('PASS', 'FAIL', 'WARN', 'SKIP')) {
            [void]$sb.AppendLine(('  {0,-4} {1}{2}' -f $r.Status, $r.Name, $(if ($r.Detail) { ' :: ' + $r.Detail } else { '' })))
        }
    }
    return $sb.ToString()
}

function Write-Report {
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine('# Root 反代理 · 设备验证报告')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('- 时间: ' + (Get-Date).ToString('yyyy-MM-dd HH:mm:ss'))
    [void]$sb.AppendLine('- 设备: ' + $script:Serial)
    if ($script:State.TempRoot) {
        [void]$sb.AppendLine('- 模式: **临时 root 会话（-TempRoot）**：adb root、设备无任何 su 入口；enable 走 enableTempSession()，PATH 目录 /system/xbin bind staging（原内容+su shim），重启自动恢复')
        if ($script:State.TempEnableSec -gt 0) { [void]$sb.AppendLine('- enable 耗时: ' + $script:State.TempEnableSec + 's') }
    } else {
        [void]$sb.AppendLine('- 模式: 持久接管（假 su / 完整接管路径）')
    }
    [void]$sb.AppendLine('- APK: ' + $script:State.ApkPath + ' (' + $script:State.ApkVersion + ' / code=' + $script:State.ApkVersionCode + ')')
    [void]$sb.AppendLine('- 设备安装 versionCode: ' + $script:State.InstalledCode)
    [void]$sb.AppendLine('- 证据目录: ' + $script:Evidence)
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 结果统计')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('| 状态 | 数量 |')
    [void]$sb.AppendLine('| --- | --- |')
    foreach ($k in @('PASS', 'FAIL', 'WARN', 'SKIP', 'INFO')) { [void]$sb.AppendLine('| ' + $k + ' | ' + $script:Counters[$k] + ' |') }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 明细')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('| 时间 | 状态 | 检查项 | 说明 |')
    [void]$sb.AppendLine('| --- | --- | --- | --- |')
    foreach ($r in $script:Results) {
        $d = ([string]$r.Detail) -replace '\|', '\|' -replace "`r?`n", ' '
        if ($d.Length -gt 300) { $d = $d.Substring(0, 300) + '…' }
        [void]$sb.AppendLine(('| {0} | {1} | {2} | {3} |' -f $r.Time, $r.Status, $r.Name, $d))
    }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('## 证据文件')
    [void]$sb.AppendLine('')
    foreach ($f in (Get-ChildItem -LiteralPath $script:Evidence -File | Sort-Object Name)) {
        [void]$sb.AppendLine('- ' + $f.Name)
    }
    $path = Join-Path $script:Evidence 'report.md'
    [IO.File]::WriteAllText($path, $sb.ToString(), (New-Object Text.UTF8Encoding($false)))
    return $path
}

# ===========================================================================
# 主流程
# ===========================================================================
$script:AdbPath = Resolve-AdbPath -Explicit $Adb
if (-not $script:AdbPath) {
    Write-Host 'FATAL: 找不到 adb.exe，请用 -Adb 指定' -ForegroundColor Red
    exit 2
}
Write-Log ('adb: ' + $script:AdbPath + '  证据目录: ' + $script:Evidence)

# DryRun 走独立分支，不进主 try/finally —— 绝不能让 finally 里的 teardown 改设备。
if ($DryRun) {
    $dryCode = Invoke-DryRun
    exit $dryCode
}

# 预检（只读）。失败时还什么都没改，直接退出，不跑 teardown。
$pre = Run-Preflight
if ((-not $pre) -or ($script:Counters['FAIL'] -gt 0)) {
    Add-Result '预检' 'FAIL' '存在阻塞项（见上），未开始执行'
    try { Write-Report | Out-Null } catch { }
    exit 2
}

$script:TestEnvTouched = $false
$exitCode = 3
try {
    # 唤醒屏幕（避免 uiautomator dump 拿到锁屏/黑屏）
    Invoke-DeviceShell 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Start-Sleep -Milliseconds 500
    Invoke-DeviceShell 'wm dismiss-keyguard 2>/dev/null' | Out-Null

    if (-not $SkipInstall) {
        if (-not (Install-TestApk)) { throw 'APK 安装失败，终止' }
    } else {
        Add-Result '安装 APK' 'SKIP' '-SkipInstall：使用设备上已安装版本（注意 versionCode 相同不代表是同一份构建）'
    }
    $script:State.InstalledCode = Get-InstalledVersion
    Add-Check ('设备安装 versionCode >= ' + $MinVersionCode) ($script:State.InstalledCode -ge $MinVersionCode) ([string]$script:State.InstalledCode) ([string]$script:State.InstalledCode) | Out-Null
    Add-Result '设备安装版本' 'INFO' ('versionCode=' + $script:State.InstalledCode)

    $script:State.StellarOk = Restart-Stellar
    if (-not $script:State.StellarOk) { throw 'stellar_server 起不来，终止（无法执行 root 命令）' }

    if (-not (Push-SetupScript)) { throw 'setup_test_env.sh 推送失败，终止' }
    # 从这一刻起设备上已有测试产物：无论成败 finally 都要 teardown 还原
    $script:TestEnvTouched = $true
    if (-not (Invoke-SetupPhase)) { throw '测试环境搭建失败，终止' }

    # setup 后核对
    $snapAfterSetup = Get-DeviceSnapshot -Tag '00-after-setup'
    if ($TempRoot) {
        Assert-TempSetupReady -SetupOutput $script:LastSetupOutput -Snap $snapAfterSetup | Out-Null
        Add-Result '临时 root 场景' 'INFO' ('/system/xbin=[' + $script:State.XbinListPre + ']；无 su 入口、无假 su；应用将按 PATH 命中 shim')
    } else {
        $fakeSha = Snap-Get $snapAfterSetup 'SNAP_ENTRY_SHA'
        if ($fakeSha) { $script:State.FakeSuSha = $fakeSha }
        Add-Result '假 su 就绪' 'PASS' ($script:EntryPath + ' sha=' + $script:State.FakeSuSha)

        # 普通应用执行入口预检（接管之前：假 su 不真正提权，应输出 App 自己 uid）
        $preCmd = $script:EntryPath + " -c 'id -u'"
        Start-ProbeCommand $preCmd | Out-Null
        $preOut = Wait-ProbeOutcome -TimeoutSec 25 -Tag 'app-exec-precheck'
        $preText = ([string]$preOut.Result.Output).Trim()
        Save-EvidenceText -Tag '05-app-exec-precheck' -Content ($preOut.Result.Raw) | Out-Null
        if ($preOut.Result.Found -and $preText -match '^\d+$' -and [int]$preText -ge 10000) {
            Add-Result '普通应用能执行到 su 入口（假 su 阶段）' 'PASS' ('App uid=' + $preText + '，说明 /data/adb 穿越与 exec 权限 OK')
            $script:State.AppExecOk = $true
        } else {
            Add-Result '普通应用能执行到 su 入口（假 su 阶段）' 'FAIL' ('输出=' + $preText + '；后续 App 侧 root 请求用例会失败。若是 Permission denied，检查 setup 的 app-exec 权限微调（或换用 -NoAppExecTweak 之外的可执行入口）')
        }
    }

    # 启动 App / 等 WebView
    Invoke-DeviceShell ('am start -W -n ' + $script:AppPkg + '/.MainActivity') | Out-Null
    $ready = Wait-UiUntil -Predicate {
        param($nodes)
        $n = Find-UiNode -Nodes $nodes -IdEquals 'rootProxyToggle'
        if ($n) { return $n }
        return $null
    } -TimeoutSec 90 -Tag 'app-ready'
    if (-not $ready.Ok) {
        $focus = (Invoke-DeviceShell 'dumpsys window 2>/dev/null | grep -m1 mCurrentFocus').Output
        Add-Result 'MainActivity WebView 加载完成' 'FAIL' ('90s 内没等到 rootProxyToggle 节点；当前焦点=' + $focus)
        Save-Screenshot -Tag 'app-ready-fail' | Out-Null
        throw 'App 首页没就绪，终止（无法操作开关）'
    }
    $script:State.AppReady = $true
    Add-Result 'MainActivity WebView 加载完成' 'PASS' 'uiautomator 已能拿到 rootProxyToggle 节点'

    # 开启
    if ($TempRoot) { $enabled = Enable-RootProxyTemp } else { $enabled = Enable-RootProxy }
    if (-not $enabled) {
        Add-Result '开启流程' 'FAIL' '未能完成接管，仍继续收集诊断并尝试还原'
    }

    # 接管成功后做 App 侧 root 请求测试
    if ($script:State.EnableOk) {
        if ($TempRoot) {
            Invoke-TempRootReadonlyProbe | Out-Null
            Invoke-TempRootAllowProbe | Out-Null
            Invoke-TempRootDangerProbe | Out-Null
        } elseif (-not $script:State.AppExecOk) {
            Add-Result '普通应用 root 请求测试' 'SKIP' 'App 无法执行到 su 入口（预检失败）'
        } else {
            Invoke-ProbeReadonlyTest | Out-Null
            Invoke-ProbeAskTest | Out-Null
            Invoke-ProbeDangerTest | Out-Null
        }
    } else {
        Add-Result '普通应用 root 请求测试' 'SKIP' '接管未成功，su 入口不存在 shim'
    }

    # 关闭 / 还原
    $prefNow = $false
    try { $prefNow = Get-PrefOn (Get-DeviceSnapshot -Tag '09-pre-disable-check' -NoSave) } catch { }
    if ($TempRoot) {
        Disable-RootProxyTemp | Out-Null
    } elseif ($script:State.EnableOk -or $prefNow) {
        Disable-RootProxy | Out-Null
    } else {
        Add-Result '关闭开关' 'SKIP' '开关未打开'
    }
    $exitCode = if ($script:Counters['FAIL'] -gt 0) { 1 } else { 0 }
}
catch {
    Add-Result '未捕获异常' 'FAIL' ($_.Exception.Message)
    Write-Log ($_.ScriptStackTrace) 'Red'
    $exitCode = 1
}
finally {
    Write-Section '收尾'
    try {
        if ($TempRoot) { Remove-TempArtifacts }
        if ($KeepTestEnv) {
            Add-Result '收尾' 'WARN' '-KeepTestEnv：跳过 teardown，设备保持测试状态，需人工还原（sh /data/local/tmp/rootproxy/setup_test_env.sh teardown）！'
        } elseif ($script:TestEnvTouched) {
            Invoke-TeardownPhase | Out-Null
        } else {
            Add-Result '收尾' 'INFO' '测试环境未搭建，跳过 teardown（设备未被测试脚本改动）'
        }
        # 收尾最终快照（只读；teardown 后确认干净）
        if ($script:TestEnvTouched) {
            $final = Get-DeviceSnapshot -Tag '99-final-state'
            Add-Result '最终状态' 'INFO' ('fake_su=' + (Snap-Get $final 'SNAP_ENTRY_PRESENT') + ' hook=' + (Snap-Get $final 'SNAP_HOOK_PRESENT') + ' enabled=' + (Snap-Get $final 'SNAP_ENABLED') + ' status=' + (Snap-Get $final 'SNAP_STATUS') + ' pref=' + (Snap-Get $final 'SNAP_PREF_RAW') + ' pref_temp=' + (Snap-Get $final 'SNAP_PREF_TEMP_RAW') + ' xbin_mounted=' + (Snap-Get $final 'SNAP_XBIN_MOUNTED') + ' xbin_su=' + (Snap-Get $final 'SNAP_XBIN_SU') + ' temp_session=' + (Snap-Get $final 'SNAP_TEMP_SESSION') + ' su_entries=[' + (Snap-Get $final 'SNAP_SU_ENTRIES') + '] adb_mode=' + (Snap-Get $final 'SNAP_ADB_MODE') + ' ksu_mode=' + (Snap-Get $final 'SNAP_KSU_MODE'))
            Save-Screenshot -Tag '99-final-state' | Out-Null
            if ($TempRoot) { Assert-FinalCleanTemp -Snap $final | Out-Null }
        } else {
            $final = Get-InlineState -Tag '99-final-state'
            Add-Result '最终状态' 'INFO' ('fake_su=' + (Inl-Get $final 'ENTRY') + ' hook=' + (Inl-Get $final 'HOOK') + ' enabled=' + (Inl-Get $final 'ENABLED') + ' status=' + (Inl-Get $final 'STATUS') + ' xbin_mounted=' + (Inl-Get $final 'XBIN_MOUNTED') + ' xbin_su=' + (Inl-Get $final 'XBIN_SU') + ' adb_mode=' + (Inl-Get $final 'ADB_MODE') + ' ksu_mode=' + (Inl-Get $final 'KSU_MODE'))
        }
    } catch {
        Write-Log ('收尾失败: ' + $_.Exception.Message) 'Red'
    }
    try {
        $report = Write-Report
        Write-Section '报告'
        Write-Host (Get-ResultSummaryText)
        Write-Host ''
        Write-Host ('证据与报告: ' + $report) -ForegroundColor Cyan
    } catch {
        Write-Host ('写报告失败: ' + $_.Exception.Message) -ForegroundColor Red
    }
}

if ($script:Counters['FAIL'] -gt 0 -and $exitCode -eq 0) { $exitCode = 1 }
exit $exitCode

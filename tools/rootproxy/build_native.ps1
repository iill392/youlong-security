# 编译防格机的两个原生 ELF，并写进 app/src/main/res/raw/
#
# 为什么需要脚本：ylsu / ylsupd 都是**会被模块挂到 su 入口上的可执行文件**，
# 必须用 NDK 交叉编译；手工敲三条 clang 命令很容易漏 ABI 或带错 -pie。
#
# 用法（默认 NDK 路径与本机一致）：
#   powershell -ExecutionPolicy Bypass -File tools\rootproxy\build_native.ps1
#   powershell ... -Ndk D:\Android\sdk\ndk\29.0.13113456
#
# 产物：
#   app/src/main/res/raw/ylsu_{arm64,armv7,x86_64}
#   app/src/main/res/raw/ylsupd_{arm64,armv7,x86_64}
#
# 校验：编译后自动跑 `--version` / `--probe` 的机器码字符串检查，
# 并打印每个文件的 sha256（写进 ROUND45 文档，便于和 APK 内的 res/raw 比对）。

param(
    [string]$Ndk = "D:\Android\sdk\ndk\29.0.13113456",
    [string]$Api = "21"
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = (Resolve-Path (Join-Path $here "..\..")).Path
$raw  = Join-Path $repo "app\src\main\res\raw"
$bin  = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin"

if (-not (Test-Path $bin)) { throw "找不到 NDK clang：$bin" }
if (-not (Test-Path $raw)) { throw "找不到 res/raw：$raw" }

$abis = @(
    @{ name = "arm64";  triple = "aarch64-linux-android" },
    @{ name = "armv7";  triple = "armv7a-linux-androideabi" },
    @{ name = "x86_64"; triple = "x86_64-linux-android" }
)

$sources = @("ylsu.c", "ylsupd.c")
$results = @()

foreach ($src in $sources) {
    $srcPath = Join-Path $here $src
    if (-not (Test-Path $srcPath)) { throw "缺少源文件：$srcPath" }
    foreach ($abi in $abis) {
        $cc = Join-Path $bin ("{0}{1}-clang.cmd" -f $abi.triple, $Api)
        if (-not (Test-Path $cc)) { throw "缺少编译器：$cc" }
        $base = [System.IO.Path]::GetFileNameWithoutExtension($src)   # ylsu / ylsupd
        $out  = Join-Path $raw ("{0}_{1}" -f $base, $abi.name)
        Write-Host ("[build] {0,-9} {1,-8} -> {2}" -f $base, $abi.name, (Split-Path -Leaf $out))
        & $cc -O2 -Wall -Wextra -fPIE -pie -s -o $out $srcPath
        if ($LASTEXITCODE -ne 0) { throw "编译失败：$src / $($abi.name)" }
        $results += [pscustomobject]@{
            file = (Split-Path -Leaf $out)
            size = (Get-Item $out).Length
            sha  = (Get-FileHash $out -Algorithm SHA256).Hash
        }
    }
}

Write-Host ""
Write-Host "=== 产物（请与 APK 内 res/raw 的 sha256 比对）==="
$results | Format-Table -AutoSize

# 关键字符串自检：入口/监护器都必须带自己的标记，否则说明编错了源文件
foreach ($r in $results) {
    $p = Join-Path $raw $r.file
    $bytes = [System.IO.File]::ReadAllBytes($p)
    $text = [System.Text.Encoding]::ASCII.GetString($bytes)
    $need = if ($r.file -like "ylsu_*") { "YLSU4" } else { "YLSUPD4" }
    if (-not $text.Contains($need)) { throw "$($r.file) 缺少标记 $need" }
}
Write-Host "标记自检通过：ylsu_* 含 YLSU4，ylsupd_* 含 YLSUPD4"
exit 0

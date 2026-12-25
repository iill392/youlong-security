#!/system/bin/sh
# ==========================================================================
# 模拟器测试环境准备（root 下运行）
# --------------------------------------------------------------------------
# 把 App 平时会部署到 $Y 的运行时文件、以及模块载荷，按真实布局摆好，
# 这样 install_temp.sh / post-fs-data.sh 可以在没有 App 参与的情况下被完整验证。
# ==========================================================================
set -u
Y=/data/adb/youlong
S=$(cd "$(dirname "$0")" 2>/dev/null && pwd); [ -n "$S" ] || S=/data/local/tmp
Q=/data/local/tmp/youlong/q
MOD=/data/adb/modules/youlong_gate

say() { printf '%s\n' "$*"; }
die() { say "SETUP_FAIL $1"; exit 1; }

[ "$(id -u)" = "0" ] || die "需要 root（adb root）"

say "[1] 目录"
mkdir -p "$Y" "$Q" "$Y/module_payload" || die "建目录失败"
chmod 1733 "$Q" 2>/dev/null
chmod 0710 "$Y" 2>/dev/null

say "[2] 运行时文件"
for f in ylsu ylsupd; do
  [ -f "$S/$f" ] || die "缺少 $S/$f"
  cp -f "$S/$f" "$Y/$f" || die "复制 $f 失败"
  chmod 0755 "$Y/$f"; chown 0:0 "$Y/$f" 2>/dev/null
done
for f in broker.sh broker_launch.sh shield_text.sh keeper.sh; do
  [ -f "$S/rootmodule/$f" ] || die "缺少 $S/rootmodule/$f"
  cp -f "$S/rootmodule/$f" "$Y/$f" || die "复制 $f 失败"
  chmod 0755 "$Y/$f"; chown 0:0 "$Y/$f" 2>/dev/null
done
for f in readonly_words.txt sensitive_paths.txt; do
  [ -f "$S/rootmodule/$f" ] && cp -f "$S/rootmodule/$f" "$Y/$f"
  chmod 0644 "$Y/$f" 2>/dev/null
done
[ -f "$S/su.sh" ] || die "缺少 $S/su.sh"
cp -f "$S/su.sh" "$Y/su.sh"; chmod 0755 "$Y/su.sh"; chown 0:0 "$Y/su.sh" 2>/dev/null

say "[3] 完整性清单（四行，供 broker_launch 校验）"
( cd "$Y" && sha256sum broker.sh shield_text.sh su.sh ylsupd ) >"$Y/broker.sh.sha256" 2>/dev/null \
  || die "生成清单失败"
chmod 0644 "$Y/broker.sh.sha256"
cat "$Y/broker.sh.sha256"

say "[4] 模块载荷（App 平时部署的那份）"
rm -rf "$Y/module_payload"
cp -R "$S/rootmodule" "$Y/module_payload" || die "复制载荷失败"
mkdir -p "$Y/module_payload/system/bin" "$Y/module_payload/system/xbin"
cp -f "$S/ylsu" "$Y/module_payload/system/bin/su" || die "写 system/bin/su 失败"
cp -f "$S/ylsu" "$Y/module_payload/system/xbin/su" || die "写 system/xbin/su 失败"
chmod 0755 "$Y/module_payload/system/bin/su" "$Y/module_payload/system/xbin/su"
# 载荷里不应残留旧的 shell shim（module 只认 ELF 网关）
rm -f "$Y/module_payload/su" 2>/dev/null
say "载荷文件数=$(find "$Y/module_payload" -type f | wc -l | tr -d ' ')"

say "[5] 临时安装器"
for f in install_temp.sh teardown_temp.sh; do
  [ -f "$S/roottemp/$f" ] || die "缺少 $S/roottemp/$f"
  cp -f "$S/roottemp/$f" "$Y/$f" || die "复制 $f 失败"
  chmod 0755 "$Y/$f"
done

say "[6] 清理旧状态"
rm -f "$Q"/*.proc "$Q"/*.ack "$Q"/*.req "$Q"/*.resp "$Q"/*.out "$Q"/*.err "$Q"/*.rc "$Q"/*.cancel "$Q"/*.mode "$Q"/*.argv "$Q"/*.stdin 2>/dev/null  # 清空队列残留
rm -rf "$MOD" /data/adb/modules_update/youlong_gate 2>/dev/null
rm -f "$Y/enabled" "$Y/mode" "$Y/temp_session" 2>/dev/null
printf 'deny\n' >"$Y/delete_policy"; chmod 0600 "$Y/delete_policy"
: >"$Y/delete_allow.txt"; chmod 0600 "$Y/delete_allow.txt"

say "[7] 自检"
say "ylsu: $("$Y/ylsu" --gate-check 2>&1)"
say "ylsupd: $("$Y/ylsupd" --probe 2>&1)"
say "SETUP_OK"

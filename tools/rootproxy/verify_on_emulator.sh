#!/system/bin/sh
# ==========================================================================
# 防格机 v2 · 模拟器/真机端到端自检（root 下运行，不需要点界面）
# --------------------------------------------------------------------------
# 覆盖：
#   A. 基础工具可用性（老 ROM 上缺 sha256sum/setsid 会直接导致 broker 起不来）
#   B. ylsu --gate-check / ylsupd --probe
#   C. 删除拦截：deny / allow / 白名单 / 加密脚本 / 子进程 / rename
#   D. 入口挂载能力：bind mount 覆盖文件、umount 还原
#   E. broker 全链路：ylsu 入队 → broker 认领 → 只读直通 / 审批卡 → ylsupd 执行 → 回执
#      （用“假审批器”自动写 resp，模拟 App 点允许）
#
# 用法（宿主）：
#   adb root
#   adb push tools/rootproxy/verify_on_emulator.sh /data/local/tmp/
#   adb shell sh /data/local/tmp/verify_on_emulator.sh /data/local/tmp
# ==========================================================================
set -u

SRC=${1:-/data/local/tmp}
Y=/data/adb/youlong
Q=/data/local/tmp/youlong/q
ND=$Y/_notice
T=/data/local/tmp/yltest.$$
PASS=0; FAIL=0; SKIP=0

ok()   { PASS=$((PASS+1)); echo "  PASS  $*"; }
no()   { FAIL=$((FAIL+1)); echo "  FAIL  $*"; }
skip() { SKIP=$((SKIP+1)); echo "  SKIP  $*"; }
say()  { echo "$*"; }

cleanup() {
  [ -f "$Y/broker.lock/pid" ] && kill -9 "$(cat "$Y/broker.lock/pid" 2>/dev/null)" 2>/dev/null
  [ -n "${FAKE_PID:-}" ] && kill -9 "$FAKE_PID" 2>/dev/null
  rm -rf "$T"
}
trap cleanup EXIT INT TERM

say "== 防格机 v2 端到端自检 =="
say "src=$SRC  时间=$(date '+%F %T')  uid=$(id -u)  Android=$(getprop ro.build.version.release)"
[ "$(id -u)" = "0" ] || { say "必须以 root 运行（adb root）"; exit 2; }

# ---------------------------------------------------------------- A. 工具
say ""
say "[A] 基础工具可用性（缺一个就可能导致模块起不来）"
for c in sh sha256sum base64 stat find setsid nohup chcon getprop am cmd mount umount ps awk sed tr cut; do
  if command -v "$c" >/dev/null 2>&1; then ok "$c"; else no "$c 缺失"; fi
done
# sleep 小数（Android 6/7 的 toolbox sleep 不支持，脚本里有 fallback）
if sleep 0.1 2>/dev/null; then ok "sleep 小数支持"; else skip "sleep 不支持小数（脚本有 fallback）"; fi
# overlay 支持
if grep -q overlay /proc/filesystems 2>/dev/null; then ok "内核支持 overlayfs"; else skip "内核无 overlayfs（模块会回退 bind mount）"; fi
# SELinux 状态（记录，不判失败）
say "  INFO  SELinux=$(getenforce 2>/dev/null)"

# ---------------------------------------------------------------- B. 二进制
say ""
say "[B] 网关与监护器"
for f in ylsu ylsupd; do
  if [ -f "$SRC/$f" ]; then
    cp -f "$SRC/$f" "$Y/$f" 2>/dev/null || { mkdir -p "$Y" && cp -f "$SRC/$f" "$Y/$f"; }
    chmod 0755 "$Y/$f"; chown 0:0 "$Y/$f" 2>/dev/null
    ok "已部署 $Y/$f"
  else
    no "缺少 $SRC/$f"
  fi
done
g=$("$Y/ylsu" --gate-check 2>&1)
case "$g" in YLSU4*) ok "ylsu --gate-check: $g" ;; *) no "gate-check 异常: $g" ;; esac
p=$("$Y/ylsupd" --probe 2>&1)
case "$p" in YLSUPD_OK*) ok "ylsupd --probe: $p" ;; YLSUPD_FAIL*) no "probe 失败: $p" ;; *) no "probe 无输出: $p" ;; esac

# ---------------------------------------------------------------- C. 删除拦截
say ""
say "[C] 删除拦截（内核边界）"
mkdir -p "$Q" "$T" 2>/dev/null; chmod 1733 "$Q" 2>/dev/null
c1="$T/del.txt"; : >"$c1"
"$Y/ylsupd" --queue "$Q" --policy deny --audit "$T/d1.log" -- /system/bin/rm -f "$c1" >/dev/null 2>&1
rc=$?
[ -f "$c1" ] && ok "deny：文件仍在（rc=$rc）" || no "deny：文件被删了"
[ "$rc" != "0" ] && ok "deny：退出码非 0（$rc）" || no "deny：退出码是 0"
[ -s "$T/d1.log" ] && ok "deny：审计有记录" || no "deny：审计为空"

c2="$T/dir/sub"; mkdir -p "$c2"
"$Y/ylsupd" --queue "$Q" --policy deny -- /system/bin/rm -rf "$T/dir" >/dev/null 2>&1
[ -d "$T/dir" ] && ok "deny：目录仍在" || no "deny：目录被删了"

c3="$T/r.txt"; : >"$c3"
"$Y/ylsupd" --queue "$Q" --policy deny -- /system/bin/mv "$c3" "$T/r2.txt" >/dev/null 2>&1
[ -f "$c3" ] && ok "deny：rename 源文件仍在" || no "deny：源文件被 rename 走了"

c4="$T/allow.txt"; : >"$c4"
"$Y/ylsupd" --queue "$Q" --policy allow -- /system/bin/rm -f "$c4" >/dev/null 2>&1
[ ! -f "$c4" ] && ok "allow：确实删掉了（策略可控）" || no "allow：没删掉"

c5="$T/secret.txt"; : >"$c5"
b64=$(printf 'rm -f %s; echo done' "$c5" | base64 | tr -d '\n')
"$Y/ylsupd" --queue "$Q" --policy deny -- /system/bin/sh -c \
  "printf '%s' '$b64' | base64 -d | /system/bin/sh" >/dev/null 2>&1
[ -f "$c5" ] && ok "加密脚本里的 rm 被拦住" || no "加密脚本把文件删掉了"

c6="$T/sub.txt"; : >"$c6"
"$Y/ylsupd" --queue "$Q" --policy deny -- /system/bin/sh -c \
  "echo x | /system/bin/cat >/dev/null; /system/bin/rm -f '$c6'" >/dev/null 2>&1
[ -f "$c6" ] && ok "子 shell 的删除被拦住" || no "子 shell 绕过拦截"

"$Y/ylsupd" --queue "$Q" --policy deny -- /system/bin/sh -c 'exit 42' >/dev/null 2>&1
[ "$?" = "42" ] && ok "退出码透传正确" || no "退出码透传错误"

# ---------------------------------------------------------------- D. 挂载
say ""
say "[D] 入口挂载能力（永久/临时模块依赖）"
m1="$T/fake_su"; echo '#!/system/bin/sh' >"$m1"; chmod 0755 "$m1"
if mount --bind "$Y/ylsu" "$m1" 2>/dev/null; then
  if "$m1" --gate-check 2>/dev/null | grep -q YLSU4; then ok "bind mount 覆盖文件 + 执行成功"
  else no "bind mount 成功但执行失败（SELinux 可能拦了执行）"; fi
  umount "$m1" 2>/dev/null && ok "umount 还原成功" || no "umount 失败"
else
  no "bind mount 失败（该 ROM 不支持，永久/临时模块都无法挂入口）"
fi
# overlay 实测（能挂就挂，失败只记录：模块有 bind 回退）
U=$T/up; W=$T/wk; mkdir -p "$U/bin" "$W"
if mount -t overlay overlay -o "lowerdir=/system/bin,upperdir=$U/bin,workdir=$W" "$T/ovl" 2>/dev/null; then
  ok "overlay 挂载可用"; umount "$T/ovl" 2>/dev/null
else
  mkdir -p "$T/ovl"
  if mount -t overlay overlay -o "lowerdir=/system/bin,upperdir=$U/bin,workdir=$W" "$T/ovl" 2>/dev/null; then
    ok "overlay 挂载可用"; umount "$T/ovl" 2>/dev/null
  else skip "overlay 不可用（模块回退逐条 bind）"; fi
fi

# ---------------------------------------------------------------- E. broker 全链路
say ""
say "[E] broker + ylsu 全链路（假审批器自动点允许）"
mkdir -p "$Y" "$ND" 2>/dev/null
chmod 0700 "$ND" 2>/dev/null
# broker 默认把审批卡写到 App 私有目录 files/youlong_notice；测试里没有 App 进程，
# 所以显式指定到测试目录，假审批器才看得到。
export YL_NOTICE_DIR="$ND"
for f in broker.sh broker_launch.sh shield_text.sh; do
  cp -f "$SRC/rootmodule/$f" "$Y/$f" 2>/dev/null || no "缺少 $SRC/rootmodule/$f"
  chmod 0755 "$Y/$f" 2>/dev/null
done
cp -f "$SRC/su.sh" "$Y/su.sh" 2>/dev/null; chmod 0755 "$Y/su.sh" 2>/dev/null
# 四行完整性清单（broker_launch 会校验）
: >"$Y/broker.sh.sha256"
for f in broker.sh shield_text.sh su.sh ylsupd; do
  [ -f "$Y/$f" ] && sha256sum "$Y/$f" 2>/dev/null | sed "s|  .*/|  |" >>"$Y/broker.sh.sha256"
done
printf 'deny\n' >"$Y/delete_policy"
: >"$Y/delete_allow.txt"
chmod 0600 "$Y/delete_policy" "$Y/delete_allow.txt" 2>/dev/null

# 清场必须在启动假审批器**之前**做：否则会把刚起来的审批器一起杀掉。
ps -A -o PID,ARGS 2>/dev/null | grep 'broker\.sh' | grep -v grep \
  | awk '{print $1}' | while read -r _p; do kill -9 "$_p" 2>/dev/null; done
ps -A -o PID,ARGS 2>/dev/null | grep 'broker_launch\.sh' | grep -v grep \
  | awk '{print $1}' | while read -r _p; do kill -9 "$_p" 2>/dev/null; done
ps -A -o PID,ARGS 2>/dev/null | grep '_fake_approver' | grep -v grep \
  | awk '{print $1}' | while read -r _p; do kill -9 "$_p" 2>/dev/null; done
rm -rf "$Y/broker.lock"

# 假审批器：读 req_<id>.json 拿 token，写 resp_<id>=ALLOW:<token>
FAKE=$Y/_fake_approver.sh
cat >"$FAKE" <<'EOF'
#!/system/bin/sh
ND="$1"
while :; do
  for f in "$ND"/req_*.json; do
    [ -f "$f" ] || continue
    id=${f##*/}; id=${id#req_}; id=${id%.json}
    tok=$(sed -n 's/.*"token":"\([^"]*\)".*/\1/p' "$f" 2>/dev/null)
    [ -n "$tok" ] && printf 'ALLOW:%s' "$tok" >"$ND/resp_$id.tmp" 2>/dev/null \
      && mv -f "$ND/resp_$id.tmp" "$ND/resp_$id" 2>/dev/null
  done
  sleep 0.2 2>/dev/null || sleep 1
done
EOF
chmod 0755 "$FAKE"
"$FAKE" "$ND" &
FAKE_PID=$!
sleep 1

# 用短窗口启动 broker，避免等满 60 秒。
YL_FORCE_ONLINE=1 YL_NOTICE_TIMEOUT=6 YL_UI_GRACE=3 nohup /system/bin/sh "$Y/broker_launch.sh" >>"$Y/broker.log" 2>&1 &
sleep 2
# 等心跳
i=0; while [ $i -lt 30 ]; do [ -f "$Q/.root_hb" ] && break; i=$((i+1)); sleep 0.5 2>/dev/null || sleep 1; done
[ -f "$Q/.root_hb" ] && ok "broker 心跳已出现" || no "broker 没起来（看 $Y/broker.log）"

# E1 只读直通：`ylsu -c id` 不应弹卡，直接由 root 执行
out=$("$Y/ylsu" -c 'id' 2>&1); rc=$?
case "$out" in *"uid=0"*) ok "ylsu -c id：只读直通，root 执行（rc=$rc）" ;;
  *) no "ylsu -c id 结果异常：$out" ;;
esac

# E2 需审批命令：假审批器点允许后应真的执行
marker="$T/approved.txt"; rm -f "$marker"
out=$("$Y/ylsu" -c "touch $marker" 2>&1); rc=$?
[ -f "$marker" ] && ok "审批通过后命令真的执行了（rc=$rc）" || no "审批通过但没执行：$out"

# E3 审批拒绝路径：非法命令被硬拦截（不应该创建文件）
bad="$T/blocked.txt"
"$Y/ylsu" -c "dd if=/dev/zero of=/dev/block/by-name/boot bs=1 count=1" >/dev/null 2>&1
[ "$?" != "0" ] && ok "硬拦截规则生效（写块设备被拒）" || no "硬拦截没生效"

# E4 审计落盘
[ -f "$Y/audit.log" ] && grep -qE "ylsu|ALLOW" "$Y/audit.log" 2>/dev/null && ok "审计有记录" || no "审计缺失"
# E5 删除拦截经 broker 链路：policy=deny 时 su -c 'rm ...' 应失败
f9="$T/viabroker.txt"; : >"$f9"
"$Y/ylsu" -c "rm -f $f9" >/dev/null 2>&1
[ -f "$f9" ] && ok "经 broker 的 rm 被 ylsupd 拦住" || no "经 broker 的 rm 把文件删了"

# ---------------------------------------------------------------- F. 模块离线自审
say ""
say "[F] App 不在线 → 模块自审（照常执行 + 删除拦截 + 终端提示）"
# 复制一份不带 YL_FORCE_ONLINE 的环境：真正模拟“App 没运行”的现场
ps -A -o PID,ARGS 2>/dev/null | grep 'broker\.sh' | grep -v grep \
  | awk '{print $1}' | while read -r _p; do kill -9 "$_p" 2>/dev/null; done
rm -rf "$Y/broker.lock"
nohup /system/bin/sh "$Y/broker_launch.sh" >>"$Y/broker.log" 2>&1 &
sleep 2

MSG='游龙安全护盾提醒：检测到危险指令，我们已阻止此威胁。'

# F1 普通命令：离线不能“全拒”，否则模块单独存在时 root 完全不可用
f1="$T/offline_ok.txt"; rm -f "$f1"
"$Y/ylsu" -c "touch $f1" >/dev/null 2>&1
[ -f "$f1" ] && ok "离线：普通命令照常执行" || no "离线：普通命令没执行"

# F2 删除：必须拦，且终端出现统一提示
f2="$T/offline_victim.txt"; : >"$f2"
f2out=$("$Y/ylsu" -c "rm -f $f2" 2>&1)
[ -f "$f2" ] && ok "离线：删除被拦截（文件仍在）" || no "离线：文件被删掉了"
case "$f2out" in
  *"$MSG"*) ok "离线：终端提示文案正确" ;;
  *) no "离线：终端提示缺失（输出：$f2out）" ;;
esac

# F3 加密脚本：离线无法询问 → 直接执行；但执行期删除必须被拦住
f3="$T/enc_ok.txt"; f3v="$T/enc_victim.txt"
rm -f "$f3"; : >"$f3v"
payload="echo ok > '$f3'; rm -f '$f3v'"
b64p=$(printf '%s' "$payload" | base64 | tr -d '\n')
f3out=$("$Y/ylsu" -c "printf '%s' '$b64p' | base64 -d | /system/bin/sh" 2>&1)
[ -f "$f3" ] && ok "离线加密脚本：确实执行了（能建文件）" || no "离线加密脚本：没执行"
[ -f "$f3v" ] && ok "离线加密脚本：删除被拦截" || no "离线加密脚本：文件被删掉了"
case "$f3out" in
  *"我们已阻止此威胁"*) ok "离线加密脚本：终端有提示" ;;
  *) no "离线加密脚本：终端无提示（输出：$f3out）" ;;
esac

# F4 明显恶意：离线直接拒绝（不给“允许”）
f4out=$("$Y/ylsu" -c "dd if=/dev/zero of=/dev/block/by-name/boot bs=1 count=1" 2>&1)
case "$f4out" in
  *"我们已阻止此威胁"*) ok "离线：明显恶意命令被直接阻止" ;;
  *) no "离线：恶意命令未被阻止（输出：$f4out）" ;;
esac

# 收尾：停掉离线 broker，避免残留抢后续请求
ps -A -o PID,ARGS 2>/dev/null | grep 'broker\.sh' | grep -v grep \
  | awk '{print $1}' | while read -r _p; do kill -9 "$_p" 2>/dev/null; done

# ---------------------------------------------------------------- 汇总
say ""
say "== 结果：PASS=$PASS  FAIL=$FAIL  SKIP=$SKIP =="
[ "$FAIL" = "0" ] && { say "全部通过"; exit 0; }
say "存在失败项（见上）"
exit 1

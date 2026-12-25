#!/system/bin/sh
# ==========================================================================
# ylsupd 删除监护器 · 真机自检（不需要 App、不需要 broker）
# --------------------------------------------------------------------------
# 用法（root 下）：
#   adb push tools/rootproxy/verify_delete_guard.sh /data/local/tmp/
#   adb shell su -c 'sh /data/local/tmp/verify_delete_guard.sh'
#
# 它验证的是本轮最核心的能力：**加密脚本运行时才产生的删除行为也能被拦**。
# 全部用例都是“真的去删一个文件”，看文件是否还在、以及退出码/输出是否符合预期。
# ==========================================================================

SUPD=${SUPD:-/data/adb/youlong/ylsupd}
Q=${Q:-/data/local/tmp/youlong/q}
T=/data/local/tmp/ylsupd_selftest.$$
PASS=0
FAIL=0

say() { echo "$*"; }
ok() { PASS=$((PASS + 1)); say "  PASS  $*"; }
no() { FAIL=$((FAIL + 1)); say "  FAIL  $*"; }

cleanup() { rm -rf "$T"; }
trap cleanup EXIT INT TERM

say "== ylsupd 删除监护器自检 =="
say "supd=$SUPD queue=$Q"

if [ ! -x "$SUPD" ]; then
  say "找不到可执行的 ylsupd：$SUPD"
  say "（先安装防护，或 -e SUPD=/path/to/ylsupd 指定）"
  exit 2
fi
mkdir -p "$Q" "$T" 2>/dev/null

# ---------------------------------------------------------------- 1. 自检模式
say ""
say "[1] 监护能力探测"
out=$("$SUPD" --probe 2>&1)
case "$out" in
  YLSUPD_OK*) ok "probe: $out" ;;
  *) no "probe 失败: $out（seccomp 与 ptrace 都不可用，删除拦截无法工作）" ;;
esac

# ---------------------------------------------------------------- 2. deny
say ""
say "[2] deny 策略：删除必须被拦"
: >"$T/a.txt"
"$SUPD" --queue "$Q" --policy deny --audit "$T/audit.log" -- /system/bin/rm -f "$T/a.txt" >/dev/null 2>&1
rc=$?
if [ -f "$T/a.txt" ]; then ok "文件仍在（rc=$rc）"; else no "文件被删掉了（rc=$rc）—— 拦截未生效"; fi
case "$rc" in
  0) no "退出码是 0，调用方会以为删除成功" ;;
  *) ok "退出码非 0（$rc），失败语义正确" ;;
esac
if [ -s "$T/audit.log" ]; then ok "审计有记录"; else no "审计为空"; fi

# ---------------------------------------------------------------- 3. rmdir
say ""
say "[3] 目录删除也必须被拦"
mkdir -p "$T/d/sub"
"$SUPD" --queue "$Q" --policy deny -- /system/bin/rm -rf "$T/d" >/dev/null 2>&1
if [ -d "$T/d" ]; then ok "目录仍在"; else no "目录被删掉了"; fi

# ---------------------------------------------------------------- 4. rename
say ""
say "[4] rename 也是一种删除（旧路径消失）"
: >"$T/r.txt"
"$SUPD" --queue "$Q" --policy deny -- /system/bin/mv "$T/r.txt" "$T/r2.txt" >/dev/null 2>&1
if [ -f "$T/r.txt" ]; then ok "源文件仍在"; else no "源文件被 rename 走了"; fi

# ---------------------------------------------------------------- 5. allow
say ""
say "[5] allow 策略：白名单生效时应放行"
: >"$T/b.txt"
"$SUPD" --queue "$Q" --policy allow -- /system/bin/rm -f "$T/b.txt" >/dev/null 2>&1
rc=$?
if [ ! -f "$T/b.txt" ] && [ "$rc" = "0" ]; then ok "allow 策略下删除成功（rc=0）"
else no "allow 策略异常（rc=$rc，文件$([ -f "$T/b.txt" ] && echo 仍在 || echo 已删)）"; fi

# ---------------------------------------------------------------- 6. 白名单
say ""
say "[6] 内置白名单（不回弹、不误拦）"
out=$("$SUPD" --queue "$Q" --policy deny -- /system/bin/sh -c 'true' 2>&1)
[ "$?" = "0" ] && ok "普通命令正常执行" || no "普通命令被执行拦住了：$out"

# ---------------------------------------------------------------- 7. 加密脚本
say ""
say "[7] 加密脚本：执行前看不出内容，运行时删除照样被拦"
# 模拟“加密脚本”：把脚本内容 base64 编码后运行时解码执行
payload='rm -f '"$T"'/secret.txt; echo done'
b64=$(printf '%s' "$payload" | base64 | tr -d '\n')
: >"$T/secret.txt"
"$SUPD" --queue "$Q" --policy deny -- /system/bin/sh -c \
  "printf '%s' '$b64' | base64 -d | /system/bin/sh" >/dev/null 2>&1
if [ -f "$T/secret.txt" ]; then ok "加密脚本里的 rm 被拦住（文件仍在）"
else no "加密脚本把文件删掉了 —— 这是本轮要解决的场景，未通过"; fi

# ---------------------------------------------------------------- 8. 子进程
say ""
say "[8] 子进程/管道里的删除也要拦"
: >"$T/c.txt"
"$SUPD" --queue "$Q" --policy deny -- /system/bin/sh -c \
  "echo x | /system/bin/cat >/dev/null; /system/bin/rm -f '$T/c.txt'" >/dev/null 2>&1
if [ -f "$T/c.txt" ]; then ok "子 shell 的删除被拦住"; else no "子 shell 绕过了拦截"; fi

# ---------------------------------------------------------------- 9. 退出码透传
say ""
say "[9] 被监护命令的退出码原样透传"
"$SUPD" --queue "$Q" --policy deny -- /system/bin/sh -c 'exit 42' >/dev/null 2>&1
[ "$?" = "42" ] && ok "退出码 42 透传正确" || no "退出码透传错误（$?）"

# ---------------------------------------------------------------- 汇总
say ""
say "== 结果：PASS=$PASS FAIL=$FAIL =="
[ "$FAIL" = "0" ] && { say "全部通过"; exit 0; }
say "存在失败项，见上"
exit 1

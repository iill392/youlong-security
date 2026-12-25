#!/system/bin/sh
# ==========================================================================
# 游龙安全护盾 —— root 反代理 shim（标记：YLRP3）
# --------------------------------------------------------------------------
# 本文件会被 bind-mount 成系统的 su（原文件不动，umount 即恢复）。
# 任何应用执行 su 都会走到这里：先把命令放进文件队列，交给 broker 审查
# （同一套规则 + 审计），放行后由 broker 以 root 执行，输出原样返回；
# 危险命令直接拒绝，不会执行。
#
# 2026-11-11：传输从 127.0.0.1 TCP 改成**文件队列**。
#   原因：没有 INTERNET 权限的应用连 loopback TCP 都会被 netd 按 uid 拦掉，
#   而绝大多数应用没有这个权限 —— 那条路上我们的 su 对它们等于坏的。
#   文件队列不经过网络栈，任何 uid 都能用。
#
# 队列协议 v3（目录 /data/local/tmp/youlong/q，权限 1733 sticky）：
#   请求  <id>.req    内容：命令行的 base64（单行，不带换行）
#         <id>.mode   内容：shell | exec（可缺省，缺省=shell）
#         <id>.argv   仅 exec：每行一个参数的 base64（参数边界不丢）
#         <id>.stdin  仅当调用方有标准输入：<=1MB 的原始字节
#   应答  <id>.resp   内容：
#           OK <rc>                      成功；stdout/stderr 在下面两个文件里
#           DENY <b64_msg>               拒绝（shim exit 1，等同真 su 权限被拒）
#         <id>.out / <id>.err            broker 写的原始 stdout / stderr（属主=请求者）
#         兼容 App broker 的整段回执："OK <rc> <b64out>@<b64err>" 或 "OK <b64>"；
#         这条兼容路径用 awk 按字段切分，不做长字符串展开（mksh 上是 O(n^2)）。
#   能力  <id>.cap 不存在；`<q>/.cap` 由 broker 启动时写，声明它支持哪些字段
#         （v3 rc stdin stderr mode exec）。.cap 里没有 stdin 就**拒绝**带输入的
#         命令，绝不放过去执行一条读不到输入的命令。
#   归属：由内核记录的**文件 owner uid** 决定（文件名可伪造，owner 不行），
#         broker 用 stat 读 owner 做归因；.mode/.argv/.stdin 也必须同属主才采信。
#
# 两种命令形态（安全关键）：
#   su -c "字符串"   → shell 模式：字符串原样交给 broker 的 `sh -c`（与真 su 一致）
#   su 命令 参数...  → exec 模式：参数边界写进 .argv，broker 直接 execve，
#                      绝不再拼成字符串过一遍 shell（否则 $、;、*、空格会变味，
#                      审计看到的和真正执行的就不是同一条命令）
# ==========================================================================

# 拒绝文案唯一来源（与 broker.sh 同一份 shield_text.sh）。
# 读不到就按空前缀继续（文案缺失不该让 su 不可用），但 broker 侧会记 SHIELD_TEXT_MISSING。
SHIELD_TEXT=${0%/*}/shield_text.sh
[ -r "$SHIELD_TEXT" ] || SHIELD_TEXT=/data/adb/youlong/shield_text.sh
if [ -r "$SHIELD_TEXT" ]; then . "$SHIELD_TEXT"; else YL_DENY_PREFIX=""; fi

QDIR=${YLRP_QDIR:-/data/local/tmp/youlong/q}
STDIN_MAX=1048576       # 1MB，超过直接拒绝（避免把大文件塞进队列）

# 自己的绝对路径：交互式会话里逐行执行时递归调用本 shim 的 -c 模式。
# MT 管理器等应用通过 PATH 调 `su`，argv[0] 可能只是 "su"，所以要解析一次。
case "$0" in
  */*) SELF="$0" ;;
  *)   SELF=$(command -v "$0" 2>/dev/null) ;;
esac
[ -n "$SELF" ] || SELF=/system/xbin/su

# 逐行代理：每行都作为一个独立 root 请求（弹窗/审计/拦截走同一套规则）。
# $1=1 表示交互终端（打印提示符；MT 必须看到提示符才会发送命令）；
# $1=0 表示管道（不打印提示符，避免污染程序输出）。
line_proxy() {
  _prompt="${1:-0}"
  if [ "$_prompt" = "1" ]; then
    printf '%s\n' "${YL_DENY_PREFIX}交互式 root 会话已被接管：每条命令单独审查（输入 exit 结束）" >&2
    printf '# '
  fi
  last_rc=0
  while IFS= read -r line; do
    # 终端会混入 ANSI 控制序列（实测 MT 管理器发送 `ESC[D` 光标左移，若原样
    # 交给 broker，弹窗里会出现 `[Dcd ...` 且 allow 后 shell 语法错误）。
    line=$(printf '%s' "$line" | tr -d '\r')
    line=$(printf '%s\n' "$line" | awk 'BEGIN{ e=sprintf("%c",27) }
      { gsub(e "\\[[0-9;?]*[A-Za-z]", ""); gsub(e "\\][^\007]*\007", "");
        gsub(e "O[A-Za-z]", ""); print }')
    line=$(printf '%s' "$line" | tr -d '\000-\010\013\014\016-\037\177')
    trimmed=$(printf '%s' "$line" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
    case "$trimmed" in
      '') [ "$_prompt" = "1" ] && printf '# '; continue ;;
      exit|logout|quit) break ;;
      '#'*) [ "$_prompt" = "1" ] && printf '# '; continue ;;
    esac
    # 防止下一层再把 `sh` 当成“交互 shell”而读空 stdin；
    # 在子请求里它只是一条待审批的普通命令。
    YL_NESTED=1 "$SELF" -c "$line" </dev/null
    last_rc=$?
    [ "$_prompt" = "1" ] && printf '# '
  done
  exit "$last_rc"
}

# 判断一条命令是不是“直接开一个读 stdin 的 shell”（shell 形态与 exec 形态共用）。
is_shell_only_cmd() {
  _c="$1"
  [ -n "$_c" ] || return 1
  case "$_c" in
    *" -c "*|*" --command "*|*"-c"*) return 1 ;;
  esac
  set -f
  set -- $_c
  while [ $# -gt 0 ]; do
    case "$1" in
      exec|env|nohup|setsid) shift ;;
      [A-Za-z_]*=*) shift ;;
      *) break ;;
    esac
  done
  case "${1##*/}" in
    sh|bash|ash|dash|mksh|ksh|zsh)
      shift
      _has_c=0; _script=0; _saw_s=0
      for _a in "$@"; do
        case "$_a" in
          -c|--command) _has_c=1; break ;;
          -c*) _has_c=1; break ;;
          -s) _saw_s=1 ;;
          -*) ;;
          *) [ "$_saw_s" = "1" ] || _script=1 ;;
        esac
      done
      set +f
      [ "$_has_c" = "0" ] && [ "$_script" = "0" ]
      return $?
      ;;
  esac
  set +f
  return 1
}

mode=shell
argv_mode=0
cmd=""

while [ $# -gt 0 ]; do
  case "$1" in
    -c|--command)
      cmd="$2"
      shift 2
      ;;
    -c*)
      cmd="${1#-c}"
      shift
      ;;
    --command=*)
      cmd="${1#--command=}"
      shift
      ;;
    # 这些选项**带一个参数**，必须跳过两个，否则参数会被当成命令的一部分。
    # 2026-11-12 实测：`su -s sh -c "echo B"` 旧实现会把 "sh" 当命令。
    -s|--shell|-u|--user|-g|--group|-G|--supplementary-groups|-t|--target-uid)
      shift 2
      ;;
    --context)
      shift 2
      ;;
    # 无参数开关
    -p|-m|--mount-master|-k|-r|--preserve-environment|-Z|-d|-v|--version|-h|--help)
      shift
      ;;
    --)
      # `--` 之后整段是命令 + 参数：exec 模式，保留参数边界（$@ 不再 shift）
      shift
      argv_mode=1
      mode=exec
      break
      ;;
    -*)
      shift
      ;;
    *)
      # WHO：user/group 或数字 uid，跳过它继续找命令。
      # 2026-11-12 实测：`su 1000 -c "id -u"` 旧实现把 "1000 -c …" 整串当命令，
      # 结果是真的去执行一个叫 1000 的程序（not found），属于兼容性缺口。
      case "$1" in
        0|root|shell|system) shift; continue ;;
        [0-9]*) shift; continue ;;
      esac
      # 第一个非选项参数就是命令本身：exec 模式，$@ 原样保留为 argv。
      # 旧实现这里用 cmd="$*" 空格拼接，会把 `su echo "a b"` 变成两个参数。
      argv_mode=1
      mode=exec
      break
      ;;
  esac
done

# 2026-11-22：`su -c 'sh'` / `sh -s` 这类“直接开一个读 stdin 的 shell”不能把
# 整段 stdin 交给一个不受控的 root shell；改成逐行代理（每行重新审批）。
# 只认“直接解释器、没有 -c、没有脚本文件”的形态；`sh /path/x.sh` 仍走脚本沙箱。
shell_only=0
if [ "$mode" = "shell" ] && [ "${YL_NESTED:-0}" != "1" ] && is_shell_only_cmd "$cmd"; then
  shell_only=1
fi

argv_b64=""
if [ "$argv_mode" = "1" ]; then
  if [ $# -eq 0 ]; then
    echo "${YL_DENY_PREFIX}缺少要执行的命令，命令未执行" >&2
    exit 1
  fi
  # 展示串：按 shell 引用规则把 argv 拼成可读形式，只用于弹窗/审计/老 broker 兼容；
  # 真正执行用的是 .argv（每行一个参数），不经过二次解析。
  disp=""
  for a in "$@"; do
    case "$a" in
      '') q="''" ;;
      *[!A-Za-z0-9_./:=@%+,-]*)
        esc=$(printf '%s' "$a" | sed "s/'/'\\\\''/g")
        q="'$esc'"
        ;;
      *) q="$a" ;;
    esac
    disp="$disp $q"
    ae=$(printf '%s' "$a" | base64 2>/dev/null | tr -d '\n')
    argv_b64="${argv_b64}${ae}
"
  done
  cmd=${disp# }
  # exec 形态也可能是读 stdin 的 shell：`su 0 sh`、`su -- sh`、`su -- env sh`。
  if [ "${YL_NESTED:-0}" != "1" ] && is_shell_only_cmd "$cmd"; then
    if [ -t 0 ]; then line_proxy 1; fi
    line_proxy 0
  fi
else
  # 只对“无参数 su / su -c 'sh' / sh -s”走逐行代理；
  # 普通 `su -c '命令'` 仍然是一条请求（由 broker/App 审批整条命令）。
  if [ "$shell_only" = "1" ] || [ -z "$cmd" ]; then
    # tty 要打印提示符（MT 管理器会等提示符才发送命令）；管道不打印，避免污染输出。
    if [ -t 0 ]; then
      line_proxy 1
    fi
    line_proxy 0
  fi
fi

[ -z "$cmd" ] && exit 1

if [ ! -d "$QDIR" ]; then
  echo "${YL_DENY_PREFIX}root 代理队列不可用（$QDIR 不存在），命令未执行" >&2
  exit 1
fi

enc=$(printf '%s' "$cmd" | base64 2>/dev/null | tr -d '\n')
[ -z "$enc" ] && exit 1

# 随机 id：pid + 纳秒时间 + 随机数，避免并发 su 撞名
id="r$$_$(date +%s%N 2>/dev/null)_$RANDOM"
[ -z "$id" ] && id="r$$_$(date +%s)_$RANDOM"

tmp="$QDIR/.tmp_$$"
req="$QDIR/$id.req"
resp="$QDIR/$id.resp"
stdinf="$QDIR/$id.stdin"
modef="$QDIR/$id.mode"
argvf="$QDIR/$id.argv"

# ---------------------------------------------------------------------------
# stdin 透传（2026-11-12）：`echo x | su -c "cat"`、`su -c "sh -s"`、`pm install -`
# 这类全靠标准输入。不传的话命令读不到数据，表现是"空输出/挂住"，而调用方还
# 以为成功了——这是最坏的静默错行为。
#
# 规则：只在 stdin 不是 tty 时抓；上限 1MB；用 timeout 2 兜底，长期不关闭的管道
# 最多等 2 秒。**读到一半被 timeout 掐断时直接拒绝**，不把半截数据当完整输入
# 送进去（否则是"看起来成功、数据只进去一半"）。没有数据就什么都不写。
# ---------------------------------------------------------------------------
have_stdin=0
if [ ! -t 0 ]; then
  tmpin="$QDIR/.in_$$"
  if command -v timeout >/dev/null 2>&1; then
    timeout 2 cat > "$tmpin" 2>/dev/null
    inrc=$?
  else
    cat > "$tmpin" 2>/dev/null
    inrc=0
  fi
  insize=$(stat -c %s "$tmpin" 2>/dev/null || echo 0)
  case "$insize" in ''|*[!0-9]*) insize=0 ;; esac
  if [ "$inrc" = "124" ] && [ "$insize" -gt 0 ]; then
    rm -f "$tmpin" 2>/dev/null
    echo "${YL_DENY_PREFIX}标准输入 2 秒内没有写完，命令未执行（已读 $insize 字节）" >&2
    exit 1
  fi
  if [ "$insize" -gt "$STDIN_MAX" ]; then
    rm -f "$tmpin" 2>/dev/null
    echo "${YL_DENY_PREFIX}标准输入超过 1MB，命令未执行（请把数据写成文件再执行）" >&2
    exit 1
  fi
  if [ "$insize" -gt 0 ]; then
    # 能力闸门：broker 不支持 stdin 就拒绝，别执行一条读不到输入的命令。
    # root broker 的能力看 .cap.root，且必须心跳新鲜（.root_hb 40 秒内）；
    # 否则退回 App broker 声明的 .cap（App 不支持 stdin 时进去就快，也不会误以为自己支持）。
    cap=""
    rhb=$(stat -c %Y "$QDIR/.root_hb" 2>/dev/null || echo 0)
    nows=$(date +%s)
    case "$rhb" in ''|*[!0-9]*) rhb=0 ;; esac
    if [ "$rhb" -gt 0 ] && [ $((nows - rhb)) -lt 40 ]; then
      cap=$(cat "$QDIR/.cap.root" 2>/dev/null)
    else
      cap=$(cat "$QDIR/.cap" 2>/dev/null)
    fi
    case "$cap" in
      *stdin*) : ;;
      *)
        rm -f "$tmpin" 2>/dev/null
        echo "${YL_DENY_PREFIX}当前 root broker 不支持标准输入透传，带输入的命令已拒绝执行" >&2
        exit 1
        ;;
    esac
    chmod 0600 "$tmpin" 2>/dev/null
    mv -f "$tmpin" "$stdinf" 2>/dev/null || {
      rm -f "$tmpin" 2>/dev/null
      echo "${YL_DENY_PREFIX}无法写入标准输入，命令未执行" >&2
      exit 1
    }
    have_stdin=1
  else
    rm -f "$tmpin" 2>/dev/null
  fi
fi

# exec 模式：先落 .mode / .argv，最后 rename .req（.req 出现即代表请求完整）
if [ "$mode" = "exec" ]; then
  tmpm="$QDIR/.mode_$$"
  printf '%s' "exec" > "$tmpm" 2>/dev/null
  chmod 0644 "$tmpm" 2>/dev/null
  mv -f "$tmpm" "$modef" 2>/dev/null
  tmpa="$QDIR/.argv_$$"
  printf '%s' "$argv_b64" > "$tmpa" 2>/dev/null
  chmod 0644 "$tmpa" 2>/dev/null
  mv -f "$tmpa" "$argvf" 2>/dev/null
fi

printf '%s' "$enc" > "$tmp" 2>/dev/null || {
  rm -f "$stdinf" "$modef" "$argvf" 2>/dev/null
  echo "${YL_DENY_PREFIX}无法写入 root 代理队列，命令未执行" >&2
  exit 1
}
chmod 0644 "$tmp" 2>/dev/null
# rename 是原子的：broker 不会读到写了一半的请求
mv -f "$tmp" "$req" 2>/dev/null || {
  rm -f "$tmp" "$stdinf" "$modef" "$argvf" 2>/dev/null
  echo "${YL_DENY_PREFIX}无法提交 root 请求，命令未执行" >&2
  exit 1
}

i=0
acks=0

# 阶段一：broker 必须在 ~8 秒内「接单」（touch <id>.ack）。
# 这一步把「broker 已经死了」和「broker 正在等用户点允许」区分开：
# 死的时候快速失败（8s），不再让每个应用白等 38 秒；
# 活着但要用户确认时，可以慢慢等（阶段二）。
while [ $i -lt 160 ]; do          # 160 × 50ms ≈ 8 秒
  if [ -f "$resp" ]; then
    break
  fi
  if [ -f "$QDIR/$id.ack" ]; then
    acks=1
    break
  fi
  sleep 0.05
  i=$((i + 1))
done

if [ ! -f "$resp" ] && [ "$acks" -eq 0 ]; then
  # broker 没接单：写 cancel 标记（broker 执行前必须检查），并撤掉请求。
  # 竞态窗口：broker 可能恰好在这一刻读到请求，所以 cancel 文件和 rm 一起做。
  printf '1' > "$QDIR/$id.cancel" 2>/dev/null
  rm -f "$req" "$stdinf" "$modef" "$argvf" 2>/dev/null
  echo "${YL_DENY_PREFIX}root 代理没有响应，命令未执行" >&2
  exit 1
fi

# 阶段二：等判定。用户可能要看清命令再点。
# 2026-11-12（喵喵喵~ 复核）：必须比 broker 的等待长，否则会出现
# 「shim 已返回失败、broker 还在等，用户迟到的允许被执行」的错位。
# 2026-11-13：broker 改成两段计时——先等界面拉起（UI_GRACE=35 秒，排队不算用户时间），
# 界面起来后才开始 20 秒决策窗口。两者之和 55 秒，shim 这里放到 60 秒（共 68 秒），
# 保证「客户端先拿到我们回的 DENY」而不是自己先超时——超时输出的是没有原因的空结果。
# 不变量：UI_GRACE + NOTICE_TIMEOUT < 8(阶段一) + 60(阶段二)，当前 55 < 68，余量 13 秒。
# 改任何一个值都要重算这条不等式（判定器里是 H6）。
i=0
while [ ! -f "$resp" ] && [ $i -lt 1200 ]; do
  sleep 0.05
  i=$((i + 1))
done

if [ ! -f "$resp" ]; then
  printf '1' > "$QDIR/$id.cancel" 2>/dev/null
  rm -f "$req" "$stdinf" "$modef" "$argvf" 2>/dev/null
  echo "${YL_DENY_PREFIX}等待确认超时，命令未执行" >&2
  exit 1
fi

outf="$QDIR/$id.out"
errf="$QDIR/$id.err"
rsize=$(stat -c %s "$resp" 2>/dev/null || echo 0)
case "$rsize" in ''|*[!0-9]*) rsize=0 ;; esac
reply=""
if [ "$rsize" -le 4096 ]; then
  reply=$(cat "$resp" 2>/dev/null)
fi

# 通道一（v3，root broker 默认）：stdout/stderr 直接落 <id>.out / <id>.err，
# resp 只有 "OK <rc>"。这样 shim 不做 base64、不碰大变量，256KB 输出也毫秒级。
if [ -f "$outf" ]; then
  rc=${reply#* }
  case "$rc" in ''|*[!0-9]*) rc=0 ;; esac
  cat "$outf" 2>/dev/null
  if [ -f "$errf" ]; then
    cat "$errf" >&2
  fi
  rm -f "$outf" "$errf" 2>/dev/null
  rm -f "$resp" "$req" "$QDIR/$id.ack" "$QDIR/$id.cancel" "$stdinf" "$modef" "$argvf" 2>/dev/null
  [ "$rc" -gt 255 ] && rc=$((rc % 256))
  exit "$rc"
fi

# 通道二（兼容 App broker / 旧格式）：整段 base64 放在 resp 里。
#
# 2026-11-12 实测（关键）：不能把大 payload 放进 shell 变量再用 ${payload#*@}
# 这类展开切分 —— mksh 的长字符串模式匹配是 O(n^2)，267KB 的 payload 会让 shim
# 空转好几分钟（实测进程 R 状态、无子进程、utime 涨到 293 秒）；而且这里的
# printf 是 /system/bin/printf（非内建），超过 128KB 直接 "Argument list too long"。
# 所以这条兼容路径改用 awk 按字段切分（C 实现，任意长度都不退化）。
verb=$(awk 'NR==1{print $1}' "$resp" 2>/dev/null)
rc=0
if [ "$verb" = "OK" ]; then
  rc=$(awk 'NR==1{ if ($2 ~ /^[0-9]+$/) print $2; else print 0 }' "$resp" 2>/dev/null)
  case "$rc" in ''|*[!0-9]*) rc=0 ;; esac
  ob="$QDIR/.ob_$$"
  eb="$QDIR/.eb_$$"
  awk -v ob="$ob" -v eb="$eb" 'NR==1{
    line=$0
    sub(/^[^ ]+ /,"",line)
    if (line ~ /^[0-9]+ /) sub(/^[0-9]+ /,"",line)
    at=index(line,"@")
    if (at>0) { printf "%s", substr(line,1,at-1) > ob; printf "%s", substr(line,at+1) > eb }
    else { printf "%s", line > ob; printf "" > eb }
    exit
  }' "$resp" 2>/dev/null
  decf="$QDIR/.dec_$$"
  base64 -d < "$ob" > "$decf" 2>/dev/null
  cat "$decf" 2>/dev/null
  if [ -s "$eb" ]; then
    decf2="$QDIR/.dec2_$$"
    base64 -d < "$eb" > "$decf2" 2>/dev/null
    cat "$decf2" >&2
    rm -f "$decf2" 2>/dev/null
  fi
  rm -f "$decf" "$ob" "$eb" "$resp" "$req" "$QDIR/$id.ack" "$QDIR/$id.cancel" "$stdinf" "$modef" "$argvf" 2>/dev/null
  [ "$rc" -gt 255 ] && rc=$((rc % 256))
  exit "$rc"
fi

# 拒绝：DENY <b64_msg>
msgf="$QDIR/.msg_$$"
awk 'NR==1{print $2}' "$resp" > "$msgf.b64" 2>/dev/null
base64 -d < "$msgf.b64" > "$msgf" 2>/dev/null
rm -f "$msgf.b64" "$resp" "$req" "$QDIR/$id.ack" "$QDIR/$id.cancel" "$stdinf" "$modef" "$argvf" 2>/dev/null
msg=$(cat "$msgf" 2>/dev/null)
rm -f "$msgf" 2>/dev/null
if [ -n "$msg" ]; then
  # 拒绝原因必须走 stderr：真 su 的权限拒绝就是 stderr。
  # 写到 stdout 会被 `out=$(su -c ...)` 当命令输出，把中文错误混进数据里。
  printf '%s\n' "$msg" >&2
else
  echo "Operation not permitted by YouLong Shield" >&2
fi
exit 1

#!/system/bin/sh
# ==========================================================================
# 游龙安全护盾 · Root 反代理 —— 设备测试台（setup / teardown / status）
# --------------------------------------------------------------------------
# 作用：在一台「adb 已是 root、但系统里没有真 su」的模拟器上，搭出
#       RootProxy.enable() 能识别、且普通应用（com.yl.probe）能执行到的
#       su 入口，并在测试结束后把设备还原。
#
# 由 tools/rootproxy/device_test.ps1 自动 push 到
#     /data/local/tmp/rootproxy/setup_test_env.sh
# 后执行（也可以手工 adb push + adb shell sh 执行）：
#     sh setup_test_env.sh setup                   # 搭环境（默认会做 app-exec 权限微调）
#     sh setup_test_env.sh setup --no-app-exec-tweak
#     sh setup_test_env.sh teardown                # 还原（含 umount / 删假 su / 恢复权限 / 清开关）
#     sh setup_test_env.sh reset-pref              # 只把 App 的 root_proxy_on 开关复位成 false
#     sh setup_test_env.sh status                  # 只读打印当前状态
#
# 设计要点（都是实测踩出来的）：
#   1) 假 su 放在 /data/adb/ksu/bin/su：findSuPath() 会优先命中它；
#      RootProvider.probe() 对 `su -c 'su --version …'` 只要能看到 NO_VERSION
#      就不判 probe 失败；App 的 root 执行走 Stellar（root），不依赖这个假 su
#      真正提权。
#   2) 普通应用要执行 /data/adb/ksu/bin/su，必须能穿越 /data/adb 与
#      /data/adb/ksu（系统默认都是 0700 root:root，App uid 会被 EACCES）。
#      所以 setup 默认把这两个目录临时改成 0711（execute-only，仍不能列目录），
#      并把原 mode 写进 perm_backup，teardown 精确恢复。这是**测试台**需要，
#      不是产品行为。若被测版本已支持别的方式（比如把 shim 装到 /system/xbin），
#      用 --no-app-exec-tweak 跳过。
#   3) 测试台只碰测试产物：/data/adb/youlong、/data/local/tmp/youlong、
#      /data/adb/service.d/youlong_su_hook.sh、假 su 本身，以及（上面的）目录权限。
#      /data/adb/ksu 下的其它内容一律不动（busybox/ksud/resetprop 等）。
#   4) 所有会破坏设备 root 的动作前都先判断「这个挂载/这个 su 是不是我们的」：
#      只拆 inode 等于我们的 shim、或内容带 YLRP 标记的挂载；只删带假 su 标记的文件。
#      teardown 即使被跑到一半，重复执行也是幂等的。
#
# 机器可读输出：以 "YLENV_" 开头的行，device_test.ps1 靠它们判断结果。
# ==========================================================================

ADB_DIR=/data/adb/youlong
WORK_DIR=/data/local/tmp/youlong
SERVICE_D=/data/adb/service.d
POSTFS_D=/data/adb/post-fs-data.d
FAKE_SU=/data/adb/ksu/bin/su
FAKE_BAK=/data/adb/ksu/bin/su.yl_test_orig
FAKE_MARK=YLROOTPROXY-FAKE-SU
TOOL_DIR=/data/local/tmp/rootproxy
PERM_BACKUP=$TOOL_DIR/perm_backup
HOOK_NAMES="youlong_su_hook.sh youlong_su_hook"
SU_TARGETS="/system/bin/su /system/xbin/su /sbin/su /system/sbin/su /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su /data/adb/magisk/su /data/adb/ap/bin/su"
PKG=com.youlong.hd
PREFS=/data/data/$PKG/shared_prefs/shield_prefs.xml

MODE=$1
[ -n "$MODE" ] || MODE=status
shift 2>/dev/null
APP_EXEC_TWEAK=1
for a in "$@"; do
    case "$a" in
        --no-app-exec-tweak) APP_EXEC_TWEAK=0 ;;
        --app-exec-tweak) APP_EXEC_TWEAK=1 ;;
    esac
done

log() { echo "[yltest] $*"; }
warn() { echo "[yltest][WARN] $*"; }
ylenv() { echo "YLENV_$1=$2"; }
die() { echo "[yltest][FATAL] $*"; exit 2; }

is_root() {
    [ "$(id -u 2>/dev/null)" = "0" ]
}

# ---------------------------------------------------------------------------
# 挂载判断：只认「目标上挂的是我们的 shim」的挂载
# ---------------------------------------------------------------------------
shim_inode() {
    [ -f "$ADB_DIR/su.sh" ] || { echo ""; return; }
    stat -c '%d:%i' "$ADB_DIR/su.sh" 2>/dev/null
}

target_inode() {
    stat -c '%d:%i' "$1" 2>/dev/null
}

is_our_mount() {
    t="$1"
    [ -n "$t" ] || return 1
    [ -e "$t" ] || return 1
    a=$(target_inode "$t")
    b=$(shim_inode)
    if [ -n "$a" ] && [ -n "$b" ] && [ "$a" = "$b" ]; then
        return 0
    fi
    # shim 文件已经被删（异常中断）时，只凭内容标记兜底
    # shim 标记 YLRP 在第 3 行（约 150B 处）：按全文件判断，避免头部注释变长后假红
    grep -q 'YLRP' "$t" 2>/dev/null && return 0
    return 1
}

umount_one() {
    t="$1"
    umount "$t" 2>/dev/null && return 0
    umount -l "$t" 2>/dev/null && return 0
    return 1
}

# 停掉 App 自部署的 root 常驻 broker（/data/adb/youlong/broker.sh）。
# 不停掉就删 /data/adb/youlong，broker 会继续跑但文件没了；再开启时可能两个实例抢锁。
stop_root_broker() {
    lock=$ADB_DIR/broker.lock
    if [ -d "$lock" ]; then
        bp=$(cat "$lock/pid" 2>/dev/null)
        if [ -n "$bp" ] && tr -d '\000' < "/proc/$bp/cmdline" 2>/dev/null | grep -q 'broker\.sh'; then
            kill "$bp" 2>/dev/null
            sleep 1
            kill -9 "$bp" 2>/dev/null
            log "已停止 root broker pid=$bp"
        fi
        rm -rf "$lock" 2>/dev/null
    fi
    pids=$(pgrep -f 'data/adb/youlong/broker[.]sh' 2>/dev/null)
    if [ -z "$pids" ]; then
        pids=$(ps -A -o PID,CMD 2>/dev/null | grep 'data/adb/youlong/broker[.]sh' | awk '{print $1}')
    fi
    for p in $pids; do
        case "$p" in ''|*[!0-9]*) continue ;; esac
        kill -9 "$p" 2>/dev/null && log "兜底停止 root broker pid=$p"
    done
    rm -f "$WORK_DIR/q/.root_hb" 2>/dev/null
}

# 卸载我们自己的 su 入口挂载。/system/xbin 的「整目录 bind」是上一轮老测试台
# 留下的形态，这里也识别并拆除（只拆确认为我们 staging 的）。
cleanup_mounts() {
    # 优先走应用侧写出来的 mounted 清单（里面只有我们的目标）
    if [ -f "$ADB_DIR/mounted" ]; then
        while read -r t; do
            [ -n "$t" ] || continue
            if is_our_mount "$t"; then
                umount_one "$t" && log "已卸载 $t" || warn "卸载失败 $t"
            fi
        done < "$ADB_DIR/mounted"
        rm -f "$ADB_DIR/mounted" 2>/dev/null
    fi
    for t in $SU_TARGETS; do
        [ -e "$t" ] || continue
        if is_our_mount "$t"; then
            umount_one "$t" && log "兜底卸载 $t" || warn "兜底卸载失败 $t"
        fi
    done
    # 老测试台：把整个 /system/xbin bind 到 staging 目录
    if awk '$2 == "/system/xbin" { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts; then
        old_stage=$ADB_DIR/xbin
        if [ -d "$old_stage" ] && [ "$(target_inode /system/xbin)" = "$(target_inode "$old_stage")" ]; then
            umount_one /system/xbin && log "已拆除老测试台的 /system/xbin bind" \
                || warn "老测试台 /system/xbin 卸载失败（重启即恢复）"
        elif grep -q 'YLRP' /system/xbin/su 2>/dev/null; then
            umount_one /system/xbin && log "已拆除 /system/xbin 上的 shim" \
                || warn "/system/xbin 卸载失败（重启即恢复）"
        else
            warn "/system/xbin 有非本测试台的挂载，不碰"
        fi
    fi
}

# ---------------------------------------------------------------------------
# App 开关复位（edit 保留 inode/属主，不能直接 mv/sed -i，否则属主会变 root）
# ---------------------------------------------------------------------------
reset_pref() {
    command -v am >/dev/null 2>&1 && am force-stop "$PKG" >/dev/null 2>&1
    sleep 1
    [ -f "$PREFS" ] || { log "无 $PREFS（App 未启动过，视为已复位）"; return 0; }
    if grep -q 'name="root_proxy_on" value="true"' "$PREFS" 2>/dev/null \
        || grep -q 'name="root_proxy_temp_session" value="true"' "$PREFS" 2>/dev/null; then
        sed -e 's/name="root_proxy_on" value="true"/name="root_proxy_on" value="false"/' \
            -e 's/name="root_proxy_temp_session" value="true"/name="root_proxy_temp_session" value="false"/' \
            -e 's#<string name="root_proxy_su_path">[^<]*</string>#<string name="root_proxy_su_path"></string>#' \
            "$PREFS" > "$TOOL_DIR/prefs.new" 2>/dev/null
        if [ -s "$TOOL_DIR/prefs.new" ]; then
            cat "$TOOL_DIR/prefs.new" > "$PREFS"   # 覆盖写：保留原 inode / 属主 / mode
            rm -f "$TOOL_DIR/prefs.new"
            log "已把 root_proxy_on / root_proxy_temp_session 复位为 false"
        else
            warn "prefs 改写失败（prefs.new 为空），开关可能仍是 true"
        fi
    else
        log "root_proxy_on / root_proxy_temp_session 已经是 false"
    fi
}

# ---------------------------------------------------------------------------
# 假 su
# ---------------------------------------------------------------------------
write_fake_su() {
    mkdir -p /data/adb/ksu/bin 2>/dev/null || die "无法创建 /data/adb/ksu/bin"
    if [ -e "$FAKE_SU" ]; then
        if head -c 200 "$FAKE_SU" 2>/dev/null | grep -q "$FAKE_MARK"; then
            rm -f "$FAKE_SU" 2>/dev/null
        elif head -c 4 "$FAKE_SU" 2>/dev/null | grep -q 'ELF'; then
            # ELF = 真的 su 二进制，绝不覆盖
            cp -f "$FAKE_SU" "$FAKE_BAK" 2>/dev/null
            die "$FAKE_SU 是 ELF 二进制（真 su），已备份到 $FAKE_BAK 后退出（不覆盖真 su）"
        else
            # 非 ELF（脚本）＝上一轮测试台/别的脚本留下的假 su：备份后覆盖，teardown 会恢复
            cp -f "$FAKE_SU" "$FAKE_BAK" 2>/dev/null
            warn "$FAKE_SU 已存在且是文本脚本（不是本测试台标记），已备份到 $FAKE_BAK 后覆盖"
            rm -f "$FAKE_SU" 2>/dev/null
        fi
    fi
    cat > "$FAKE_SU" <<'YLTEST_FAKE_SU'
#!/system/bin/sh
# ==========================================================================
# YLROOTPROXY-FAKE-SU —— 仅用于测试台
# 不真正提权（本机也没有内核 root）：-c 原样交给 /system/bin/sh 执行。
# 存在的意义：让 RootProxy.findSuPath()/RootProvider.probe() 看到一个
# 「存在、可执行、版本串为 NO_VERSION」的 su，从而走完整的接管路径。
# 真执行由 App broker 经 Stellar（root）完成，不经过这里。
# ==========================================================================
case "$1" in
    --version|-v|-V) echo NO_VERSION; exit 0 ;;
esac
cmd=""
while [ $# -gt 0 ]; do
    case "$1" in
        -c|--command)
            cmd="$2"; shift 2 ;;
        -c*)
            cmd="${1#-c}"; shift ;;
        --command=*)
            cmd="${1#--command=}"; shift ;;
        --context|-s|--shell|-u|--user|-g|--group|-G|--supp-group)
            shift 2 ;;
        0|root|1000|shell|2000|system)
            shift ;;
        --)
            shift; cmd="$*"; break ;;
        -*)
            shift ;;
        *)
            cmd="$*"; break ;;
    esac
done
if [ -z "$cmd" ]; then
    if [ -t 0 ]; then
        echo "yl-test fake su: 不提供交互式 shell，请用 su -c '命令'" >&2
        exit 1
    fi
    cmd=$(cat)
fi
[ -z "$cmd" ] && exit 1
exec /system/bin/sh -c "$cmd"
YLTEST_FAKE_SU
    chmod 0755 "$FAKE_SU" 2>/dev/null
    chown 0:0 "$FAKE_SU" 2>/dev/null
    # SELinux：普通应用域要能 exec。permissive 下失败也无所谓，记一行日志。
    chcon u:object_r:system_file:s0 "$FAKE_SU" 2>/dev/null \
        || chcon u:object_r:su_exec:s0 "$FAKE_SU" 2>/dev/null \
        || log "chcon 失败（SELinux 若 enforcing 需额外放行；当前 $(getenforce 2>/dev/null)）"
    log "假 su 已写入 $FAKE_SU"
}

# App uid 要执行 /data/adb/ksu/bin/su，路径上每一级目录都要有 o+x。
# 系统默认 /data/adb 与 /data/adb/ksu 都是 0700 root，App 会被 EACCES。
app_exec_tweak_on() {
    [ "$APP_EXEC_TWEAK" = "1" ] || { log "按参数跳过 app-exec 权限微调"; ylenv APP_EXEC_TWEAK 0; return 0; }
    mkdir -p "$TOOL_DIR" 2>/dev/null; chmod 0755 "$TOOL_DIR" 2>/dev/null
    a=$(stat -c '%a' /data/adb 2>/dev/null)
    b=$(stat -c '%a' /data/adb/ksu 2>/dev/null)
    if [ ! -f "$PERM_BACKUP" ]; then
        {
            echo "# 原始权限（teardown 精确恢复）；记录于 $(date)"
            echo "/data/adb $a"
            echo "/data/adb/ksu $b"
        } > "$PERM_BACKUP" 2>/dev/null
    fi
    for d in /data/adb /data/adb/ksu; do
        cur=$(stat -c '%a' "$d" 2>/dev/null)
        case "$cur" in
            *1|*3|*5|*7) : ;;   # 已有 o+x
            *) chmod 0711 "$d" 2>/dev/null && log "临时 chmod 0711 $d（原 $cur，teardown 恢复）" ;;
        esac
    done
    ylenv_APP_EXEC_TWEAK=1
}

app_exec_tweak_off() {
    [ -f "$PERM_BACKUP" ] || return 0
    while read -r p m; do
        case "$p" in
            /*) [ -n "$m" ] || continue
                [ -e "$p" ] || continue
                chmod "$m" "$p" 2>/dev/null && log "已恢复 $p -> $m"
            ;;
        esac
    done < "$PERM_BACKUP"
    rm -f "$PERM_BACKUP" 2>/dev/null
}

# 以 root 身份自检假 su（注意：这不是提权验证，root 调它本来就 root）
selftest_fake_su() {
    [ -x "$FAKE_SU" ] || { echo "[yltest][FATAL] 假 su 不可执行"; return 1; }
    v=$("$FAKE_SU" --version 2>&1 | tr -d '\r\n')
    p=$("$FAKE_SU" -c 'su --version 2>/dev/null || echo NO_VERSION' 2>&1 | tr -d '\r\n')
    u=$("$FAKE_SU" -c 'id -u' 2>&1 | tr -d '\r\n')
    echo "YLENV_FAKE_VERSION=$v"
    echo "YLENV_FAKE_PROBE=$p"
    echo "YLENV_FAKE_IDU=$u"
    [ "$v" = "NO_VERSION" ] || { warn "假 su --version 输出异常: $v"; return 1; }
    [ "$p" = "NO_VERSION" ] || { warn "probe 命令输出异常: $p"; return 1; }
    [ "$u" = "0" ] || { warn "root 下 -c 'id -u' 输出异常: $u"; return 1; }
    return 0
}

# ---------------------------------------------------------------------------
# 临时 root 用例（-TempRoot）：设备“有 adb root、没有任何 su 入口”
# ---------------------------------------------------------------------------
# 和 setup 的唯一区别：**不创建** /data/adb/ksu/bin/su 假 su、不做 app-exec 权限微调
# （临时接管是把含 su shim 的 staging bind 到 /system/xbin，普通应用按 PATH 就能执行，
#  不需要穿越 /data/adb）。其余清理逻辑复用。
remove_stale_su_for_temp() {
    if [ ! -e "$FAKE_SU" ]; then
        log "[/temp] $FAKE_SU 不存在（符合临时 root 场景）"
        return 0
    fi
    if head -c 200 "$FAKE_SU" 2>/dev/null | grep -q "$FAKE_MARK"; then
        rm -f "$FAKE_SU" 2>/dev/null && log "[/temp] 已删除遗留测试假 su $FAKE_SU"
    elif head -c 4 "$FAKE_SU" 2>/dev/null | grep -q 'ELF'; then
        die "[/temp] $FAKE_SU 是 ELF 真 su 二进制——本机不是“临时 root/无 su”场景，不能用 -TempRoot"
    else
        cp -f "$FAKE_SU" "$FAKE_BAK" 2>/dev/null
        rm -f "$FAKE_SU" 2>/dev/null
        warn "[/temp] 遗留文本 su 已备份到 $FAKE_BAK 后移除（teardown 会恢复）"
    fi
}

do_setup_temp() {
    is_root || die "需要 root（adb shell id -u == 0）"
    log "== [temp] 清理上一轮残留（不创建假 su、不做 app-exec 权限微调） =="
    stop_root_broker
    if [ -f "$ADB_DIR/unhook.sh" ]; then
        log "[/temp] 调用上一轮的 unhook.sh --purge"
        sh "$ADB_DIR/unhook.sh" --purge >/dev/null 2>&1
    fi
    cleanup_mounts
    reset_pref
    stop_root_broker
    rm -rf "$ADB_DIR" "$WORK_DIR" 2>/dev/null
    for d in "$SERVICE_D" "$POSTFS_D"; do
        for n in $HOOK_NAMES; do rm -f "$d/$n" 2>/dev/null; done
    done
    app_exec_tweak_off        # 若上一轮留下 0711 权限，恢复原值
    remove_stale_su_for_temp
    mkdir -p "$TOOL_DIR" 2>/dev/null; chmod 0755 "$TOOL_DIR" 2>/dev/null

    # ---- 场景自检：/system/xbin 存在且未挂载；设备上没有任何 su 入口 ----
    [ -d /system/xbin ] || die "[/temp] /system/xbin 不存在，无法做 PATH 目录临时接管"
    if awk '$2 == "/system/xbin" { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts; then
        die "[/temp] /system/xbin 仍处于挂载状态（上一轮没还原？先 teardown）"
    fi
    su_left=""
    for t in $SU_TARGETS; do
        [ -e "$t" ] && su_left="$su_left $t"
    done
    if [ -n "$su_left" ]; then
        die "[/temp] 本机仍存在 su 入口:$su_left —— -TempRoot 要求“没有任何 su 入口”"
    fi

    xbin_n=$(ls /system/xbin 2>/dev/null | wc -l | tr -d ' ')
    echo "YLENV_SETUP_OK=1"
    echo "YLENV_TEMP_READY=1"
    echo "YLENV_TEMP_SCENARIO=adb-root-no-su"
    echo "YLENV_XBIN_PRESENT=1"
    echo "YLENV_XBIN_MOUNTED=no"
    echo "YLENV_XBIN_COUNT=$xbin_n"
    echo "YLENV_SU_NONE=1"
    echo "YLENV_FAKE_SU_PRESENT=$([ -e "$FAKE_SU" ] && echo yes || echo no)"
    echo "YLENV_ADB_MODE=$(stat -c '%a' /data/adb 2>/dev/null)"
    echo "YLENV_KSU_MODE=$(stat -c '%a' /data/adb/ksu 2>/dev/null)"
    echo "YLENV_SELINUX=$(getenforce 2>/dev/null)"
    log "[/temp] 场景就绪：/system/xbin 存在且未挂载（$xbin_n 项），无 su 入口"
    return 0
}

# ---------------------------------------------------------------------------
# setup
# ---------------------------------------------------------------------------
do_setup() {
    is_root || die "需要 root（adb shell id -u == 0）"
    log "== 清理上一轮测试残留 =="
    stop_root_broker
    if [ -f "$ADB_DIR/unhook.sh" ]; then
        log "调用上一轮的 unhook.sh --purge"
        sh "$ADB_DIR/unhook.sh" --purge >/dev/null 2>&1
    fi
    cleanup_mounts
    reset_pref
    stop_root_broker
    rm -rf "$ADB_DIR" "$WORK_DIR" 2>/dev/null
    for d in "$SERVICE_D" "$POSTFS_D"; do
        for n in $HOOK_NAMES; do rm -f "$d/$n" 2>/dev/null; done
    done
    rm -f /data/adb/service.d/youlong_su_hook.sh 2>/dev/null
    mkdir -p "$TOOL_DIR" 2>/dev/null; chmod 0755 "$TOOL_DIR" 2>/dev/null

    log "== 写测试假 su =="
    write_fake_su
    selftest_fake_su || die "假 su 自检失败"

    log "== app-exec 权限微调 =="
    app_exec_tweak_on

    # 目录基线快照（便于报告与人工核对）
    echo "YLENV_SETUP_OK=1"
    echo "YLENV_FAKE_SU=$FAKE_SU"
    echo "YLENV_FAKE_SU_SHA=$(sha256sum "$FAKE_SU" 2>/dev/null | awk '{print $1}')"
    echo "YLENV_FAKE_SU_INODE=$(stat -c '%d:%i' "$FAKE_SU" 2>/dev/null)"
    echo "YLENV_ADB_MODE=$(stat -c '%a' /data/adb 2>/dev/null)"
    echo "YLENV_KSU_MODE=$(stat -c '%a' /data/adb/ksu 2>/dev/null)"
    echo "YLENV_SELINUX=$(getenforce 2>/dev/null)"
    echo "YLENV_STELLAR_PID=$(pidof stellar_server 2>/dev/null)"
    echo "YLENV_BROKER_PS=$(pgrep -f 'data/adb/youlong/broker[.]sh' 2>/dev/null | tr -d '\n')"
    log "环境就绪：假 su=$FAKE_SU app_exec_tweak=$APP_EXEC_TWEAK"
    return 0
}

# ---------------------------------------------------------------------------
# teardown
# ---------------------------------------------------------------------------
do_teardown() {
    is_root || die "需要 root（adb shell id -u == 0）"
    log "== 还原：停止 App / 复位开关 =="
    reset_pref
    log "== 还原：停止 root 常驻 broker =="
    stop_root_broker
    log "== 还原：拆 su 入口挂载 =="
    if [ -f "$ADB_DIR/unhook.sh" ]; then
        log "调用 unhook.sh --purge"
        sh "$ADB_DIR/unhook.sh" --purge >/dev/null 2>&1
    fi
    cleanup_mounts
    log "== 还原：清理测试目录与钩子 =="
    rm -rf "$ADB_DIR" "$WORK_DIR" 2>/dev/null
    for d in "$SERVICE_D" "$POSTFS_D"; do
        for n in $HOOK_NAMES; do rm -f "$d/$n" 2>/dev/null; done
    done
    log "== 还原：删除假 su =="
    if [ -e "$FAKE_SU" ] && head -c 200 "$FAKE_SU" 2>/dev/null | grep -q "$FAKE_MARK"; then
        rm -f "$FAKE_SU" 2>/dev/null && log "已删除假 su $FAKE_SU"
    elif [ -e "$FAKE_SU" ]; then
        warn "$FAKE_SU 仍在，但内容不是测试假 su（不删，请人工确认）"
    fi
    if [ -e "$FAKE_BAK" ]; then
        mv -f "$FAKE_BAK" "$FAKE_SU" 2>/dev/null && log "已恢复测试前备份的 $FAKE_SU"
    fi
    log "== 还原：恢复目录权限 =="
    app_exec_tweak_off
    rm -f "$TOOL_DIR/prefs.new" 2>/dev/null

    # 最终核对
    left=""
    for t in $SU_TARGETS; do
        [ -e "$t" ] || continue
        is_our_mount "$t" && left="$left $t"
    done
    [ -n "$left" ] && warn "仍有我们的挂载未拆:$left"
    [ -e "$ADB_DIR" ] && warn "$ADB_DIR 未删净"
    [ -e "$WORK_DIR" ] && warn "$WORK_DIR 未删净"
    [ -f "$SERVICE_D/youlong_su_hook.sh" ] && warn "$SERVICE_D/youlong_su_hook.sh 未删净"
    if [ -e "$FAKE_SU" ] && head -c 200 "$FAKE_SU" 2>/dev/null | grep -q "$FAKE_MARK"; then
        warn "假 su 未删净"
    fi

    # 临时 root 会话的还原核对：/system/xbin 不应再被挂载、不应有 su、临时文件应清空
    xbin_mounted=no
    if awk '$2 == "/system/xbin" { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts; then
        xbin_mounted=yes
        warn "/system/xbin 仍被挂载（临时接管未还原）"
    fi
    xbin_su=no
    if [ -e /system/xbin/su ]; then xbin_su=yes; warn "/system/xbin/su 仍存在（原内容不应包含 su）"; fi
    temp_left=""
    for f in "$ADB_DIR/temp_session" "$ADB_DIR/temp_mounted" "$ADB_DIR/temp_targets" \
             "$ADB_DIR/xbin" "$ADB_DIR/xbin_pristine"; do
        [ -e "$f" ] && temp_left="$temp_left $f"
    done
    [ -n "$temp_left" ] && warn "临时接管残留:$temp_left"

    # 逐项核对：全部干净才算成功
    ok=1
    [ -n "$left" ] && ok=0
    [ -e "$ADB_DIR" ] && ok=0
    [ -e "$WORK_DIR" ] && ok=0
    [ -f "$SERVICE_D/youlong_su_hook.sh" ] && ok=0
    if [ -e "$FAKE_SU" ] && head -c 200 "$FAKE_SU" 2>/dev/null | grep -q "$FAKE_MARK"; then ok=0; fi
    [ "$xbin_mounted" = "yes" ] && ok=0
    [ "$xbin_su" = "yes" ] && ok=0
    [ -n "$temp_left" ] && ok=0
    brokers=$(pgrep -f 'data/adb/youlong/broker[.]sh' 2>/dev/null)
    [ -n "$brokers" ] && { warn "root broker 仍在运行: $brokers"; ok=0; }
    [ "$ok" = "1" ] && echo "YLENV_TEARDOWN_OK=1"
    echo "YLENV_BROKER_PS=${brokers:-none}"
    echo "YLENV_ADB_MODE=$(stat -c '%a' /data/adb 2>/dev/null)"
    echo "YLENV_KSU_MODE=$(stat -c '%a' /data/adb/ksu 2>/dev/null)"
    echo "YLENV_FAKE_SU_PRESENT=$([ -e "$FAKE_SU" ] && echo yes || echo no)"
    echo "YLENV_HOOK_PRESENT=$([ -f "$SERVICE_D/youlong_su_hook.sh" ] && echo yes || echo no)"
    echo "YLENV_LEFT_MOUNTS=${left:-none}"
    echo "YLENV_XBIN_MOUNTED=$xbin_mounted"
    echo "YLENV_XBIN_SU=$xbin_su"
    echo "YLENV_TEMP_LEFT=${temp_left:-none}"
    echo "YLENV_PREF_TEMP=$(grep -o 'name="root_proxy_temp_session" value="[a-z]*"' "$PREFS" 2>/dev/null | head -n 1)"
    echo "YLENV_PREF=$(grep -o 'name="root_proxy_on" value="[a-z]*"' "$PREFS" 2>/dev/null | head -n 1)"
    log "还原完成（ok=$ok）"
    [ "$ok" = "1" ]
}

# ---------------------------------------------------------------------------
# status
# ---------------------------------------------------------------------------
do_status() {
    echo "YLENV_ADB_MODE=$(stat -c '%a' /data/adb 2>/dev/null)"
    echo "YLENV_KSU_MODE=$(stat -c '%a' /data/adb/ksu 2>/dev/null)"
    echo "YLENV_FAKE_SU_PRESENT=$([ -e "$FAKE_SU" ] && echo yes || echo no)"
    echo "YLENV_FAKE_SU_SHA=$(sha256sum "$FAKE_SU" 2>/dev/null | awk '{print $1}')"
    echo "YLENV_ENABLED=$([ -f "$ADB_DIR/enabled" ] && echo yes || echo no)"
    echo "YLENV_STATUS=$(cat "$WORK_DIR/status" 2>/dev/null | tail -n 1)"
    echo "YLENV_HOOK_PRESENT=$([ -f "$SERVICE_D/youlong_su_hook.sh" ] && echo yes || echo no)"
    echo "YLENV_MOUNTED=$(cat "$ADB_DIR/mounted" 2>/dev/null | tr '\n' ' ')"
    echo "YLENV_PREF=$(grep -o 'name="root_proxy_on" value="[a-z]*"' "$PREFS" 2>/dev/null | head -n 1)"
    echo "YLENV_PREF_TEMP=$(grep -o 'name="root_proxy_temp_session" value="[a-z]*"' "$PREFS" 2>/dev/null | head -n 1)"
    echo "YLENV_TEMP_SESSION=$([ -e "$ADB_DIR/temp_session" ] && echo yes || echo no)"
    echo "YLENV_TEMP_MOUNTED=$(cat "$ADB_DIR/temp_mounted" 2>/dev/null | tr '\n' ' ')"
    xbin_mounted=no
    if awk '$2 == "/system/xbin" { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts; then xbin_mounted=yes; fi
    echo "YLENV_XBIN_MOUNTED=$xbin_mounted"
    echo "YLENV_XBIN_SU=$([ -e /system/xbin/su ] && echo yes || echo no)"
    echo "YLENV_MOUNTS=$(awk '$2 ~ /(su|system\/xbin)$/ {print $2}' /proc/mounts | tr '\n' ' ')"
    echo "YLENV_STELLAR_PID=$(pidof stellar_server 2>/dev/null)"
    echo "YLENV_APP_PID=$(pidof "$PKG" 2>/dev/null)"
    echo "YLENV_SELINUX=$(getenforce 2>/dev/null)"
}

case "$MODE" in
    setup) do_setup ;;
    setup-temp) do_setup_temp ;;
    teardown) do_teardown ;;
    reset-pref) reset_pref ;;
    status) do_status ;;
    *) echo "用法: $0 setup|setup-temp|teardown|reset-pref|status [--no-app-exec-tweak]"; exit 64 ;;
esac

#!/system/bin/sh
# ==========================================================================
# 游龙安全护盾 —— root 反代理开机钩子（标记：YLSH2）
# --------------------------------------------------------------------------
# 放在 /data/adb/service.d/（Magisk / KernelSU / APatch 都以 root 执行）。
# 把 shim 以 bind-mount 方式盖到系统所有 su 入口，让任何应用「正常申请 root」
# 都先经过我们的 broker。
#
# 路径约定（2026-11-11 修正，解决「两边路径不是同一个」）：
#   /data/adb/youlong/            0710 root:root —— 防篡改区
#       su.sh                     shim 本体（应用侧用 root 写入）
#       enabled                   开关文件（应用侧用 root 写入/删除）
#       mounted                   本次挂载清单
#   /data/local/tmp/youlong/      应用可读区（0755），供界面显示真实状态
#       status                    active / no-su / failed / disabled
#       health                    健康检查原始结果
#       hook.log                  钩子日志
#
# 为什么不放 post-fs-data.d：那个阶段 zygote 还没起来，`am` 不可用，broker 拉不起来；
# shim 是 fail-closed 的，先挂 shim 而没 broker = 全机 su 立刻失效。
#
# 铁律：任何一步失败都必须回到「原始 su」。宁可不拦，也绝不弄坏设备的 root。
# ==========================================================================

YLDIR=/data/adb/youlong
SHIM=$YLDIR/su.sh
FLAG=$YLDIR/enabled
MOUNTED=$YLDIR/mounted

# KernelSU 的 su_compat 不能在这里关：必须等下面确认开关真的 enabled；
# 否则用户关闭防格机后每次开机仍会把 KSU 的 su 关掉，root 再也回不来。
# 2026-11-18（v1.2 总闸门）：管理器符号链接会被替换成 shim 文件（目标二进制不动）。
# symlinks 记录 path|原始target 用于还原；replaced 记录替换过的路径。
REPLACED=$YLDIR/replaced
SYMLINKS=$YLDIR/symlinks
# 2026-11-18（v1.2 总闸门）：原生 ELF 客户端。存在就优先用它，否则退回 shell shim。
GATE=$YLDIR/ylsu
gate_src() {
    if [ -x "$GATE" ]; then echo "$GATE"; else echo "$SHIM"; fi
}

# 2026-11-19（v1.2 续）：管理器二进制也包装。
# 应用可以绕过 su 路径直接执行 /debug_ramdisk/magisk；把该路径换成闸门 ELF，
# 真身留在 .real（0700）和管理器私有目录（管理器 uid 可执行），
# 应用执行 `magisk su ...` 走审批，管理器自身直通真身。
MANAGER_WRAPPED=$YLDIR/manager_wrapped
wrap_manager_bin() {
    [ -x "$GATE" ] || return 0
    _bp=/debug_ramdisk/magisk
    [ -f "$_bp" ] || return 0
    is_ours_file "$_bp" && return 0
    _real="$_bp.real"
    if [ ! -f "$_real" ]; then
        cp -f "$_bp" "$_real" 2>/dev/null || return 0
        chmod 0700 "$_real" 2>/dev/null
        chown 0:0 "$_real" 2>/dev/null
    fi
    _muid=$(cat /data/local/tmp/youlong/manager_uid 2>/dev/null)
    for _d in /data/data/com.topjohnwu.magisk /data/user/0/com.topjohnwu.magisk; do
        [ -d "$_d" ] || continue
        cp -f "$_real" "$_d/yl_real" 2>/dev/null || continue
        [ -n "$_muid" ] && chown "$_muid:$_muid" "$_d/yl_real" 2>/dev/null
        chmod 0755 "$_d/yl_real" 2>/dev/null
        chcon u:object_r:system_file:s0 "$_d/yl_real" 2>/dev/null \
            || chcon u:object_r:app_data_file:s0 "$_d/yl_real" 2>/dev/null
        echo "$_d/yl_real" > /data/local/tmp/youlong/manager_real
        chmod 0644 /data/local/tmp/youlong/manager_real 2>/dev/null
        break
    done
    cp -f "$GATE" "$_bp" 2>/dev/null || { cp -f "$_real" "$_bp"; return 0; }
    chmod 0755 "$_bp" 2>/dev/null
    chown 0:0 "$_bp" 2>/dev/null
    chcon u:object_r:system_file:s0 "$_bp" 2>/dev/null
    echo "$_bp" >> "$MANAGER_WRAPPED"
    log "已包装管理器二进制 $_bp（真身 $_real；管理器私有副本见 manager_real）"
    return 0
}

restore_manager_bin() {
    [ -f "$MANAGER_WRAPPED" ] || return 0
    _list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$MANAGER_WRAPPED")
    for _p in $_list; do
        [ -n "$_p" ] || continue
        rm -f "$_p" 2>/dev/null
        if [ -f "$_p.real" ]; then
            mv -f "$_p.real" "$_p" 2>/dev/null
            chmod 0755 "$_p" 2>/dev/null
            chown 0:0 "$_p" 2>/dev/null
            chcon u:object_r:appdomain_tmpfs:s0 "$_p" 2>/dev/null
            log "已还原管理器二进制 $_p"
        fi
    done
    _mr=$(cat /data/local/tmp/youlong/manager_real 2>/dev/null)
    [ -n "$_mr" ] && rm -f "$_mr" 2>/dev/null
    rm -f "$MANAGER_WRAPPED" /data/local/tmp/youlong/manager_real 2>/dev/null
    return 0
}
# 2026-11-14（用户要求：临时 root 也要正常用）：
# 临时根没有持久 su 入口，也没有会执行 service.d 的开机管理器。这里在**本次会话**内
# 把一个包含 su shim 的目录 bind-mount 到 PATH 目录（/system/xbin 等），
# 让其他应用的 `su`（PATH 查找 / 硬编码 /system/xbin/su）照常命中我们的审查入口。
TEMP_FLAG=$YLDIR/temp_session
TEMP_TARGETS=$YLDIR/temp_targets
TEMP_MOUNTED=$YLDIR/temp_mounted
TMPSTAGE=$YLDIR/xbin
PRISTINE=$YLDIR/xbin_pristine

STATDIR=/data/local/tmp/youlong
STATUS=$STATDIR/status
RESULT=$STATDIR/health
LOG=$STATDIR/hook.log

QDIR=$STATDIR/q
PKG=com.youlong.hd
# 2026-11-18（AVD + Magisk 实测）：shim 标成 app_data_file，普通应用在
# SELinux Enforcing 下才能执行它（su_exec 在 stock/部分设备上会被
# untrusted_app 直接拒绝）；真正的 root 执行仍由 broker 完成，不靠这个标签。
SU_EXEC_CTX=u:object_r:app_data_file:s0
FALLBACK_CTX=u:object_r:app_data_file:s0

# 只挂真实存在、且被 root 管理器实际提供的 su 路径。
# 2026-11-17（v1.1 3.1 入口全接管）：把临时注入/非常规路径也纳入候选，
# 与 RootProxy.findSuPath() 的候选表保持一致，避免“App 能探测到、hook 却没挂”。
TARGETS="/system/bin/su /system/xbin/su /sbin/su /system/sbin/su /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su /data/adb/magisk/su /data/adb/ap/bin/su /dev/su /dev/ylsu/su /data/local/tmp/su /system/local/bin/su /su/bin/su"
# 设备特定路径：root 侧写入 /data/adb/youlong/coverage_extra（每行一个），
# 由测试/真机核验后补；App 不自动写它，避免把未核验路径贸然挂成 shim。
if [ -f "$YLDIR/coverage_extra" ]; then
    while IFS= read -r _extra; do
        case "$_extra" in ''|'#'*) continue ;; esac
        case "$_extra" in /*/su) TARGETS="$TARGETS $_extra" ;; esac
    done < "$YLDIR/coverage_extra"
fi

mkdir -p "$YLDIR" 2>/dev/null
chmod 0710 "$YLDIR" 2>/dev/null
chown 0:0 "$YLDIR" 2>/dev/null
mkdir -p "$STATDIR" 2>/dev/null
chmod 0755 "$STATDIR" 2>/dev/null

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null
}

set_status() {
    echo "$1" > "$STATUS" 2>/dev/null
    chmod 0644 "$STATUS" 2>/dev/null
}

# 目标路径上挂的到底是不是我们的 shim？
#
# 2026-11-11 实测纠错：bind mount 在 /proc/mounts 第 1 列显示的是**底层块设备**
# （例：/dev/block/sdc3），不是源文件路径。所以「src == $SHIM」永远不成立，
# 会把我们自己的挂载全判成「别人的」，回滚和还原都拆不掉。
# 正确判法是比较 **inode**：挂上去之后，目标路径的 %d:%i 与 shim 完全一致。
is_ours_mount() {
    t="$1"
    [ -n "$t" ] || return 1
    a=$(stat -c '%d:%i' "$t" 2>/dev/null)
    for src in "$GATE" "$SHIM"; do
        b=$(stat -c '%d:%i' "$src" 2>/dev/null)
        if [ -n "$a" ] && [ -n "$b" ] && [ "$a" = "$b" ]; then
            return 0
        fi
    done
    # stat 不可用时的兜底：内容里有 shim 标记（shell shim 是 YLRP3，ELF 是 YLRP4）
    head -c 200 "$t" 2>/dev/null | grep -q 'YLRP' && return 0
    return 1
}

is_mounted() {
    awk -v t="$1" '$2 == t { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts
}

umount_one() {
    t="$1"
    [ -n "$t" ] || return 0
    umount "$t" 2>/dev/null && return 0
    umount -l "$t" 2>/dev/null && return 0
    return 1
}

# 目标路径是不是我们放进去的 shim 文件（链接替换场景，不是挂载）。
is_ours_file() {
    [ -f "$1" ] && grep -q 'YLRP' "$1" 2>/dev/null
}

# 把「指向管理器二进制的符号链接」替换成 shim 文件本身：
#   - 不能 mount --bind 到链接上（内核会解析链接、盖住 magisk/ksud 二进制）；
#   - 这里删链接、原位置放 shim，管理器二进制完全不动；
#   - shim 标成 app_data_file，普通应用在 Enforcing 下也能执行（live 策略不需要）。
# 原链接写进 symlinks，关闭/还原时恢复。
replace_symlink() {
    _p="$1"; _tgt="$2"
    is_ours_file "$_p" && return 0
    grep -qs "^$_p|" "$SYMLINKS" 2>/dev/null || echo "$_p|$_tgt" >> "$SYMLINKS"
    rm -f "$_p" 2>/dev/null || return 1
    if cp -f "$(gate_src)" "$_p" 2>/dev/null; then
        chmod 0755 "$_p" 2>/dev/null
        chown 0:0 "$_p" 2>/dev/null
        if grep -q 'YLRP4' "$_p" 2>/dev/null; then
            chcon u:object_r:system_file:s0 "$_p" 2>/dev/null
        else
            chcon u:object_r:app_data_file:s0 "$_p" 2>/dev/null
        fi
        echo "$_p" >> "$REPLACED"
        log "已替换符号链接入口 $_p -> $_tgt（管理器二进制未动）"
        return 0
    fi
    # 放不进去就把原链接还回去，绝不留半截
    ln -s "$_tgt" "$_p" 2>/dev/null
    return 1
}

# 还原所有被替换的符号链接（关闭 / 卸载时调用）。
restore_replaced() {
    [ -f "$SYMLINKS" ] || return 0
    while IFS='|' read -r _p _tgt; do
        [ -n "$_p" ] || continue
        if is_ours_file "$_p"; then
            rm -f "$_p" 2>/dev/null
            ln -s "$_tgt" "$_p" 2>/dev/null && log "已还原符号链接 $_p -> $_tgt"
        fi
    done < "$SYMLINKS"
    rm -f "$SYMLINKS" "$REPLACED" 2>/dev/null
    return 0
}

# 逆序卸载。只有**真的拆掉**的条目才从清单里删；
# 拆失败的必须留着，否则清单被清空后连重试的依据都没了（实测踩过）。
unhook_all() {
    restore_replaced
    restore_manager_bin
    [ -f "$MOUNTED" ] || return 0
    list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$MOUNTED")
    keep=""
    for t in $list; do
        [ -n "$t" ] || continue
        if is_ours_mount "$t"; then
            if umount_one "$t"; then
                log "已卸载 $t"
            else
                log "卸载失败 $t（保留清单，下次重试）"
                keep="$keep$t
"
            fi
        elif is_mounted "$t"; then
            log "跳过 $t（挂载的不是我们，不拆别人的）"
        fi
    done
    if [ -n "$keep" ]; then
        printf '%s' "$keep" > "$MOUNTED"
    else
        rm -f "$MOUNTED" 2>/dev/null
    fi
    return 0
}

# --------------------------------------------------------------------------
# 健康检查：必须走**和应用完全相同的通道**（文件队列），否则是假阳性。
# 钩子以 root 跑，用 127.0.0.1 TCP 探测一定通；而没有 INTERNET 权限的普通应用
# 连 loopback 都会被 netd 按 uid 拦掉。文件队列不经过网络栈，root 和应用走同一条路。
# --------------------------------------------------------------------------
b64() {
    printf '%s' "$1" | base64 2>/dev/null | tr -d '\n'
}

# 一次健康探测：最多等 <loops> × 50ms（默认 60 次 ≈ 3 秒）。
# 注意：这个参数必须小 —— 外层是**总预算**循环，单次探测过长会把总预算撑爆。
# （2026-11-11 游龙实测：200 次 = 13.27 秒，45 轮外层 = 近 10 分钟才回滚。）
broker_ok() {
    loops=${1:-60}
    mkdir -p "$QDIR" 2>/dev/null
    chmod 1733 "$QDIR" 2>/dev/null

    id="hook$$$(date +%s)$RANDOM"
    tmp="$QDIR/.tmp_hook_$$"
    resp="$QDIR/$id.resp"

    b64 "id -u" > "$tmp" 2>/dev/null || return 1
    mv -f "$tmp" "$QDIR/$id.req" 2>/dev/null || return 1
    chmod 0644 "$QDIR/$id.req" 2>/dev/null

    i=0
    while [ $i -lt "$loops" ]; do
        if [ -f "$resp" ]; then
            reply=$(cat "$resp" 2>/dev/null)
            rm -f "$QDIR/$id.req" 2>/dev/null
            echo "${reply:-EMPTY}" > "$RESULT" 2>/dev/null
            case "$reply" in
                OK\ *)
                    # 2026-11-12 实测纠错：以前只要 broker 回 "OK" 就算健康，
                    # 但 broker 可能回了 OK 而真正的执行失败（su.real 不可用/被 SELinux 拒），
                    # 那种情况下用户拿到的每条命令都是报错。必须真的跑出 uid=0 才算接管成功。
                    #
                    # 2026-11-14（移植修正）：root broker 用 v3 协议——resp 只有 "OK <rc>"，
                    # stdout 在 <id>.out 里；旧 App broker 才是把 base64 输出塞进 resp。
                    # 之前只认旧格式，会把已经正常应答的 root broker 判成 OK_BUT_EXEC_FAIL。
                    outf="$QDIR/$id.out"
                    if [ -f "$outf" ]; then
                        got=$(tr -d ' \t\r\n' < "$outf" 2>/dev/null)
                    else
                        payload=${reply#OK }
                        got=$(printf '%s' "$payload" | base64 -d 2>/dev/null | tr -d ' \t\r\n')
                    fi
                    rm -f "$resp" "$outf" "$QDIR/$id.err" 2>/dev/null
                    if [ "$got" = "0" ]; then
                        return 0
                    fi
                    echo "OK_BUT_EXEC_FAIL:[$got]" > "$RESULT" 2>/dev/null
                    return 1
                    ;;
                *) rm -f "$resp" "$QDIR/$id.out" "$QDIR/$id.err" 2>/dev/null; return 1 ;;
            esac
        fi
        sleep 0.05
        i=$((i + 1))
    done

    rm -f "$QDIR/$id.req" 2>/dev/null
    echo "TIMEOUT" > "$RESULT" 2>/dev/null
    return 1
}

# 兜底诊断：队列不通时看 broker 心跳/进程还在不在（只用于日志，不拿它判成功）
broker_diag() {
    [ -f "$QDIR/.root_hb" ] && echo "hb_yes" || echo "hb_no"
    pidof /system/bin/sh 2>/dev/null | tr ' ' '\n' | while read -r p; do
        tr -d '\000' < "/proc/$p/cmdline" 2>/dev/null | grep -q 'broker\.sh' && echo "pid:$p"
    done
}

# --------------------------------------------------------------------------
# 临时 root 会话接管（2026-11-14，用户要求：临时 root 也要正常用）
# --------------------------------------------------------------------------
# 触发条件：App 在 temp_session 标记存在、且设备没有持久 su 入口时调用本 hook。
# 做法：把 PATH 里一个**已存在**的目录（优先 /system/xbin）bind-mount 成
#       “原内容 + 我们的 su shim”。应用无论按 PATH 找 su 还是硬编码
#       /system/xbin/su，命中的都是 shim → 文件队列 → root broker → 审批/拦截。
# 安全/可逆：
#   · staging 与原内容都放 /data/adb/youlong（root 0700），不写 /system；
#   · 只挂本次会话；重启后临时 root 本身失效，挂载自动消失；
#   · 关闭开关 → unhook 按 temp_mounted 清单精确 umount，原目录原样回来。
# PATH 里可安全替换的候选（**不碰 /system/bin、/vendor/bin** 这类关键大目录）：
#   /system/xbin（老 AOSP，现代设备多为空目录）、/system/sbin、/vendor/xbin。
setup_temp_entry() {
    # $1=1 表示“持久入口不可挂载时的强制降级”：跳过“存在持久 su 就不走临时”的保护，
    # 因为此时持久入口本身已经挂不上（悬空链接/被清理），PATH 查找会自动回退到
    # /system/xbin/su——临时会话仍然是对其他应用有效的审查入口。
    force="${1:-0}"
    [ -f "$TEMP_FLAG" ] || return 1
    # 已经挂好了就直接复用（watchdog 每 120 秒跑一次 hook：不能每次都重拷 6MB，
    # 慢设备上那会把一次健康检查拖到 20 秒以上）。清单丢了也能现场认出来。
    if [ -f "$TEMP_MOUNTED" ]; then
        first=$(head -n 1 "$TEMP_MOUNTED" 2>/dev/null)
        if [ -n "$first" ] && [ -d "$first" ] && is_mounted "$first" \
                && head -c 200 "$first/su" 2>/dev/null | grep -q 'YLRP'; then
            return 0
        fi
    fi
    for d in /system/xbin /system/sbin /vendor/xbin; do
        if [ -d "$d" ] && is_mounted "$d" \
                && head -c 200 "$d/su" 2>/dev/null | grep -q 'YLRP'; then
            echo "$d" > "$TEMP_MOUNTED" 2>/dev/null
            log "临时接管挂载已存在，重建清单: $d"
            return 0
        fi
    done
    # 有持久 su 入口就绝不走临时分支：否则可能把真实 root 管理器的入口挂坏。
    if [ "$force" != "1" ]; then
        for t in $TARGETS; do
            { [ -e "$t" ] || [ -L "$t" ]; } && { log "临时接管跳过：存在持久 su 入口 $t"; return 1; }
        done
    fi
    target=""
    for d in /system/xbin /system/sbin /vendor/xbin; do
        [ -d "$d" ] && { target=$d; break; }
    done
    [ -n "$target" ] || { log "临时接管失败：PATH 里没有可安全接管的目录"; return 1; }

    mkdir -p "$TMPSTAGE" "$PRISTINE" 2>/dev/null
    chown 0:0 "$TMPSTAGE" "$PRISTINE" 2>/dev/null
    chmod 0711 "$TMPSTAGE" "$PRISTINE" 2>/dev/null
    # 第一次备份目标目录原内容，之后每次从备份重建 staging（避免把我们的 su 再复制进去）
    if [ ! -f "$PRISTINE/.saved" ]; then
        cp -a "$target"/. "$PRISTINE"/ 2>/dev/null \
            || cp -r "$target"/. "$PRISTINE"/ 2>/dev/null
        touch "$PRISTINE/.saved" 2>/dev/null
        log "临时接管：已备份 $target 原内容到 $PRISTINE"
    fi
    rm -rf "$TMPSTAGE"/* 2>/dev/null
    cp -a "$PRISTINE"/. "$TMPSTAGE"/ 2>/dev/null \
        || cp -r "$PRISTINE"/. "$TMPSTAGE"/ 2>/dev/null
    cp -f "$(gate_src)" "$TMPSTAGE/su" 2>>"$LOG" || { log "临时接管失败：写 su shim 失败"; return 1; }
    chmod 0755 "$TMPSTAGE/su" 2>/dev/null
    chmod 0711 "$TMPSTAGE" 2>/dev/null
    chown 0:0 "$TMPSTAGE"/* "$TMPSTAGE" 2>/dev/null
    # 应用域要能 exec 这些文件：统一 system_file（stock 策略允许 app 执行系统二进制）
    chcon -R u:object_r:system_file:s0 "$TMPSTAGE" 2>/dev/null \
        || log "临时接管：chcon 失败（SELinux 可能 enforcing，执行可能被拒）"

    echo "$target" > "$TEMP_MOUNTED" 2>/dev/null
    if mount --bind "$TMPSTAGE" "$target" 2>>"$LOG"; then
        log "临时接管 PATH 入口: $target（本次会话有效，重启自动恢复）"
    else
        log "临时接管失败：mount --bind $TMPSTAGE $target"
        rm -f "$TEMP_MOUNTED" 2>/dev/null
        return 1
    fi
    # 额外的非标准 su 路径（临时注入的 su）：直接文件挂载
    if [ -f "$TEMP_TARGETS" ]; then
        while read -r tp; do
            [ -n "$tp" ] || continue
            [ -e "$tp" ] || continue
            if is_ours_mount "$tp"; then continue; fi
            if mount --bind "$(gate_src)" "$tp" 2>>"$LOG"; then
                echo "$tp" >> "$TEMP_MOUNTED"
                log "临时接管额外 su 入口: $tp"
            else
                log "临时接管额外入口失败: $tp"
            fi
        done < "$TEMP_TARGETS"
    fi
    return 0
}

# 拆掉临时会话的挂载（hook 自己回滚/开机禁用时用；正常关闭由 unhook.sh 处理）
teardown_temp() {
    [ -f "$TEMP_MOUNTED" ] || return 0
    list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$TEMP_MOUNTED")
    for t in $list; do
        [ -n "$t" ] || continue
        if grep -qs " $t " /proc/mounts; then
            umount "$t" 2>/dev/null || umount -l "$t" 2>/dev/null \
                && log "已还原临时接管 $t"
        fi
    done
    rm -f "$TEMP_MOUNTED" 2>/dev/null
    return 0
}

start_broker() {
    # 2026-11-14（移植修正）：执行侧优先起 **root 常驻 broker**（/data/adb/youlong/broker_launch.sh）。
    # 为什么不是先起 App：本次真机实测暴露两个硬问题——
    #   ① App broker 在 sticky 队列目录里 rename 不了 root/别的应用的 .req，
    #      而本钩子的健康探测请求属主是 root → App 永远回不了，接管必然 failed；
    #   ② App 进程被杀后 su 入口上只剩一个没人应答的 shim（全机 su 变哑）。
    # root broker 由 root 常驻、自己执行命令，App 只负责弹窗与回执；
    # App 侧 RootProxyService 仍作为兜底入口（见下）。
    BROKER_LAUNCH=$YLDIR/broker_launch.sh
    if [ -x "$BROKER_LAUNCH" ]; then
        # 已有活着的 broker 就不要再起第二个（否则同一请求可能被执行两次）。
        # 只有锁里的 pid 已经不存在、或那个 pid 不是 broker.sh 时，才清锁重起。
        lock=$YLDIR/broker.lock
        alive=0
        if [ -f "$lock/pid" ]; then
            bp=$(cat "$lock/pid" 2>/dev/null)
            case "$bp" in ''|*[!0-9]*) bp="" ;; esac
            if [ -n "$bp" ] && [ -r "/proc/$bp/cmdline" ] \
                    && tr -d '\000' < "/proc/$bp/cmdline" 2>/dev/null | grep -q 'broker\.sh'; then
                alive=1
            fi
        fi
        if [ "$alive" = "1" ]; then
            log "root broker 已在运行 pid=$bp，不重复启动"
        else
            rm -rf "$lock" 2>/dev/null
            # 2026-11-18 MuMu 实测：broker 原来直接挂在 hook 的进程树下（nohup setsid &），
            # stellar_server 重启时可能连带把它带走。这里用子 shell 立刻退出，
            # 让 broker 尽快被 init 收养（双 fork 效果），减少被上一级进程树回收的窗口。
            ( nohup setsid /system/bin/sh "$BROKER_LAUNCH" \
                >>"$YLDIR/broker.log" 2>&1 </dev/null & )
            log "root broker 已拉起 pid=$!"
        fi
        # 同时拉起 App 前台服务：负责弹窗/回执（broker 的 notice 需要有人处理）。
        am start-foreground-service -n "$PKG/.RootProxyService" >/dev/null 2>&1 \
            || am startservice -n "$PKG/.RootProxyService" >/dev/null 2>&1
        return 0
    fi
    # 旧部署（没有 broker_launch.sh）才退回 App broker。
    am start-foreground-service -n "$PKG/.RootProxyService" >/dev/null 2>&1 \
        || am start-foreground-service -n "$PKG/.ProtectService" >/dev/null 2>&1 \
        || am startservice -n "$PKG/.ProtectService" >/dev/null 2>&1 \
        || am startservice -n "$PKG/.ForegroundService" >/dev/null 2>&1 \
        || monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
}

# --------------------------------------------------------------------------
# 主流程
# --------------------------------------------------------------------------

if [ ! -f "$FLAG" ] || [ ! -f "$SHIM" ]; then
    teardown_temp
    unhook_all
    # 2026-11-21（用户反馈「掉root」）：Pro 模块装出来的 /system/bin overlay
    # 不在上面的 mounted 清单里。只拆 hook 自己的挂载，会把“网关还在、broker
    # 已经没了”的状态留到下次开机 —— 那时整机每一次 su 都要等到超时才失败。
    # unhook.sh 里已有模块 overlay 摘除 + KSU su_compat 恢复，这里统一走它。
    if [ -x "$YLDIR/unhook.sh" ]; then
        /system/bin/sh "$YLDIR/unhook.sh" >/dev/null 2>&1
    fi
    set_status disabled
    rm -f "$YLDIR/coverage" 2>/dev/null
    log "未启用或 shim 不存在（FLAG=$FLAG SHIM=$SHIM），已确保无残留挂载"
    exit 0
fi

# App 已卸载 / 数据被清空时，不能把 su 入口继续挂在网关上：
# 没有 App 就没有审批界面，网关会把整机 su 全部 timeout。
if [ -f /data/system/packages.list ] \
    && ! grep -q '^com.youlong.hd ' /data/system/packages.list 2>/dev/null; then
    sh "$YLDIR/unhook.sh" --purge >/dev/null 2>&1
    [ -x /data/adb/ksud ] && /data/adb/ksud feature set su_compat 1 >/dev/null 2>&1
    log "App 已卸载，自动还原 su 入口"
    exit 0
fi

# KernelSU：只有开关真的 enabled 时才关闭 su_compat；关闭状态必须保持原值。
# 先记录原值，unhook/关闭时恢复，避免“关掉防格机反而永远没有 su”。
if [ -x /data/adb/ksud ]; then
    if [ ! -f "$YLDIR/ksu_su_compat" ]; then
        # 2026-11-21：ksud 输出里第一个数字是 feature id（su_compat (0)），
        # 不是值；只取 Value: 这一行，否则会把“原值”记成 0，关闭后 su 永远回不来。
        _v=$(/data/adb/ksud feature get su_compat 2>/dev/null \
            | sed -n 's/^Value: *\([01]\).*/\1/p' | head -n 1)
        case "$_v" in 0|1) echo "$_v" > "$YLDIR/ksu_su_compat" ;; esac
    fi
    /data/adb/ksud feature set su_compat 0 >/dev/null 2>&1
fi

chmod 0755 "$SHIM" 2>/dev/null
chown 0:0 "$SHIM" 2>/dev/null
# 2026-11-18（v1.2 总闸门）：原生 ELF 标成 system_file（实测 untrusted_app 可执行），
# shell shim 标成 app_data_file 作为回退。
if [ -x "$GATE" ]; then
    chmod 0755 "$GATE" 2>/dev/null
    chown 0:0 "$GATE" 2>/dev/null
    chcon u:object_r:system_file:s0 "$GATE" 2>/dev/null \
        || chcon u:object_r:app_data_file:s0 "$GATE" 2>/dev/null
    # 包装 /debug_ramdisk/magisk（存在才做），必须在替换 su 入口前留好真身
    wrap_manager_bin
fi
# 文件标签必须让普通应用的域可执行，否则 bind 上去也会被 SELinux 拒。
chcon "$SU_EXEC_CTX" "$SHIM" 2>/dev/null \
    || chcon "$FALLBACK_CTX" "$SHIM" 2>/dev/null \
    || log "chcon 失败（若执行被拒请查 dmesg 的 avc denied）"

set_status mounting
: > "$MOUNTED"

# 队列目录先建好（1733 = 能写不能列，防同机其它应用读别人的命令/输出）；
# SELinux 标签用 app_data_file，应用域才能写进这个目录（与模块 sepolicy.rule 同一口径）。
# 顺便把陈旧残留清掉：
#   超时没人处理的 .req、broker 的接单标记 .ack、shim 放弃时的 .cancel、
#   孤儿 .resp，以及半成品 .tmp_*。
#   只清 .req/.resp 是不够的——实测每超时一次就多一个 .cancel 永久堆积。
# 运行期的清理由 broker 的 janitor 负责，这里只兜底开机这一下。
mkdir -p "$QDIR" 2>/dev/null
chmod 1733 "$QDIR" 2>/dev/null
chown 0:0 "$QDIR" 2>/dev/null
chcon u:object_r:app_data_file:s0 "$QDIR" 2>/dev/null
find "$QDIR" -maxdepth 1 \( -name '*.req' -o -name '*.resp' -o -name '*.ack' \
    -o -name '*.cancel' -o -name '.tmp_*' \) -mmin +10 -delete 2>/dev/null

# 逐个挂载：su 路径可能在启动早期还没被 root 管理器创建，最多重试 20 秒。
# 2026-11-14（用户实测：临时 root 设备上 /system/bin/su 后来才出现）：
# **临时会话也要先试持久 su 入口**——临时 root 工具/月虹可能在 App 判断“无 su”
# 之后才把 KernelSU 的 su 挂出来，这时它就是真实可接管的入口，必须先挂它，
# 不能再因为 temp 标记跳过（否则最后会误报“没有可接管的 su 入口”）。
i=0
fail_count=0
if [ -f "$TEMP_FLAG" ]; then
    tries=10        # 临时会话给 5 秒：等 su 刚出现的窗口，又不拖慢临时接管
else
    tries=40
fi

# 解析符号链接（最多 5 跳）；目标不存在也返回最终路径（悬空链接）。
resolve_target() {
    cur="$1"
    n=0
    while [ -L "$cur" ] && [ $n -lt 5 ]; do
        nxt=$(readlink "$cur" 2>/dev/null)
        [ -n "$nxt" ] || break
        case "$nxt" in
            /*) cur="$nxt" ;;
            *) cur="$(dirname "$cur")/$nxt" ;;
        esac
        n=$((n + 1))
    done
    printf '%s' "$cur"
}

# 挂一个入口：先按符号链接解析后的真实路径挂（/system/bin/su 常是
# /data/adb/ksu/bin/su 的符号链接），再按原路径兜底。
mount_one() {
    mt="$1"
    # 2026-11-18（AVD + Magisk 实测）：/debug_ramdisk/su -> ./magisk、
    # /data/adb/ksu/bin/su -> ksud 都是**指向管理器二进制的符号链接**。
    # mount --bind 会解析符号链接、直接盖在真实二进制上——Magisk 的 magisk
    # （--sqlite/收权都靠它）和 KSU 的 ksud 会当场被我们的脚本替换掉，
    # 管理器操作全部坏掉。这类入口一律跳过，并在台账里如实记 skipped。
    if [ -L "$mt" ]; then
        _lt=$(readlink -f "$mt" 2>/dev/null)
        _lb=$(basename "$_lt" 2>/dev/null)
        case "$_lb" in
            magisk|magisk32|magisk64|magiskinit|magiskpolicy|ksud|ksud.real|apd|ap|ksu)
                # 2026-11-18（v1.2 总闸门）：不再跳过。符号链接挂载会盖住目标
                # 二进制（magisk/ksud），所以改为「删链接 + 放 shim 文件」；
                # 目标二进制原封不动，管理器自身仍可用。
                _raw=$(readlink "$mt" 2>/dev/null)
                replace_symlink "$mt" "$_raw" && return 0
                log "替换管理器符号链接失败 $mt（继续，不影响其它入口）"
                return 2
                ;;
        esac
    fi
    mrp=$(resolve_target "$mt")
    [ -n "$mrp" ] || mrp="$mt"
    if [ "$mrp" != "$mt" ] && [ -e "$mrp" ]; then
        if mount --bind "$(gate_src)" "$mrp" 2>>"$LOG"; then
            echo "$mt" >> "$MOUNTED"
            log "已接管 $mt（符号链接→$mrp）"
            return 0
        fi
        log "挂载失败 $mt 的真实路径 $mrp（继续）"
    elif [ "$mrp" != "$mt" ] && [ ! -e "$mrp" ]; then
        # 2026-11-14（用户实测：临时 root 工具用完 su 就清理，/system/bin/su
        # 变成悬空符号链接，mount 报 ENOENT，接管必然失败）：
        # 目标文件不在了就在**允许目录**里补一个占位文件再挂 shim，让原符号链接
        # 重新指向我们的审查入口。限制在已知 su 目录族，不往任意路径写。
        case "$mrp" in
            /data/local/tmp/*|/data/adb/ksu/*|/data/adb/magisk/*|/debug_ramdisk/*|/system/sbin/*)
                mkdir -p "${mrp%/*}" 2>/dev/null
                : > "$mrp" 2>/dev/null
                echo "$mrp" >> "$YLDIR/placeholders" 2>/dev/null
                if [ -e "$mrp" ] && mount --bind "$(gate_src)" "$mrp" 2>>"$LOG"; then
                    echo "$mt" >> "$MOUNTED"
                    log "已接管 $mt（悬空链接目标 $mrp，已补占位）"
                    return 0
                fi
                log "挂载失败 $mt 的悬空目标 $mrp（补占位/挂载失败）"
                ;;
            *)
                log "挂载失败 $mt（悬空链接目标 $mrp 不在允许补占位目录）"
                ;;
        esac
    fi
    if [ -e "$mt" ]; then
        if mount --bind "$(gate_src)" "$mt" 2>>"$LOG"; then
            echo "$mt" >> "$MOUNTED"
            log "已接管 $mt"
            return 0
        fi
    fi
    log "挂载失败 $mt（继续，不影响其它入口；realpath=$mrp exists=$([ -e "$mrp" ] && echo yes || echo no) link=$(readlink "$mt" 2>/dev/null)）"
    return 1
}

while [ $i -lt $tries ]; do
    for t in $TARGETS; do
        { [ -e "$t" ] || [ -L "$t" ]; } || continue
        if is_ours_mount "$t"; then
            grep -qsx "$t" "$MOUNTED" || echo "$t" >> "$MOUNTED"
            continue
        fi
        if is_mounted "$t" && ! is_ours_mount "$t"; then
            # Magisk/KernelSU 自己也 bind 过这个路径：我们必须**叠在上面**，
            # 否则拦截根本不存在。umount 时按 inode 只拆我们这一层，下面那层原样还在。
            log "在其它组件的挂载之上叠加接管 $t"
        fi
        mount_one "$t"; _rc=$?
        [ $_rc -eq 2 ] && continue
        [ $_rc -ne 0 ] && fail_count=$((fail_count + 1))
    done
    [ -s "$MOUNTED" ] && break
    i=$((i + 1))
    sleep 0.5
done

if [ ! -s "$MOUNTED" ]; then
    # 再给“su 刚出现但第一次挂载失败”一次机会（例如 KSU 先建符号链接、后建目标）。
    for t in $TARGETS; do
        { [ -e "$t" ] || [ -L "$t" ]; } || continue
        if is_ours_mount "$t"; then
            grep -qsx "$t" "$MOUNTED" || echo "$t" >> "$MOUNTED"
        else
            mount_one "$t" >/dev/null 2>&1 || true
        fi
    done
fi

if [ ! -s "$MOUNTED" ]; then
    # 有真实 su 入口却挂不上：这是“接管失败”，不是“没有 su”，必须分别报告，
    # 否则用户只会看到一句“这台设备可能没有 su”，无从排查。
    persistent_su=""
    for t in $TARGETS; do
        { [ -e "$t" ] || [ -L "$t" ]; } && { persistent_su="$t"; break; }
    done
    if [ -n "$persistent_su" ]; then
        # 2026-11-18（真机：/system/bin/su 悬空/被临时 root 工具清理，mount 报 ENOENT）：
        # 不再直接判失败——降级为临时会话接管。应用按 PATH 找 su 时，/system/bin/su
        # 如果已经消失/悬空（ENOENT），shell 会继续搜索 PATH，最终命中 /system/xbin/su
        # 上我们的 shim；即使悬空链接还在，等工具清理掉也会自动回退。
        log "持久 su 入口 $persistent_su 挂载失败，诊断: $(ls -l "$persistent_su" 2>&1 | head -1) / readlink=$(readlink "$persistent_su" 2>/dev/null)"
        if setup_temp_entry 1; then
            log "已降级为临时会话接管（PATH 回退 /system/xbin/su）；持久入口保持原样未动"
        else
            set_status failed
            log "接管失败：找到 su 入口 $persistent_su 但挂载不上，且临时会话接管也不可用（见上方日志）"
            exit 0
        fi
    else
        # 2026-11-14（用户要求：临时 root 也要正常用）：没有持久 su 入口时，
        # 如果 App 写了 temp_session 标记，就在 PATH 目录上做本次会话的 shim 接管。
        if setup_temp_entry; then
            log "临时 root 会话接管已建立（不写 /system、重启自动恢复）"
        else
            set_status no-su
            log "没有找到可接管的 su 入口（这台设备可能没有 su，或临时接管条件不满足）"
            exit 0
        fi
    fi
fi

# 挂上之后第一件事：确认 broker 活着。活着才继续，死了立刻回滚。
# 这里用**总预算 45 秒**：从 start_broker 开始计时，超时无条件回滚。
# 以前是「外层 45 轮 × 每轮一次 10 秒探测」= 近 10 分钟才回滚，
# 那段窗口里全机 su 会被挂在一个死 shim 上，比不回滚还危险。
start_broker
ok=0
budget_start=$(date +%s)
elapsed() { echo $(( $(date +%s) - budget_start )); }
am_step=0

while :; do
    e=$(elapsed)
    [ "$e" -ge 45 ] && break
    # 单次探测上限 2 秒，保证总预算不会被一次探测吃掉
    if broker_ok 40; then ok=1; break; fi

    e=$(elapsed)
    [ "$e" -ge 45 ] && break
    # 第 5 秒、第 20 秒各再催一次 am（都算在总预算里）
    if [ "$am_step" -eq 0 ] && [ "$e" -ge 5 ]; then
        start_broker; am_step=1; log "第 ${e}s 再催一次 broker"
    elif [ "$am_step" -eq 1 ] && [ "$e" -ge 20 ]; then
        start_broker; am_step=2; log "第 ${e}s 最后再催一次 broker"
    fi
    sleep 1
done
log "健康检查窗口结束，耗时 $(elapsed)s，结果 ok=$ok"

if [ "$ok" -ne 1 ]; then
    log "健康检查失败，broker 诊断: $(broker_diag | tr '\n' ' ')"
    log "健康检查失败，回滚全部挂载（宁可没拦住，也不能让全机 su 失效）"
    teardown_temp
    unhook_all
    set_status failed
    exit 0
fi

# 二次确认：真的从被挂载的路径执行一次，证明「路径 → shim → broker」全通。
probe_path=$(head -n 1 "$MOUNTED" 2>/dev/null)
if [ -z "$probe_path" ] && [ -f "$TEMP_MOUNTED" ]; then
    tgt=$(head -n 1 "$TEMP_MOUNTED" 2>/dev/null)
    [ -d "$tgt" ] && probe_path="$tgt/su"
fi
if [ -n "$probe_path" ]; then
    out=$("$probe_path" -c 'echo YL_PROBE_OK' 2>/dev/null)
    case "$out" in
        *YL_PROBE_OK*) log "路径执行自检通过: $probe_path" ;;
        *) log "路径执行自检未通过: $probe_path 输出=[$out]" ;;
    esac
fi

# 2026-11-18（v1.1 3.1 入口全接管）：把“哪些 su 路径真的被接管、哪些存在但没覆盖”
# 落成一份台账，App 侧如实展示。只读，不改任何挂载。
write_coverage() {
    : > "$YLDIR/coverage" 2>/dev/null
    for t in $TARGETS; do
        { [ -e "$t" ] || [ -L "$t" ]; } || continue
        if is_ours_mount "$t" || is_ours_file "$t"; then
            echo "covered $t" >> "$YLDIR/coverage" 2>/dev/null
        elif [ -L "$t" ]; then
            # 指向管理器二进制的符号链接是**故意跳过**的，不是缺口。
            _lt=$(readlink -f "$t" 2>/dev/null)
            _lb=$(basename "$_lt" 2>/dev/null)
            case "$_lb" in
                magisk|magisk32|magisk64|magiskinit|magiskpolicy|ksud|ksud.real|apd|ap|ksu)
                    echo "skipped $t -> $_lt" >> "$YLDIR/coverage" 2>/dev/null
                    ;;
                *)
                    echo "uncovered $t" >> "$YLDIR/coverage" 2>/dev/null
                    ;;
            esac
        else
            echo "uncovered $t" >> "$YLDIR/coverage" 2>/dev/null
        fi
    done
    if [ -s "$TEMP_MOUNTED" ]; then
        while IFS= read -r _d; do
            [ -n "$_d" ] || continue
            if [ -d "$_d" ] && head -c 200 "$_d/su" 2>/dev/null | grep -q 'YLRP'; then
                echo "covered $_d/su" >> "$YLDIR/coverage" 2>/dev/null
            elif [ -e "$_d" ]; then
                echo "uncovered $_d" >> "$YLDIR/coverage" 2>/dev/null
            fi
        done < "$TEMP_MOUNTED"
    fi
    chmod 0644 "$YLDIR/coverage" 2>/dev/null
}

# 2026-11-22（用户要求“别掉”）：Pro 模块的 keeper 也要活着 —— 它负责 5 秒级把
# broker / App 服务 / 网关拉回来。hook 本身由 App 看门狗每 120 秒跑一次，这里兜底。
if [ -f /data/adb/modules/youlong_gate/keeper.sh ]; then
    _kalive=0
    if command -v pgrep >/dev/null 2>&1; then
        pgrep -f 'youlong_gate/keeper\.sh' >/dev/null 2>&1 && _kalive=1
    else
        ps 2>/dev/null | grep -q '[k]eeper\.sh' && _kalive=1
    fi
    if [ "$_kalive" = "0" ]; then
        ( nohup setsid /system/bin/sh /data/adb/modules/youlong_gate/keeper.sh \
            >> /data/adb/ylgate_boot.log 2>&1 </dev/null & )
        log "已兜底拉起 Pro 模块 keeper"
    fi
fi

if [ -s "$TEMP_MOUNTED" ]; then
    write_coverage
    set_status active-temp
    log "临时接管完成（本次会话有效，重启自动恢复），入口：$(tr '\n' ' ' < "$TEMP_MOUNTED")"
else
    write_coverage
    set_status active
    log "接管完成，已挂载入口：$(tr '\n' ' ' < "$MOUNTED")"
fi
exit 0

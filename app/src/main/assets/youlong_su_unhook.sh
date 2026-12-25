#!/system/bin/sh
# ==========================================================================
# 游龙安全护盾 —— root 反代理「一键还原」（标记：YLUH2）
# --------------------------------------------------------------------------
# 关闭 root 反代理 / 卸载前恢复原状。可被应用用 root 调用一次，
# 也可以临时放 /data/adb/service.d/ 让开机自愈一次。
#
# 只拆**挂载源是我们 shim** 的挂载点：Magisk/KernelSU 自己的 overlay 一概不碰。
# 不写 /system、不动真 su 文件；umount 一拆，原文件自动回来。
# ==========================================================================

YLDIR=/data/adb/youlong
SHIM=$YLDIR/su.sh
FLAG=$YLDIR/enabled
MOUNTED=$YLDIR/mounted
# 2026-11-18（v1.2 总闸门）：被替换成 shim 的符号链接，还原时按记录恢复。
SYMLINKS=$YLDIR/symlinks
REPLACED=$YLDIR/replaced
# 临时 root 会话接管（PATH 目录 bind-mount + 非标准 su 文件挂载）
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

HOOK_DIRS="/data/adb/service.d /data/adb/post-fs-data.d"
HOOK_NAMES="youlong_su_hook.sh youlong_su_hook"

log() {
    echo "$(date '+%m-%d %H:%M:%S') [restore] $*" >> "$LOG" 2>/dev/null
}

is_mounted() {
    awk -v t="$1" '$2 == t { found = 1 } END { exit(found ? 0 : 1) }' /proc/mounts
}

# 目标路径上挂的到底是不是我们的 shim？
# bind mount 在 /proc/mounts 第 1 列是**底层块设备**而不是源文件路径，
# 必须比 inode（%d:%i）；内容标记只作兜底。
is_ours_mount() {
    t="$1"
    [ -n "$t" ] || return 1
    a=$(stat -c '%d:%i' "$t" 2>/dev/null)
    for src in "$YLDIR/ylsu" "$SHIM"; do
        b=$(stat -c '%d:%i' "$src" 2>/dev/null)
        if [ -n "$a" ] && [ -n "$b" ] && [ "$a" = "$b" ]; then
            return 0
        fi
    done
    head -c 200 "$t" 2>/dev/null | grep -q 'YLRP' && return 0
    return 1
}

umount_one() {
    t="$1"
    [ -n "$t" ] || return 0
    umount "$t" 2>/dev/null && return 0
    umount -l "$t" 2>/dev/null && return 0
    return 1
}

# ⓪.0 还原被包装的管理器二进制（v1.2：/debug_ramdisk/magisk 换成闸门 ELF）
MW=$YLDIR/manager_wrapped
if [ -f "$MW" ]; then
    _list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$MW")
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
    rm -f "$MW" /data/local/tmp/youlong/manager_real 2>/dev/null
fi

# ⓪ 还原被替换成 shim 的符号链接（v1.2 总闸门：/debug_ramdisk/su 等）
if [ -f "$SYMLINKS" ]; then    while IFS='|' read -r _p _tgt; do
        [ -n "$_p" ] || continue
        if [ -f "$_p" ] && grep -q 'YLRP' "$_p" 2>/dev/null; then
            rm -f "$_p" 2>/dev/null
            ln -s "$_tgt" "$_p" 2>/dev/null && log "已还原符号链接 $_p -> $_tgt"
        fi
    done < "$SYMLINKS"
    rm -f "$SYMLINKS" "$REPLACED" 2>/dev/null
fi

# ① 逆序卸载（后挂的先拆，和挂载顺序严格对称）
#    只有真正拆掉的才从清单里删；拆失败的保留，下次还能重试。
keep=""
if [ -f "$MOUNTED" ]; then
    list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$MOUNTED")
    for t in $list; do
        [ -n "$t" ] || continue
        if is_ours_mount "$t"; then
            if umount_one "$t"; then
                log "已还原 $t"
            else
                log "还原失败 $t（有进程正在执行，保留清单等下次/重启）"
                keep="$keep$t
"
            fi
        elif is_mounted "$t"; then
            log "跳过 $t（挂载的不是我们，不动别人的）"
        fi
    done
fi

# ①.5 临时 root 会话接管：按 temp_mounted 清单精确还原（目录挂载不能按 inode 判 ours）
if [ -f "$TEMP_MOUNTED" ]; then
    list=$(awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$TEMP_MOUNTED")
    for t in $list; do
        [ -n "$t" ] || continue
        if is_mounted "$t"; then
            if umount_one "$t"; then
                log "已还原临时接管 $t"
            else
                log "还原临时接管失败 $t（保留清单等下次/重启）"
            fi
        fi
    done
    rm -f "$TEMP_MOUNTED" 2>/dev/null
fi
# 清单丢了也兜底扫 PATH 候选：只有当目标目录里确实挂着我们的 shim 才拆
for d in /system/xbin /system/sbin /vendor/xbin; do
    [ -d "$d" ] || continue
    if is_mounted "$d" && head -c 200 "$d/su" 2>/dev/null | grep -q 'YLRP'; then
        umount_one "$d" && log "兜底还原临时接管 $d"
    fi
done
rm -rf "$TMPSTAGE" "$PRISTINE" 2>/dev/null

# ①.6 清掉 hook 为“悬空 su 符号链接”补的占位文件（不动真实文件；挂载已在上一步拆掉）
if [ -f "$YLDIR/placeholders" ]; then
    while read -r ph; do
        [ -n "$ph" ] || continue
        case "$ph" in
            /data/local/tmp/*|/data/adb/ksu/*|/data/adb/magisk/*|/debug_ramdisk/*|/system/sbin/*)
                rm -f "$ph" 2>/dev/null && log "已清理占位文件 $ph"
                ;;
        esac
    done < "$YLDIR/placeholders"
    rm -f "$YLDIR/placeholders" 2>/dev/null
fi

# ①.7 Pro 模块（youlong_gate）清理 —— 2026-11-21（用户反馈「掉root」）
# --------------------------------------------------------------------------
# Pro/临时 root 模式会装一个独立 Magisk/KSU 模块，由它的 post-fs-data 把
# /system/bin 挂成 overlay，把 /system/bin/su 换成 ylsu 网关。
# 这个 overlay **不在 hook 的 mounted 清单里**，所以以前“关闭/卸载”后它会被留下：
# 网关还在、broker 已经没了 → 整机每一次 su 都等到超时，用户就是“root 没了”。
# 这里按 upperdir 精确认出这个 overlay 再摘掉，并删模块、恢复 KSU su_compat。
ylgate_teardown() {
    _mod=/data/adb/modules/youlong_gate
    _upd=/data/adb/modules_update/youlong_gate
    if grep -qs 'upperdir=/dev/ylgate_upper' /proc/mounts 2>/dev/null; then
        umount /system/bin 2>/dev/null || umount -l /system/bin 2>/dev/null
        log "已摘掉 Pro 模块的 /system/bin overlay"
    fi
    if [ -d "$_mod" ] || [ -d "$_upd" ]; then
        rm -rf "$_mod" "$_upd" 2>/dev/null
        log "已删除 Pro 网关模块 youlong_gate"
    fi
    rm -rf /dev/ylgate_upper /dev/ylgate_work 2>/dev/null
}
ylgate_teardown

# ② 清单丢了也扫一遍常见入口，仍然只拆 ours
for t in /system/bin/su /system/xbin/su /sbin/su /system/sbin/su \
         /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su \
         /data/adb/magisk/su /data/adb/ap/bin/su; do
    if is_ours_mount "$t"; then
        if umount_one "$t"; then
            log "兜底还原 $t"
        else
            log "兜底还原失败 $t（保留清单）"
            echo "$t" >> /tmp/.yl_keep_$$ 2>/dev/null || true
        fi
    fi
done

# 兜底扫描中拆失败的条目也要留进清单，别丢
if [ -f /tmp/.yl_keep_$$ ]; then
    while read -r t; do
        [ -n "$t" ] || continue
        case "$keep" in *"$t"*) ;; *) keep="$keep$t
";; esac
    done < /tmp/.yl_keep_$$
    rm -f /tmp/.yl_keep_$$ 2>/dev/null
fi

if [ -n "$keep" ]; then
    printf '%s' "$keep" > "$MOUNTED" 2>/dev/null
else
    rm -f "$MOUNTED" 2>/dev/null
fi

# ②.5 停掉 root 常驻 broker（2026-11-14：App 自部署的 broker）。
# 只拆挂载不停 broker 的话，关闭后它还在跑、还占着单实例锁；再次开启时
# hook 的 rm -rf lock 也可能和它竞争。这里按锁里的 pid + cmdline 双重确认后杀掉。
if [ -d "$YLDIR/broker.lock" ]; then
    bp=$(cat "$YLDIR/broker.lock/pid" 2>/dev/null)
    case "$bp" in ''|*[!0-9]*) bp="" ;; esac
    if [ -n "$bp" ] && tr -d '\000' < "/proc/$bp/cmdline" 2>/dev/null | grep -q 'broker\.sh'; then
        kill "$bp" 2>/dev/null
        sleep 0.3
        kill -9 "$bp" 2>/dev/null
        log "已停止 root broker pid=$bp"
    fi
    rm -rf "$YLDIR/broker.lock" 2>/dev/null
fi
# 锁丢了也兜底扫一遍 cmdline（只杀我们目录下那个 broker.sh）
for p in $(pgrep -f '/data/adb/youlong/broker\.sh' 2>/dev/null); do
    kill -9 "$p" 2>/dev/null && log "兜底停止 broker pid=$p"
done

# ③ 恢复 KernelSU su 兼容（启用时记录的原值；没有记录按默认 1）。
# 不恢复的话，KSU 用户关掉防格机后本会话会完全没有 su。
if [ -x /data/adb/ksud ]; then
    _v=$(cat "$YLDIR/ksu_su_compat" 2>/dev/null)
    case "$_v" in 0|1) ;; *) _v=1 ;; esac
    /data/adb/ksud feature set su_compat "$_v" >/dev/null 2>&1
    log "已恢复 KernelSU su_compat=$_v"
fi
# 原值文件留给 RootProxy.disable 的 Pro 模块清理脚本读取并删除；
# 这里提前删会让清理脚本误以为原值是默认 1。

# ④ 清开关与状态
rm -f "$FLAG" 2>/dev/null
rm -f "$TEMP_FLAG" "$TEMP_TARGETS" 2>/dev/null
rm -f "$YLDIR/coverage" 2>/dev/null
echo "disabled" > "$STATUS" 2>/dev/null
chmod 0644 "$STATUS" 2>/dev/null
rm -f "$RESULT" 2>/dev/null
# 2026-11-14：清掉 root broker 的能力/心跳文件。不清的话关闭后 40 秒内
# App 的 rootBrokerMode() 仍会认为“模块 broker 在跑”，界面会误报“接管不完整”。
rm -f "$QDIR/.root_hb" "$QDIR/.cap.root" 2>/dev/null
# 队列里残留的请求无人应答，直接清掉（避免下次开机 broker 收到一堆旧命令）
if [ -d "$QDIR" ]; then
    rm -f "$QDIR"/*.req "$QDIR"/*.resp "$QDIR"/*.ack "$QDIR"/*.cancel \
          "$QDIR"/.tmp_* 2>/dev/null
fi

# ④ --purge：彻底拔掉钩子（卸载应用前用）
if [ "$1" = "--purge" ]; then
    for d in $HOOK_DIRS; do
        for n in $HOOK_NAMES; do
            [ -f "$d/$n" ] && rm -f "$d/$n" 2>/dev/null && log "已删除钩子 $d/$n"
        done
    done
fi

# ⑤ 验证：已知入口 + 清单里保留下来的条目，都不该再由我们挂着
left=""
for t in /system/bin/su /system/xbin/su /sbin/su /system/sbin/su \
         /vendor/bin/su /debug_ramdisk/su /data/adb/ksu/bin/su \
         /data/adb/magisk/su /data/adb/ap/bin/su; do
    is_ours_mount "$t" && left="$left $t"
done
if [ -f "$MOUNTED" ]; then
    while read -r t; do
        [ -n "$t" ] || continue
        case "$left" in *"$t"*) ;; *) left="$left $t" ;; esac
    done < "$MOUNTED"
fi

if [ -n "$left" ]; then
    log "仍有挂载未拆：$left（清单已保留，可再跑一次；重启也一定会恢复）"
    echo "已还原大部分，仍有残留：$left"
    echo "（清单已保留，可以再跑一次本脚本；重启也一定会恢复）"
    exit 1
fi

log "已全部还原"
echo "已还原：系统 su 入口全部恢复原样"
exit 0

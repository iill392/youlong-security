#!/system/bin/sh
# ==========================================================================
# 游龙安全护盾 —— 日常模式【预卸载】脚本
# --------------------------------------------------------------------------
# 作用：在批量 pm uninstall 之前，解除设备上第三方应用的「设备管理员」身份。
#       持有 DeviceAdmin 的应用无法被 pm uninstall 卸载（系统会拒绝），
#       必须先 dpm remove-active-admin 摘掉它的管理员身份。
#
# 用法：sh uninstall_helpers.sh <目标包名列表，空格分隔>
#       （目标包名列表用于日志展示；本脚本只处理设备管理员）
#
# 设计要点（都是为了避免「卡住」）：
#   1. 每一步都套 timeout，单条命令最多 15 秒；超时后**继续往下走**，
#      绝不因为某条命令阻塞而把整个卸载流程挂死。
#   2. list-owners 超时/失败时，退化为解析 dumpsys device_policy；两者都拿不到
#      才放弃，不能因为一条命令失败就误判“没有管理员”。
#   3. 明确跳过本应用自身（com.youlong.hd）：绝不解除护盾自己的设备管理员。
#      同时只处理用户本次选中的目标应用，不误伤未选中的应用。
#   4. 不用 grep -oP：Android 的 toybox grep 不支持 -P / PCRE（设备实测
#      报 "grep: Unknown option 'P'"），所以提取改用 awk。
#   5. 总时长有条件上限（循环内检查 NOW >= DEADLINE 就 break），
#      最坏情况约 15s(list) + 遍历清理，Java 侧另有 runCommand 的硬超时与
#      destroyForcibly 兜底。
# ==========================================================================

TARGETS="$*"
if [ -z "$TARGETS" ]; then
    TARGETS="(未指定目标应用)"
fi

echo '=== 正在获取设备管理员列表 ==='

# 提取 ComponentInfo{包/类} 里的内容；天然排除 "Active admin:" 等标题行
AWK_EXTRACT='{ if (match($0, /ComponentInfo\{[^,}]*/)) { s=substr($0, RSTART+14, RLENGTH-14); print s } }'

# ---- 第 1 步：拿设备管理员列表（只跑一次 dumpsys，最多 4 秒）--------------
# 2026-12-02（用户反馈：卸载要等半分钟）：旧实现先 `timeout 15 dpm list-owners`，
# 失败再 `timeout 15 dumpsys device_policy`，某些 ROM 上 list-owners 直接卡满
# 15 秒，合计 30 秒，卸载还没开始。现在只跑 dumpsys，4 秒拿不到就按“没有管理员”
# 继续，绝不把卸载流程拖住。
ADMINS=$(timeout 4 dumpsys device_policy 2>/dev/null | awk "$AWK_EXTRACT" | sort -u)
LIST_OK=1

# ---- 第 2 步：解除第三方应用的设备管理员 --------------------------------
# 2026-11-30（用户反馈）：这里以前会先无条件执行
#     dpm remove-active-admin com.youlong.hd/.DeviceAdminReceiver
# 结果日常/Super 模式卸载可疑应用时，把护盾自身的设备管理员也摘掉了。
# 现在明确保留自身管理员，只处理第三方应用；遍历时也会跳过 com.youlong.hd。
if [ -z "$ADMINS" ]; then
    echo '未发现其他设备管理员。'
    echo '批量操作完成。'
    exit 0
fi

echo '发现以下管理员:'
echo "$ADMINS"
echo ''
echo '=== 开始批量移除 ==='
echo '目标（即将卸载）:'
echo "$TARGETS"
echo ''

# 总时长的兜底上限（秒）。超出就停止继续清理，避免无限拖。
DEADLINE=$(( $(date +%s 2>/dev/null || echo 0) + 20 ))

for admin in $ADMINS; do
    # 超时兜底
    NOW=$(date +%s 2>/dev/null || echo 0)
    if [ "$NOW" -ge "$DEADLINE" ]; then
        echo '（已到时间上限，停止继续移除管理员；未处理的将在下次执行）'
        break
    fi

    # 跳过本应用自身：护盾自己的设备管理员必须保留，绝不能在这里误伤
    case "$admin" in
        com.youlong.hd*)
            echo "跳过（本应用自身，保留管理员）: $admin"
            echo '---'
            continue ;;
    esac

    # 只处理本次用户选中的应用；未指定的旧调用才处理全部（保持兼容）
    pkg=${admin%%/*}
    if [ "$TARGETS" != "(未指定目标应用)" ]; then
        case " $TARGETS " in
            *" $pkg "*) ;;
            *) echo "跳过（未选中）: $admin"; echo '---'; continue ;;
        esac
    fi

    # 组件名必须含 '/'，否则不拿它去 remove-active-admin
    case "$admin" in
        */*) ;;
        *) echo "跳过（非组件名）: $admin"; echo '---'; continue ;;
    esac

    echo "尝试移除: $admin"
    # 先 disable-user：部分 ROM 上应用被停用后，dpm remove 才允许成功；
    # 即使 remove 失败，停用也能让后续 pm uninstall 不再被管理员阻止。
    pm disable-user --user 0 "$pkg" >/dev/null 2>&1
    if command -v timeout >/dev/null 2>&1; then
        OUT=$(timeout 8 dpm remove-active-admin "$admin" 2>&1)
    else
        OUT=$(dpm remove-active-admin "$admin" 2>&1)
    fi
    RC=$?
    if [ $RC -eq 0 ]; then
        echo "✓ 成功移除: $admin"
    elif [ $RC -eq 124 ]; then
        echo "✗ 移除超时（已跳过）: $admin"
    else
        # dpm 失败时会打印整段 Java 堆栈。只取第一行有效信息，
        # 否则用户可见的日志区会被几十行 at com.android.server... 灌满。
        echo "✗ 移除失败: $admin"
        echo "   原因: $(echo "$OUT" | head -n 1)"
    fi
    echo '---'
done

echo '批量操作完成。'
exit 0

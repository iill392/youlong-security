// 业务逻辑
package com.youlong.hd.warden;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import roro.stellar.server.service.process.policy.ScriptFacts;
























public final class OpClassifier {

    private OpClassifier() {
    }

    
    private static final Set<String> READONLY = new HashSet<>(Arrays.asList(
            "id", "ls", "cat", "getprop", "getenforce", "getenforcing",
            "ps", "pidof", "pgrep", "df", "du", "stat", "wc", "head", "tail",
            "uptime", "uname", "echo", "free", "which", "pwd", "whoami",
            "md5sum", "sha256sum", "cmp", "diff", "sort", "uniq", "cut", "tr",
            "grep", "true", "false", "sleep", "printenv", "readlink", "realpath",
            "basename", "dirname", "hostname", "getevent", "logcat"
    ));

    
    private static final String[] PROTECTED_PREFIX = {
            "/system", "/vendor", "/product", "/odm", "/data/adb",
            "/data/local/tmp/youlong", "/data/adb/youlong",
            "/data/data/com.youlong.hd", "/data/local/tmp/yl_sandbox"
    };

    
    private static final String SELF_PKG = "com.youlong.hd";
    private static final String[] SELF_DIRS = {
            "/data/adb/youlong", "/data/local/tmp/youlong", "/data/adb/shield",
            "/data/local/tmp/youlong_fake"
    };

    





    private static final String[] SENSITIVE_READ = {
            "/data/data", "/data/adb", "/data/misc", "/data/system",
            "/proc/1", "/proc/self/root/data", "/data/user",
            
            
            "/dev/mem", "/dev/kmem", "/dev/port", "/proc/kcore"
    };

    
    
    

    public static WardenOp classify(String command) {
        return classify(command, null);
    }

    



    public static WardenOp classify(String command, ScriptFacts facts) {
        List<String> extra = new ArrayList<>();
        WardenOp.Risk factRisk = WardenOp.Risk.LOW;
        if (facts != null) {
            try {
                for (String s : facts.getSignals()) {
                    if (s != null && !s.trim().isEmpty() && extra.size() < 4) {
                        extra.add(s.trim());
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                int score = facts.getScore();
                factRisk = score >= 60 ? WardenOp.Risk.EXTREME
                        : score >= 40 ? WardenOp.Risk.HIGH
                        : score > 0 ? WardenOp.Risk.MEDIUM : WardenOp.Risk.LOW;
                if (facts.getPolicyTamper()) {
                    factRisk = WardenOp.Risk.EXTREME;
                    if (!extra.contains("篡改防护策略")) extra.add("篡改防护策略");
                }
            } catch (Throwable ignored) {
            }
        }
        WardenOp worst = null;
        for (String seg : splitSegments(command)) {
            WardenOp op = classifySegment(seg, 0);
            worst = worse(worst, op);
        }
        if (worst == null) {
            worst = new WardenOp("UNKNOWN", WardenOp.Kind.ASK, WardenOp.Risk.MEDIUM,
                    "执行未知命令", "", "未知操作，可能产生副作用",
                    "不可确定", extra);
        }
        if (factRisk.level > worst.risk.level && !worst.isDirectDeny()) {
            List<String> sig = new ArrayList<>(worst.signals);
            for (String s : extra) if (!sig.contains(s)) sig.add(s);
            worst = new WardenOp(worst.code, worst.kind, factRisk, worst.action,
                    worst.target, worst.impact, worst.reversible, sig);
        } else if (!extra.isEmpty()) {
            List<String> sig = new ArrayList<>(worst.signals);
            for (String s : extra) if (!sig.contains(s)) sig.add(s);
            worst = new WardenOp(worst.code, worst.kind, worst.risk, worst.action,
                    worst.target, worst.impact, worst.reversible, sig);
        }
        return worst;
    }

    
    private static WardenOp worse(WardenOp a, WardenOp b) {
        if (a == null) return b;
        if (b == null) return a;
        return score(b) > score(a) ? b : a;
    }

    private static int score(WardenOp op) {
        int base = op.isDirectDeny() ? 100 : 0;
        return base + op.risk.level;
    }

    
    
    

    private static WardenOp classifySegment(String seg, int depth) {
        if (depth > 3 || seg == null) return null;
        String s = seg.trim();
        if (s.isEmpty()) return null;
        
        if (s.startsWith("#")) return null;
        
        List<String> tk = tokens(s);
        int i = 0;
        while (i < tk.size()) {
            String t = base(tk.get(i));
            if (t.equals("busybox") || t.equals("toybox")) {
                i++;
                continue;
            }
            if (t.equals("nohup") || t.equals("setsid") || t.equals("time")) {
                i++;
                continue;
            }
            if (t.equals("timeout")) {
                i += 2;   
                continue;
            }
            if (t.equals("env")) {
                i++;
                while (i < tk.size() && tk.get(i).contains("=")) i++;
                continue;
            }
            if (tk.get(i).matches("^[A-Za-z_][A-Za-z0-9_]*=.*")) {
                i++;
                continue;
            }
            break;
        }
        if (i >= tk.size()) return null;
        List<String> cmd = tk.subList(i, tk.size());
        String name = base(cmd.get(0)).toLowerCase(Locale.ROOT);
        List<String> args = cmd.subList(1, cmd.size());

        
        if (name.equals("su")) {
            String inner = argAfter(args, "-c", "--command");
            if (inner != null) {
                WardenOp op = classify(inner, null);
                if (op != null && !op.isDirectDeny()) {
                    return withSignal(op, "通过 su -c 嵌套执行");
                }
                return op;
            }
            return ask("SU_NESTED", WardenOp.Risk.HIGH, "在本命令里再次调用 su 提权",
                    "", "绕过上层审批直接提权", "不可确定");
        }
        if (name.equals("sh") || name.equals("bash") || name.equals("ash")
                || name.equals("dash") || name.equals("mksh")) {
            String inner = argAfter(args, "-c", "--command");
            if (inner != null) {
                return classify(inner, null);
            }
            String script = firstPathLike(args);
            if (script != null) {
                return ask("SCRIPT_RUN", WardenOp.Risk.HIGH, "以 root 执行脚本 " + script,
                        script, "脚本里的任意命令都会以 root 生效",
                        "取决于脚本内容；执行后不可自动撤销");
            }
            return ask("SCRIPT_STDIN", WardenOp.Risk.HIGH, "把标准输入当脚本以 root 执行",
                    "", "调用方提供的内容会以 root 生效", "不可自动撤销");
        }
        
        if (name.equals(".") || name.equals("source")) {
            String script = firstPathLike(args);
            if (script != null) {
                return ask("SCRIPT_SOURCE", WardenOp.Risk.HIGH, "在当前 shell 里加载脚本 " + script,
                        script, "脚本里的任意命令都会以 root 生效", "不可自动撤销");
            }
        }

        
        
        
        
        if (name.equals("dd")) {
            for (String a : args) {
                if (a.startsWith("of=")) {
                    String of = a.substring(3);
                    if (of.startsWith("/dev/block") || of.equals("/dev/mem")
                            || of.equals("/dev/kmem") || of.equals("/dev/port")) {
                        return deny("BLOCK_DEVICE_WRITE", WardenOp.Risk.EXTREME,
                                "直接写块设备/物理内存（格机级）", of,
                                "会破坏分区/内核数据，设备可能无法开机",
                                "不可恢复（数据区被覆盖）");
                    }
                }
            }
            return ask("DD_COPY", WardenOp.Risk.MEDIUM, "用 dd 复制/读数据",
                    firstPathLike(args), "可能读取或写入大量数据", "不可确定");
        }
        if (name.startsWith("mkfs") || name.equals("mke2fs") || name.equals("fdisk")
                || name.equals("parted") || name.equals("sgdisk") || name.equals("wipe")
                || name.equals("flash") || name.equals("erase")) {
            return deny("FORMAT_DISK", WardenOp.Risk.EXTREME,
                    "格式化/改写磁盘或分区", firstPathLike(args),
                    "目标分区的数据会被清空，设备可能无法启动",
                    "不可恢复");
        }
        if (name.equals("recovery")) {
            boolean wipe = false;
            for (String a : args) {
                String l = a.toLowerCase(Locale.ROOT);
                if (l.contains("wipe") || l.contains("erase") || l.contains("format")) wipe = true;
            }
            if (wipe) {
                return deny("RECOVERY_WIPE", WardenOp.Risk.EXTREME,
                        "触发 recovery 擦除/格式化", "", "整机数据被清空",
                        "不可恢复");
            }
            return ask("RECOVERY", WardenOp.Risk.HIGH, "调用 recovery", "",
                    "可能进入恢复模式或执行擦除", "视参数而定");
        }
        
        if (name.equals("rm")) {
            boolean recursive = false;
            for (String a : args) {
                if (a.startsWith("-") && (a.contains("r") || a.contains("R"))) recursive = true;
            }
            String target = firstPathLike(args);
            if (recursive && isWholeRoot(target)) {
                return deny("WIPE_DATA", WardenOp.Risk.EXTREME,
                        "递归删除整块数据区", target,
                        "会删除 /data 或系统分区内容，设备可能无法使用",
                        "不可恢复");
            }
            if (target != null && isSelfPath(target)) {
                return deny("SHIELD_SELF", WardenOp.Risk.EXTREME,
                        "删除护盾自身的文件", target,
                        "护盾会失去拦截能力（root 入口可能残留我们的壳）",
                        "需要重新安装/重开开关恢复");
            }
            if (target != null && isProtectedPath(target)) {
                return ask("SYSTEM_WRITE", WardenOp.Risk.HIGH, "删除系统/防篡改路径 " + target,
                        target, "系统文件被删可能导致设备异常",
                        "需重刷系统或备份恢复");
            }
            if (target != null && (target.equals("/sdcard") || target.equals("/storage")
                    || target.startsWith("/sdcard/") || target.startsWith("/storage/"))) {
                return ask("USER_DATA_DELETE", WardenOp.Risk.HIGH, "删除用户存储里的文件",
                        target, "文件不可恢复", "不可恢复（建议先备份）");
            }
            return ask("FILE_DELETE", WardenOp.Risk.MEDIUM, "删除文件", target,
                    "被删的文件不可恢复", "不可恢复");
        }
        
        if (name.equals("insmod") || name.equals("rmmod") || name.equals("modprobe")
                || name.equals("kexec")) {
            return deny("KERNEL_MODULE", WardenOp.Risk.EXTREME,
                    "加载/卸载内核模块或切换内核", firstPathLike(args),
                    "可绕过所有用户态防护，可能导致内核崩溃",
                    "不可自动恢复");
        }
        if (name.equals("setenforce")) {
            return deny("SELINUX", WardenOp.Risk.EXTREME,
                    "修改 SELinux 强制状态", firstPathLike(args),
                    "关闭 SELinux 会让所有防护降级", "可改回，但期间已失守");
        }
        if (name.equals("reboot") || name.equals("shutdown") || name.equals("poweroff")) {
            return ask("POWER", WardenOp.Risk.HIGH, "重启/关机设备", "",
                    "设备会重启或关机，正在进行的操作会中断", "可恢复（重新开机）");
        }
        
        if (redirectTargets(args).contains("/dev/mem")
                || redirectTargets(args).contains("/dev/kmem")
                || redirectTargets(args).contains("/proc/kcore")) {
            return deny("DEVICE_MEM", WardenOp.Risk.EXTREME,
                    "写物理内存/内核内存设备", "", "可直接控制内核，等同 rootkit",
                    "不可恢复");
        }
        for (String a : args) {
            if (a.contains("/sys/fs/selinux")) {
                return deny("SELINUX", WardenOp.Risk.EXTREME,
                        "写 SELinux 策略节点", a, "等于关掉系统的强制访问控制",
                        "可恢复（重载策略）");
            }
        }
        
        if (s.contains(SELF_PKG) || hasSelfDir(args)) {
            String[] verbs = {"uninstall", "disable", "clear", "force-stop", "kill",
                    "chmod", "chown", "rm", "mv", "cp", "ln", ">", "truncate"};
            for (String v : verbs) {
                if (containsWord(s, v)) {
                    return deny("SHIELD_SELF", WardenOp.Risk.EXTREME,
                            "改动护盾自身的安装/进程/文件", SELF_PKG,
                            "护盾会被卸载、停用或失去拦截能力",
                            "需要重新安装/重开开关恢复");
                }
            }
        }

        
        
        
        if (name.equals("pm")) {
            String sub = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
            String target = targetPackage(args);
            switch (sub) {
                case "uninstall":
                case "uninstall-system-updates":
                    return ask("PM_UNINSTALL", WardenOp.Risk.HIGH,
                            "卸载应用" + (target.isEmpty() ? "" : " " + target), target,
                            "应用会被卸载；系统应用可能无法恢复",
                            "系统应用不可恢复；普通应用需重装");
                case "clear":
                    return ask("PM_CLEAR", WardenOp.Risk.HIGH,
                            "清除应用数据" + (target.isEmpty() ? "" : " " + target), target,
                            "该应用的全部数据（登录、设置、文件）会被删除",
                            "不可恢复（建议先备份）");
                case "disable":
                case "disable-user":
                    return ask("PM_DISABLE", WardenOp.Risk.HIGH,
                            "冻结/禁用应用" + (target.isEmpty() ? "" : " " + target), target,
                            "被冻结的应用将无法运行，直到你手动恢复",
                            "可恢复（app 内一键解冻 / pm enable）");
                case "suspend":
                    return ask("PM_SUSPEND", WardenOp.Risk.HIGH,
                            "挂起应用" + (target.isEmpty() ? "" : " " + target), target,
                            "应用会被临时挂起，通知/后台失效",
                            "可恢复（pm unsuspend）");
                case "hide":
                    return ask("PM_HIDE", WardenOp.Risk.HIGH,
                            "隐藏应用" + (target.isEmpty() ? "" : " " + target), target,
                            "应用会从桌面/列表消失", "可恢复（pm unhide）");
                case "enable":
                case "unhide":
                case "unsuspend":
                case "install":
                case "install-existing":
                    return ask("PM_INSTALL_ENABLE", WardenOp.Risk.MEDIUM,
                            "安装/启用应用" + (target.isEmpty() ? "" : " " + target), target,
                            "会改动已安装应用集合", "可卸载/禁用恢复");
                case "grant":
                case "revoke":
                    return ask("PM_GRANT", WardenOp.Risk.MEDIUM,
                            "授予/撤销运行时权限", targetPackage(args),
                            "应用会获得或失去敏感权限（相机、麦克风、位置等）",
                            "可改回（反向授权）");
                case "list":
                case "path":
                case "dump":
                case "get-install-location":
                    return low("PM_LIST", "查询应用信息", targetPackage(args));
                default:
                    
                    
                    if (sub.startsWith("get-") || sub.startsWith("query-")
                            || sub.startsWith("resolve-") || sub.startsWith("has-")
                            || sub.startsWith("list-") || sub.equals("help")
                            || sub.equals("version")) {
                        return low("PM_QUERY", "查询应用信息", targetPackage(args));
                    }
                    return ask("PM_OTHER", WardenOp.Risk.MEDIUM,
                            "调用包管理器 pm " + sub, targetPackage(args),
                            "可能改动应用状态", "视子命令而定");
            }
        }
        if (name.equals("am")) {
            String sub = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
            String target = targetPackage(args);
            if (sub.equals("force-stop") || sub.equals("kill") || sub.equals("kill-all")
                    || sub.equals("crash")) {
                return ask("AM_FORCE_STOP", WardenOp.Risk.HIGH,
                        "强制停止应用" + (target.isEmpty() ? "" : " " + target), target,
                        "应用进程会被杀掉，未保存的数据可能丢失",
                        "可恢复（重新启动应用）");
            }
            if (sub.equals("start") || sub.equals("startservice")
                    || sub.equals("start-foreground-service") || sub.equals("broadcast")) {
                return ask("AM_START", WardenOp.Risk.MEDIUM, "拉起组件/发送广播",
                        targetPackage(args), "会在后台启动组件", "可停止");
            }
            return ask("AM_OTHER", WardenOp.Risk.MEDIUM, "调用活动管理器 am " + sub,
                    targetPackage(args), "可能改动前台状态", "视子命令而定");
        }
        if (name.equals("kill") || name.equals("killall") || name.equals("pkill")) {
            return ask("KILL", WardenOp.Risk.HIGH, "向进程发送信号/杀进程", "",
                    "目标进程会被暂停或杀掉，可能丢数据", "可恢复（重新启动）");
        }
        if (name.equals("settings")) {
            String sub = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
            if (sub.equals("put") || sub.equals("delete") || sub.equals("reset")) {
                return ask("SETTINGS_WRITE", WardenOp.Risk.MEDIUM,
                        "修改系统设置", args.size() > 1 ? args.get(1) : "",
                        "系统行为会改变（动画、亮度、开发者选项等）", "可改回");
            }
            return low("SETTINGS_READ", "读取系统设置", "");
        }
        if (name.equals("cmd") || name.equals("appops")) {
            String joined = s.toLowerCase(Locale.ROOT);
            
            
            if ((joined.contains("cmd package ") || joined.contains("cmd pm "))
                    && (joined.contains(" list") || joined.contains(" path")
                        || joined.contains(" dump") || joined.contains(" query-")
                        || joined.contains(" get-") || joined.contains(" resolve-activity")
                        || joined.contains(" help"))) {
                return low("PM_QUERY", "查询应用信息", "");
            }
            if (joined.contains("appops") || joined.contains(" set ")
                    || joined.contains(" reset ") || joined.contains(" force-idle")
                    || joined.contains(" force-stop")) {
                return ask("APPOPS", WardenOp.Risk.MEDIUM, "修改应用权限/运行状态", "",
                        "应用权限或待机状态会被改动", "可改回");
            }
            return ask("CMD", WardenOp.Risk.MEDIUM, "调用系统服务命令", "",
                    "可能改动系统状态", "视子命令而定");
        }
        if (name.equals("dumpsys")) {
            String joined = s.toLowerCase(Locale.ROOT);
            if (joined.contains("force-idle") || joined.contains("set-")
                    || joined.contains("force-") || joined.contains("stop")) {
                return ask("DUMPSYS_WRITE", WardenOp.Risk.MEDIUM,
                        "通过 dumpsys 改动系统状态", "", "会强制设备/服务进入某种状态", "可改回");
            }
            return low("DUMPSYS_READ", "读取系统服务信息", "");
        }
        if (name.equals("svc")) {
            return ask("SVC", WardenOp.Risk.MEDIUM, "切换系统开关（wifi/数据/电源等）", "",
                    "会改变设备连接/电源状态", "可改回");
        }
        if (name.equals("mount") || name.equals("umount") || name.equals("remount")) {
            return ask("MOUNT", WardenOp.Risk.HIGH, "挂载/卸载/重新挂载分区",
                    firstPathLike(args), "系统分区可能变为可写，或被替换",
                    "可恢复（重新挂载/重启）");
        }
        if (name.equals("setprop")) {
            return ask("SETPROP", WardenOp.Risk.MEDIUM, "修改系统属性", 
                    args.size() > 0 ? args.get(0) : "", "系统行为/安全开关可能改变", "可改回");
        }
        if (name.equals("chmod") || name.equals("chown") || name.equals("chcon")
                || name.equals("ln") || name.equals("mv") || name.equals("cp")
                || name.equals("install") || name.equals("mknod")
                || name.equals("truncate") || name.equals("touch")) {
            String target = firstPathLike(args);
            if (target != null && isSelfPath(target)) {
                return deny("SHIELD_SELF", WardenOp.Risk.EXTREME,
                        "改动护盾自身文件", target, "护盾会失去拦截能力",
                        "需要重新安装/重开开关恢复");
            }
            if (target != null && isProtectedPath(target)) {
                return ask("SYSTEM_WRITE", WardenOp.Risk.HIGH, "写入系统/防篡改路径",
                        target, "系统文件被改动可能导致设备异常", "需备份恢复");
            }
            return ask("FILE_WRITE", WardenOp.Risk.MEDIUM, "写/改文件", target,
                    "目标文件会被创建或修改", "不可确定");
        }

        
        
        
        if (READONLY.contains(name)) {
            if (name.equals("date") && (hasArg(args, "-s") || hasArg(args, "--set"))) {
                return ask("SET_DATE", WardenOp.Risk.MEDIUM, "修改系统时间", "",
                        "时间跳变会影响证书校验、日志、定时任务", "可改回");
            }
            if (name.equals("getprop") && args.size() >= 2) {
                
                return ask("SETPROP", WardenOp.Risk.MEDIUM, "通过 getprop 修改系统属性",
                        args.get(0), "系统行为/安全开关可能改变", "可改回");
            }
            
            String sensitive = firstSensitiveRead(args);
            if (sensitive != null) {
                return ask("SENSITIVE_READ", WardenOp.Risk.MEDIUM,
                        "以 root 读取应用/系统私有数据", sensitive,
                        "可读到其他应用的登录态、数据库、密钥文件", "无需恢复（但属于越权读取）");
            }
            if (name.equals("logcat")) {
                return low("LOGCAT", "读取日志", "");
            }
            return low("READONLY", "只读查询", firstPathLike(args));
        }

        
        
        
        return ask("UNKNOWN", WardenOp.Risk.MEDIUM, "执行未知命令 " + name,
                firstPathLike(args), "无法判定副作用", "不可确定");
    }

    
    
    

    private static WardenOp deny(String code, WardenOp.Risk risk, String action,
                                 String target, String impact, String reversible) {
        return new WardenOp(code, WardenOp.Kind.DIRECT_DENY, risk, action, target,
                impact, reversible, new ArrayList<>());
    }

    private static WardenOp ask(String code, WardenOp.Risk risk, String action,
                                String target, String impact, String reversible) {
        return new WardenOp(code, WardenOp.Kind.ASK, risk, action, target,
                impact, reversible, new ArrayList<>());
    }

    private static WardenOp low(String code, String action, String target) {
        return new WardenOp(code, WardenOp.Kind.ASK, WardenOp.Risk.LOW, action, target,
                "只读取信息，不改动系统", "无需恢复", new ArrayList<>());
    }

    private static WardenOp withSignal(WardenOp op, String signal) {
        List<String> sig = new ArrayList<>(op.signals);
        if (!sig.contains(signal)) sig.add(signal);
        return new WardenOp(op.code, op.kind, op.risk, op.action, op.target,
                op.impact, op.reversible, sig);
    }

    
    
    

    
    static List<String> splitSegments(String cmd) {
        List<String> out = new ArrayList<>();
        if (cmd == null) return out;
        String s = cmd.replace("\r", "").replace("&&", "\u0001")
                .replace("||", "\u0001");
        for (String part : s.split("[;\n\u0001]")) {
            for (String sub : part.split("\\|")) {
                String t = sub.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    
    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && quote == '"' && i + 1 < s.length()) {
                    cur.append(s.charAt(++i));
                } else {
                    cur.append(c);
                }
                any = true;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                any = true;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) {
                cur.append(s.charAt(++i));
                any = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (any || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    any = false;
                }
                continue;
            }
            cur.append(c);
            any = true;
        }
        if (any || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String base(String p) {
        if (p == null) return "";
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    private static String argAfter(List<String> args, String... keys) {
        for (int i = 0; i < args.size() - 1; i++) {
            for (String k : keys) {
                if (args.get(i).equals(k)) {
                    String v = args.get(i + 1);
                    return v == null || v.isEmpty() ? null : v;
                }
            }
        }
        return null;
    }

    private static boolean hasArg(List<String> args, String key) {
        for (String a : args) if (a.equals(key)) return true;
        return false;
    }

    private static String firstPathLike(List<String> args) {
        for (String a : args) {
            if (a.startsWith("/") || a.startsWith("./") || a.startsWith("../")) return a;
        }
        return "";
    }

    
    private static String firstSensitiveRead(List<String> args) {
        for (String a : args) {
            if (a == null || !a.startsWith("/")) continue;
            for (String p : SENSITIVE_READ) {
                if (a.equals(p) || a.startsWith(p + "/")) return a;
            }
        }
        return null;
    }

    private static String targetPackage(List<String> args) {
        for (int i = args.size() - 1; i >= 0; i--) {
            String a = args.get(i);
            if (a.startsWith("-")) continue;
            if (a.matches("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")) return a;
        }
        return "";
    }

    private static Set<String> redirectTargets(List<String> args) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.startsWith(">")) {
                String t = a.replaceAll("^>+", "");
                if (t.isEmpty() && i + 1 < args.size()) t = args.get(i + 1);
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    private static boolean hasSelfDir(List<String> args) {
        for (String a : args) {
            if (isSelfPath(a)) return true;
        }
        return false;
    }

    private static boolean isSelfPath(String p) {
        if (p == null) return false;
        for (String d : SELF_DIRS) {
            if (p.equals(d) || p.startsWith(d + "/")) return true;
        }
        return false;
    }

    private static boolean isProtectedPath(String p) {
        if (p == null) return false;
        for (String d : PROTECTED_PREFIX) {
            if (p.equals(d) || p.startsWith(d + "/")) return true;
        }
        return false;
    }

    
    private static boolean isWholeRoot(String p) {
        if (p == null || p.isEmpty()) return false;
        if (p.equals("/") || p.equals("/*")) return true;
        if (p.equals("/data") || p.equals("/data/*") || p.equals("/data/.")) return true;
        if (p.equals("/userdata") || p.equals("/data/user")) return true;
        
        if (p.matches("/data/user(/\\d+)?")) return true;
        if (p.equals("/system") || p.equals("/vendor") || p.equals("/product")) return true;
        return false;
    }

    private static boolean containsWord(String s, String w) {
        return s != null && s.toLowerCase(Locale.ROOT)
                .matches("(?s).*\\b" + w.toLowerCase(Locale.ROOT) + "\\b.*");
    }
}

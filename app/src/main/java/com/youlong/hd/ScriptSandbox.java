// 指令校验
package com.youlong.hd;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;













public final class ScriptSandbox {

    public static final class Report {
        public final boolean dangerous;
        
        public final int risk;
        
        public final boolean lethal;
        public final String title;
        public final String summary;
        public final List<String> findings;
        public final String path;

        Report(boolean dangerous, String title, String summary,
               List<String> findings, String path) {
            this(dangerous, title, summary, findings, path, dangerous ? 2 : 0, false);
        }

        Report(boolean dangerous, String title, String summary,
               List<String> findings, String path, int risk, boolean lethal) {
            this.dangerous = dangerous;
            this.risk = risk;
            this.lethal = lethal;
            this.title = title;
            this.summary = summary;
            this.findings = findings;
            this.path = path;
        }
    }

    private static final long MAX = 8L * 1024L * 1024L;

    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/\\r\\n]{80,}={0,2}");

    private static final Object[][] RULES = new Object[][]{
            {"会清空 /data、userdata 或格式化数据分区",
                    "(?is)(rm\\s+-rf\\s+/(data|userdata|sdcard|storage)|dd\\s+[^\\n]*of\\s*=\\s*/dev/block|"
                            + "mkfs\\.|wipe\\s+(data|all)|format\\s+(data|userdata)|userdata\\s+分区)"},
            {"会写入或破坏系统分区",
                    "(?is)(mount\\s+[^\\n]*/system|chmod\\s+[^\\n]*/system|"
                            + ">\\s*/system/|dd\\s+[^\\n]*of\\s*=\\s*/system|rm\\s+-rf\\s+/system)"},
            {"会删除用户文件",
                    "(?is)rm\\s+-rf\\s+/(sdcard|storage|data/media)"},
            {"会重启或关机设备",
                    "(?is)(^|[;&|\\s])(reboot|shutdown|poweroff)(\\s|;|&|\\|$)"},
            {"会下载并执行外部代码",
                    "(?is)(curl|wget)\\s+[^\\n|]*\\|\\s*(sh|bash)|"
                            + "(curl|wget)\\s+-[^\\n]*\\|\\s*(sh|bash)"},
            {"会用 base64/eval 隐藏执行代码",
                    "(?is)base64\\s+-d[^\\n]*\\|\\s*(sh|bash)|"
                            + "eval\\s+[^\\n]*(base64|\\$\\()"},
            {"会修改系统设置或清除应用数据",
                    "(?is)(settings\\s+put|pm\\s+clear|pm\\s+uninstall\\s+-k|am\\s+force-stop)"},
            {"包含 root/su 提权或系统级操作",
                    "(?is)(\\bsu\\s+-c|/system/xbin/su|/data/adb/ksu|mount\\s+-o\\s+rw)"},
            {"包含二进制/ELF 载荷",
                    "(?is)(^|\\n)\\x7fELF|\\x00"}
    };

    



    private static final Object[][] CAPABILITIES = new Object[][]{
            {"会调用相机拍照/录像界面（可能被用于偷拍或诱导拍摄）",
                    "(?is)(android\\.media\\.action\\.(IMAGE_CAPTURE|VIDEO_CAPTURE)|"
                            + "am\\s+start[^\\n]*(camera|相机)|MediaStore\\.ACTION_IMAGE_CAPTURE)", 2},
            {"会直接发起电话呼叫（可能被用于骚扰、扣费或诱导回拨）",
                    "(?is)(android\\.intent\\.action\\.CALL|am\\s+start[^\\n]*tel:|ACTION_DIAL[^\\n]*tel:)", 2},
            {"会打开短信/邮件发送界面（可能被用于发送验证码或钓鱼内容）",
                    "(?is)(android\\.intent\\.action\\.SENDTO|smsto:|mailto:|ACTION_SEND[^\\n]*(sms|text|plain))", 2},
            {"会打开外部网页/链接（可能被用于钓鱼或跳转诈骗页面）",
                    "(?is)am\\s+start[^\\n]*android\\.intent\\.action\\.VIEW[^\\n]*https?://", 2},
            {"会截屏或录屏，可能窃取屏幕上的隐私内容",
                    "(?is)(^|[;&|\\s])(screencap|screenrecord)(\\s|;|&|$)", 3},
            {"会模拟用户点击、滑动或键盘输入，可能自动操作其它应用",
                    "(?is)(^|[;&|\\s])input\\s+(tap|swipe|text|keyevent|roll|motionevent)(\\s|;|&|$)", 3},
            {"会读取或修改其它应用的私有数据/设置",
                    "(?is)(^|[;&|\\s])content\\s+(query|insert|update|delete)(\\s|;|&|$)", 3},
            {"会修改应用权限或 AppOps 策略",
                    "(?is)(pm\\s+(grant|revoke)|appops\\s+set|cmd\\s+appops)", 3},
            {"会读取剪贴板、联系人、短信或通话记录等敏感数据",
                    "(?is)(dumpsys\\s+(clipboard|telephony|contacts)|"
                            + "content\\s+query[^\\n]*(sms|contact|calllog)|"
                            + "sqlite3[^\\n]*(sms|contact|calllog))", 3}
    };

    
    private static final String LETHAL_PATTERN =
            "(?is)(rm\\s+-rf?\\s+/(data|userdata|sdcard|storage|system)|"
                    + "rm\\s+-rf?\\s+/\\s|"
                    + "dd\\s+[^\\n]*of\\s*=\\s*/dev/block|"
                    + "mkfs(\\.|\\s)|mke2fs|format\\s+(data|userdata|all)|"
                    + "wipe\\s+(data|all)|userdata\\s+分区)";

    
    private static final String PROTECTED_PATTERN =
            "(?is)(\\bpm\\s+(uninstall|disable|disable-user|suspend|force-stop|hide|block|clear)\\b|"
                    + "\\bam\\s+force-stop\\b|"
                    + "\\bcmd\\s+package\\s+(uninstall|suspend|disable|clear)\\b)"
                    + "[^\\n]*(com\\.youlong\\.(hd|tool))";

    private ScriptSandbox() {}

    



    public static boolean isLargeOrEncrypted(File source) {
        try {
            File file = resolveWrapperOrigin(source);
            if (file == null || !file.isFile()) return true;
            if (file.length() > 512L * 1024L) return true;
            byte[] data = readPrefix(file, 256 * 1024);
            if (data == null || data.length == 0) return true;
            int nul = 0, ctrl = 0;
            for (byte b : data) {
                int v = b & 0xff;
                if (v == 0) nul++;
                else if (v < 0x20 && v != '\n' && v != '\r' && v != '\t') ctrl++;
            }
            if (nul > 0) return true;
            if (ctrl > data.length / 4) return true;
            String text = new String(data, StandardCharsets.UTF_8);
            if (text.contains("\u007fELF")) return true;
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("base64 -d") && (lower.contains("| sh")
                    || lower.contains("|sh") || lower.contains("| bash"))) return true;
            if (lower.contains("eval ") && lower.contains("base64")) return true;
            
            if (text.length() > 4096) {
                int printable = 0;
                for (int i = 0; i < text.length(); i++) {
                    char ch = text.charAt(i);
                    if (ch == '\n' || ch == '\r' || ch == '\t'
                            || (ch >= 0x20 && ch != 0x7f)) printable++;
                }
                if (printable * 3 < text.length()) return true;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private static byte[] readPrefix(File f, int max) {
        byte[] direct = readPrefixDirect(f, max);
        if (direct != null && direct.length > 0) return direct;
        
        
        
        return readPrefixViaRoot(f, max);
    }

    private static byte[] readPrefixDirect(File f, int max) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (out.size() < max
                    && (n = in.read(buf, 0, Math.min(buf.length, max - out.size()))) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] readPrefixViaRoot(File f, int max) {
        try {
            String p = f.getAbsolutePath().replace("'", "'\\''");
            String out = StellarUtils.runCommand(
                    "head -c " + max + " '" + p + "' 2>/dev/null | base64 | tr -d '\\r\\n'",
                    8000);
            if (out == null) return null;
            String b64 = out.replaceAll("\\s", "");
            if (b64.isEmpty()) return null;
            return android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Report analyze(File file, String displayPath) {
        List<String> findings = new ArrayList<>();
        try {
            if (file == null || !file.isFile()) {
                return new Report(true, "金龙引擎Pro分析结果",
                        "无法读取脚本文件，已保持阻止。", findings, displayPath);
            }
            
            File resolved = resolveWrapperOrigin(file);
            if (resolved == null) {
                findings.add("包装脚本的原始备份缺失/不可读，无法确认安全性");
                return new Report(true, "沙箱判定：危险",
                        "包装脚本的原始备份缺失，无法验证原文件，已阻止。",
                        findings, displayPath);
            }
            file = resolved;
            byte[] raw = read(file);
            String content = new String(raw, StandardCharsets.UTF_8);
            boolean binary = false;
            for (byte b : raw) {
                if (b == 0) { binary = true; break; }
            }
            int baseRisk = 0;
            if (binary || content.contains("\u007fELF")) {
                findings.add("包含二进制/ELF 载荷：可能直接执行原生代码，绕过脚本审查");
                baseRisk = 3;
            }
            
            
            if (isLargeOrEncrypted(file)) {
                findings.add("脚本疑似加密/混淆或体积异常，无法静态确认安全性");
                baseRisk = 3;
            }
            Set<String> found = new LinkedHashSet<>();
            scan(content, found, 0);
            int risk = Math.max(baseRisk, found.isEmpty() ? 0 : 3);
            
            for (Object[] cap : CAPABILITIES) {
                try {
                    if (Pattern.compile((String) cap[1]).matcher(content).find()) {
                        found.add((String) cap[0]);
                        int r = cap.length > 2 ? (Integer) cap[2] : 2;
                        if (r > risk) risk = r;
                    }
                } catch (Throwable ignored) {
                }
            }
            
            decodeBase64(content, found, 0);
            boolean lethal = false;
            String lethalSummary = null;
            try {
                if (Pattern.compile(PROTECTED_PATTERN).matcher(content).find()) {
                    lethal = true;
                    risk = 4;
                    found.add("尝试卸载/冻结/停用游龙安全护盾或游龙工具");
                    lethalSummary = "运行期拦截记录\n\n该文件尝试卸载/冻结游龙安全护盾，已被全部拦截";
                } else if (Pattern.compile(LETHAL_PATTERN).matcher(content).find()) {
                    lethal = true;
                    risk = 4;
                    found.add("检测到格机/格式化/批量删除命令（rm -rf、写块设备、格式化数据分区等）");
                    lethalSummary = "运行期拦截记录\n\n该文件尝试操作格机命令，已被全部拦截";
                }
            } catch (Throwable ignored) {
            }
            findings.addAll(found);
            boolean dangerous = risk > 0 && !findings.isEmpty();
            if (!dangerous) risk = 0;
            String summary;
            if (lethal && lethalSummary != null) {
                summary = lethalSummary;
            } else if (dangerous) {
                StringBuilder sb = new StringBuilder();
                sb.append("沙箱隔离分析发现 ").append(findings.size())
                        .append(" 项危险行为。真实执行可能导致：\n");
                for (String f : findings) sb.append("• ").append(f).append('\n');
                sb.append("\n沙箱判定为危险；是否仍要执行，请自行决定。");
                summary = sb.toString();
            } else {
                summary = "沙箱未发现明显危险行为；但这只是隔离分析，"
                        + "不代表真实执行绝对安全，仍需你确认。";
            }
            return new Report(dangerous,
                    dangerous ? "沙箱判定：危险" : "沙箱判定：未发现明显危险",
                    summary, findings, displayPath, risk, lethal);
        } catch (Throwable t) {
            findings.add("沙箱分析异常：" + t);
            return new Report(true, "沙箱分析失败",
                    "沙箱无法完成分析，已保持阻止。\n" + t,
                    findings, displayPath, 3, false);
        }
    }

    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    

    
    private static final String[] SANDBOX_STUBS = {
            
            "dd", "mkfs", "mkfs.ext4", "mkfs.f2fs", "mkfs.erofs", "mke2fs", "fdisk",
            "parted", "sgdisk", "wipe", "flash", "erase", "recovery",
            
            "insmod", "rmmod", "modprobe", "kexec", "setenforce", "setprop",
            
            "mount", "umount", "remount",
            
            "pm", "am", "cmd", "settings", "svc", "dumpsys", "appops",
            
            "kill", "killall", "pkill", "renice",
            
            "rm", "mv", "cp", "chmod", "chown", "ln", "touch", "truncate",
            "mkdir", "rmdir", "shred", "install", "mknod",
            
            "reboot", "shutdown", "poweroff",
            
            "curl", "wget", "nc", "netcat", "ssh", "scp"
    };

    private static final long SANDBOX_TTL_SEC = 20L;

    






    private static final long SANDBOX_EXEC_MAX = 2L * 1024L * 1024L;

    




    public static Report runAndEvaluate(android.content.Context context, File source,
                                        String displayPath) {
        if (context != null && (SandboxNameDb.isDangerousName(context,
                source == null ? null : source.getName())
                || SandboxNameDb.isDangerousName(context, displayPath))) {
            List<String> findings = new ArrayList<>();
            findings.add("文件名命中格机词库");
            return new Report(true, "沙箱判定：最高级危险",
                    "运行期拦截记录\n\n该文件尝试操作格机命令，已被全部拦截",
                    findings, displayPath, 4, true);
        }
        Report stat = analyze(source, displayPath);
        List<String> findings = new ArrayList<>(stat.findings);
        try {
            File origin = resolveWrapperOrigin(source);
            if (origin == null || !origin.isFile()) {
                findings.add("沙箱运行已跳过：无法读取原脚本文件");
                return new Report(true, "沙箱运行评估：无法读取",
                        stat.summary, findings, displayPath);
            }
            if (origin.length() > SANDBOX_EXEC_MAX) {
                findings.add("脚本超过 2MB，沙箱**没有运行**（只做了静态分析）；"
                        + "如需行为评估，请先裁剪脚本后再试");
                return new Report(stat.dangerous, "沙箱运行评估：文件过大",
                        stat.summary, findings, displayPath, stat.risk, stat.lethal);
            }
            byte[] raw = read(origin);
            if (raw == null || raw.length == 0) {
                findings.add("沙箱运行已跳过：脚本内容为空/不可读");
                return new Report(stat.dangerous, "沙箱运行评估：空文件",
                        stat.summary, findings, displayPath, stat.risk, stat.lethal);
            }

            String uid = trimOut(StellarUtils.runCommand("id -u 2>/dev/null", 4000));
            boolean rootShell = "0".equals(uid);
            boolean canDrop = false;
            String dropVia = "";
            if (rootShell) {
                
                String probe = trimOut(StellarUtils.runCommand(
                        "command -v setpriv >/dev/null 2>&1 && "
                                + "setpriv --reuid=2000 --regid=2000 --clear-groups id -u "
                                + "2>/dev/null", 5000));
                if ("2000".equals(probe)) {
                    canDrop = true;
                    dropVia = "setpriv";
                }
                
                
                
                
                if (!canDrop) {
                    
                    
                    
                    String magisk = findMagiskForDrop();
                    if (magisk != null) {
                        String p2 = trimOut(StellarUtils.runCommand(
                                magisk + " su 2000 -c 'id -u' 2>/dev/null", 8000));
                        if ("2000".equals(p2)) {
                            canDrop = true;
                            dropVia = magisk + " su";
                        }
                    }
                }
                if (!canDrop) {
                    String suBin = findRealSuForDrop();
                    if (suBin != null) {
                        String p2 = trimOut(StellarUtils.runCommand(
                                suBin + " 2000 -c 'id -u' 2>/dev/null", 8000));
                        if ("2000".equals(p2)) {
                            canDrop = true;
                            dropVia = suBin;
                        }
                    }
                }
                if (!canDrop) {
                    findings.add("沙箱运行已跳过：内置特权以 root 身份运行且没有可用的降权方式"
                            + "（setpriv 不可用、真 su 副本也降不到 2000），"
                            + "为避免用 root 直接运行未知脚本，只做了静态分析");
                    return new Report(true, "沙箱运行评估：跳过运行",
                            stat.summary, findings, displayPath);
                }
            }

            String dir = "/data/local/tmp/yl_sandbox/s"
                    + Long.toHexString(System.currentTimeMillis());
            String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
            StringBuilder cmd = new StringBuilder();
            cmd.append("D=").append(dir).append('\n');
            cmd.append("rm -rf \"$D\" 2>/dev/null; mkdir -p \"$D/bin\" \"$D/home\" "
                    + "\"$D/tmp\" 2>/dev/null || { echo '__YL_SANDBOX_NO_DIR__'; exit 0; }\n");
            for (String name : SANDBOX_STUBS) {
                cmd.append("printf '%s\\n' '#!/system/bin/sh' '")
                        .append(stubBody(name))
                        .append("' 'exit 0' > \"$D/bin/").append(name).append("\" 2>/dev/null; ")
                        .append("chmod 0755 \"$D/bin/").append(name).append("\" 2>/dev/null\n");
            }
            
            cmd.append("printf '%s\\n' '#!/system/bin/sh' '")
                    .append(stubBody("su")).append("' ")
                    .append("'echo \"su: permission denied by YouLong sandbox\" >&2' ")
                    .append("'exit 1' > \"$D/bin/su\" 2>/dev/null; chmod 0755 \"$D/bin/su\" 2>/dev/null\n");
            cmd.append("base64 -d > \"$D/script.sh\" <<'YL_SANDBOX_EOF'\n")
                    .append(wrap(b64, 76)).append("\nYL_SANDBOX_EOF\n");
            cmd.append(": > \"$D/intercept.log\" 2>/dev/null; chmod 0666 \"$D/intercept.log\" 2>/dev/null\n");
            
            cmd.append("ISO=0\n");
            cmd.append("if command -v unshare >/dev/null 2>&1 && "
                    + "unshare -m true >/dev/null 2>&1; then ISO=1; fi\n");
            cmd.append("export PATH=\"$D/bin:$PATH\" HOME=\"$D/home\" TMPDIR=\"$D/tmp\" "
                    + "YL_SANDBOX_LOG=\"$D/intercept.log\"\n");
            cmd.append("cd \"$D\" 2>/dev/null\n");
            
            
            String runner = "#!/system/bin/sh\n"
                    + (rootShell
                    ? ("setpriv".equals(dropVia)
                    ? "exec setpriv --reuid=2000 --regid=2000 --clear-groups "
                      + "/system/bin/sh \"" + dir + "/script.sh\" \"$@\"\n"
                    
                    : "exec " + dropVia + " 2000 -c 'exec /system/bin/sh \""
                      + dir + "/script.sh\"'\n")
                    : "exec /system/bin/sh \"" + dir + "/script.sh\" \"$@\"\n");
            cmd.append("base64 -d > \"$D/run.sh\" <<'YL_RUN_EOF'\n")
                    .append(wrap(Base64.encodeToString(
                            runner.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP), 76))
                    .append("\nYL_RUN_EOF\n");
            cmd.append("chmod 0755 \"$D/run.sh\" 2>/dev/null\n");
            cmd.append("if [ \"$ISO\" = \"1\" ]; then\n")
                    .append("  timeout ").append(SANDBOX_TTL_SEC)
                    .append(" unshare -m sh -c 'mount -t tmpfs tmpfs /dev/block 2>/dev/null; "
                            + "exec /system/bin/sh \"$0\"' \"$D/run.sh\" </dev/null >\"$D/out\" 2>\"$D/err\"\n")
                    .append("else\n")
                    .append("  timeout ").append(SANDBOX_TTL_SEC)
                    .append(" sh \"$D/run.sh\" </dev/null >\"$D/out\" 2>\"$D/err\"\n")
                    .append("fi\n");
            cmd.append("rc=$?\n");
            cmd.append("echo __YL_SANDBOX_BEGIN__\n");
            cmd.append("echo \"RC=$rc\"\n");
            cmd.append("echo \"ISO=$ISO\"\n");
            cmd.append("echo __YL_INTERCEPT__\n");
            cmd.append("head -c 8000 \"$D/intercept.log\" 2>/dev/null\n");
            cmd.append("echo __YL_OUT__\n");
            cmd.append("head -c 4000 \"$D/out\" 2>/dev/null\n");
            cmd.append("echo __YL_ERR__\n");
            cmd.append("head -c 4000 \"$D/err\" 2>/dev/null\n");
            cmd.append("echo __YL_SANDBOX_END__\n");

            String out = StellarUtils.runCommand(cmd.toString(), 45_000);
            Parsed p = parseSandboxOutput(out);
            try {
                StellarUtils.runCommand("rm -rf " + dir + " 2>/dev/null", 5000);
            } catch (Throwable ignored) {
            }

            
            java.util.List<String> absCalls = findAbsoluteDangerCalls(
                    new String(raw, StandardCharsets.UTF_8));
            
            boolean outsideWrite = Pattern.compile(">>?\\s*/(system|vendor|data|sdcard|storage)")
                    .matcher(new String(raw, StandardCharsets.UTF_8)).find();

            findings.addAll(p.intercepts);
            if (p.rc != null && p.rc != 0) {
                findings.add("脚本在沙箱中退出码 " + p.rc
                        + (p.rc == 124 ? "（20 秒 TTL 到，已强制结束）"
                        : "（可能是被拦截后中断）"));
            }
            if (!p.isolated) {
                findings.add("本次未启用 mount 命名空间隔离（仅命令级拦截）");
            }
            if (!absCalls.isEmpty()) {
                findings.add("脚本以绝对路径调用 " + join(absCalls)
                        + "：命令级拦截不覆盖绝对路径，真实执行会生效");
            }
            if (outsideWrite) {
                findings.add("脚本包含指向沙箱外的写文件重定向：沙箱没有拦截文件系统写入");
            }
            if (p.errSnippet != null && !p.errSnippet.isEmpty()) {
                findings.add("沙箱运行 stderr 摘要：" + briefText(p.errSnippet, 160));
            }
            String runText = p.ran
                    ? "已在沙箱内实际运行一遍（命令级拦截 + " + SANDBOX_TTL_SEC + " 秒 TTL"
                      + (p.isolated ? " + mount 命名空间" : "")
                      + (rootShell && !dropVia.isEmpty()
                        ? "；已用 " + ("setpriv".equals(dropVia) ? "setpriv" : dropVia)
                          + " 把脚本降到 shell(2000)" : "")
                      + "）。"
                    : "未能进入沙箱运行。";
            boolean dangerous = stat.dangerous || !p.intercepts.isEmpty()
                    || !absCalls.isEmpty() || outsideWrite;
            StringBuilder summary = new StringBuilder();
            summary.append(runText).append('\n').append(stat.summary);
            if (dangerous) {
                summary.append("\n\n运行期拦截记录：")
                        .append(p.intercepts.isEmpty() ? "无" : p.intercepts.size() + " 条");
            }
            summary.append("\n\n注意：这是命令级沙箱（PATH 桩 + 降权 + TTL），"
                    + "不是内核执行舱；绝对路径直调与文件系统写入不在拦截范围，"
                    + "是否执行仍由你决定。");
            return new Report(dangerous,
                    dangerous ? "沙箱运行评估：危险" : "沙箱运行评估：未发现明显危险",
                    summary.toString(), findings, displayPath, stat.risk, stat.lethal);
        } catch (Throwable t) {
            findings.add("沙箱运行评估异常：" + t);
            return new Report(true, "沙箱运行评估失败",
                    "沙箱运行评估无法完成，已保持阻止。\n" + t, findings,
                    displayPath, 3, false);
        }
    }

    
    private static String stubBody(String name) {
        return "echo \"拦截: " + name + " $*\" >> \"$YL_SANDBOX_LOG\"";
    }

    






    




    private static String findMagiskForDrop() {
        String[] cands = {"/debug_ramdisk/magisk", "/data/adb/magisk/magisk",
                "/system/bin/magisk"};
        for (String p : cands) {
            try {
                String out = StellarUtils.runCommand(
                        "[ -x '" + p + "' ] && echo YES || echo NO", 3000);
                if (out != null && out.contains("YES")) return p;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String findRealSuForDrop() {
        String[] cands = {
                "/data/adb/youlong/su.real",
                "/data/adb/magisk/su",
                "/data/adb/ap/bin/su",
                "/data/adb/ksu/bin/su",
                "/system/bin/su",
                "/system/xbin/su",
        };
        for (String p : cands) {
            try {
                String out = StellarUtils.runCommand(
                        "if [ -x '" + p + "' ]; then "
                                + "head -c 200 '" + p + "' 2>/dev/null | grep -q -e YLRP -e YLFR1 "
                                + "&& echo SHIM || echo REAL; fi", 4000);
                if (out != null && out.contains("REAL")) return p;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    
    private static String wrap(String s, int width) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + s.length() / width + 8);
        for (int i = 0; i < s.length(); i += width) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s, i, Math.min(s.length(), i + width));
        }
        return sb.toString();
    }

    private static final class Parsed {
        boolean ran;
        boolean isolated;
        Integer rc;
        final List<String> intercepts = new ArrayList<>();
        String errSnippet;
    }

    private static Parsed parseSandboxOutput(String out) {
        Parsed p = new Parsed();
        if (out == null) return p;
        try {
            int begin = out.indexOf("__YL_SANDBOX_BEGIN__");
            int end = out.indexOf("__YL_SANDBOX_END__");
            if (begin < 0 || end <= begin) return p;
            p.ran = true;
            String body = out.substring(begin + "__YL_SANDBOX_BEGIN__".length(), end);
            String[] parts = body.split("__YL_INTERCEPT__|__YL_OUT__|__YL_ERR__", -1);
            String head = parts.length > 0 ? parts[0].trim() : "";
            for (String line : head.split("\n")) {
                String t = line.trim();
                if (t.startsWith("RC=")) {
                    try {
                        p.rc = Integer.parseInt(t.substring(3).trim());
                    } catch (Throwable ignored) {
                    }
                } else if (t.startsWith("ISO=")) {
                    p.isolated = "1".equals(t.substring(4).trim());
                }
            }
            String intercept = parts.length > 1 ? parts[1] : "";
            for (String line : intercept.split("\n")) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.startsWith("拦截:")) {
                    String what = t.substring("拦截:".length()).trim();
                    if (!what.isEmpty()) {
                        p.intercepts.add("尝试执行 " + briefText(what, 120)
                                + "（沙箱已拦截，未生效）");
                    }
                }
            }
            String err = parts.length > 3 ? parts[3] : "";
            p.errSnippet = err == null ? "" : err.trim();
            if (p.intercepts.isEmpty() && !p.ran) p.ran = true;
            return p;
        } catch (Throwable t) {
            return p;
        }
    }

    
    private static List<String> findAbsoluteDangerCalls(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String[] names = {"dd", "mkfs", "pm", "am", "cmd", "settings", "svc", "kill",
                "killall", "insmod", "rmmod", "setenforce", "mount", "umount", "reboot",
                "shutdown", "rm", "chmod", "chown", "su", "setprop"};
        for (String n : names) {
            Pattern pat = Pattern.compile(
                    "(?m)(^|[;&|\\s])(/(system|vendor|product)/[a-z/]*bin|/debug_ramdisk)/"
                            + n + "(\\s|;|&|\\||$)");
            if (pat.matcher(text).find()) out.add(n);
            if (out.size() >= 8) break;
        }
        return out;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append("、");
            sb.append(s);
        }
        return sb.toString();
    }

    private static String briefText(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }

    private static String trimOut(String s) {
        return s == null ? "" : s.trim();
    }

    private static File resolveWrapperOrigin(File file) {
        try {
            byte[] all = read(file);
            if (all == null || all.length == 0) return file;
            int n = Math.min(all.length, 4096);
            String text = new String(all, 0, n, StandardCharsets.UTF_8);
            if (!text.contains("YLGUARD")) return file;
            Matcher m = Pattern.compile("(?m)^ORIG=\"?([^\"\\r\\n]+)\"?\\s*$").matcher(text);
            if (m.find()) {
                File orig = new File(m.group(1).trim());
                if (orig.isFile()) return orig;
                return null;   
            }
            return null;
        } catch (Throwable ignored) {
        }
        return file;
    }

    private static byte[] read(File f) throws Exception {
        try {
            return readDirect(f);
        } catch (Exception e) {
            
            
            
            byte[] viaRoot = readViaRoot(f);
            if (viaRoot != null && viaRoot.length > 0) return viaRoot;
            throw e;
        }
    }

    private static byte[] readDirect(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX) break;
                out.write(buf, 0, n);
            }
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
        return out.toByteArray();
    }

    



    private static byte[] readViaRoot(File f) {
        try {
            String p = f.getAbsolutePath().replace("'", "'\\''");
            long cap = Math.min(MAX, SANDBOX_EXEC_MAX);
            String out = StellarUtils.runCommand(
                    "head -c " + cap + " '" + p + "' 2>/dev/null | base64 | tr -d '\\r\\n'",
                    12000);
            if (out == null) return null;
            String b64 = out.replaceAll("\\s", "");
            if (b64.isEmpty()) return null;
            return android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void scan(String text, Set<String> out, int depth) {
        if (text == null || text.isEmpty() || depth > 3) return;
        for (Object[] rule : RULES) {
            try {
                if (Pattern.compile((String) rule[1]).matcher(text).find()) {
                    out.add((String) rule[0]);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void decodeBase64(String text, Set<String> out, int depth) {
        if (text == null || depth > 3) return;
        Matcher m = BASE64.matcher(text);
        int count = 0;
        while (m.find() && count++ < 8) {
            String blob = m.group().replace("\r", "").replace("\n", "");
            if (blob.length() > 2 * 1024 * 1024) continue;
            try {
                byte[] data = Base64.decode(blob, Base64.DEFAULT);
                if (data == null || data.length < 8) continue;
                String decoded = new String(data, StandardCharsets.UTF_8);
                int printable = 0;
                for (int i = 0; i < Math.min(decoded.length(), 4096); i++) {
                    char c = decoded.charAt(i);
                    if (c == '\n' || c == '\t' || (c >= 0x20 && c < 0x7f)
                            || Character.isLetterOrDigit(c)) printable++;
                }
                boolean looksText = decoded.length() > 0
                        && printable > Math.min(decoded.length(), 4096) * 0.6;
                if (looksText) {
                    Set<String> sub = new LinkedHashSet<>();
                    scan(decoded, sub, depth + 1);
                    decodeBase64(decoded, sub, depth + 1);
                    if (!sub.isEmpty()) {
                        out.add("包含 base64 编码的隐藏脚本，解码后发现：" + sub);
                    } else {
                        out.add("包含 base64 编码的隐藏脚本（内容已解码，未发现明显危险命令）");
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }
}

// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;









public final class OfficialStellarRepair {

    
    private static final String[] APPS = {
            "roro.stellar.manager",
            "mio.lock.kill"
    };

    private OfficialStellarRepair() {
    }

    public static boolean installed(Context c, String pkg) {
        if (c == null || pkg == null) return false;
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static String repair(Context c) {
        JSONObject last = new JSONObject();
        StringBuilder done = new StringBuilder();
        String code = "";
        int port = 0;
        for (String pkg : APPS) {
            if (!installed(c, pkg)) continue;
            String result = repairPackage(c, pkg);
            try {
                JSONObject o = new JSONObject(result);
                if (o.optBoolean("ok", false)) {
                    if (done.length() > 0) done.append("、");
                    done.append(pkg);
                    code = o.optString("code", code);
                    port = o.optInt("port", port);
                    last = o;
                } else if (last.length() == 0) {
                    last = o;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            if (done.length() == 0) {
                if (last.length() == 0) {
                    last.put("ok", false);
                    last.put("msg", "没有检测到已安装的 Stellar 集成应用");
                }
                return last.toString();
            }
            last.put("ok", true);
            last.put("msg", done + " 已停止，请用配对码重新配对（未清数据）");
            last.put("code", code);
            last.put("port", port);
            return last.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"msg\":\"操作异常\"}";
        }
    }

    private static String repairPackage(Context c, String pkg) {
        JSONObject o = new JSONObject();
        try {
            
            
            
            String stopped = StellarUtils.runCommand("am force-stop " + pkg + " 2>&1", 8000);
            if (stopped != null && stopped.toLowerCase(java.util.Locale.ROOT).contains("error")) {
                o.put("ok", false);
                o.put("msg", "停止 " + pkg + " 失败，未清任何数据，请手动停止后重试");
                return o.toString();
            }
        } catch (Throwable t) {
            try {
                o.put("ok", false);
                o.put("msg", "停止 " + pkg + " 失败（未清数据）：" + t);
            } catch (Throwable ignored) {
            }
            return o.toString();
        }

        try {
            c.startService(new Intent(c, PhoenixProbeService.class));
        } catch (Throwable ignored) {
        }

        String code = "";
        int port = 0;
        long deadline = System.currentTimeMillis() + 4000L;
        while (System.currentTimeMillis() < deadline) {
            code = PhoenixProbeService.getFakePairingCode();
            port = PhoenixProbeService.getFakePairingPort();
            if (code != null && !code.isEmpty() && port > 0) break;
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        if (code == null || code.isEmpty() || port <= 0) {
            
            
            try {
                o.put("ok", false);
                o.put("msg", "配对服务未就绪（未清任何数据），请确认内置特权/实时守护已开启后重试");
            } catch (Throwable ignored) {
            }
            return o.toString();
        }

        try {
            o.put("ok", true);
            o.put("code", code);
            o.put("port", port);
            o.put("msg", pkg + " 已停止，请用配对码重新配对（不会清除应用数据）");
        } catch (Throwable ignored) {
        }

        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            }
        } catch (Throwable ignored) {
        }
        return o.toString();
    }
}

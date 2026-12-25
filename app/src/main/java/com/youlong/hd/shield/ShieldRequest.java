// 业务逻辑
package com.youlong.hd.shield;


public final class ShieldRequest {
    public final int requesterUid;
    public final String requesterPkg;
    public final String op;
    public final String target;
    public final String args;
    public final int ttlSeconds;
    public final String reason;

    public ShieldRequest(int requesterUid, String requesterPkg, String op,
                         String target, String args, int ttlSeconds, String reason) {
        this.requesterUid = requesterUid;
        this.requesterPkg = requesterPkg == null ? "" : requesterPkg;
        this.op = op == null ? "" : op;
        this.target = target == null ? "" : target;
        this.args = args == null ? "" : args;
        this.ttlSeconds = ttlSeconds <= 0 ? 30 : ttlSeconds;
        this.reason = reason == null ? "" : reason;
    }

    public String toJson() {
        return "{\"uid\":" + requesterUid + ",\"pkg\":\"" + esc(requesterPkg)
                + "\",\"op\":\"" + esc(op) + "\",\"target\":\"" + esc(target)
                + "\",\"args\":\"" + esc(args) + "\",\"ttl_s\":" + ttlSeconds
                + ",\"reason\":\"" + esc(reason) + "\"}";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n");
    }
}

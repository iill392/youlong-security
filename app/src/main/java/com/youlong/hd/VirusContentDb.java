// 病毒检测
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;







































public final class VirusContentDb {

    private static final String TAG = "VirusContentDb";

    
    
    

    
    private static final String PREF = "virus_content_db";

    private static final String K_RAW_DB = "raw_db";
    private static final String K_RAW_RULES = "raw_rules";
    
    private static final String K_RAW_DB_PREV = "raw_db_prev";
    private static final String K_RAW_RULES_PREV = "raw_rules_prev";
    private static final String K_ETAG_DB = "etag_db";
    private static final String K_ETAG_RULES = "etag_rules";
    private static final String K_ETAG_DB_PREV = "etag_db_prev";
    private static final String K_ETAG_RULES_PREV = "etag_rules_prev";
    private static final String K_VERSION = "version";
    private static final String K_UPDATED_AT = "updated_at";
    private static final String K_LAST_FETCH = "last_fetch";
    
    private static final String K_LAST_SUCCESS = "last_success";
    private static final String K_ERROR = "last_error";

    
    private static final String FILE_DB = "virus-db.json";
    private static final String FILE_RULES = "virus-db-rules.json";

    
    public static final String SNAPSHOT_SCHEMA = "youlong/virus-db/snapshot/1";
    
    public static final String SNAPSHOT_PATH = "/data/local/tmp/stellar_guard/virus_db.json";

    
    public static final int CLEAN = 0;
    public static final int WARN = 1;
    public static final int BLOCK = 2;

    
    private static final long MIN_FETCH_INTERVAL_MS = 30000L;

    






    private static final long PERIODIC_INTERVAL_MS = 3L * 60L * 1000L;

    
    private static final long PERIODIC_INITIAL_DELAY_MS = PERIODIC_INTERVAL_MS;

    
    private static final long APK_HASH_MAX_BYTES = 150L * 1024 * 1024;

    
    private static final long TOKEN_SCAN_MAX_BYTES = 64L * 1024 * 1024;

    
    private static final Pattern DEX_ENTRY = Pattern.compile("classes\\d*\\.dex");

    
    private static final String[] TOKEN_SCAN_SUFFIX = {".dex", ".arsc", ".xml", ".properties", ".sh"};

    
    private static final int VERDICT_CACHE_MAX = 512;

    
    private static final int IO_BUFFER = 64 * 1024;

    



    private static final String[][] BUILTIN_LOCK_TOKENS = {
            {"miozhi_ball", "锁机木马"},
            {"mio.lock.zhi", "锁机木马"},
            {"mio/lock/zhi", "锁机木马"},
            {"mio/lock/kill", "锁机木马"},
            {"ZhiAccessibilityService", "锁机木马"},
            {"PasswordRequestReceiver", "锁机木马"},
            {"mio.lock.kill.randomizer", "锁机木马"},
    };

    private static void addBuiltinTokens(Db d) {
        if (d == null) return;
        for (String[] item : BUILTIN_LOCK_TOKENS) {
            boolean exists = false;
            for (int i = 0; i < d.highTokens.size(); i++) {
                if (item[0].equals(d.highTokens.get(i).token)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                d.highTokens.add(new TokenEntry(item[0], "block", "locker", item[1]));
            }
        }
    }

    
    
    

    






    public static final class Verdict {
        public final int level;
        public final String family;
        public final String reason;
        



        public final boolean truncated;

        Verdict(int level, String family, String reason, boolean truncated) {
            this.level = level;
            this.family = family == null ? "" : family;
            this.reason = reason == null ? "" : reason;
            this.truncated = truncated;
        }
    }

    
    
    

    
    private static final class CertEntry {
        final String sha256;
        final String action;
        final String family;
        final String displayName;

        CertEntry(String sha256, String action, String family, String displayName) {
            this.sha256 = sha256;
            this.action = action;
            this.family = family;
            this.displayName = displayName;
        }
    }

    
    private static final class PkgEntry {
        final String pkg;
        final String action;
        final String family;
        final String displayName;

        PkgEntry(String pkg, String action, String family, String displayName) {
            this.pkg = pkg;
            this.action = action;
            this.family = family;
            this.displayName = displayName;
        }
    }

    
    private static final class ApkEntry {
        final String sha256;
        final String action;
        final String family;
        final String displayName;
        
        final long fileSize;

        ApkEntry(String sha256, String action, String family, String displayName, long fileSize) {
            this.sha256 = sha256;
            this.action = action;
            this.family = family;
            this.displayName = displayName;
            this.fileSize = fileSize;
        }
    }

    
    private static final class DexEntry {
        final String name;
        final String sha256;
        final String action;
        final String family;
        final String displayName;

        DexEntry(String name, String sha256, String action, String family, String displayName) {
            this.name = name;
            this.sha256 = sha256;
            this.action = action;
            this.family = family;
            this.displayName = displayName;
        }
    }

    
    private static final class AssetEntry {
        final String path;
        final String sha256;
        final String action;
        final String family;
        final String displayName;

        AssetEntry(String path, String sha256, String action, String family, String displayName) {
            this.path = path;
            this.sha256 = sha256;
            this.action = action;
            this.family = family;
            this.displayName = displayName;
        }
    }

    







    private static final class StructSig {
        int dexCount = -1;
        int fwCount = -1;
        
        int hasArsclib = -1;
        int hasP12 = -1;
        String action = "warn";
        String family = "";
        String displayName = "";

        boolean matches(int dc, int fc, boolean arsclib, boolean p12) {
            if (dexCount >= 0 && dc != dexCount) return false;
            if (fwCount >= 0 && fc != fwCount) return false;
            if (hasArsclib >= 0 && (arsclib ? 1 : 0) != hasArsclib) return false;
            if (hasP12 >= 0 && (p12 ? 1 : 0) != hasP12) return false;
            return true;
        }
    }

    
    private static final class PkgPattern {
        int segments = -1;
        int[] lengths;
        String charset = "";
        String action = "warn";
        String family = "";
        String displayName = "";

        
        boolean matches(String pkg) {
            if (pkg == null || pkg.isEmpty()) return false;
            String[] parts = pkg.split("\\.");
            if (segments > 0 && parts.length != segments) return false;
            if (lengths != null && lengths.length > 0) {
                if (parts.length != lengths.length) return false;
                for (int i = 0; i < parts.length; i++) {
                    if (parts[i].length() != lengths[i]) return false;
                }
            }
            if (charset != null && !charset.isEmpty()) {
                if ("a-z".equalsIgnoreCase(charset)) {
                    
                    for (String p : parts) {
                        if (p.isEmpty()) return false;
                        for (int i = 0; i < p.length(); i++) {
                            char c = p.charAt(i);
                            if (c < 'a' || c > 'z') return false;
                        }
                    }
                } else {
                    for (String p : parts) {
                        for (int i = 0; i < p.length(); i++) {
                            if (charset.indexOf(p.charAt(i)) < 0) return false;
                        }
                    }
                }
            }
            return true;
        }
    }

    
    private static final class TokenEntry {
        final String token;
        final boolean ascii;
        final String action;
        final String family;
        final String displayName;

        TokenEntry(String token, String action, String family, String displayName) {
            this.token = token;
            this.ascii = isAscii(token);
            this.action = action;
            this.family = family;
            this.displayName = displayName;
        }

        private static boolean isAscii(String s) {
            if (s == null) return false;
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) > 0x7F) return false;
            }
            return true;
        }
    }

    



    private static final class Rule {
        String id = "";
        String family = "";
        String displayName = "";
        String kind = "token";
        String pattern = "";
        int weight = 0;
        String action = "warn";
        String description = "";
    }

    
    private static final class Ioc {
        final String type;
        final String value;
        final String description;
        final String family;

        Ioc(String type, String value, String description, String family) {
            this.type = type;
            this.value = value;
            this.description = description;
            this.family = family;
        }
    }

    
    private static final class Db {
        String schema = "";
        String version = "";
        String updatedAt = "";

        int highTokenBlockMin = 2;
        String weakOnlyAction = "warn";
        String fuzzyAction = "warn";
        final List<String> strongSignals = new ArrayList<>();

        final Map<String, CertEntry> certs = new LinkedHashMap<>();
        final Map<String, PkgEntry> packages = new LinkedHashMap<>();
        final Map<String, ApkEntry> apkSamples = new LinkedHashMap<>();
        final List<DexEntry> dexSamples = new ArrayList<>();
        final List<AssetEntry> assetSamples = new ArrayList<>();
        final List<StructSig> structures = new ArrayList<>();
        final List<PkgPattern> patterns = new ArrayList<>();
        final List<TokenEntry> highTokens = new ArrayList<>();
        final List<TokenEntry> lowTokens = new ArrayList<>();
        final Set<String> allowlistCerts = new HashSet<>();
        final Map<String, Rule> rules = new LinkedHashMap<>();
        final List<Ioc> iocs = new ArrayList<>();
        
        final Map<String, String> familySeverity = new LinkedHashMap<>();

        boolean isEmpty() {
            return certs.isEmpty() && packages.isEmpty() && apkSamples.isEmpty()
                    && dexSamples.isEmpty() && assetSamples.isEmpty()
                    && highTokens.isEmpty() && lowTokens.isEmpty()
                    && structures.isEmpty() && patterns.isEmpty() && rules.isEmpty();
        }

        int tokenCount() {
            return highTokens.size() + lowTokens.size();
        }

        
        DexEntry matchDex(String name, String sha256) {
            if (name == null || sha256 == null) return null;
            for (int i = 0; i < dexSamples.size(); i++) {
                DexEntry de = dexSamples.get(i);
                if (de.name.equals(name) && de.sha256.equalsIgnoreCase(sha256)) return de;
            }
            return null;
        }
    }

    
    
    

    private static final Object LOAD_LOCK = new Object();
    private static final Object FETCH_LOCK = new Object();
    private static final Map<String, Verdict> VERDICT_CACHE = new ConcurrentHashMap<>();

    
    private static final String PREF_VERDICT = "virus_verdict_cache";
    private static final String K_VERDICT_PREFIX = "v_";
    
    private static volatile Context verdictCtx = null;
    
    private static final AtomicInteger PERSISTED_COUNT = new AtomicInteger(-1);
    
    private static volatile SharedPreferences verdictPrefs = null;

    
    private static volatile Db cache = null;
    private static volatile boolean loadedFromDisk = false;
    private static volatile boolean refreshing = false;
    private static volatile long lastFetch = 0L;
    
    private static volatile long lastSuccess = 0L;
    private static volatile String lastError = "";
    
    private static volatile String pushedVersion = "";
    
    private static volatile String pushedSignature = "";

    



    private static final Set<String> MATCHED_PKGS = ConcurrentHashMap.newKeySet();
    private static final String PREF_MATCHED = "virus_matched_pkgs";
    private static final String K_MATCHED = "matched";
    private static volatile boolean matchedLoaded = false;

    
    private static final AtomicBoolean POLLER_STARTED = new AtomicBoolean(false);
    private static volatile ScheduledExecutorService poller = null;
    
    private static volatile long lastPollAt = 0L;
    
    private static volatile int pollCount = 0;

    private VirusContentDb() {}

    
    
    

    
    public static void loadFromCache(Context ctx) {
        if (ctx == null) return;
        synchronized (LOAD_LOCK) {
            try {
                SharedPreferences sp = prefs(ctx);
                if (sp == null) {
                    loadedFromDisk = true;
                    return;
                }
                String rawDb = sp.getString(K_RAW_DB, "");
                String rawRules = sp.getString(K_RAW_RULES, "");
                lastFetch = sp.getLong(K_LAST_FETCH, 0L);
                lastSuccess = sp.getLong(K_LAST_SUCCESS, 0L);
                lastError = oString(sp.getString(K_ERROR, ""));

                Db d = parse(rawDb, rawRules);
                if (d == null && rawDb != null && !rawDb.trim().isEmpty()) {
                    
                    String prevDb = sp.getString(K_RAW_DB_PREV, "");
                    String prevRules = sp.getString(K_RAW_RULES_PREV, "");
                    Db prev = parse(prevDb, prevRules);
                    if (prev != null) {
                        d = prev;
                        sp.edit()
                                .putString(K_RAW_DB, prevDb == null ? "" : prevDb)
                                .putString(K_RAW_RULES, prevRules == null ? "" : prevRules)
                                .putString(K_ETAG_DB, oString(sp.getString(K_ETAG_DB_PREV, "")))
                                .putString(K_ETAG_RULES, oString(sp.getString(K_ETAG_RULES_PREV, "")))
                                .putString(K_VERSION, prev.version)
                                .putString(K_UPDATED_AT, prev.updatedAt)
                                .apply();
                        Log.w(TAG, "当前特征库解析失败，已回滚上一版: " + prev.version);
                    }
                }
                cache = d;
                loadedFromDisk = true;
                if (d != null) {
                    Log.i(TAG, "特征库缓存已加载: version=" + d.version
                            + " certs=" + d.certs.size()
                            + " packages=" + d.packages.size()
                            + " apk=" + d.apkSamples.size()
                            + " dex=" + d.dexSamples.size()
                            + " asset=" + d.assetSamples.size()
                            + " token=" + d.tokenCount()
                            + " rules=" + d.rules.size());
                } else {
                    Log.i(TAG, "特征库缓存为空（尚未同步）");
                }
            } catch (Throwable tr) {
                Log.e(TAG, "读取特征库缓存失败", tr);
                loadedFromDisk = true;
            }
        }
    }

    





    public static void refreshNow(Context ctx) {
        if (ctx == null) return;
        synchronized (FETCH_LOCK) {
            ensureLoaded(ctx);
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;

            String host = oString(VirusDb.getServerHost()).trim();
            while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
            if (host.isEmpty()) {
                lastError = "服务器地址为空";
                Log.w(TAG, lastError);
                return;
            }

            String oldDbRaw = oString(sp.getString(K_RAW_DB, ""));
            String oldRulesRaw = oString(sp.getString(K_RAW_RULES, ""));
            String oldEtagDb = oString(sp.getString(K_ETAG_DB, ""));
            String oldEtagRules = oString(sp.getString(K_ETAG_RULES, ""));
            long now = System.currentTimeMillis();
            lastFetch = now;

            HttpResult rDb = httpGet("https://" + host + "/" + FILE_DB, oldEtagDb);
            HttpResult rRules = httpGet("https://" + host + "/" + FILE_RULES, oldEtagRules);

            if (!rDb.ok && !rDb.notModified && !rRules.ok && !rRules.notModified) {
                
                lastError = "拉取失败：" + rDb.error + " / " + rRules.error;
                saveFetchMeta(sp, lastError);
                Log.w(TAG, lastError);
                return;
            }

            String newDbRaw = (rDb.ok && !rDb.notModified) ? rDb.body : oldDbRaw;
            String newRulesRaw = (rRules.ok && !rRules.notModified) ? rRules.body : oldRulesRaw;

            
            boolean dbUnchanged = rDb.notModified || sameText(newDbRaw, oldDbRaw);
            boolean rulesUnchanged = rRules.notModified || sameText(newRulesRaw, oldRulesRaw);
            if (dbUnchanged && rulesUnchanged) {
                
                String etagDb = pickEtag(rDb, oldEtagDb);
                String etagRules = pickEtag(rRules, oldEtagRules);
                if (!etagDb.equals(oldEtagDb) || !etagRules.equals(oldEtagRules)) {
                    sp.edit()
                            .putString(K_ETAG_DB, etagDb)
                            .putString(K_ETAG_RULES, etagRules)
                            .apply();
                }
                lastError = "";
                
                lastSuccess = now;
                sp.edit().putLong(K_LAST_SUCCESS, now).apply();
                saveFetchMeta(sp, "");
                Log.d(TAG, "特征库未变化（304/同版本），跳过解析");
                pushSnapshot(ctx);
                return;
            }

            if (newDbRaw.trim().isEmpty()) {
                lastError = FILE_DB + " 无有效内容，保留旧版";
                saveFetchMeta(sp, lastError);
                Log.w(TAG, lastError);
                return;
            }

            
            Db nd = parse(newDbRaw, newRulesRaw);
            if (nd == null) {
                rollback(sp, oldDbRaw, oldRulesRaw, oldEtagDb, oldEtagRules);
                lastError = "新特征库解析失败，已回滚旧版";
                saveFetchMeta(sp, lastError);
                Log.w(TAG, lastError);
                return;
            }

            String newEtagDb = pickEtag(rDb, oldEtagDb);
            String newEtagRules = pickEtag(rRules, oldEtagRules);

            
            sp.edit()
                    .putString(K_RAW_DB_PREV, oldDbRaw)
                    .putString(K_RAW_RULES_PREV, oldRulesRaw)
                    .putString(K_ETAG_DB_PREV, oldEtagDb)
                    .putString(K_ETAG_RULES_PREV, oldEtagRules)
                    .putString(K_RAW_DB, newDbRaw)
                    .putString(K_RAW_RULES, newRulesRaw)
                    .putString(K_ETAG_DB, newEtagDb)
                    .putString(K_ETAG_RULES, newEtagRules)
                    .putString(K_VERSION, nd.version)
                    .putString(K_UPDATED_AT, nd.updatedAt)
                    .putLong(K_LAST_FETCH, now)
                    .putLong(K_LAST_SUCCESS, now)
                    .putString(K_ERROR, "")
                    .apply();

            cache = nd;
            loadedFromDisk = true;
            lastSuccess = now;
            lastError = "";
            VERDICT_CACHE.clear();
            
            
            clearPersistedVerdicts(ctx);
            Log.i(TAG, "特征库已更新: version=" + nd.version
                    + " updated_at=" + nd.updatedAt
                    + " certs=" + nd.certs.size()
                    + " packages=" + nd.packages.size()
                    + " apk=" + nd.apkSamples.size()
                    + " dex=" + nd.dexSamples.size()
                    + " asset=" + nd.assetSamples.size()
                    + " token=" + nd.tokenCount()
                    + " rules=" + nd.rules.size());

            pushSnapshot(ctx);
        }
    }

    





    public static void refreshAsync(final Context ctx) {
        if (ctx == null) return;
        if (refreshing) {
            Log.d(TAG, "特征库正在拉取中，忽略本次请求");
            return;
        }
        ensureLoaded(ctx);
        if (System.currentTimeMillis() - lastFetch < MIN_FETCH_INTERVAL_MS) {
            Log.d(TAG, "特征库距上次拉取不足 30 秒，跳过网络请求");
            maybePushAsync(ctx);
            return;
        }
        refreshing = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    refreshNow(ctx);
                } catch (Throwable tr) {
                    Log.w(TAG, "特征库异步拉取异常", tr);
                } finally {
                    refreshing = false;
                }
            }
        }, "VirusContentDb-Fetch").start();
    }

    












    public static void startPeriodicRefresh(final Context ctx) {
        if (ctx == null) return;
        if (!POLLER_STARTED.compareAndSet(false, true)) {
            Log.d(TAG, "定时拉取已启动，忽略重复调用");
            return;
        }
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        try {
            ScheduledExecutorService es = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "VirusContentDb-Poll");
                t.setDaemon(true);
                return t;
            });
            es.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    lastPollAt = System.currentTimeMillis();
                    pollCount++;
                    try {
                        Log.i(TAG, "定时拉取黑名单列表（第 " + pollCount + " 次）");
                        VirusDb.refreshNow(app);
                        pushSnapshot(app);
                    } catch (Throwable tr) {
                        Log.w(TAG, "定时拉取异常（下个周期重试）", tr);
                    }
                    
                    
                    try {
                        VirusAutoScanner.scanOnce(app);
                    } catch (Throwable tr) {
                        Log.w(TAG, "后台病毒库检测异常（下轮继续）", tr);
                    }
                }
            }, PERIODIC_INITIAL_DELAY_MS, PERIODIC_INTERVAL_MS, TimeUnit.MILLISECONDS);
            
            
            es.schedule(new Runnable() {
                @Override
                public void run() {
                    try {
                        VirusAutoScanner.scanOnce(app);
                    } catch (Throwable tr) {
                        Log.w(TAG, "启动后台检测异常", tr);
                    }
                }
            }, 30L, TimeUnit.SECONDS);
            poller = es;
            Log.i(TAG, "已启动黑名单定时拉取 + 后台检测：每 "
                    + (PERIODIC_INTERVAL_MS / 60000L) + " 分钟一次");
        } catch (Throwable tr) {
            
            POLLER_STARTED.set(false);
            Log.w(TAG, "启动定时拉取失败", tr);
        }
    }

    
    public static boolean isPeriodicRefreshStarted() {
        return POLLER_STARTED.get();
    }

    
    public static long getPollIntervalMs() {
        return PERIODIC_INTERVAL_MS;
    }

    
    public static int getPollCount() {
        return pollCount;
    }

    
    public static long getLastPollAt() {
        return lastPollAt;
    }

    
    
    

    
    public static long getLastSuccessAt() {
        return lastSuccess;
    }

    





    public static boolean requestSync(final Context ctx, boolean force) {
        if (ctx == null) return false;
        try {
            ensureLoaded(ctx);
            if (!force && System.currentTimeMillis() - lastFetch < MIN_FETCH_INTERVAL_MS) {
                Log.d(TAG, "手动同步被节流（距上次拉取不足 30 秒）");
                maybePushAsync(ctx);
                return false;
            }
            if (refreshing) {
                Log.d(TAG, "手动同步：已有同步在进行中");
                return false;
            }
            refreshing = true;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        
                        VirusDb.refreshNow(ctx);
                        pushSnapshot(ctx);
                    } catch (Throwable tr) {
                        Log.w(TAG, "手动同步异常", tr);
                    } finally {
                        refreshing = false;
                    }
                    
                    try {
                        VirusAutoScanner.scanOnce(ctx);
                    } catch (Throwable tr) {
                        Log.w(TAG, "手动同步后的后台检测异常", tr);
                    }
                }
            }, "VirusContentDb-ManualSync").start();
            Log.i(TAG, "手动同步已启动");
            return true;
        } catch (Throwable tr) {
            Log.w(TAG, "requestSync error", tr);
            return false;
        }
    }

    





    public static roro.stellar.manager.virusdb.VirusDbSyncStatus syncStatus(Context ctx) {
        try {
            
            VirusDb.Data vdb = ctx != null ? VirusDb.get(ctx) : null;
            Set<String> seen = new HashSet<>();
            int pkgs = 0;
            int names = 0;
            if (vdb != null) {
                for (String p : vdb.certainPkgs) if (p != null && seen.add(p)) pkgs++;
                for (String p : vdb.suspectPkgs) if (p != null && seen.add(p)) pkgs++;
                names = vdb.certainNames.size() + vdb.suspectNames.size();
            }
            for (String p : MATCHED_PKGS) if (p != null && seen.add(p)) pkgs++;
            long fetchedAt = VirusDb.getCachedFetchTime();
            String version = "";
            if (fetchedAt > 0) {
                version = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                        java.util.Locale.ROOT).format(new java.util.Date(fetchedAt));
            }
            return new roro.stellar.manager.virusdb.VirusDbSyncStatus(
                    vdb != null && !vdb.isEmpty(),
                    version,
                    VirusDb.getLastSuccess(),
                    fetchedAt,
                    VirusDb.isRefreshing(),
                    oString(VirusDb.getLastError()),
                    POLLER_STARTED.get(),
                    PERIODIC_INTERVAL_MS,
                    !pushedSignature.isEmpty(),
                    pkgs,
                    names
            );
        } catch (Throwable tr) {
            Log.w(TAG, "syncStatus error", tr);
            return new roro.stellar.manager.virusdb.VirusDbSyncStatus(
                    false, "", 0L, 0L, false,
                    tr.getClass().getSimpleName(), false, PERIODIC_INTERVAL_MS,
                    false, 0, 0);
        }
    }

    
    public static boolean isReady(Context ctx) {
        if (ctx == null) return false;
        VirusDb.Data vdb = VirusDb.get(ctx);
        return vdb != null && !vdb.isEmpty();
    }

    
    public static String getVersion(Context ctx) {
        long t = VirusDb.getCachedFetchTime();
        return t > 0 ? String.valueOf(t) : "";
    }

    
    
    

    



    public static void onPackagesMatched(Context ctx, Collection<String> pkgs) {
        if (ctx == null || pkgs == null || pkgs.isEmpty()) return;
        boolean changed = false;
        for (String p : pkgs) {
            if (p == null) continue;
            String name = p.trim();
            if (name.isEmpty()) continue;
            if (VirusAutoScanner.isWhitelisted(ctx, name)) {
                if (MATCHED_PKGS.remove(name)) changed = true;
                continue;
            }
            if (MATCHED_PKGS.add(name)) changed = true;
        }
        if (!changed) return;
        saveMatched(ctx);
        Log.i(TAG, "已记录黑名单应用 " + MATCHED_PKGS.size() + " 个，准备推送内置特权");
        maybePushAsync(ctx);
    }

    
    public static void onPackageMatched(Context ctx, String pkg) {
        if (pkg == null) return;
        onPackagesMatched(ctx, Collections.singletonList(pkg));
    }

    
    public static boolean isMatchedPackage(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return false;
        if (VirusAutoScanner.isWhitelisted(ctx, pkg)) return false;
        loadMatched(ctx);
        return MATCHED_PKGS.contains(pkg.trim());
    }

    
    public static java.util.Set<String> matchedPackages(Context ctx) {
        if (ctx == null) return java.util.Collections.emptySet();
        loadMatched(ctx);
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String p : MATCHED_PKGS) {
            if (!VirusAutoScanner.isWhitelisted(ctx, p)) out.add(p);
        }
        return out;
    }

    
    public static void removeMatchedPackage(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return;
        if (MATCHED_PKGS.remove(pkg.trim())) {
            saveMatched(ctx);
            maybePushAsync(ctx);
        }
    }

    
    public static void pruneWhitelisted(Context ctx) {
        if (ctx == null) return;
        loadMatched(ctx);
        boolean changed = false;
        for (String p : new java.util.ArrayList<>(MATCHED_PKGS)) {
            if (p != null && VirusAutoScanner.isWhitelisted(ctx, p) && MATCHED_PKGS.remove(p)) {
                changed = true;
            }
        }
        if (changed) {
            saveMatched(ctx);
            maybePushAsync(ctx);
            Log.i(TAG, "已从命中记录移除白名单应用，剩余 " + MATCHED_PKGS.size() + " 个");
        }
    }

    private static void loadMatched(Context ctx) {
        synchronized (LOAD_LOCK) {
            if (matchedLoaded) return;
            try {
                SharedPreferences sp = prefs(ctx, PREF_MATCHED);
                if (sp != null) {
                    Set<String> saved = sp.getStringSet(K_MATCHED, null);
                    if (saved != null) {
                        for (String p : saved) {
                            if (p != null && !p.trim().isEmpty()) MATCHED_PKGS.add(p.trim());
                        }
                    }
                }
                
                if (MATCHED_PKGS.isEmpty()) {
                    java.io.File ext = ctx.getExternalFilesDir(null);
                    java.io.File f = ext == null ? null : new java.io.File(ext, "locker_pkgs.txt");
                    if (f != null && f.isFile()) {
                        try (java.io.BufferedReader br = new java.io.BufferedReader(
                                new java.io.InputStreamReader(
                                        new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = br.readLine()) != null) {
                                String p = line.trim();
                                if (!p.matches("[A-Za-z0-9_.]+")) continue;
                                try {
                                    ctx.getPackageManager().getApplicationInfo(p, 0);
                                    MATCHED_PKGS.add(p);
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                }
            } catch (Throwable tr) {
                Log.w(TAG, "读取黑名单应用列表失败", tr);
            }
            matchedLoaded = true;
        }
    }

    private static void saveMatched(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx, PREF_MATCHED);
            if (sp == null) return;
            sp.edit().putStringSet(K_MATCHED, new HashSet<>(MATCHED_PKGS)).apply();
        } catch (Throwable tr) {
            Log.w(TAG, "保存黑名单应用列表失败", tr);
        }
        try {
            java.io.File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            dir.mkdirs();
            java.io.File out = new java.io.File(dir, "locker_pkgs.txt");
            StringBuilder sb = new StringBuilder();
            for (String p : MATCHED_PKGS) if (p != null && !p.isEmpty()) sb.append(p).append('\n');
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out, false);
            try { fos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            finally { fos.close(); }
        } catch (Throwable ignored) {}
    }

    
    public static String statusJson(Context ctx) {
        try {
            VirusDb.Data vdb = ctx != null ? VirusDb.get(ctx) : null;
            Set<String> seen = new HashSet<>();
            if (vdb != null) {
                for (String p : vdb.certainPkgs) if (p != null) seen.add(p);
                for (String p : vdb.suspectPkgs) if (p != null) seen.add(p);
            }
            for (String p : MATCHED_PKGS) if (p != null) seen.add(p);
            int names = vdb == null ? 0 : vdb.certainNames.size() + vdb.suspectNames.size();
            long fetchedAt = VirusDb.getCachedFetchTime();
            JSONObject o = new JSONObject();
            o.put("ready", vdb != null && !vdb.isEmpty());
            o.put("loaded", loadedFromDisk);
            o.put("refreshing", VirusDb.isRefreshing());
            o.put("version", fetchedAt > 0 ? String.valueOf(fetchedAt) : "");
            o.put("updatedAt", fetchedAt > 0 ? String.valueOf(fetchedAt) : "");
            o.put("schema", "lists");
            o.put("lastFetch", fetchedAt);
            o.put("error", oString(VirusDb.getLastError()));
            o.put("certs", 0);
            o.put("packages", seen.size());
            o.put("names", names);
            o.put("apkSamples", 0);
            o.put("dexSamples", 0);
            o.put("assetSamples", 0);
            o.put("highTokens", 0);
            o.put("lowTokens", 0);
            o.put("structures", 0);
            o.put("patterns", 0);
            o.put("rules", 0);
            o.put("iocs", 0);
            o.put("allowlistCerts", 0);
            o.put("highTokenBlockMin", 0);
            o.put("pushedVersion", oString(pushedVersion));
            o.put("snapshotPushed", !pushedSignature.isEmpty());
            o.put("pushedSignature", oString(pushedSignature));
            o.put("snapshotPath", SNAPSHOT_PATH);
            o.put("periodic", POLLER_STARTED.get());
            o.put("pollIntervalMs", PERIODIC_INTERVAL_MS);
            o.put("pollCount", pollCount);
            o.put("lastPoll", lastPollAt);
            o.put("lastSuccess", VirusDb.getLastSuccess());
            return o.toString();
        } catch (Throwable tr) {
            Log.e(TAG, "statusJson error", tr);
            return "{\"ready\":false}";
        }
    }

    















    public static Verdict inspectApk(Context ctx, String pkg) {
        return inspectApk(ctx, pkg, 0L);
    }

    





    static Verdict inspectApk(Context ctx, String pkg, long deadlineMs) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return new Verdict(CLEAN, "", "参数为空", false);
        }
        ensureLoaded(ctx);
        Db d = cache;
        if (d == null || d.isEmpty()) {
            
            d = new Db();
            d.schema = "youlong/virus-db/builtin/1";
            d.version = "builtin-locker-1";
            addBuiltinTokens(d);
        }

        final PackageManager pm = ctx.getPackageManager();
        PackageInfo info;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            } else {
                
                info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "inspectApk: 读取包信息失败 " + pkg + " → " + tr.getMessage());
            return new Verdict(CLEAN, "", "无法读取包信息", false);
        }

        
        
        
        final String cacheKey = pkg + "|" + info.versionCode + "|" + info.lastUpdateTime + "|" + d.version;
        Verdict cached = VERDICT_CACHE.get(cacheKey);
        if (cached != null) return cached;
        verdictCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Verdict persisted = loadPersistedVerdict(verdictCtx, cacheKey);
        if (persisted != null) {
            VERDICT_CACHE.put(cacheKey, persisted);
            return persisted;
        }

        String sourceDir = null;
        try {
            if (info.applicationInfo != null) sourceDir = info.applicationInfo.sourceDir;
            if (sourceDir == null) {
                sourceDir = pm.getApplicationInfo(pkg, 0).sourceDir;
            }
        } catch (Throwable tr) {
            Log.w(TAG, "inspectApk: 读取 APK 路径失败 " + pkg + " → " + tr.getMessage());
        }

        
        Verdict warnVerdict = null;
        try {
            
            List<String> certShas = certSha256List(info);
            for (String sha : certShas) {
                if (d.allowlistCerts.contains(sha)) {
                    return remember(cacheKey, new Verdict(CLEAN, "", "证书在 allowlist，放行", false));
                }
            }
            for (String sha : certShas) {
                CertEntry ce = d.certs.get(sha);
                if (ce == null) continue;
                String why = dn(ce.displayName, ce.family) + "：签名证书命中";
                if (isBlock(ce.action)) {
                    return remember(cacheKey, new Verdict(BLOCK, ce.family, why, false));
                }
                if (warnVerdict == null) {
                    warnVerdict = new Verdict(WARN, ce.family, why + "（仅告警）", false);
                }
            }

            
            
            PkgEntry pkgEntry = d.packages.get(pkg);
            if (pkgEntry != null) {
                String why = dn(pkgEntry.displayName, pkgEntry.family) + "：包名命中";
                if (isBlock(pkgEntry.action)) {
                    return remember(cacheKey, new Verdict(BLOCK, pkgEntry.family, why, false));
                }
                if (warnVerdict == null) {
                    warnVerdict = new Verdict(WARN, pkgEntry.family, why + "（仅告警）", false);
                }
            }

            if (sourceDir == null) {
                return remember(cacheKey, warnVerdict != null
                        ? warnVerdict
                        : new Verdict(CLEAN, "", "无法读取 APK 文件", false));
            }            File apkFile = new File(sourceDir);
            if (!apkFile.isFile()) {
                return remember(cacheKey, warnVerdict != null
                        ? warnVerdict
                        : new Verdict(CLEAN, "", "APK 文件不存在", false));
            }

            
            
            
            
            if (!d.apkSamples.isEmpty()
                    && apkFile.length() <= APK_HASH_MAX_BYTES
                    && apkSizeMayMatch(d, apkFile.length())) {
                if (expired(deadlineMs)) return truncatedVerdict();
                String apkSha = sha256File(apkFile);
                ApkEntry ae = apkSha == null ? null : d.apkSamples.get(apkSha);
                if (ae != null) {
                    String why = dn(ae.displayName, ae.family) + "：APK 哈希命中";
                    if (isBlock(ae.action)) {
                        return remember(cacheKey, new Verdict(BLOCK, ae.family, why, false));
                    }
                    if (warnVerdict == null) {
                        warnVerdict = new Verdict(WARN, ae.family, why + "（仅告警）", false);
                    }
                }
            } else if (apkFile.length() > APK_HASH_MAX_BYTES) {
                Log.i(TAG, "APK 超过 150MB，跳过整包哈希: " + pkg + " (" + apkFile.length() + ")");
            }

            
            ZipFile zip = null;
            try {
                zip = new ZipFile(apkFile);

                
                List<ZipEntry> dexEntries = new ArrayList<>();
                int fwCount = 0;
                boolean hasArsclib = false;
                boolean hasP12 = false;
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry ze = en.nextElement();
                    if (ze == null) continue;
                    String name = ze.getName();
                    if (name == null || ze.isDirectory()) continue;
                    if (DEX_ENTRY.matcher(name).matches()) {
                        dexEntries.add(ze);
                    } else if (name.startsWith("frameworks/android/android-") && name.endsWith(".apk")) {
                        fwCount++;
                    } else if (name.equals("arsclib.properties") || name.endsWith("/arsclib.properties")) {
                        hasArsclib = true;
                    } else if (name.startsWith("assets/") && name.endsWith(".p12")) {
                        hasP12 = true;
                    }
                }
                final int dexCount = dexEntries.size();

                
                
                if (!d.dexSamples.isEmpty()) {
                    for (int i = 0; i < dexEntries.size(); i++) {
                        if (expired(deadlineMs)) return truncatedVerdict();
                        ZipEntry ze = dexEntries.get(i);
                        String sha = sha256Stream(zip, ze);
                        DexEntry de = sha == null ? null : d.matchDex(ze.getName(), sha);
                        if (de == null) continue;
                        String why = dn(de.displayName, de.family) + "：DEX 哈希命中（" + de.name + "）";
                        if (isBlock(de.action)) {
                            return remember(cacheKey, new Verdict(BLOCK, de.family, why, false));
                        }
                        if (warnVerdict == null) {
                            warnVerdict = new Verdict(WARN, de.family, why + "（仅告警）", false);
                        }
                    }
                }

                
                for (int i = 0; i < d.assetSamples.size(); i++) {
                    if (expired(deadlineMs)) return truncatedVerdict();
                    AssetEntry ae = d.assetSamples.get(i);
                    ZipEntry ze = zip.getEntry(ae.path);
                    if (ze == null || ze.isDirectory()) continue;
                    String sha = sha256Stream(zip, ze);
                    if (sha == null || !sha.equalsIgnoreCase(ae.sha256)) continue;
                    String why = dn(ae.displayName, ae.family) + "：关键资产哈希命中（" + ae.path + "）";
                    if (isBlock(ae.action)) {
                        return remember(cacheKey, new Verdict(BLOCK, ae.family, why, false));
                    }
                    if (warnVerdict == null) {
                        warnVerdict = new Verdict(WARN, ae.family, why + "（仅告警）", false);
                    }
                }

                
                int maxHigh = 0;
                String highFamily = "";
                String highDisplay = "";
                boolean lowHit = false;
                String lowFamily = "";
                String lowDisplay = "";
                TokenScan ts = null;
                if (!d.highTokens.isEmpty() || !d.lowTokens.isEmpty()) {
                    ts = scanTokens(zip, d, deadlineMs);
                    for (Map.Entry<String, Integer> e : ts.highByFamily.entrySet()) {
                        int n = e.getValue() == null ? 0 : e.getValue().intValue();
                        if (n > maxHigh) {
                            maxHigh = n;
                            highFamily = e.getKey();
                            highDisplay = ts.displayOf(highFamily, d);
                        }
                    }
                    for (Map.Entry<String, Integer> e : ts.lowByFamily.entrySet()) {
                        int n = e.getValue() == null ? 0 : e.getValue().intValue();
                        if (n > 0) {
                            lowHit = true;
                            if (lowFamily.isEmpty()) {
                                lowFamily = e.getKey();
                                lowDisplay = ts.displayOf(lowFamily, d);
                            }
                        }
                    }
                }

                if (maxHigh >= d.highTokenBlockMin) {
                    return remember(cacheKey, new Verdict(BLOCK, highFamily,
                            dn(highDisplay, highFamily) + "：高特异字符串命中 " + maxHigh + " 个", false));
                }
                if (maxHigh == 1 && warnVerdict == null) {
                    warnVerdict = new Verdict(WARN, highFamily,
                            dn(highDisplay, highFamily) + "：高特异字符串命中 1 个（仅告警）", false);
                }

                
                int weak = 0;
                String weakFamily = "";
                String weakDisplay = "";
                for (int i = 0; i < d.structures.size(); i++) {
                    StructSig ss = d.structures.get(i);
                    if (ss.matches(dexCount, fwCount, hasArsclib, hasP12)) {
                        weak++;
                        if (weakFamily.isEmpty()) {
                            weakFamily = ss.family;
                            weakDisplay = ss.displayName;
                        }
                    }
                }
                for (int i = 0; i < d.patterns.size(); i++) {
                    PkgPattern pp = d.patterns.get(i);
                    if (pp.matches(pkg)) {
                        weak++;
                        if (weakFamily.isEmpty()) {
                            weakFamily = pp.family;
                            weakDisplay = pp.displayName;
                        }
                    }
                }
                if (lowHit) {
                    weak++;
                    if (weakFamily.isEmpty()) {
                        weakFamily = lowFamily;
                        weakDisplay = lowDisplay;
                    }
                }

                
                if (maxHigh == 0 && weak >= 2) {
                    return remember(cacheKey, new Verdict(WARN, weakFamily,
                            dn(weakDisplay, weakFamily) + "：弱信号累计 " + weak + " 项（结构/包名形态/通用字符串）", false));
                }
                if (warnVerdict != null) {
                    return remember(cacheKey, warnVerdict);
                }
                if (ts != null && ts.truncated) {
                    
                    return truncatedVerdict();
                }
                String cleanWhy = weak > 0 ? "未命中特征（弱信号 " + weak + " 项）" : "未命中特征";
                return remember(cacheKey, new Verdict(CLEAN, weakFamily, cleanWhy, false));
            } finally {
                if (zip != null) {
                    try { zip.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "inspectApk: 内容检测异常 " + pkg + " → " + tr.getClass().getSimpleName(), tr);
            return new Verdict(CLEAN, "", "内容检测异常（已忽略）", false);
        }
    }

    















    public static String snapshotJson(Context ctx) {
        try {
            ensureLoaded(ctx);
            VirusDb.Data vdb = VirusDb.get(ctx);
            long fetchedAt = VirusDb.getCachedFetchTime();
            JSONObject root = new JSONObject();
            root.put("schema", SNAPSHOT_SCHEMA);
            root.put("version", fetchedAt > 0 ? String.valueOf(fetchedAt) : "lists");
            root.put("updated_at", fetchedAt > 0 ? String.valueOf(fetchedAt) : "");

            JSONObject policy = new JSONObject();
            policy.put("high_token_block_min", 2);
            policy.put("weak_only_action", "warn");
            policy.put("fuzzy_action", "warn");
            root.put("decision_policy", policy);

            root.put("allowlist_certs", new JSONArray());
            
            root.put("certs", new JSONArray());

            
            JSONArray packages = new JSONArray();
            Set<String> addedPkgs = new HashSet<>();
            if (vdb != null) {
                addPackages(packages, addedPkgs, vdb.certainPkgs);
                addPackages(packages, addedPkgs, vdb.suspectPkgs);
            }
            for (String p : MATCHED_PKGS) {
                if (VirusAutoScanner.isWhitelisted(ctx, p)) continue;
                addPackage(packages, addedPkgs, p, "Matched");
            }
            root.put("packages", packages);

            
            JSONArray names = new JSONArray();
            Set<String> addedNames = new HashSet<>();
            if (vdb != null) {
                addNames(names, addedNames, vdb.certainNames);
                addNames(names, addedNames, vdb.suspectNames);
            }
            root.put("names", names);

            
            root.put("rules", new JSONArray());

            return root.toString();
        } catch (Throwable tr) {
            Log.e(TAG, "snapshotJson error", tr);
            return "{}";
        }
    }

    private static void addPackages(JSONArray arr, Set<String> added, Set<String> pkgs) {
        if (pkgs == null) return;
        for (String p : pkgs) addPackage(arr, added, p, "VirusDb");
    }

    private static void addPackage(JSONArray arr, Set<String> added, String pkg, String family) {
        if (pkg == null) return;
        String name = pkg.trim();
        if (name.isEmpty() || !added.add(name)) return;
        try {
            JSONObject o = new JSONObject();
            o.put("package_name", name);
            o.put("action", "block");
            o.put("family", family);
            arr.put(o);
        } catch (Throwable ignored) {}
    }

    private static void addNames(JSONArray arr, Set<String> added, Set<String> names) {
        if (names == null) return;
        for (String n : names) {
            if (n == null) continue;
            String name = n.trim();
            if (name.isEmpty()) continue;
            String key = name.toLowerCase(Locale.ROOT);
            if (!added.add(key)) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("action", "block");
                o.put("family", "VirusDb");
                arr.put(o);
            } catch (Throwable ignored) {}
        }
    }

    









    public static void pushSnapshot(Context ctx) {
        if (ctx == null) return;
        try {
            ensureLoaded(ctx);
            
            VirusDb.Data vdb = VirusDb.get(ctx);
            if ((vdb == null || vdb.isEmpty()) && MATCHED_PKGS.isEmpty()) return;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                Log.i(TAG, "内置特权未就绪，暂不推送特征库快照");
                return;
            }
            String json = snapshotJson(ctx);
            if (json == null || json.length() <= 2 || "{}".equals(json)) {
                Log.w(TAG, "快照 JSON 为空，跳过推送");
                return;
            }
            
            
            String sig = oString(sha256Bytes(json.getBytes(StandardCharsets.UTF_8)));
            if (!sig.isEmpty() && sig.equals(pushedSignature)) return;
            boolean ok = StellarUtils.writeVirusSnapshot(json);
            if (ok) {
                pushedSignature = sig;
                long fetchedAt = VirusDb.getCachedFetchTime();
                pushedVersion = fetchedAt > 0 ? String.valueOf(fetchedAt) : "lists";
                Log.i(TAG, "黑名单快照已推送: " + SNAPSHOT_PATH
                        + " (" + json.length() + " 字节, fetchTime=" + fetchedAt + ")");
            } else {
                Log.w(TAG, "特征库快照推送失败（下次重试）");
            }
        } catch (Throwable tr) {
            Log.w(TAG, "pushSnapshot error", tr);
        }
    }

    
    
    

    
    private static Db parse(String rawDb, String rawRules) {
        if (rawDb == null) return null;
        String text = stripBom(rawDb).trim();
        if (text.isEmpty()) return null;

        Db d = new Db();
        try {
            JSONObject root = new JSONObject(text);

            d.schema = str(root, "schema");
            d.version = str(root, "version");
            d.updatedAt = str(root, "updated_at");

            JSONObject policy = root.optJSONObject("decision_policy");
            if (policy != null) {
                d.highTokenBlockMin = policy.optInt("high_token_block_min", 2);
                if (d.highTokenBlockMin < 1) d.highTokenBlockMin = 1;
                String weak = str(policy, "weak_only_action");
                if (!weak.isEmpty()) d.weakOnlyAction = weak;
                String fuzzy = str(policy, "fuzzy_action");
                if (!fuzzy.isEmpty()) d.fuzzyAction = fuzzy;
                JSONArray ss = policy.optJSONArray("strong_signals");
                if (ss != null) {
                    for (int i = 0; i < ss.length(); i++) {
                        String s = oString(ss.optString(i, "")).trim();
                        if (!s.isEmpty()) d.strongSignals.add(s);
                    }
                }
            }

            JSONArray families = root.optJSONArray("families");
            if (families != null) {
                for (int i = 0; i < families.length(); i++) {
                    JSONObject f = families.optJSONObject(i);
                    if (f != null) parseFamily(d, f);
                }
            }

            JSONArray allow = root.optJSONArray("allowlist_certs");
            if (allow != null) {
                for (int i = 0; i < allow.length(); i++) {
                    String sha = lower(oString(allow.optString(i, "")).trim());
                    if (!sha.isEmpty()) d.allowlistCerts.add(sha);
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "virus-db.json 解析失败", tr);
            return null;
        }

        
        addBuiltinTokens(d);

        
        
        
        if (d.schema.isEmpty() || !d.schema.startsWith("youlong/virus-db/")) {
            Log.w(TAG, "virus-db.json schema 不合法，拒绝使用: " + d.schema);
            return null;
        }
        if (d.version.isEmpty() || d.isEmpty()) {
            Log.w(TAG, "virus-db.json 缺少 version/families，按解析失败处理");
            return null;
        }

        
        if (rawRules != null && !rawRules.trim().isEmpty()) {
            try {
                JSONObject root = new JSONObject(stripBom(rawRules).trim());
                JSONArray rules = root.optJSONArray("rules");
                if (rules != null) {
                    for (int i = 0; i < rules.length(); i++) {
                        JSONObject o = rules.optJSONObject(i);
                        if (o == null) continue;
                        Rule r = ruleOf(o, "", "");
                        mergeRule(d, r);
                    }
                }
            } catch (Throwable tr) {
                Log.w(TAG, "virus-db-rules.json 解析失败", tr);
                return null;
            }
        }

        return d;
    }

    
    private static void parseFamily(Db d, JSONObject f) {
        String family = str(f, "family");
        if (family.isEmpty()) return;
        String display = str(f, "display_name");
        if (display.isEmpty()) display = family;
        String action = orDefault(str(f, "action"), "block");
        
        d.familySeverity.put(family, orDefault(str(f, "severity"), "medium"));

        
        JSONArray certs = f.optJSONArray("certs");
        if (certs != null) {
            for (int i = 0; i < certs.length(); i++) {
                JSONObject c = certs.optJSONObject(i);
                if (c == null) continue;
                String sha = lower(str(c, "sha256"));
                if (sha.isEmpty()) continue;
                CertEntry entry = new CertEntry(sha, orDefault(str(c, "action"), action), family, display);
                CertEntry old = d.certs.get(sha);
                
                if (old == null || (!isBlock(old.action) && isBlock(entry.action))) {
                    d.certs.put(sha, entry);
                }
            }
        }

        
        JSONArray pkgs = f.optJSONArray("packages");
        if (pkgs != null) {
            for (int i = 0; i < pkgs.length(); i++) {
                JSONObject p = pkgs.optJSONObject(i);
                if (p == null) continue;
                String name = str(p, "package_name");
                if (name.isEmpty()) continue;
                PkgEntry entry = new PkgEntry(name, orDefault(str(p, "action"), action), family, display);
                PkgEntry old = d.packages.get(name);
                if (old == null || (!isBlock(old.action) && isBlock(entry.action))) {
                    d.packages.put(name, entry);
                }
            }
        }

        
        JSONArray apks = f.optJSONArray("apk_samples");
        if (apks != null) {
            for (int i = 0; i < apks.length(); i++) {
                JSONObject a = apks.optJSONObject(i);
                if (a == null) continue;
                String sha = lower(str(a, "sha256"));
                if (sha.isEmpty()) continue;
                long fileSize = a.optLong("file_size", -1L);
                ApkEntry entry = new ApkEntry(sha,
                        orDefault(str(a, "action"), action), family, display, fileSize);
                ApkEntry old = d.apkSamples.get(sha);
                if (old == null || (!isBlock(old.action) && isBlock(entry.action))) {
                    d.apkSamples.put(sha, entry);
                }
            }
        }

        
        JSONObject content = f.optJSONObject("content");
        if (content != null) {
            
            JSONObject dex = content.optJSONObject("dex_sha256");
            if (dex != null) {
                java.util.Iterator<String> it = dex.keys();
                while (it != null && it.hasNext()) {
                    String name = it.next();
                    String sha = lower(oString(dex.optString(name, "")).trim());
                    if (name == null || name.isEmpty() || sha.isEmpty()) continue;
                    d.dexSamples.add(new DexEntry(name, sha,
                            orDefault(str(content, "action"), action), family, display));
                }
            }

            
            JSONObject assets = content.optJSONObject("asset_sha256");
            if (assets != null) {
                java.util.Iterator<String> it = assets.keys();
                while (it != null && it.hasNext()) {
                    String path = it.next();
                    String sha = lower(oString(assets.optString(path, "")).trim());
                    if (path == null || path.isEmpty() || sha.isEmpty()) continue;
                    d.assetSamples.add(new AssetEntry(path, sha,
                            orDefault(str(content, "action"), action), family, display));
                }
            }

            
            JSONObject pattern = content.optJSONObject("package_pattern");
            if (pattern != null) {
                PkgPattern pp = new PkgPattern();
                pp.segments = pattern.optInt("segments", -1);
                JSONArray lengths = pattern.optJSONArray("lengths");
                if (lengths != null && lengths.length() > 0) {
                    pp.lengths = new int[lengths.length()];
                    for (int i = 0; i < lengths.length(); i++) {
                        pp.lengths[i] = lengths.optInt(i, -1);
                    }
                }
                pp.charset = str(pattern, "charset");
                pp.action = orDefault(str(content, "action"), action);
                pp.family = family;
                pp.displayName = display;
                d.patterns.add(pp);
            }

            
            JSONObject structure = content.optJSONObject("structure");
            if (structure != null) {
                StructSig ss = new StructSig();
                ss.dexCount = structure.has("dex_count") ? structure.optInt("dex_count", -1) : -1;
                ss.fwCount = structure.has("frameworks_android_count")
                        ? structure.optInt("frameworks_android_count", -1) : -1;
                ss.hasArsclib = structure.has("has_arsclib")
                        ? (structure.optBoolean("has_arsclib", false) ? 1 : 0) : -1;
                ss.hasP12 = structure.has("has_p12_asset")
                        ? (structure.optBoolean("has_p12_asset", false) ? 1 : 0) : -1;
                ss.action = orDefault(str(content, "action"), action);
                ss.family = family;
                ss.displayName = display;
                d.structures.add(ss);
            }

            
            JSONObject tokens = content.optJSONObject("string_tokens");
            if (tokens != null) {
                String tokenAction = orDefault(str(content, "action"), action);
                JSONArray high = tokens.optJSONArray("high");
                if (high != null) {
                    for (int i = 0; i < high.length(); i++) {
                        String t = oString(high.optString(i, "")).trim();
                        if (!t.isEmpty()) d.highTokens.add(new TokenEntry(t, tokenAction, family, display));
                    }
                }
                JSONArray low = tokens.optJSONArray("low");
                if (low != null) {
                    for (int i = 0; i < low.length(); i++) {
                        String t = oString(low.optString(i, "")).trim();
                        if (!t.isEmpty()) d.lowTokens.add(new TokenEntry(t, tokenAction, family, display));
                    }
                }
            }
        }

        
        JSONArray rules = f.optJSONArray("behavior_rules");
        if (rules != null) {
            for (int i = 0; i < rules.length(); i++) {
                JSONObject o = rules.optJSONObject(i);
                if (o == null) continue;
                mergeRule(d, ruleOf(o, family, display));
            }
        }

        
        JSONArray iocs = f.optJSONArray("iocs");
        if (iocs != null) {
            for (int i = 0; i < iocs.length(); i++) {
                JSONObject o = iocs.optJSONObject(i);
                if (o == null) continue;
                d.iocs.add(new Ioc(str(o, "type"), str(o, "value"), str(o, "description"), family));
            }
        }
    }

    
    private static Rule ruleOf(JSONObject o, String family, String display) {
        Rule r = new Rule();
        r.id = str(o, "id");
        r.family = str(o, "family");
        if (r.family.isEmpty()) r.family = family == null ? "" : family;
        r.displayName = display == null ? "" : display;
        r.kind = orDefault(str(o, "kind"), "token");
        r.pattern = str(o, "pattern");
        r.weight = o.optInt("weight", 0);
        r.action = orDefault(str(o, "action"), "warn");
        r.description = str(o, "description");
        return r;
    }

    
    private static void mergeRule(Db d, Rule r) {
        if (r == null || r.id.isEmpty() || r.pattern.isEmpty()) return;
        Rule old = d.rules.get(r.id);
        if (old == null) {
            d.rules.put(r.id, r);
            return;
        }
        if (old.family.isEmpty() && !r.family.isEmpty()) old.family = r.family;
        if (old.displayName.isEmpty() && !r.displayName.isEmpty()) old.displayName = r.displayName;
    }

    
    
    

    
    private static final class TokenScan {
        final Map<String, Integer> highByFamily = new HashMap<>();
        final Map<String, Integer> lowByFamily = new HashMap<>();
        final Map<String, String> familyDisplay = new HashMap<>();
        long bytesScanned = 0L;
        boolean truncated = false;

        String displayOf(String family, Db d) {
            String dn = familyDisplay.get(family);
            if (dn != null && !dn.isEmpty()) return dn;
            
            for (int i = 0; i < d.highTokens.size(); i++) {
                TokenEntry t = d.highTokens.get(i);
                if (t.family.equals(family)) return t.displayName;
            }
            return family;
        }
    }

    







    private static TokenScan scanTokens(ZipFile zip, Db d, long deadlineMs) {
        TokenScan r = new TokenScan();
        Set<String> hitHigh = new HashSet<>();
        Set<String> hitLow = new HashSet<>();
        
        int maxTokenBytes = 1;
        for (int i = 0; i < d.highTokens.size(); i++) {
            int len = d.highTokens.get(i).token.getBytes(StandardCharsets.UTF_8).length;
            if (len > maxTokenBytes) maxTokenBytes = len;
        }
        for (int i = 0; i < d.lowTokens.size(); i++) {
            int len = d.lowTokens.get(i).token.getBytes(StandardCharsets.UTF_8).length;
            if (len > maxTokenBytes) maxTokenBytes = len;
        }
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                if (r.bytesScanned >= TOKEN_SCAN_MAX_BYTES) { r.truncated = true; break; }
                if (expired(deadlineMs)) { r.truncated = true; break; }
                ZipEntry ze = en.nextElement();
                if (ze == null || ze.isDirectory()) continue;
                String name = ze.getName();
                if (name == null || !matchTokenSuffix(name)) continue;

                InputStream in = null;
                try {
                    in = zip.getInputStream(ze);
                    if (in == null) continue;
                    scanEntryStream(in, d, r, hitHigh, hitLow, maxTokenBytes, deadlineMs);
                } catch (Throwable tr) {
                    Log.w(TAG, "token 扫描条目失败: " + name, tr);
                } finally {
                    closeQuietly(in);
                }
                if (r.truncated) break;
            }
        } catch (Throwable tr) {
            Log.w(TAG, "token 扫描失败", tr);
            r.truncated = true;
        }
        return r;
    }

    
    private static void scanEntryStream(InputStream in, Db d, TokenScan r,
                                        Set<String> hitHigh, Set<String> hitLow,
                                        int maxTokenBytes, long deadlineMs) throws java.io.IOException {
        final int overlap = Math.max(0, maxTokenBytes - 1);
        final int chunk = 256 * 1024;
        byte[] buf = new byte[chunk + overlap];
        int carry = 0;
        while (true) {
            if (r.bytesScanned >= TOKEN_SCAN_MAX_BYTES || expired(deadlineMs)) {
                r.truncated = true;
                return;
            }
            int want = (int) Math.min((long) chunk, TOKEN_SCAN_MAX_BYTES - r.bytesScanned);
            if (want <= 0) {
                r.truncated = true;
                return;
            }
            int n = in.read(buf, carry, want);
            if (n <= 0) return;
            int total = carry + n;
            r.bytesScanned += n;
            matchTokenChunk(buf, total, d, r, hitHigh, hitLow);
            if (total > overlap) {
                System.arraycopy(buf, total - overlap, buf, 0, overlap);
                carry = overlap;
            } else {
                carry = total;
            }
        }
    }

    
    private static void matchTokenChunk(byte[] buf, int len, Db d, TokenScan r,
                                        Set<String> hitHigh, Set<String> hitLow) {
        String latin1 = null;
        for (int i = 0; i < d.highTokens.size(); i++) {
            TokenEntry t = d.highTokens.get(i);
            String key = t.family + "\u0000" + t.token;
            if (hitHigh.contains(key)) continue;
            boolean hit;
            if (t.ascii) {
                if (latin1 == null) latin1 = new String(buf, 0, len, StandardCharsets.ISO_8859_1);
                hit = latin1.contains(t.token);
            } else {
                hit = byteContains(buf, len, t.token.getBytes(StandardCharsets.UTF_8));
            }
            if (!hit) continue;
            hitHigh.add(key);
            r.familyDisplay.put(t.family, t.displayName);
            Integer c = r.highByFamily.get(t.family);
            r.highByFamily.put(t.family, c == null ? 1 : c.intValue() + 1);
        }
        for (int i = 0; i < d.lowTokens.size(); i++) {
            TokenEntry t = d.lowTokens.get(i);
            String key = t.family + "\u0000" + t.token;
            if (hitLow.contains(key)) continue;
            boolean hit;
            if (t.ascii) {
                if (latin1 == null) latin1 = new String(buf, 0, len, StandardCharsets.ISO_8859_1);
                hit = latin1.contains(t.token);
            } else {
                hit = byteContains(buf, len, t.token.getBytes(StandardCharsets.UTF_8));
            }
            if (!hit) continue;
            hitLow.add(key);
            r.familyDisplay.put(t.family, t.displayName);
            Integer c = r.lowByFamily.get(t.family);
            r.lowByFamily.put(t.family, c == null ? 1 : c.intValue() + 1);
        }
    }

    private static boolean matchTokenSuffix(String name) {
        for (int i = 0; i < TOKEN_SCAN_SUFFIX.length; i++) {
            if (name.endsWith(TOKEN_SCAN_SUFFIX[i])) return true;
        }
        return false;
    }

    
    private static boolean byteContains(byte[] hay, int hayLen, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hayLen < needle.length) return false;
        byte first = needle[0];
        int limit = hayLen - needle.length;
        for (int i = 0; i <= limit; i++) {
            if (hay[i] != first) continue;
            int j = 1;
            while (j < needle.length && hay[i + j] == needle[j]) j++;
            if (j == needle.length) return true;
        }
        return false;
    }

    
    private static String sha256Stream(ZipFile zip, ZipEntry ze) {
        InputStream in = null;
        try {
            in = zip.getInputStream(ze);
            if (in == null) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[IO_BUFFER];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return hex(md.digest());
        } catch (Throwable tr) {
            Log.w(TAG, "计算条目哈希失败: " + (ze == null ? "" : ze.getName()), tr);
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    
    private static String sha256File(File file) {
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[IO_BUFFER];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return hex(md.digest());
        } catch (Throwable tr) {
            Log.w(TAG, "计算文件哈希失败: " + (file == null ? "" : file.getPath()), tr);
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    
    private static List<String> certSha256List(PackageInfo info) {
        List<String> out = new ArrayList<>();
        try {
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (info != null && info.signingInfo != null) {
                    sigs = info.signingInfo.hasMultipleSigners()
                            ? info.signingInfo.getApkContentsSigners()
                            : info.signingInfo.getSigningCertificateHistory();
                }
            } else if (info != null) {
                
                sigs = info.signatures;
            }
            if (sigs == null) return out;
            for (int i = 0; i < sigs.length; i++) {
                Signature s = sigs[i];
                if (s == null) continue;
                String sha = sha256Bytes(s.toByteArray());
                if (sha != null && !sha.isEmpty()) out.add(sha);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "读取签名证书失败", tr);
        }
        return out;
    }

    private static String sha256Bytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(data));
        } catch (Throwable tr) {
            Log.w(TAG, "计算证书哈希失败", tr);
            return null;
        }
    }

    
    
    

    private static final class HttpResult {
        boolean ok = false;
        boolean notModified = false;
        String body = "";
        String etag = "";
        String error = "";
    }

    private static HttpResult httpGet(String url, String ifNoneMatch) {
        HttpResult r = new HttpResult();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            
            
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "YulongShield/9.2.9");
            conn.setRequestProperty("Accept-Charset", "UTF-8");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                r.notModified = true;
                r.etag = ifNoneMatch == null ? "" : ifNoneMatch;
                Log.d(TAG, "特征库未变更(304): " + url);
                return r;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                r.error = "HTTP " + code;
                Log.w(TAG, "特征库拉取失败(" + code + "): " + url);
                return r;
            }
            String etag = conn.getHeaderField("ETag");
            if (etag != null) r.etag = etag.trim();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            r.body = sb.toString();
            r.ok = true;
            return r;
        } catch (Throwable tr) {
            r.error = tr.getClass().getSimpleName()
                    + (tr.getMessage() == null ? "" : ": " + tr.getMessage());
            Log.w(TAG, "特征库拉取异常: " + url + " → " + tr.getMessage());
            return r;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    
    
    

    private static void ensureLoaded(Context ctx) {
        if (!loadedFromDisk) loadFromCache(ctx);
        if (!matchedLoaded) loadMatched(ctx);
    }

    private static SharedPreferences prefs(Context ctx) {
        return prefs(ctx, PREF);
    }

    private static SharedPreferences prefs(Context ctx, String name) {
        try {
            return ctx.getSharedPreferences(name, Context.MODE_PRIVATE);
        } catch (Throwable tr) {
            Log.w(TAG, "打开 SharedPreferences 失败", tr);
            return null;
        }
    }

    private static void saveFetchMeta(SharedPreferences sp, String error) {
        try {
            sp.edit()
                    .putLong(K_LAST_FETCH, lastFetch)
                    .putString(K_ERROR, error == null ? "" : error)
                    .apply();
        } catch (Throwable tr) {
            Log.w(TAG, "保存拉取状态失败", tr);
        }
    }

    
    private static void rollback(SharedPreferences sp, String oldDbRaw, String oldRulesRaw,
                                 String oldEtagDb, String oldEtagRules) {
        try {
            sp.edit()
                    .putString(K_RAW_DB, oldDbRaw == null ? "" : oldDbRaw)
                    .putString(K_RAW_RULES, oldRulesRaw == null ? "" : oldRulesRaw)
                    .putString(K_ETAG_DB, oldEtagDb == null ? "" : oldEtagDb)
                    .putString(K_ETAG_RULES, oldEtagRules == null ? "" : oldEtagRules)
                    .apply();
            Log.w(TAG, "已回滚到本地旧版特征库");
        } catch (Throwable tr) {
            Log.w(TAG, "回滚特征库失败", tr);
        }
    }

    private static String pickEtag(HttpResult r, String oldEtag) {
        if (r == null) return oldEtag == null ? "" : oldEtag;
        if (!r.ok || r.notModified) return oldEtag == null ? "" : oldEtag;
        return (r.etag == null || r.etag.isEmpty()) ? (oldEtag == null ? "" : oldEtag) : r.etag;
    }

    private static void maybePushAsync(final Context ctx) {
        try {
            
            VirusDb.Data vdb = VirusDb.get(ctx);
            if ((vdb == null || vdb.isEmpty()) && MATCHED_PKGS.isEmpty()) return;
            
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        pushSnapshot(ctx);
                    } catch (Throwable ignored) {
                        
                    }
                }
            }, "VirusContentDb-Push").start();
        } catch (Throwable tr) {
            Log.w(TAG, "maybePushAsync error", tr);
        }
    }

    
    private static Verdict remember(String key, Verdict v) {
        if (v != null && !v.truncated) {
            try {
                if (VERDICT_CACHE.size() > VERDICT_CACHE_MAX) VERDICT_CACHE.clear();
                VERDICT_CACHE.put(key, v);
                Context c = verdictCtx;
                if (c != null) persistVerdict(c, key, v);
            } catch (Throwable ignored) {}
        }
        return v;
    }

    
    
    

    
    private static void persistVerdict(Context ctx, String key, Verdict v) {
        try {
            SharedPreferences sp = verdictPrefs(ctx);
            if (sp == null) return;
            SharedPreferences.Editor ed = sp.edit();
            if (PERSISTED_COUNT.get() < 0) {
                PERSISTED_COUNT.set(sp.getAll().size());
            }
            if (PERSISTED_COUNT.incrementAndGet() > 1200) {
                ed.clear(); 
                PERSISTED_COUNT.set(1);
            }
            ed.putString(K_VERDICT_PREFIX + key,
                    v.level + "\u0001" + v.family + "\u0001" + v.reason);
            ed.apply();
        } catch (Throwable ignored) {}
    }

    private static SharedPreferences verdictPrefs(Context ctx) {
        SharedPreferences sp = verdictPrefs;
        if (sp == null) {
            sp = prefs(ctx, PREF_VERDICT);
            verdictPrefs = sp;
        }
        return sp;
    }

    private static Verdict loadPersistedVerdict(Context ctx, String key) {
        try {
            SharedPreferences sp = verdictPrefs(ctx);
            if (sp == null) return null;
            String val = sp.getString(K_VERDICT_PREFIX + key, null);
            if (val == null || val.isEmpty()) return null;
            String[] p = val.split("\u0001", 3);
            if (p.length < 3) return null;
            return new Verdict(Integer.parseInt(p[0]), p[1], p[2], false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    
    private static void clearPersistedVerdicts(Context ctx) {
        try {
            SharedPreferences sp = verdictPrefs(ctx);
            if (sp != null) {
                sp.edit().clear().apply();
                PERSISTED_COUNT.set(0);
            }
        } catch (Throwable ignored) {}
    }

    



    private static boolean apkSizeMayMatch(Db d, long size) {
        for (ApkEntry ae : d.apkSamples.values()) {
            if (ae.fileSize <= 0L || ae.fileSize == size) return true;
        }
        return false;
    }

    private static Verdict truncatedVerdict() {
        return new Verdict(CLEAN, "", "内容检测超出时间预算，结果不完整", true);
    }

    private static boolean expired(long deadlineMs) {
        return deadlineMs > 0L && System.currentTimeMillis() > deadlineMs;
    }

    private static boolean isBlock(String action) {
        return action != null && "block".equalsIgnoreCase(action.trim());
    }

    private static String dn(String displayName, String family) {
        String d = oString(displayName).trim();
        if (!d.isEmpty()) return d;
        String f = oString(family).trim();
        return f.isEmpty() ? "特征库" : f;
    }

    private static boolean sameText(String a, String b) {
        String x = a == null ? "" : a;
        String y = b == null ? "" : b;
        return x.equals(y);
    }

    private static String stripBom(String s) {
        if (s == null) return "";
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') return s.substring(1);
        return s;
    }

    private static String str(JSONObject o, String key) {
        if (o == null || key == null) return "";
        try {
            return oString(o.optString(key, "")).trim();
        } catch (Throwable tr) {
            return "";
        }
    }

    private static String orDefault(String v, String def) {
        return (v == null || v.isEmpty()) ? def : v;
    }

    
    private static String oString(String s) {
        if (s == null) return "";
        if ("null".equals(s)) return "";
        return s;
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) return;
        try { in.close(); } catch (Throwable ignored) {}
    }
}

package com.youlong.hd.gen10;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gen-10 待扫描对象（十代输入契约）。
 *
 * <p>输入遵循 fail-closed 纪律：构造即校验，非法输入直接抛异常，
 * 绝不带病进入管线。相比老版 ScanSubject 的三字段，Gen-10 携带六引擎
 * 所需的完整静态特征：
 * <ul>
 *   <li>哈希层：sha256 / dexSha256 列表 / 签名证书指纹</li>
 *   <li>结构层：dexHashCount / sizeBytes / 危险权限集</li>
 *   <li>语义层：嵌入 token（高特异字符串）/ 仿冒包名标志</li>
 * </ul>
 *
 * <p>不可变；集合字段防御性拷贝。
 */
public final class Gen10Subject {

    /** 文件路径（仅审计展示，不参与判定）。 */
    private final String path;

    /** 整包 SHA-256，64 字符小写十六进制；哈希引擎主匹配键。 */
    private final String sha256;

    /** 包名；普通文件可为空串。 */
    private final String packageName;

    /** 签名证书 SHA-256；未签名传空串。 */
    private final String signerSha256;

    /** 文件大小（字节）。 */
    private final long sizeBytes;

    /** DEX 文件哈希数量（结构异常信号）。 */
    private final int dexHashCount;

    /** 危险权限集（如 SEND_SMS / BIND_ACCESSIBILITY_SERVICE）。 */
    private final Set<String> dangerousPermissions;

    /** 高特异嵌入 token（可含通配特征片段）。 */
    private final List<String> embeddedTokens;

    /** 包名疑似仿冒热门应用（编辑距离近）但签名不一致。 */
    private final boolean popularPackageMimic;

    private Gen10Subject(Builder b) {
        this.path = b.path;
        this.sha256 = b.sha256;
        this.packageName = b.packageName;
        this.signerSha256 = b.signerSha256;
        this.sizeBytes = b.sizeBytes;
        this.dexHashCount = b.dexHashCount;
        this.dangerousPermissions = Collections.unmodifiableSet(new HashSet<>(b.dangerousPermissions));
        this.embeddedTokens = Collections.unmodifiableList(new ArrayList<>(b.embeddedTokens));
        this.popularPackageMimic = b.popularPackageMimic;
    }

    public String path() {
        return path;
    }

    public String sha256() {
        return sha256;
    }

    public String packageName() {
        return packageName;
    }

    public String signerSha256() {
        return signerSha256;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public int dexHashCount() {
        return dexHashCount;
    }

    public Set<String> dangerousPermissions() {
        return dangerousPermissions;
    }

    public List<String> embeddedTokens() {
        return embeddedTokens;
    }

    public boolean popularPackageMimic() {
        return popularPackageMimic;
    }

    public boolean isApk() {
        return path != null && path.toLowerCase(java.util.Locale.ROOT).endsWith(".apk");
    }

    public boolean isUnsignedApk() {
        return isApk() && (signerSha256 == null || signerSha256.isEmpty());
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 建造者：唯一合法构造途径，build() 时执行 fail-closed 校验。 */
    public static final class Builder {
        private String path = "";
        private String sha256 = "";
        private String packageName = "";
        private String signerSha256 = "";
        private long sizeBytes = 0L;
        private int dexHashCount = 0;
        private Set<String> dangerousPermissions = new HashSet<>();
        private List<String> embeddedTokens = new ArrayList<>();
        private boolean popularPackageMimic = false;

        public Builder path(String v) {
            this.path = v;
            return this;
        }

        public Builder sha256(String v) {
            this.sha256 = v;
            return this;
        }

        public Builder packageName(String v) {
            this.packageName = v;
            return this;
        }

        public Builder signerSha256(String v) {
            this.signerSha256 = v;
            return this;
        }

        public Builder sizeBytes(long v) {
            this.sizeBytes = v;
            return this;
        }

        public Builder dexHashCount(int v) {
            this.dexHashCount = v;
            return this;
        }

        public Builder dangerousPermissions(Set<String> v) {
            this.dangerousPermissions = v;
            return this;
        }

        public Builder addPermission(String permission) {
            this.dangerousPermissions.add(permission);
            return this;
        }

        public Builder embeddedTokens(List<String> v) {
            this.embeddedTokens = v;
            return this;
        }

        public Builder addToken(String token) {
            this.embeddedTokens.add(token);
            return this;
        }

        public Builder popularPackageMimic(boolean v) {
            this.popularPackageMimic = v;
            return this;
        }

        /** fail-closed：任何非法字段立刻拒绝，绝不猜测。 */
        public Gen10Subject build() {
            requireHex64(sha256, "sha256");
            if (signerSha256 != null && !signerSha256.isEmpty()) {
                requireHex64(signerSha256, "signerSha256");
            }
            if (sizeBytes < 0L) {
                throw new IllegalArgumentException("sizeBytes 必须非负：" + sizeBytes);
            }
            if (dexHashCount < 0) {
                throw new IllegalArgumentException("dexHashCount 必须非负：" + dexHashCount);
            }
            return new Gen10Subject(this);
        }

        private static void requireHex64(String v, String field) {
            if (v == null || v.length() != 64) {
                throw new IllegalArgumentException(field + " 必须为 64 字符十六进制");
            }
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if (!ok) {
                    throw new IllegalArgumentException(field + " 含非法字符：'" + c + "'");
                }
            }
        }
    }
}

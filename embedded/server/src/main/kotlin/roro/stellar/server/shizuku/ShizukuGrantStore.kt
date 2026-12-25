package roro.stellar.server.shizuku

import java.io.File

/**
 * Shizuku 兼容层的授权表（2026-11-08，喵喵喵~ 安全复核）。
 *
 * <p>落盘路径：`/data/local/tmp/stellar_guard/shizuku_grants.txt`
 * （server 是 shell uid，可写；App 侧可读，用来渲染授权页）。
 *
 * <p>格式：每行 `uid,package,granted,userServiceAllowed`：
 * - `granted=1`   该应用被用户允许「当 shell 客户端」，否则一律拒绝；
 * - `userServiceAllowed=1` 额外允许它用 `addUserService` 起 user service
 *   （那是它自己的 Java 代码以 shell 身份运行，绕开所有命令级审查，默认必须关）。
 *
 * <p>**文件不存在或对应包名没有条目 = 全拒**，绝不写默认放行。
 */
object ShizukuGrantStore {

    private const val GRANTS_FILE = "/data/local/tmp/stellar_guard/shizuku_grants.txt"

    /** 一次授权条目。 */
    data class Grant(
        val uid: Int,
        val packageName: String,
        val granted: Boolean,
        val userServiceAllowed: Boolean
    )

    private data class Snapshot(val loadedAt: Long, val grants: List<Grant>)

    @Volatile
    private var snapshot: Snapshot? = null

    /** 文件改动后最多 2 秒生效，避免每次 binder 调用都读盘。 */
    private const val CACHE_MS = 2000L

    private fun load(): List<Grant> {
        val now = System.currentTimeMillis()
        val cached = snapshot
        if (cached != null && now - cached.loadedAt < CACHE_MS) return cached.grants
        val list = ArrayList<Grant>()
        try {
            val f = File(GRANTS_FILE)
            if (f.isFile) {
                f.forEachLine { raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                    val parts = line.split(',')
                    if (parts.size < 3) return@forEachLine
                    val uid = parts[0].trim().toIntOrNull() ?: 0
                    val pkg = parts[1].trim()
                    val granted = parts[2].trim() == "1"
                    val userSvc = parts.size >= 4 && parts[3].trim() == "1"
                    if (pkg.isNotEmpty()) list.add(Grant(uid, pkg, granted, userSvc))
                }
            }
        } catch (_: Throwable) {
        }
        snapshot = Snapshot(now, list)
        return list
    }

    fun find(uid: Int, packageName: String?): Grant? {
        if (packageName.isNullOrEmpty()) return null
        return load().firstOrNull { it.packageName == packageName }
    }

    /** 该应用能否当 shell 客户端（默认 false）。 */
    fun isGranted(uid: Int, packageName: String?): Boolean =
        find(uid, packageName)?.granted == true

    /** 该应用能否用 addUserService（默认 false，必须单独开关）。 */
    fun isUserServiceAllowed(uid: Int, packageName: String?): Boolean =
        find(uid, packageName)?.let { it.granted && it.userServiceAllowed } == true

    fun invalidate() {
        snapshot = null
    }
}

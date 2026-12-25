package roro.stellar.server.util

import android.app.ActivityThread
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.os.ServiceManager
import rikka.hidden.compat.PackageManagerApis
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

object PackageManagerCompat {
    private const val TAG = "PackageManagerCompat"
    private const val DEVICE_ID_DEFAULT = 0
    private const val PARCELED_LIST_SLICE = "android.content.pm.ParceledListSlice"
    private val LOGGER = Logger(TAG)

    private val systemPackageManager by lazy(LazyThreadSafetyMode.NONE) {
        ActivityThread.systemMain().systemContext.packageManager
    }

    /**
     * V19：newProcess 可能从 Binder 线程进入，而 ActivityThread.systemMain()
     * 内部会创建 Handler，Binder 线程没有 Looper 会直接抛
     * “Can't create handler inside thread ... that has not called Looper.prepare()”。
     *
     * 在 stellar_server 的主线程（已经 prepareMainLooper）先把它初始化好，
     * 之后 Binder 线程只会读取已初始化的值。
     */
    fun preload() {
        // 2026-12-06：MIUI 上 ActivityThread.systemMain() 会因
        // /data/system/theme_config/theme_compatibility.xml 不存在直接抛异常，
        // 不能让它阻断 ServerBootstrap 启动。
        // 2026-12-12：但也不能“只打日志不初始化”——之前就是这么写的，结果第一个
        // newProcess 在 Binder 线程触发懒加载，抛
        // “Can't create handler inside thread ... Looper.prepare()”，
        // 应用名称解析每次都失败（名称库黑名单失效）并刷堆栈。
        // 现在在服务端主线程（已 prepareMainLooper）真正初始化一次，失败再按需重试。
        try {
            systemPackageManager
            LOGGER.i("systemPackageManager 预加载完成")
        } catch (t: Throwable) {
            LOGGER.w(t, "systemPackageManager 预加载失败（后续按需重试）")
        }
    }

    private val packageManagerService by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { obtainPackageManagerService() }.getOrNull()
    }

    fun getPackageInfo(packageName: String, flags: Long, userId: Int): PackageInfo? {
        return try {
            PackageManagerApis.getPackageInfoNoThrow(packageName, flags, userId)
        } catch (_: Throwable) {
            tryReflectPackageInfo(packageName, flags, userId)
        }
    }

    fun getApplicationInfo(packageName: String, flags: Long, userId: Int): ApplicationInfo? {
        return try {
            PackageManagerApis.getApplicationInfoNoThrow(packageName, flags, userId)
        } catch (_: Throwable) {
            tryReflectApplicationInfo(packageName, flags, userId)
        }
    }

    /**
     * 2026-10-25：取应用显示名称（用于「名称库」黑名单匹配）。
     * 拿不到返回 null，不影响其它判定。
     */
    fun getApplicationLabel(packageName: String, userId: Int): String? {
        return try {
            val ai = getApplicationInfo(packageName, 0, userId) ?: return null
            ai.loadLabel(systemPackageManager)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            LOGGER.w(t, "读取应用名称失败: %s", packageName)
            null
        }
    }

    fun getInstalledPackagesNoThrow(flags: Long, userId: Int): List<PackageInfo?> {
        return try {
            getInstalledPackages(flags, userId) ?: emptyList()
        } catch (tr: Throwable) {
            LOGGER.w(tr, "getInstalledPackages failed")
            emptyList()
        }
    }

    fun getInstalledPackages(flags: Long, userId: Int): List<PackageInfo?>? {
        val queryFlags = flags or PackageManager.MATCH_ALL.toLong()

        return try {
            val service = packageManagerService ?: return PackageManagerApis.getInstalledPackagesNoThrow(queryFlags, userId)
            val method = findGetInstalledPackagesMethod(service)
                ?: return PackageManagerApis.getInstalledPackagesNoThrow(queryFlags, userId)
            val result = if (Build.VERSION.SDK_INT >= 33) {
                invokeMethod(service, method, queryFlags, userId)
            } else {
                invokeMethod(service, method, queryFlags.toInt(), userId)
            }
            unwrapPackageInfoList(result)
        } catch (tr: Throwable) {
            LOGGER.w(tr, "getInstalledPackages fallback failed")
            PackageManagerApis.getInstalledPackagesNoThrow(queryFlags, userId)
        }
    }

    private fun tryReflectPackageInfo(packageName: String, flags: Long, userId: Int): PackageInfo? {
        return try {
            val methodHolder = findPackageManagerMethod("getPackageInfo", 3, 4)
                ?: return null
            invokeMethod(methodHolder.first, methodHolder.second, packageName, flags, userId) as? PackageInfo
        } catch (tr: Throwable) {
            LOGGER.w(tr, "getPackageInfo fallback failed")
            null
        }
    }

    private fun tryReflectApplicationInfo(packageName: String, flags: Long, userId: Int): ApplicationInfo? {
        return try {
            val methodHolder = findPackageManagerMethod("getApplicationInfo", 3, 4)
                ?: return null
            invokeMethod(methodHolder.first, methodHolder.second, packageName, flags, userId) as? ApplicationInfo
        } catch (tr: Throwable) {
            LOGGER.w(tr, "getApplicationInfo fallback failed")
            null
        }
    }

    private fun obtainPackageManagerService(): Any {
        val binder = ServiceManager.getService("package")
        val stubClass = Class.forName($$"android.content.pm.IPackageManager$Stub")
        return checkNotNull(
            stubClass.getDeclaredMethod("asInterface", IBinder::class.java).invoke(null, binder)
        )
    }

    private fun findPackageManagerMethod(name: String, vararg parameterCounts: Int): Pair<Any, Method>? {
        packageManagerService?.javaClass?.methods?.firstOrNull { method ->
            method.name == name && parameterCounts.contains(method.parameterTypes.size)
        }?.let { return packageManagerService!! to it }

        return null
    }

    private fun findGetInstalledPackagesMethod(receiver: Any): Method? {
        val expectedFlagsType = if (Build.VERSION.SDK_INT >= 33) {
            Long::class.javaPrimitiveType
        } else {
            Int::class.javaPrimitiveType
        }
        return receiver.javaClass.methods.firstOrNull { method ->
            method.name == "getInstalledPackages" &&
                    method.parameterTypes.size in 2..3 &&
                    method.parameterTypes[0] == expectedFlagsType &&
                    method.parameterTypes[1] == Int::class.javaPrimitiveType
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun unwrapPackageInfoList(result: Any?): List<PackageInfo?> {
        if (result == null) {
            return emptyList()
        }
        if (result is List<*>) {
            return result as List<PackageInfo?>
        }

        val resultClassName = result.javaClass.name
        if (resultClassName.startsWith(PARCELED_LIST_SLICE) || resultClassName.contains("PackageInfoList")) {
            val list = result.javaClass.getMethod("getList").invoke(result)
            return list as? List<PackageInfo?> ?: emptyList()
        }

        throw IllegalStateException("Unsupported getInstalledPackages return type: $resultClassName")
    }

    private fun invokeMethod(receiver: Any, method: Method, vararg args: Any?): Any? {
        val actualArgs: Array<out Any?> = if (method.parameterTypes.size == args.size + 1) {
            arrayOf(*args, DEVICE_ID_DEFAULT)
        } else {
            args
        }
        return try {
            method.invoke(receiver, *actualArgs)
        } catch (e: InvocationTargetException) {
            when (val cause = e.cause) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                is RemoteException -> throw cause
                else -> throw e
            }
        }
    }
}

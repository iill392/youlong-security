// 界面逻辑
package com.youlong.hd

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import roro.stellar.manager.ui.theme.ShieldDarkColors
import roro.stellar.manager.ui.theme.ShieldLightColors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean








object PhoenixCommandGuardOverlay {

    
    fun interface SandboxAction {
        fun run()
    }

    
    
    private const val TIMEOUT_MS = 29_500L

    const val ALLOW = "ALLOW"
    const val ALWAYS_ALLOW = "ALWAYS_ALLOW"
    const val DENY_USER = "DENY_USER"
    const val DENY_TIMEOUT = "DENY_TIMEOUT"
    const val DENY_ORPHANED = "DENY_ORPHANED"
    const val NO_UI = "NO_UI"

    
    private val ACTIVE = java.util.concurrent.ConcurrentHashMap<String, Live>()
    private val ALL = java.util.concurrent.ConcurrentHashMap.newKeySet<Live>()
    private val LOCKER_PKGS = java.util.concurrent.ConcurrentHashMap<Live, Array<String>>()

    private class Live(
        val id: String?,
        val view: ComposeView,
        val owner: OverlayOwner,
        val wm: WindowManager,
        val latch: CountDownLatch,
        val decided: java.util.concurrent.atomic.AtomicReference<String?>,
        val done: AtomicBoolean
    )

    














    @JvmStatic
    fun decide(context: Context, command: String, dangerous: Boolean, reqId: String?): String =
        decide(context, command, dangerous, reqId, "", "")

    



    @JvmStatic
    fun decide(context: Context, command: String, dangerous: Boolean, reqId: String?,
               dangerSignals: String): String =
        decide(context, command, dangerous, reqId, dangerSignals, "")

    









    @JvmStatic
    fun decide(context: Context, command: String, dangerous: Boolean, reqId: String?,
               dangerSignals: String, riskText: String): String =
        decide(context, command, dangerous, reqId, dangerSignals, riskText, null)

    




    @JvmStatic
    fun decide(context: Context, command: String, dangerous: Boolean, reqId: String?,
               dangerSignals: String, riskText: String, sandbox: SandboxAction?): String =
        decideInternal(context, command, dangerous, reqId, dangerSignals, riskText, sandbox, false)

    
    @JvmStatic
    fun decideWithAllow(context: Context, command: String, dangerous: Boolean, reqId: String?,
                        dangerSignals: String, riskText: String): String =
        decideInternal(context, command, dangerous, reqId, dangerSignals, riskText, null, true)

    private fun decideInternal(context: Context, command: String, dangerous: Boolean, reqId: String?,
                               dangerSignals: String, riskText: String, sandbox: SandboxAction?,
                               allowWhenDangerous: Boolean): String {
        
        
        if (!Settings.canDrawOverlays(context) && AdSkipService.accessibilityOverlayType() == -1) {
            val adbId = reqId ?: ("cmd-" + System.currentTimeMillis())
            val adb = ApprovalActivity.askByAdb(context, adbId, "命令执行确认", command)
            if ("allow".equals(adb)) return "ALLOW"
            if ("deny".equals(adb)) return "DENY_USER"
        }
        if (!Settings.canDrawOverlays(context) && AdSkipService.accessibilityOverlayType() == -1) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.packageName)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {}
            return NO_UI
        }

        val latch = CountDownLatch(1)
        val decided = java.util.concurrent.atomic.AtomicReference<String?>(null)
        Handler(Looper.getMainLooper()).post {
            show(context, command, dangerous, reqId, dangerSignals, riskText,
                    sandbox, decided, latch,
                    accessibilityWarning = otherAccessibilityActive(context),
                    allowWhenDangerous = allowWhenDangerous)
        }
        try {
            latch.await(TIMEOUT_MS + 2000L, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return decided.get() ?: NO_UI
    }

    






    @JvmStatic
    fun notifyBlocked(context: Context, command: String, dangerSignals: String) {
        if (!Settings.canDrawOverlays(context)) return
        val latch = CountDownLatch(1)
        val decided = java.util.concurrent.atomic.AtomicReference<String?>(null)
        Handler(Looper.getMainLooper()).post {
            show(context, command, true, null, dangerSignals, "极高", null, decided, latch,
                accessibilityWarning = otherAccessibilityActive(context))
        }
    }

    
    @JvmStatic
    fun showLockerBlocked(context: Context, appNames: String, message: String,
                          packages: Array<String>): Boolean {
        if (appNames.isBlank() || !Settings.canDrawOverlays(context)) return false
        val latch = CountDownLatch(1)
        val shown = java.util.concurrent.atomic.AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post {
            if (LOCKER_PKGS.isNotEmpty()) {
                latch.countDown()
                return@post
            }
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm == null) {
                latch.countDown()
                return@post
            }
            val owner = OverlayOwner()
            val appIcon = resolveSelfIcon(context)
            lateinit var live: Live
            val view: ComposeView = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    MaterialTheme(
                        colorScheme = if (isSystemInDarkTheme())
                            ShieldDarkColors else ShieldLightColors
                    ) {
                        PhoenixGuardCard(
                            command = "",
                            dangerous = true,
                            appIcon = appIcon,
                            dangerSignals = "",
                            riskText = "极高",
                            allowStrip = false,
                            callerPkg = null,
                            bodyOverride = "$appNames 尝试执行危险命令",
                            analysisOverride = message,
                            hideCommandPreview = true,
                            accessibilityWarning = otherAccessibilityActive(context),
                            onAllow = { finish(live, DENY_USER) },
                            onAllowAlways = { finish(live, DENY_USER) },
                            onDeny = { finish(live, DENY_USER) },
                            onAcknowledge = { finish(live, DENY_USER) },
                            onSandbox = null,
                            onUninstall = {
                                val current = LOCKER_PKGS[live] ?: packages
                                val pkg = current.firstOrNull {
                                    it != null && it.isNotEmpty()
                                            && !VirusAutoScanner.isWhitelisted(context, it)
                                }
                                finish(live, DENY_USER)
                                if (pkg != null) {
                                    Handler(Looper.getMainLooper()).post {
                                        try {
                                            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE)
                                                .setData(Uri.parse("package:$pkg"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            intent.putExtra(Intent.EXTRA_RETURN_RESULT, true)
                                            context.startActivity(intent)
                                        } catch (_: Throwable) {
                                            try {
                                                val fallback = Intent(Intent.ACTION_DELETE)
                                                    .setData(Uri.parse("package:$pkg"))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(fallback)
                                            } catch (_: Throwable) {}
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= 26)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
            }
            @Suppress("DEPRECATION")
            view.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            try {
                wm.addView(view, lp)
            } catch (_: Throwable) {
                owner.destroy()
                latch.countDown()
                return@post
            }
            live = Live(null, view, owner, wm, CountDownLatch(1),
                java.util.concurrent.atomic.AtomicReference<String?>(null), AtomicBoolean(false))
            ALL.add(live)
            LOCKER_PKGS[live] = packages
            shown.set(true)
            latch.countDown()
        }
        try { latch.await(500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        return shown.get()
    }

    
    @JvmStatic
    fun closeById(id: String) {
        val live = ACTIVE[id] ?: return
        Handler(Looper.getMainLooper()).post { finish(live, DENY_ORPHANED) }
    }

    
    @JvmStatic
    fun dismissLockerBlockedContainingWhitelist(context: Context) {
        Handler(Looper.getMainLooper()).post {
            for ((live, pkgs) in LOCKER_PKGS.entries.toList()) {
                if (pkgs.any { it != null && VirusAutoScanner.isWhitelisted(context, it) }) {
                    finish(live, DENY_USER)
                }
            }
        }
    }

    









    @JvmStatic
    fun decideOp(context: Context, command: String, reqId: String?, dangerSignals: String,
                 riskText: String, opDetails: String, requireSecondConfirm: Boolean,
                 callerPkg: String? = null): String {
        if (!Settings.canDrawOverlays(context)) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.packageName)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {}
            return NO_UI
        }
        val latch = CountDownLatch(1)
        val decided = java.util.concurrent.atomic.AtomicReference<String?>(null)
        Handler(Looper.getMainLooper()).post {
            show(context, command, false, reqId, dangerSignals, riskText, null, decided, latch,
                opDetails, requireSecondConfirm,
                accessibilityWarning = otherAccessibilityActive(context),
                callerPkg = callerPkg)
        }
        try {
            latch.await(TIMEOUT_MS + 2000L, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return decided.get() ?: NO_UI
    }

    





    private fun otherAccessibilityActive(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
                    as? android.view.accessibility.AccessibilityManager ?: return false
            if (!am.isEnabled) return false
            val list = am.getEnabledAccessibilityServiceList(
                android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
            )
            if (list.isNullOrEmpty()) return false
            for (si in list) {
                val pkg = try {
                    si?.resolveInfo?.serviceInfo?.packageName
                } catch (_: Throwable) {
                    null
                }
                if (pkg != null && pkg != context.packageName) return true
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun show(
        context: Context,
        command: String,
        dangerous: Boolean,
        reqId: String?,
        dangerSignals: String,
        riskText: String,
        sandbox: SandboxAction?,
        decided: java.util.concurrent.atomic.AtomicReference<String?>,
        latch: CountDownLatch,
        opDetails: String = "",
        requireSecondConfirm: Boolean = false,
        accessibilityWarning: Boolean = false,
        callerPkg: String? = null,
        allowWhenDangerous: Boolean = false,
        bodyOverride: String = "",
        analysisOverride: String = "",
        hideCommandPreview: Boolean = false
    ) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm == null) {
            decided.compareAndSet(null, NO_UI)
            latch.countDown()
            return
        }

        val owner = OverlayOwner()
        val appIcon = resolveSelfIcon(context)
        lateinit var live: Live
        val view: ComposeView = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                MaterialTheme(
                    colorScheme = if (isSystemInDarkTheme())
                        ShieldDarkColors else ShieldLightColors
                ) {
                    PhoenixGuardCard(
                        command = command,
                        dangerous = dangerous,
                        appIcon = appIcon,
                        dangerSignals = dangerSignals,
                        riskText = riskText,
                        allowStrip = reqId == null,
                        opDetails = opDetails,
                        requireSecondConfirm = requireSecondConfirm,
                        accessibilityWarning = accessibilityWarning,
                        callerPkg = callerPkg,
                        allowWhenDangerous = allowWhenDangerous,
                        bodyOverride = bodyOverride,
                        analysisOverride = analysisOverride,
                        hideCommandPreview = hideCommandPreview,
                        onAllow = {
                            finish(live, if (dangerous && !allowWhenDangerous) DENY_USER else ALLOW)
                        },
                        onAllowAlways = {
                            finish(live, if (dangerous && !allowWhenDangerous) DENY_USER else ALWAYS_ALLOW)
                        },
                        onDeny = {
                            finish(live, DENY_USER)
                        },
                        onAcknowledge = {
                            finish(live, DENY_USER)
                        },
                        onSandbox = if (sandbox == null) null else {
                            {
                                sandbox.run()
                                finish(live, "DENY_SANDBOX")
                            }
                        }
                    )
                }
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            
            
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        
        @Suppress("DEPRECATION")
        view.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        try {
            wm.addView(view, lp)
        } catch (_: Throwable) {
            owner.destroy()
            decided.compareAndSet(null, NO_UI)
            latch.countDown()
            return
        }

        live = Live(
            reqId, view, owner, wm, latch, decided, AtomicBoolean(false)
        )
        ALL.add(live)
        if (reqId != null) {
            ACTIVE[reqId] = live
            
            
            writeUi(context, reqId)
        }
        
        Handler(Looper.getMainLooper()).postDelayed({
            finish(live, if (dangerous) DENY_USER else DENY_TIMEOUT)
        }, TIMEOUT_MS)
    }

    



    private fun finish(live: Live, reason: String) {
        if (!live.done.compareAndSet(false, true)) return
        live.decided.compareAndSet(null, reason)
        try { live.wm.removeViewImmediate(live.view) } catch (_: Throwable) {}
        try { live.owner.destroy() } catch (_: Throwable) {}
        live.id?.let { ACTIVE.remove(it, live) }
        ALL.remove(live)
        LOCKER_PKGS.remove(live)
        live.latch.countDown()
    }

    
    private fun writeUi(context: Context, id: String) {
        try {
            val d = RootBrokerNotice.dir(context)
            val f = java.io.File(d, "ui_$id")
            val tmp = java.io.File(d, "ui_$id." + System.nanoTime() + ".tmp")
            val o = org.json.JSONObject()
            o.put("id", id)
            o.put("createdAt", System.currentTimeMillis())
            o.put("pid", android.os.Process.myPid())
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) {
                tmp.delete()
                return
            }
            f.setReadable(true, false)
        } catch (_: Throwable) {
        }
    }

    private fun resolveSelfIcon(context: Context): ImageBitmap? {
        return try {
            val drawable = context.applicationInfo.loadIcon(context.packageManager)
            val w = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96
            val h = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bmp.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        override val viewModelStore = ViewModelStore()
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        init {
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun destroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            viewModelStore.clear()
        }
    }
}

@Composable
private fun PhoenixGuardCard(
    command: String,
    dangerous: Boolean,
    appIcon: ImageBitmap?,
    dangerSignals: String,
    riskText: String,
    allowStrip: Boolean,
    opDetails: String = "",
    requireSecondConfirm: Boolean = false,
    accessibilityWarning: Boolean = false,
    callerPkg: String? = null,
    allowWhenDangerous: Boolean = false,
    bodyOverride: String = "",
    analysisOverride: String = "",
    hideCommandPreview: Boolean = false,
    onAllow: () -> Unit,
    onAllowAlways: () -> Unit,
    onDeny: () -> Unit,
    onAcknowledge: () -> Unit,
    onSandbox: (() -> Unit)? = null,
    onUninstall: (() -> Unit)? = null
) {
    
    
    
    
    
    
    
    
    
    
    
    val marker = " 想执行："
    val firstIdx = command.indexOf(marker)
    val markerCount = command.windowed(marker.length, 1).count { it == marker }
    
    
    
    
    
    
    val prefixText = if (firstIdx > 0) command.substring(0, firstIdx).trim() else ""
    val looksLikePkg = prefixText.matches(Regex("^[A-Za-z0-9._]+$"))
    
    
    
    val cleanPrefix = allowStrip && firstIdx > 0 && markerCount == 1 && looksLikePkg
    
    val scriptPrefix = "脚本："
    val isScript = command.startsWith(scriptPrefix)
    val scriptPath = if (isScript) {
        command.removePrefix(scriptPrefix).lineSequence().firstOrNull()?.trim().orEmpty()
    } else ""
    val client = when {
        !callerPkg.isNullOrBlank() -> callerPkg
        isScript -> scriptPath
        cleanPrefix -> prefixText
        else -> ""
    }
    val remaining = if (cleanPrefix) command.substring(firstIdx + marker.length) else command
    
    
    val suspiciousPrefix = remaining.contains(marker)
    val shownCommand = remaining
    val who = when {
        isScript -> "脚本文件"
        client.isEmpty() -> "有应用"
        else -> client
    }
    
    val longCommand = command.length > 600
    val expandedState = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(!longCommand)
    }
    val expanded = expandedState.value
    
    
    val confirmedState = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(!requireSecondConfirm)
    }
    val confirmed = confirmedState.value
    Box(
        modifier = Modifier
            .fillMaxSize()
            
            .background(Color(0xFF0A1220).copy(alpha = 0.62f)),
        contentAlignment = Alignment.Center
    ) {
        val maxCardHeight = (LocalConfiguration.current.screenHeightDp * 0.92f).dp
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = maxCardHeight),
            
            shape = RoundedCornerShape(28.dp),
            color = if (isSystemInDarkTheme()) MaterialTheme.colorScheme.surfaceContainerLowest
            else Color(0xFFF5F8FC)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                if (appIcon != null) {
                    Image(
                        bitmap = appIcon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(22.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(MaterialTheme.colorScheme.errorContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "盾",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Text(
                    text = if (dangerous) "游龙安全护盾已阻止此威胁" else "命令执行确认",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    color = if (dangerous) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = if (bodyOverride.isNotBlank()) {
                        bodyOverride
                    } else if (dangerous) {
                        "$who 尝试执行危险命令"
                    } else {
                        "$who 请求执行命令，是否允许？"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                
                
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = (if (dangerous) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.secondary).copy(alpha = 0.12f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        
                        
                        val riskLevel = when {
                            riskText.isNotBlank() -> riskText
                            dangerous -> "极高"
                            else -> "中"
                        }
                        val highRisk = riskLevel == "极高" || riskLevel == "高"
                        Text(
                            text = "危险程度：$riskLevel",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (highRisk) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = if (analysisOverride.isNotBlank()) analysisOverride else when {
                                
                                
                                
                                dangerous && !highRisk ->
                                    "该通道按策略一律阻断（本条未命中危险规则），与命令内容无关。"
                                dangerous ->
                                    "${riskLevel}风险：该命令命中危险规则，已被安全策略直接阻止。"
                                
                                
                                else ->
                                    "${riskLevel}风险：$who 请求执行命令，请确认命令内容。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        
                        
                        
                        if (dangerSignals.isNotBlank()) {
                            Text(
                                text = "危险信号：$dangerSignals",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        
                        
                        if (dangerous) {
                            Text(
                                text = "若你信任此应用，请加入白名单",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                
                
                if (opDetails.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    ) {
                        Text(
                            text = opDetails,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                Text(
                    text = when {
                        isScript -> scriptPath.ifEmpty { "脚本文件" }
                        else -> client.ifEmpty { "未知来源" }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!hideCommandPreview) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (suspiciousPrefix) {
                        
                        
                        Text(
                            text = "⚠ 该命令包含疑似伪装前缀，以下为完整内容",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text(
                        text = if (isScript) "脚本内容（仅显示前 2 行）"
                        else "命令内容（完整，未省略）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp, max = 260.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Text(
                            text = shownCommand,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                }

                }   

                Spacer(modifier = Modifier.height(10.dp))

                
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                
                
                
                if (!expanded) {
                    GuardButton(
                        text = "查看完整命令（共 " + command.length + " 个字符，尚未完全显示）",
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onClick = { expandedState.value = true }
                    )
                    Text(
                        text = "展开并看完整条命令后，才会出现「允许 / 拒绝」。",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (dangerous) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (allowWhenDangerous) {
                            GuardButton(
                                text = "放行",
                                container = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                onClick = onAllow
                            )
                        }
                        if (onUninstall != null) {
                            GuardButton(
                                text = "卸载",
                                container = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                onClick = onUninstall
                            )
                        }
                        GuardButton(
                            text = "好的",
                            container = if (allowWhenDangerous) MaterialTheme.colorScheme.surfaceContainerHighest
                            else MaterialTheme.colorScheme.primaryContainer,
                            contentColor = if (allowWhenDangerous) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onAcknowledge
                        )
                        if (onSandbox != null) {
                            GuardButton(
                                text = "在沙箱里运行并评估",
                                container = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                onClick = onSandbox
                            )
                        }
                    }
                } else if (!confirmed) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "这是高风险操作，执行后可能无法自动恢复。确认要继续吗？",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.error
                        )
                        GuardButton(
                            text = "我已了解风险，继续",
                            container = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            onClick = { confirmedState.value = true }
                        )
                        GuardButton(
                            text = "拒绝",
                            container = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onDeny
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        
                        
                        GuardButton(
                            text = "允许",
                            container = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onAllow
                        )
                        GuardButton(
                            text = "拒绝",
                            container = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            onClick = onDeny
                        )
                    }
                }
                }   
            }       
        }
    }
}

@Composable
private fun GuardButton(
    text: String,
    container: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = container)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

// ==========================================================================
// 本文件来自 https://github.com/roro2239/Stellar 的
//   manager/src/main/kotlin/roro/stellar/manager/ui/features/manager/StarterScreen.kt
// （MPL-2.0；其中源自 Shizuku 的部分为 Apache-2.0）
//
// 【本工程修改声明】—— 按 MPL-2.0 第 3.4 条标注
//   改动：把界面上的品牌名由上游的 "Stellar" 改为本产品名。
//         · 启动日志的标题文案 → "游龙安全ADB"
//         · 复制日志时写进剪贴板的主键名 → "游龙安全ADB Log"
//   原因：本产品把 Stellar 管理器内置为自己的子界面，界面上的品牌名应当是
//         本产品名而不是上游项目名；这两处是用户可见文案/剪贴板标签，
//         与逻辑无关（日志内容解析、服务端输出匹配等字符串一律未动）。
//   除上述文案外，本文件其余内容与上游一致。
// ==========================================================================

package roro.stellar.manager.ui.features.manager

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import roro.stellar.manager.compat.BuildUtils.atLeast28
import roro.stellar.manager.compat.BuildUtils.atLeast30
import roro.stellar.manager.compat.BuildUtils.atLeast33
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import roro.stellar.Stellar
import roro.stellar.manager.R
import roro.stellar.manager.adb.AdbMdns
import roro.stellar.manager.adb.AdbPairingService
import roro.stellar.manager.adb.AdbWirelessHelper
import roro.stellar.manager.AppConstants
import roro.stellar.manager.compat.LocalNetwork
import roro.stellar.manager.diagnostics.FullDiagnostics
import roro.stellar.manager.startup.command.Starter
import roro.stellar.manager.startup.StartupLogPolicy
import roro.stellar.manager.startup.worker.LaunchRecoveryPolicy
import roro.stellar.manager.StellarSettings
import roro.stellar.manager.ui.navigation.components.FixedTopAppBar
import roro.stellar.manager.ui.theme.AppShape
import roro.stellar.manager.ui.theme.AppSpacing
import roro.stellar.manager.util.EnvironmentUtils
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.milliseconds

private class NotRootedException : Exception("没有 Root 权限")

enum class StepStatus { PENDING, RUNNING, COMPLETED, ERROR, WARNING }

data class StepData(
    val title: String,
    val icon: ImageVector,
    val status: StepStatus = StepStatus.PENDING,
    val description: String = "",
    val needsUserAction: Boolean = false,
    val isOptional: Boolean = false
)

/** 系统「无线调试」开关是否打开（Settings.Global.adb_wifi_enabled）。 */
private fun isWifiAdbEnabled(context: android.content.Context): Boolean {
    return try {
        android.provider.Settings.Global.getInt(
            context.contentResolver, "adb_wifi_enabled", 0
        ) == 1
    } catch (_: Throwable) {
        true  // 读不到时不打扰用户
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StarterScreen(
    isRoot: Boolean,
    host: String?,
    port: Int,
    hasSecureSettings: Boolean = false,
    showManualPairing: Boolean = false,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: StarterViewModel = viewModel(
        key = "starter_${isRoot}_${host}_${port}_$hasSecureSettings",
        factory = StarterViewModelFactory(context, isRoot, host, port, hasSecureSettings)
    )
    val steps by viewModel.steps.collectAsState()
    val currentStepIndex by viewModel.currentStepIndex.collectAsState()
    val isCompleted by viewModel.isCompleted.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val outputLines by viewModel.outputLines.collectAsState()
    val command by viewModel.command.collectAsState()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val scrollState = rememberScrollState()

    val horizontalPadding = if (isLandscape) 48.dp else AppSpacing.screenHorizontalPadding

    val hasLocalNetworkPermission by viewModel.hasLocalNetworkPermission.collectAsState()

    // 2026-12-01（用户要求）：通知栏搜不到配对时，通知里的「搜索不到配对」
    // 按钮会带 showManualPairing=true 打开本页；只输入 6 位配对码，端口由
    // AdbPairingService 当前发现的端口提供，不再让用户填端口。
    var showManualPairingDialog by remember { mutableStateOf(showManualPairing) }
    var manualPairingCode by remember { mutableStateOf("") }

    if (showManualPairingDialog) {
        AlertDialog(
            onDismissRequest = { showManualPairingDialog = false },
            title = { Text("输入配对码") },
            text = {
                Column {
                    Text("在系统「无线调试 → 使用配对码配对设备」页面查看 6 位配对码，直接填到这里。")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = manualPairingCode,
                        onValueChange = { v -> manualPairingCode = v.filter { it.isDigit() }.take(6) },
                        singleLine = true,
                        label = { Text("6 位配对码") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = manualPairingCode.length == 6,
                    onClick = {
                        val p = AdbPairingService.pairingPort.value
                        if (p !in 1..65535) {
                            Toast.makeText(context, "配对端口已失效，请重新点击激活", Toast.LENGTH_LONG).show()
                            return@TextButton
                        }
                        AdbPairingService.submitCode(context, p, manualPairingCode)
                        showManualPairingDialog = false
                        Toast.makeText(context, "已提交配对码，请稍候…", Toast.LENGTH_SHORT).show()
                    }
                ) { Text("开始配对") }
            },
            dismissButton = {
                TextButton(onClick = { showManualPairingDialog = false }) { Text("取消") }
            }
        )
    }

    // Android 17 (API 37) blocks local network access - and therefore all mDNS
    // discovery used for wireless ADB - until ACCESS_LOCAL_NETWORK is granted.
    // Request it once up front so the retry loops below have a chance to work.
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setLocalNetworkPermission(granted)
        if (!granted) {
            Toast.makeText(
                context,
                context.getString(R.string.need_local_network_permission),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    LaunchedEffect(isRoot) {
        if (viewModel.needsLocalNetworkPermission()) {
            localNetworkPermissionLauncher.launch(LocalNetwork.PERMISSION)
        }
    }

    // 2026-11-01：原生页面不再按步骤强制滚动，避免把顶部状态卡滚出屏幕。

    LaunchedEffect(isCompleted, steps) {
        if (isCompleted && steps.none { it.status == StepStatus.ERROR } && errorMessage == null) {
            delay(3000.milliseconds)
            onClose()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            FixedTopAppBar(
                title = if (isRoot) stringResource(R.string.root_start_title) else stringResource(R.string.wireless_debugging_start),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(paddingValues)
                .padding(
                    horizontal = horizontalPadding,
                    vertical = AppSpacing.topBarContentSpacing
                )
                .padding(bottom = AppSpacing.screenBottomPadding)
        ) {
            // 2026-11-01：原生状态总览卡；下方步骤改为 Material 卡片。
            NativeStartupHeader(
                steps = steps,
                currentStepIndex = currentStepIndex,
                isCompleted = isCompleted,
                errorMessage = errorMessage
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 2026-11-09（用户要求）：不再显示 PHOENIX 配对码。
            // 现在 PHOENIX 打开无线调试后会直接连到我们的假 adbd，不需要用户配对；
            // 配对码只保留在后台（服务端仍在跑），界面和通知都不再展示。
            var wifiAdbOn by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                while (true) {
                    wifiAdbOn = isWifiAdbEnabled(context)
                    delay(1500)
                }
            }

            // 2026-11-08（喵喵喵~）：走无线配对流的前提是系统「无线调试」开关打开。
            // 之前页面上没有任何提示，用户只会看到配对失败/搜不到，然后把问题算到我们头上。
            // 这里给一张操作指引卡，点击直接跳开发者选项。
            if (!wifiAdbOn) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            try {
                                context.startActivity(
                                    android.content.Intent(
                                        android.provider.Settings
                                            .ACTION_APPLICATION_DEVELOPMENT_SETTINGS
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Throwable) {
                                android.widget.Toast.makeText(
                                    context, "请手动打开：设置 → 系统管理 → 开发者选项 → 无线调试",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "无线调试未开启 → 点这里去开启",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "这条配对流程需要系统的「无线调试」开关处于打开状态；"
                                + "打开后回到本页继续即可。",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            steps.forEachIndexed { index, step ->
                // 跳过不需要的可选步骤
                if (step.isOptional && step.status == StepStatus.PENDING && index < currentStepIndex) {
                    return@forEachIndexed
                }

                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(index) {
                    delay((index * 100L).milliseconds)
                    visible = true
                }

                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    val animatedAlpha by animateFloatAsState(
                        targetValue = if (step.status == StepStatus.PENDING) 0.7f else 1f,
                        animationSpec = tween(300),
                        label = "alpha"
                    )

                    Box(modifier = Modifier.graphicsLayer { alpha = animatedAlpha }) {
                        TimelineStep(
                            isFirst = index == 0,
                            isLast = index == steps.lastIndex && errorMessage == null,
                            title = step.title,
                            icon = step.icon,
                            status = step.status,
                            description = step.description,
                            action = if (step.needsUserAction && (step.status == StepStatus.RUNNING || step.status == StepStatus.ERROR)) {
                                { StepActionContent(step, viewModel, context) }
                            } else null
                        )
                    }
                }
            }

            if (errorMessage != null) {
                var logVisible by remember { mutableStateOf(false) }
                LaunchedEffect(errorMessage) {
                    delay((steps.size * 100L + 200L).milliseconds)
                    logVisible = true
                    delay(300.milliseconds)
                    scrollState.animateScrollTo(
                        scrollState.maxValue,
                        animationSpec = tween(500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }

                AnimatedVisibility(
                    visible = logVisible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    Column {
                        if (outputLines.isNotEmpty()) {
                            TimelineLogCard(
                                isLast = false,
                                title = stringResource(R.string.error_report),
                                icon = Icons.Filled.Description,
                                command = command,
                                outputLines = outputLines,
                                context = context,
                                isSuccess = false,
                                errorMessage = errorMessage
                            )
                        }

                        TimelineActionStep(
                            isLast = false,
                            title = stringResource(R.string.retry),
                            icon = Icons.Filled.Refresh,
                            onClick = { viewModel.retry() }
                        )

                        TimelineActionStep(
                            isLast = true,
                            title = stringResource(R.string.back),
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            onClick = onClose
                        )
                    }
                }
            }

            if (isCompleted && outputLines.isNotEmpty()) {
                var logVisible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay((steps.size * 100L + 200L).milliseconds)
                    logVisible = true
                    delay(300.milliseconds)
                    scrollState.animateScrollTo(
                        scrollState.maxValue,
                        animationSpec = tween(500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }

                AnimatedVisibility(
                    visible = logVisible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    TimelineLogCard(
                        isLast = true,
                        title = stringResource(R.string.startup_log),
                        icon = Icons.Filled.Description,
                        command = command,
                        outputLines = outputLines,
                        context = context,
                        isSuccess = true
                    )
                }
            }
        }
    }
}

@Composable
private fun NativeStartupHeader(
    steps: List<StepData>,
    currentStepIndex: Int,
    isCompleted: Boolean,
    errorMessage: String?
) {
    val total = steps.size.coerceAtLeast(1)
    val completed = steps.count { it.status == StepStatus.COMPLETED }
    val progress = completed.toFloat() / total.toFloat()
    val currentTitle = steps.getOrNull(currentStepIndex)?.title.orEmpty()
    val statusText = when {
        errorMessage != null -> "启动遇到问题"
        isCompleted -> "服务已就绪"
        currentTitle.isNotEmpty() -> currentTitle
        else -> "正在准备"
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .background(
                            MaterialTheme.colorScheme.primaryContainer,
                            RoundedCornerShape(16.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "内置特权服务",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isCompleted) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                } else if (errorMessage == null) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "启动进度",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "$completed / ${steps.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun StepActionContent(
    step: StepData,
    viewModel: StarterViewModel,
    context: Context
) {
    val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsState()
    val hasLocalNetworkPermission by viewModel.hasLocalNetworkPermission.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.setNotificationPermission(isGranted)
        if (!isGranted) {
            Toast.makeText(context, context.getString(R.string.need_notification_permission), Toast.LENGTH_LONG).show()
        }
    }

    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setLocalNetworkPermission(granted)
        if (!granted) {
            Toast.makeText(context, context.getString(R.string.need_local_network_permission), Toast.LENGTH_LONG).show()
        }
    }

    // 2026-11-29（用户明确要求）：应用内不再提供任何配对码输入框。
    // 配对码只能在系统通知栏的配对通知里输入。

    Column {
        Spacer(Modifier.height(12.dp))

        // Android 17 needs the local network grant before any mDNS discovery can
        // succeed, so offer a way back if the user dismissed or denied it.
        if (!hasLocalNetworkPermission && !viewModel.isRootMode()) {
            Text(
                text = stringResource(R.string.need_local_network_permission),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { localNetworkPermissionLauncher.launch(LocalNetwork.PERMISSION) },
                modifier = Modifier.fillMaxWidth(),
                shape = AppShape.shapes.cardMedium
            ) {
                Text(stringResource(R.string.grant_permission), Modifier.padding(vertical = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
        }

        when (step.title) {
            stringResource(R.string.enable_wireless_debugging) -> {
                if (viewModel.canEnableWirelessDebuggingDirectly()) {
                    Button(
                        onClick = { viewModel.enableWirelessDebugging() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.enable_wireless_debugging), Modifier.padding(vertical = 4.dp))
                    }
                } else {
                    Button(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                                    }
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, context.getString(R.string.cannot_open_dev_options), Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.open_dev_options), Modifier.padding(vertical = 4.dp))
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = { viewModel.continueAfterSetup() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShape.shapes.cardMedium
                ) {
                    Text(stringResource(R.string.already_enabled_continue), Modifier.padding(vertical = 4.dp))
                }
            }

            stringResource(R.string.grant_notification_permission) -> {
                if (!hasNotificationPermission) {
                    Button(
                        onClick = {
                            if (atLeast33) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                try {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, context.getString(R.string.cannot_open_notification_settings), Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Text(stringResource(R.string.grant_permission), Modifier.padding(vertical = 4.dp))
                    }
                }
            }

            stringResource(R.string.wireless_debugging_pairing) -> {
                val isMiuiOrHyperOs = remember {
                    android.os.SystemProperties.get("ro.miui.ui.version.name").isNotEmpty() ||
                    android.os.SystemProperties.get("ro.mi.os.version.name").isNotEmpty()
                }
                if (isMiuiOrHyperOs) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.miui_pairing_warning_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    stringResource(R.string.miui_pairing_warning_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
                Button(
                    onClick = {
                        try {
                            context.startService(AdbPairingService.startIntent(context))
                        } catch (_: Throwable) {
                        }
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                    putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                                }
                            )
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, context.getString(R.string.cannot_open_dev_options), Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShape.shapes.cardMedium
                ) {
                    Text(stringResource(R.string.open_wireless_debugging_settings), Modifier.padding(vertical = 4.dp))
                }

                if (hasNotificationPermission) {
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = { viewModel.continueAfterSetup() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Text(stringResource(R.string.pairing_done_continue), Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineStep(
    isFirst: Boolean,
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    status: StepStatus,
    description: String,
    action: (@Composable ColumnScope.() -> Unit)? = null
) {
    val isPending = status == StepStatus.PENDING
    val isError = status == StepStatus.ERROR
    val isWarning = status == StepStatus.WARNING
    val container = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        isWarning -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val onContainer = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        isWarning -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val iconContainer = when {
        isError -> MaterialTheme.colorScheme.error
        isWarning -> MaterialTheme.colorScheme.tertiary
        isPending -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val iconTint = when {
        isError -> MaterialTheme.colorScheme.onError
        isWarning -> MaterialTheme.colorScheme.onTertiary
        isPending -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }

    // 2026-11-01：原生设置风格卡片，去掉竖向时间轴和彩色连线。
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(iconContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isPending) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            onContainer
                        }
                    )
                    if (description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isPending) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                onContainer.copy(alpha = 0.78f)
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                when (status) {
                    StepStatus.COMPLETED -> Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    StepStatus.ERROR -> Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    StepStatus.WARNING -> Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                    StepStatus.RUNNING -> CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    StepStatus.PENDING -> Unit
                }
            }
            if (action != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(modifier = Modifier.padding(16.dp)) {
                    action.invoke(this)
                }
            }
        }
    }
}

@SuppressLint("StringFormatInvalid")
@Composable
private fun TimelineLogCard(
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    command: String,
    outputLines: List<String>,
    context: Context,
    isSuccess: Boolean,
    errorMessage: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        if (isSuccess) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        else MaterialTheme.colorScheme.error.copy(alpha = 0.15f),
                        CircleShape
                    )
                    .padding(6.dp)
                    .background(
                        if (isSuccess) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSuccess) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = null,
                    tint = if (isSuccess) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(16.dp)
                )
            }
            if (!isLast) {
                Box(
                    Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(
                            if (isSuccess) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
                        )
                )
            }
        }
        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp),
            shape = AppShape.shapes.cardLarge,
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                if (isSuccess) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.errorContainer,
                                AppShape.shapes.iconSmall
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSuccess) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            val packageInfo = try {
                                context.packageManager.getPackageInfo(context.packageName, 0)
                            } catch (_: Exception) { null }
                            val unknownStr = context.getString(R.string.unknown)
                            val versionName = packageInfo?.versionName ?: unknownStr
                            val versionCode = if (atLeast28) {
                                packageInfo?.longVersionCode?.toString() ?: unknownStr
                            } else {
                                @Suppress("DEPRECATION")
                                packageInfo?.versionCode?.toString() ?: unknownStr
                            }
                            val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                            val currentTime = dateFormat.format(java.util.Date())

                            val logText = buildString {
                                appendLine("=== Stellar ${if (isSuccess) context.getString(R.string.startup_log) else context.getString(R.string.error_report)} ===")
                                appendLine()
                                appendLine(context.getString(R.string.device_info))
                                appendLine(context.getString(R.string.device_model, "${Build.MANUFACTURER} ${Build.MODEL}"))
                                appendLine(context.getString(R.string.android_version, "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"))
                                appendLine(context.getString(R.string.app_version, "$versionName ($versionCode)"))
                                appendLine(context.getString(R.string.time_label, currentTime))
                                appendLine()
                                appendLine(context.getString(R.string.executed_command))
                                appendLine(command)
                                appendLine()
                                appendLine(context.getString(R.string.command_output))
                                outputLines.forEach { appendLine(it) }
                                if (!isSuccess && !errorMessage.isNullOrBlank()) {
                                    appendLine()
                                    appendLine(context.getString(R.string.error_info))
                                    appendLine(errorMessage)
                                }
                            }
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("游龙安全ADB Log", logText))
                            Toast.makeText(context, context.getString(R.string.log_copied), Toast.LENGTH_SHORT).show()
                        },
                        shape = AppShape.shapes.buttonSmall14
                    ) {
                        Icon(
                            Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.copy), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineActionStep(
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        CircleShape
                    )
                    .padding(6.dp)
                    .background(
                        MaterialTheme.colorScheme.primary,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }
            if (!isLast) {
                Box(
                    Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                )
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp),
            shape = AppShape.shapes.cardLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
            onClick = onClick
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            MaterialTheme.colorScheme.primaryContainer,
                            AppShape.shapes.iconSmall
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

internal class StarterViewModel(
    private val context: Context,
    private val isRoot: Boolean,
    private val host: String?,
    private val port: Int,
    private val hasSecureSettings: Boolean = false
) : ViewModel() {

    companion object {
        // 2026-12-01（日志：管理器自动启动 + StellarHealth 自动恢复并发，
        // 11859/12512 两个服务端互相覆盖）：激活流程全局互斥。
        private val ACTIVATION_BUSY = java.util.concurrent.atomic.AtomicBoolean(false)
        private const val PREFS_ACTIVATION = "activation_in_progress"

        private fun setActivationBusy(context: Context, busy: Boolean) {
            ACTIVATION_BUSY.set(busy)
            val now = System.currentTimeMillis()
            try {
                val edit = StellarSettings.getPreferences().edit()
                    .putBoolean(PREFS_ACTIVATION, busy)
                if (busy) {
                    edit.putLong("activation_started_at", now)
                } else {
                    edit.remove("activation_started_at")
                }
                edit.apply()
            } catch (_: Throwable) {
            }
            // 2026-12-05：App 侧 ServerRestartManager 读取这个闸门，
            // 激活期间禁止自动杀/重启服务端，避免两边抢 Binder。
            try {
                val shieldEdit = context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE).edit()
                    .putBoolean("stellar_activation_in_progress", busy)
                if (busy) shieldEdit.putLong("activation_started_at", now)
                else shieldEdit.remove("activation_started_at")
                shieldEdit.commit()
            } catch (_: Throwable) {
            }
        }

        fun isActivationBusy(): Boolean = ACTIVATION_BUSY.get()
    }

    val canWriteSecureSettings: Boolean =
        hasSecureSettings ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

    fun canEnableWirelessDebuggingDirectly(): Boolean =
        canWriteSecureSettings && isWifiConnected()

    private fun isWifiConnected(): Boolean {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            ?: return false

        return connectivityManager.allNetworks.any { network ->
            connectivityManager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private val _steps = MutableStateFlow<List<StepData>>(emptyList())
    val steps: StateFlow<List<StepData>> = _steps.asStateFlow()

    private val _currentStepIndex = MutableStateFlow(0)
    val currentStepIndex: StateFlow<Int> = _currentStepIndex.asStateFlow()

    private val _isCompleted = MutableStateFlow(false)
    val isCompleted: StateFlow<Boolean> = _isCompleted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _command = MutableStateFlow(if (isRoot) Starter.internalCommand else "adb shell ${Starter.userCommand}")
    val command: StateFlow<String> = _command.asStateFlow()

    private val _hasNotificationPermission = MutableStateFlow(
        if (atLeast33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        }
    )
    val hasNotificationPermission: StateFlow<Boolean> = _hasNotificationPermission.asStateFlow()

    /**
     * Android 17 gates mDNS discovery behind ACCESS_LOCAL_NETWORK. Without it
     * wireless ADB discovery silently returns nothing, so the whole wireless
     * flow has to wait for the grant instead of retrying blindly.
     */
    private val _hasLocalNetworkPermission = MutableStateFlow(LocalNetwork.hasAccess(context))
    val hasLocalNetworkPermission: StateFlow<Boolean> = _hasLocalNetworkPermission.asStateFlow()

    private val _outputLines = MutableStateFlow<List<String>>(emptyList())
    val outputLines: StateFlow<List<String>> = _outputLines.asStateFlow()

    private val adbWirelessHelper = AdbWirelessHelper()
    private var adbMdns: AdbMdns? = null
    private var detectedPort: Int = 0
    private var wirelessRestartAttempted: Boolean = false

    // 2026-12-01（真机日志：两个 app main 进程同时自动激活，starter 各自拉起
    // 30455/31644）：ActivationBusy 只在本进程有效，这里再加跨进程文件锁。
    private var activationLockChannel: java.nio.channels.FileChannel? = null
    private var activationFileLock: java.nio.channels.FileLock? = null

    private fun acquireActivationLock(): Boolean {
        if (activationFileLock?.isValid == true) return true
        return try {
            val f = java.io.File(context.filesDir, "stellar_activation.lock")
            val ch = java.io.RandomAccessFile(f, "rw").channel
            val l = ch.tryLock()
            if (l == null) {
                ch.close()
                false
            } else {
                activationLockChannel = ch
                activationFileLock = l
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    // 2026-12-06（用户反馈：未检测到 ADB 端口后，点「开启无线调试」或「已开启，继续」
    // 卡在 0/8、全部步骤“等待检测”）：
    //   激活闸门（ACTIVATION_BUSY + 跨进程文件锁）只在 setSuccess / setError / retry /
    //   onCleared 里释放；而「开启无线调试」之后是在**同一个激活流程**里再次调用
    //   startProcess()。旧逻辑看到 ACTIVATION_BUSY 已经是 true，就当成“另一个激活在跑”
    //   直接 return（还顺手 release 了文件锁），于是 initializeSteps() 刚摆好的 8 步
    //   永远停在 PENDING——界面看起来就是卡死。
    //   这里记录“闸门是本 ViewModel 自己拿到的”，自己持有就允许继续。
    private var ownsActivation = false

    private fun releaseActivationLock() {
        try { activationFileLock?.release() } catch (_: Throwable) {}
        try { activationLockChannel?.close() } catch (_: Throwable) {}
        activationFileLock = null
        activationLockChannel = null
        ownsActivation = false
    }

    // 2026-10-31：先启动再切端口。此前先 tcpip 切端口，部分 ROM 上
    // 新端口 adbd 尚未完成授权/重连就发启动命令，导致 Binder 永远不出现。
    private var pendingTcpipPort: Int = -1
    private var adbStartAttempts: Int = 0
    private var rootStartAttempts: Int = 0
    /** 2026-11-28：ADB 端口检测失败次数。第一次失败→提示开启无线调试；第二次仍失败→直接重新配对。 */
    private var adbDetectFailures: Int = 0
    private var lastAdbHost: String = "127.0.0.1"
    private var lastAdbPort: Int = 0
    private var waitingForBinder: Boolean = false
    private var waitJob: Job? = null

    private enum class PairingPhase { NONE, ENABLE_WIRELESS, PAIRING }
    private var pairingPhase = PairingPhase.NONE

    /** True once the flow has been deferred waiting for the local network grant. */
    private var waitingForLocalNetwork = false

    init {
        initializeSteps()
        if (needsLocalNetworkPermission()) {
            // Ask before touching mDNS so the user sees one clear prompt
            // instead of a discovery loop that can never succeed.
            waitingForLocalNetwork = true
        } else {
            startProcess()
        }
    }

    fun needsLocalNetworkPermission(): Boolean = !isRoot && !LocalNetwork.hasAccess(context)

    fun isRootMode(): Boolean = isRoot

    fun setLocalNetworkPermission(granted: Boolean) {
        _hasLocalNetworkPermission.value = granted
        if (granted) {
            if (waitingForLocalNetwork) {
                waitingForLocalNetwork = false
                startProcess()
            }
            return
        }

        // Denied: stop here with an actionable message rather than looping.
        waitingForLocalNetwork = false
        viewModelScope.launch {
            val message = context.getString(R.string.need_local_network_permission)
            updateStep(0, StepStatus.ERROR, message, needsUserAction = true)
            _errorMessage.value = message
        }
    }

    private fun initializeSteps() {
        _steps.value = if (isRoot) {
            listOf(
                StepData(context.getString(R.string.check_root_permission), Icons.Filled.Security, StepStatus.PENDING, context.getString(R.string.waiting_check)),
                StepData(context.getString(R.string.check_existing_service), Icons.Filled.Search, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_service_process), Icons.Filled.RocketLaunch, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.wait_binder_response), Icons.Filled.Sync, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_complete), Icons.Filled.CheckCircle, StepStatus.PENDING, context.getString(R.string.waiting_complete))
            )
        } else {
            listOf(
                StepData(context.getString(R.string.detect_adb_port), Icons.Filled.Wifi, StepStatus.PENDING, context.getString(R.string.waiting_detect)),
                StepData(context.getString(R.string.detect_pairing_status), Icons.Filled.VpnKey, StepStatus.PENDING, context.getString(R.string.waiting_detect)),
                StepData(context.getString(R.string.connect_adb_service), Icons.Filled.Cable, StepStatus.PENDING, context.getString(R.string.waiting_connect)),
                StepData(context.getString(R.string.verify_connection), Icons.Filled.VerifiedUser, StepStatus.PENDING, context.getString(R.string.waiting_verify)),
                StepData(context.getString(R.string.check_existing_service), Icons.Filled.Search, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_service_process), Icons.Filled.RocketLaunch, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.wait_binder_response), Icons.Filled.Sync, StepStatus.PENDING, context.getString(R.string.waiting_execute)),
                StepData(context.getString(R.string.start_complete), Icons.Filled.CheckCircle, StepStatus.PENDING, context.getString(R.string.waiting_complete))
            )
        }
    }

    private fun updateStep(index: Int, status: StepStatus, description: String, needsUserAction: Boolean = false) {
        FullDiagnostics.log("STEP", "index=$index status=$status desc=$description needsUserAction=$needsUserAction")
        viewModelScope.launch {
            if (status == StepStatus.RUNNING || status == StepStatus.COMPLETED) {
                delay(300.milliseconds)
            }
            val currentSteps = _steps.value.toMutableList()
            if (index in currentSteps.indices) {
                currentSteps[index] = currentSteps[index].copy(
                    status = status,
                    description = description,
                    needsUserAction = needsUserAction
                )
                _steps.value = currentSteps
                if (status == StepStatus.RUNNING) {
                    _currentStepIndex.value = index
                }
            }
        }
    }

    private fun insertStep(afterIndex: Int, step: StepData) {
        val currentSteps = _steps.value.toMutableList()
        if (afterIndex in -1 until currentSteps.size) {
            currentSteps.add(afterIndex + 1, step)
            _steps.value = currentSteps
        }
    }

    private fun addOutputLine(line: String) {
        FullDiagnostics.log("OUT", line)
        viewModelScope.launch { _outputLines.value += line }
    }

    fun setNotificationPermission(granted: Boolean) {
        _hasNotificationPermission.value = granted
        if (granted) {
            val currentSteps = _steps.value
            val notificationStepIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.grant_notification_permission) }
            if (notificationStepIndex >= 0) {
                updateStep(notificationStepIndex, StepStatus.COMPLETED, context.getString(R.string.notification_permission_granted))
                val nextIndex = notificationStepIndex + 1
                if (nextIndex < currentSteps.size) {
                    val next = currentSteps[nextIndex]
                    val isPairing = next.title == context.getString(R.string.wireless_debugging_pairing)
                    updateStep(
                        nextIndex,
                        StepStatus.RUNNING,
                        if (isPairing) context.getString(R.string.pairing_instruction) else next.description,
                        true
                    )
                }
            }
            if (atLeast30 && !needsLocalNetworkPermission()) startPairingService()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun startPairingService() {
        // 2026-11-29（用户定稿）：配对通知全部取消，改为普通服务静默搜索。
        val intent = AdbPairingService.startIntent(context)
        try {
            context.startService(intent)
        } catch (e: Throwable) {
            Log.e(AppConstants.TAG, "启动配对服务失败", e)
        }
    }

    fun enableWirelessDebugging() {
        viewModelScope.launch(Dispatchers.IO) {
            val stepIndex = _steps.value.indexOfFirst {
                it.title == context.getString(R.string.enable_wireless_debugging)
            }.let { if (it >= 0) it else _currentStepIndex.value }

            try {
                val cr = context.contentResolver
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)

                launch(Dispatchers.Main) {
                    updateStep(stepIndex, StepStatus.COMPLETED, context.getString(R.string.already_enabled_continue))
                    delay(1000L.milliseconds)
                    continueAfterSetup()
                }
            } catch (e: Throwable) {
                Log.e(AppConstants.TAG, "Enable wireless debugging failed", e)
                launch(Dispatchers.Main) {
                    setError(e, stepIndex)
                }
            }
        }
    }

    fun continueAfterSetup() {
        viewModelScope.launch {
            when (pairingPhase) {
                PairingPhase.ENABLE_WIRELESS -> {
                    _outputLines.value = emptyList()
                    _errorMessage.value = null
                    pairingPhase = PairingPhase.NONE
                    initializeSteps()
                    delay(300.milliseconds)
                    startProcess()
                }
                PairingPhase.PAIRING -> {
                    val paired = AdbPairingService.pairingState.value == 1
                    if (paired && detectedPort <= 0) {
                        // 2026-12-06：旧端口被重置后已清空，配对完成后重新检测端口。
                        _outputLines.value = emptyList()
                        _errorMessage.value = null
                        pairingPhase = PairingPhase.NONE
                        startDetection()
                    } else if (detectedPort > 0 && paired) {
                        _outputLines.value = emptyList()
                        _errorMessage.value = null
                        val currentSteps = _steps.value
                        val pairingStepIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.wireless_debugging_pairing) }
                        if (pairingStepIndex >= 0) {
                            updateStep(pairingStepIndex, StepStatus.COMPLETED, context.getString(R.string.pairing_complete))
                        }

                        pairingPhase = PairingPhase.NONE
                        delay(300.milliseconds)
                        startAdbSteps()
                    } else {
                        // 2026-12-01（日志：pairing failed EOFException 后 UI 仍写“配对完成”）：
                        // 没有收到 AdbPairingService 的 success=true，绝不能继续。
                        _outputLines.value = emptyList()
                        _errorMessage.value = null
                        val currentSteps = _steps.value
                        val pairingStepIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.wireless_debugging_pairing) }
                        if (pairingStepIndex >= 0) {
                            updateStep(
                                pairingStepIndex,
                                StepStatus.ERROR,
                                "配对未成功，请在通知栏重新输入配对码后再继续"
                            )
                        }
                        pairingPhase = PairingPhase.NONE
                    }
                }
                PairingPhase.NONE -> {
                    _outputLines.value = emptyList()
                    _errorMessage.value = null
                    initializeSteps()
                    delay(300.milliseconds)
                    startProcess()
                }
            }
        }
    }

    fun retry() {
        // 用户显式重试：允许打断上一次未正常收尾的激活。
        ACTIVATION_BUSY.set(false)
        setActivationBusy(context, false)
        releaseActivationLock()
        viewModelScope.launch {
            _outputLines.value = emptyList()
            _errorMessage.value = null
            _isCompleted.value = false
            initializeSteps()
            delay(500.milliseconds)
            startProcess()
        }
    }

    private fun startProcess() {
        if (!acquireActivationLock()) {
            if (!ownsActivation) {
                FullDiagnostics.log("START", "另一个进程正在激活，跳过本次 startProcess")
                showActivationBusyElsewhere()
                return
            }
        }
        if (!ACTIVATION_BUSY.compareAndSet(false, true)) {
            // 闸门已经是 true：如果正是本 ViewModel 自己持有的（用户在“未检测到端口”
            // 后点「开启无线调试 / 已开启，继续」继续同一流程），必须放行；
            // 只有真正的另一个激活流程才跳过。
            if (!ownsActivation) {
                FullDiagnostics.log("START", "已有激活流程在跑，跳过本次 startProcess")
                releaseActivationLock()
                showActivationBusyElsewhere()
                return
            }
        } else {
            ownsActivation = true
        }
        setActivationBusy(context, true)
        // 2026-12-01（日志：Binder 已经连上，打开管理器仍自动检测/拉起新服务端）：
        // 已有 Binder 就直接视为成功，不再检测端口/启动，避免无谓重启。
        if (Stellar.pingBinder()) {
            FullDiagnostics.log("START", "Binder 已就绪，跳过激活启动")
            setSuccess()
            return
        }
        rootStartAttempts = 0
        adbStartAttempts = 0
        if (isRoot) {
            startRoot()
        } else {
            startDetection()
        }
    }

    /**
     * 另一个激活流程占着闸门：给出可见提示 + 重试按钮。
     * 旧逻辑这里是静默 return，界面会永远停在 0/8，用户只能杀进程。
     */
    private fun showActivationBusyElsewhere() {
        viewModelScope.launch {
            val message = "另一个激活流程正在进行，请稍后点击重试"
            updateStep(0, StepStatus.ERROR, message)
            _errorMessage.value = message
        }
    }

    @SuppressLint("StringFormatInvalid")
    private fun setSuccess() {
        FullDiagnostics.log("SUCCESS", "Binder ready, launch method=" + if (isRoot) "ROOT" else "ADB")
        // 只有真正拿到 Binder 才提交解除停止闩锁；失败/取消会关闭显式闸门并保持停止态。
        StellarSettings.clearUserStop(context)
        setActivationBusy(context, false)
        releaseActivationLock()
        waitingForBinder = false
        waitJob?.cancel()
        waitJob = null
        viewModelScope.launch {
            StellarSettings.setLastLaunchMethod(
                if (isRoot) StellarSettings.LaunchMethod.ROOT
                else StellarSettings.LaunchMethod.ADB
            )
            val steps = _steps.value
            val lastIndex = steps.lastIndex
            steps.forEachIndexed { index, step ->
                if (step.status != StepStatus.COMPLETED && step.status != StepStatus.WARNING) {
                    updateStep(index, StepStatus.COMPLETED, if (index == lastIndex) context.getString(R.string.service_started_successfully) else context.getString(R.string.completed))
                }
            }
            _isCompleted.value = true
        }
        switchPendingPortAfterSuccess()
    }

    /**
     * 2026-10-31：服务已经启动后再切换自定义 TCP 端口。
     * 切换失败只记录日志，不影响已经启动的 Stellar。
     */
    private fun switchPendingPortAfterSuccess() {
        val newPort = pendingTcpipPort
        if (isRoot || newPort <= 0 || newPort == lastAdbPort) {
            pendingTcpipPort = -1
            return
        }
        pendingTcpipPort = -1
        val oldPort = lastAdbPort
        val targetHost = lastAdbHost
        viewModelScope.launch {
            delay(1200.milliseconds)
            addOutputLine("服务已启动，切换 ADB 端口 $oldPort -> $newPort...")
            adbWirelessHelper.changeTcpipPortAfterStart(
                host = targetHost,
                port = oldPort,
                newPort = newPort,
                coroutineScope = viewModelScope,
                onOutput = { output -> addOutputLine(output) },
                onError = { error ->
                    Log.w(AppConstants.TAG, "服务已启动，但端口切换失败", error)
                    addOutputLine("端口切换失败（服务已启动，不影响使用）: ${error.message}")
                },
                onSuccess = {
                    detectedPort = newPort
                    addOutputLine("端口已切换到 $newPort（服务保持运行）")
                    Log.i(AppConstants.TAG, "端口已在服务启动后切换到 $newPort")
                }
            )
        }
    }

    private fun setError(error: Throwable, stepIndex: Int) {
        FullDiagnostics.log("ERROR", "step=$stepIndex error=${error.javaClass.name}: ${error.message}")
        setActivationBusy(context, false)
        releaseActivationLock()
        waitingForBinder = false
        waitJob?.cancel()
        waitJob = null
        viewModelScope.launch {
            updateStep(stepIndex, StepStatus.ERROR, error.message ?: context.getString(R.string.execution_failed))
            _errorMessage.value = error.message ?: context.getString(R.string.unknown_error)
        }
    }

    override fun onCleared() {
        setActivationBusy(context, false)
        releaseActivationLock()
        super.onCleared()
    }

    @SuppressLint("StringFormatInvalid")
    /** 2026-11-28：旧版本可能把系统无线调试写成 0，激活前尝试恢复一次。 */
    private fun ensureWirelessDebuggingOn() {
        try {
            val cr = context.contentResolver
            val on = Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
            if (!on) {
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
                FullDiagnostics.log("DETECT", "已自动恢复 adb_wifi_enabled=1")
            }
        } catch (t: Throwable) {
            FullDiagnostics.log("DETECT", "恢复无线调试失败: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun startDetection() {
        FullDiagnostics.log("DETECT", "startDetection isRoot=$isRoot host=$host port=$port")
        viewModelScope.launch(Dispatchers.IO) {
            launch(Dispatchers.Main) {
                updateStep(0, StepStatus.RUNNING, context.getString(R.string.detecting_adb_port))
            }

            // 2026-11-28：旧版本可能把系统无线调试写成关闭（adb_wifi_enabled=0），
            // 重启后仍然保持 0，表现就是“一直检测不到端口 / 配对搜不到”。
            ensureWirelessDebuggingOn()
            val adbWifiOn = try {
                Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
            } catch (_: Throwable) {
                true
            }
            if (!adbWifiOn) {
                launch(Dispatchers.Main) {
                    updateStep(0, StepStatus.WARNING,
                        "系统「无线调试」当前是关闭的，请先手动开启后再检测端口")
                    showEnableWirelessAdbStep()
                }
                return@launch
            }

            // 设置值可能残留为1但系统无线 adbd 实际没监听（mDNS 也无记录）；做一次 0→1 让它重新监听。
            if (!wirelessRestartAttempted) {
                wirelessRestartAttempted = true
                try {
                    FullDiagnostics.log("DETECT", "强制重启系统无线调试以恢复 adbd 监听")
                    Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 0)
                    Thread.sleep(700)
                    Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
                    Thread.sleep(2500)
                    FullDiagnostics.log("DETECT", "系统无线调试已重新打开")
                } catch (t: Throwable) {
                    FullDiagnostics.log("DETECT", "重启系统无线调试失败: ${t.javaClass.simpleName}")
                }
            }

            val preferences = StellarSettings.getPreferences()
            // 2026-11-28：不再清空用户配置的 TCPIP_PORT（设置页仍可配置；
            // 端口切换已由 shouldChangePort=false 禁用，旧值不会再影响激活）。
            val hasValidCustomPort = false
            val customPort = -1
            val systemPort = EnvironmentUtils.getAdbTcpPort()

            if (hasValidCustomPort) {
                val canConnect = adbWirelessHelper.hasAdbPermission(host ?: "127.0.0.1", customPort)
                if (canConnect) {
                    detectedPort = customPort
                    launch(Dispatchers.Main) {
                        updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, customPort))
                        updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                        delay(300.milliseconds)
                        startAdbSteps()
                    }
                    return@launch
                }
            }

            if (systemPort in 1..65535) {
                val canConnect = adbWirelessHelper.hasAdbPermission(host ?: "127.0.0.1", systemPort)
                if (canConnect) {
                    detectedPort = systemPort
                    launch(Dispatchers.Main) {
                        updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, systemPort))
                        updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                        delay(300.milliseconds)
                        startAdbSteps()
                    }
                    return@launch
                }
            }

            // 部分 vivo/Android14 ROM 的无线调试 mDNS 不返回 TLS_CONNECT（配对能搜到但端口扫不到）。
            // 从本机 adbd(uid=2000) 监听端口兜底，并仍用 ADB TLS 连接校验已配对，避免连到假端点。
            val localAdbdPorts = adbWirelessHelper.discoverLocalAdbdPorts()
            FullDiagnostics.log("ADB-PERM", "local adbd candidates=$localAdbdPorts")
            for (candidate in localAdbdPorts) {
                if (candidate == systemPort) continue
                if (adbWirelessHelper.hasAdbPermission(host ?: "127.0.0.1", candidate)) {
                    detectedPort = candidate
                    launch(Dispatchers.Main) {
                        updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, candidate))
                        updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                        delay(300.milliseconds)
                        startAdbSteps()
                    }
                    return@launch
                }
            }

            if (atLeast30) {
                launch(Dispatchers.Main) {
                    startMdnsDetection(hasValidCustomPort, customPort)
                }
            } else {
                launch(Dispatchers.Main) {
                    updateStep(0, StepStatus.WARNING, context.getString(R.string.no_port_detected))
                    showEnableWirelessAdbStep()
                }
            }
        }
    }

    @SuppressLint("StringFormatInvalid")
    @RequiresApi(Build.VERSION_CODES.R)
    private fun startMdnsDetection(hasValidCustomPort: Boolean, customPort: Int) {
        var handled = false
        val portObserver = Observer<Int> { discoveredPort ->
            if (discoveredPort in 1..65535 && !handled) {
                handled = true
                adbMdns?.stop()
                adbMdns = null

                viewModelScope.launch(Dispatchers.IO) {
                    val canConnect = adbWirelessHelper.hasAdbPermission(host ?: "127.0.0.1", discoveredPort)
                    launch(Dispatchers.Main) {
                        updateStep(0, StepStatus.COMPLETED, context.getString(R.string.port_available, discoveredPort))

                        if (canConnect) {
                            detectedPort = discoveredPort
                            updateStep(1, StepStatus.COMPLETED, context.getString(R.string.already_paired))
                            delay(300.milliseconds)
                            startAdbSteps()
                        } else {
                            detectedPort = discoveredPort
                            updateStep(1, StepStatus.WARNING, context.getString(R.string.need_pairing))
                            delay(300.milliseconds)
                            showPairingSteps()
                        }
                    }
                }
            }
        }

        adbMdns = AdbMdns(
            context = context,
            serviceType = AdbMdns.TLS_CONNECT,
            observer = portObserver,
            onMaxRefresh = {
                if (!handled) {
                    handled = true
                    updateStep(0, StepStatus.WARNING, context.getString(R.string.no_port_detected))
                    adbDetectFailures++
                    if (adbDetectFailures >= 2) {
                        // 第二次仍未检测到 ADB 端口 → 直接进入重新配对。
                        showPairingSteps()
                    } else {
                        showEnableWirelessAdbStep()
                    }
                }
            },
            maxRefreshCount = 16,
            onPermissionRequired = {
                if (!handled && needsLocalNetworkPermission()) {
                    handled = true
                    _hasLocalNetworkPermission.value = false
                    waitingForLocalNetwork = false
                    updateStep(0, StepStatus.ERROR, context.getString(R.string.need_local_network_permission))
                    _errorMessage.value = context.getString(R.string.need_local_network_permission)
                }
            }
        ).apply { start() }

        // 2026-11-08（用户要求）：激活内置特权时第一步是检测 ADB 端口，加一个硬超时。
        // 2026-11-28（用户定稿）：超时从 6 秒改为 10 秒；第一次失败提示开启无线调试，
        // 第二次仍失败就直接进入重新配对。
        viewModelScope.launch(Dispatchers.Main) {
            delay(10_000)
            if (!handled) {
                handled = true
                adbMdns?.stop()
                adbMdns = null
                updateStep(
                    0,
                    StepStatus.WARNING,
                    "10 秒内未检测到 ADB 端口，已跳过检测，继续下一步"
                )
                adbDetectFailures++
                if (adbDetectFailures >= 2) {
                    showPairingSteps()
                } else {
                    showEnableWirelessAdbStep()
                }
            }
        }
    }

    private fun showEnableWirelessAdbStep() {
        pairingPhase = PairingPhase.ENABLE_WIRELESS
        insertStep(0, StepData(
            title = context.getString(R.string.enable_wireless_debugging),
            icon = Icons.Filled.WifiOff,
            status = StepStatus.RUNNING,
            description = context.getString(R.string.enable_wireless_debugging_hint)
                    + "\n若一直检测不到端口：把系统「无线调试」关掉再重新打开即可恢复，无需重启手机。",
            needsUserAction = true
        ))
        _currentStepIndex.value = 1
    }

    private fun showPairingSteps() {
        pairingPhase = PairingPhase.PAIRING
        val hasPermission = _hasNotificationPermission.value

        // 2026-10-18：通知权限不再是配对的阻塞条件。
        // 没有通知权限时仍启动配对服务，端口发现后由 StarterScreen 的应用内
        // 对话框兜底输入配对码；通知步骤只作为“建议开启”的提示。
        insertStep(1, StepData(
            title = context.getString(R.string.grant_notification_permission),
            icon = Icons.Filled.Notifications,
            status = if (hasPermission) StepStatus.COMPLETED else StepStatus.WARNING,
            description = if (hasPermission) context.getString(R.string.notification_permission_granted) else context.getString(R.string.notification_permission_required),
            needsUserAction = !hasPermission
        ))

        insertStep(2, StepData(
            title = context.getString(R.string.wireless_debugging_pairing),
            icon = Icons.Filled.QrCode,
            status = if (hasPermission) StepStatus.RUNNING else StepStatus.PENDING,
            description = if (hasPermission) context.getString(R.string.pairing_instruction)
            else "请先在上一步授予通知权限，授权后才会开始无线调试配对",
            needsUserAction = hasPermission
        ))

        _currentStepIndex.value = if (hasPermission) 2 else 1

        // 2026-12-05：没有通知权限时不能开始配对；配对码只会在通知栏显示，
        // 跳过权限会让用户根本无法输入 6 位配对码。
        if (hasPermission && atLeast30 && !needsLocalNetworkPermission()) {
            startPairingService()
        }
    }

    private fun startAdbSteps(forceRestart: Boolean = false) {
        FullDiagnostics.log("ADB", "startAdbSteps detectedPort=$detectedPort")
        // 端口检测期间 Binder 可能已经恢复：不要再启动第二个服务端。
        val binderPing = Stellar.pingBinder()
        if (binderPing && !forceRestart) {
            FullDiagnostics.log("ADB", "Binder 已就绪，取消本次 ADB 启动")
            setSuccess()
            return
        }
        val connectIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
        if (connectIndex >= 0) {
            updateStep(connectIndex, StepStatus.RUNNING, context.getString(R.string.connecting_ellipsis))
        }

        val targetHost = host ?: "127.0.0.1"
        val (shouldChange, newPort) = adbWirelessHelper.shouldChangePort(detectedPort)
        // 2026-10-31 修复：先用当前已授权的端口把服务启动起来；
        // 端口切换放到 Binder 就绪之后。否则部分 ROM 在 tcpip 重启 adbd 后
        // 新端口连接/授权未就绪，启动命令发不进去，表现为“等待服务启动超时”。
        pendingTcpipPort = if (!isRoot && shouldChange && newPort > 0) newPort else -1
        if (pendingTcpipPort > 0) {
            addOutputLine("先用当前端口 ${detectedPort} 启动服务，Binder 就绪后再切换到 ${pendingTcpipPort}...")
        }
        adbStartAttempts = 0
        // 2026-11-30（用户反馈“开启后总是掉特权”）：首次激活不再因为本进程暂时
        // 没有 Binder 就 --restart。App 刚启动/进程重启时 binder 还没投递，此时
        // 强杀会误伤健康服务端。只有等待 Binder 超时后的重试才强制重启。
        val needRestart = LaunchRecoveryPolicy.shouldForceRestart(forceRestart, binderPing)
        if (needRestart) {
            FullDiagnostics.log("ADB", "当前无可用 Binder，本次启动使用 --restart")
        }
        startAdbConnection(targetHost, detectedPort, forceRestart = needRestart)
    }

    private fun startAdbConnection(host: String, port: Int, forceRestart: Boolean = false) {
        lastAdbHost = host
        lastAdbPort = port
        adbStartAttempts++
        FullDiagnostics.log("ADB", "startAdbConnection attempt=$adbStartAttempts host=$host port=$port forceRestart=$forceRestart")
        addOutputLine("Connecting to $host:$port..." + if (forceRestart) "（强制重启服务端）" else "")
        // 先挂 Binder 监听：服务端通常 1~3 秒就投递成功，不能等后台 shell 的收尾 sleep 全部结束才显示成功。
        waitForService()
        adbWirelessHelper.startStellarViaAdb(
            host = host, port = port, coroutineScope = viewModelScope, forceRestart = forceRestart,
            onOutput = { output ->
                if (_isCompleted.value) return@startStellarViaAdb
                val visibleOutput = StartupLogPolicy.filterOutput(output, Stellar.pingBinder())
                if (visibleOutput.isEmpty()) return@startStellarViaAdb
                addOutputLine(visibleOutput)
                viewModelScope.launch(Dispatchers.Main) {
                    if (_isCompleted.value) return@launch
                    val steps = _steps.value
                    val connectIndex = steps.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                    val verifyIndex = steps.indexOfFirst { it.title == context.getString(R.string.verify_connection) }
                    val checkIndex = steps.indexOfFirst { it.title == context.getString(R.string.check_existing_service) }
                    val startIndex = steps.indexOfFirst { it.title == context.getString(R.string.start_service_process) }
                    val binderIndex = steps.indexOfFirst { it.title == context.getString(R.string.wait_binder_response) }

                    when {
                        output.contains("connected") -> {
                            if (connectIndex >= 0) updateStep(connectIndex, StepStatus.COMPLETED, context.getString(R.string.connection_success))
                            if (verifyIndex >= 0) updateStep(verifyIndex, StepStatus.COMPLETED, context.getString(R.string.verification_passed))
                        }
                        output.contains("检查现有服务") || output.contains("终止现有服务") -> {
                            if (connectIndex >= 0 && steps[connectIndex].status != StepStatus.COMPLETED) {
                                updateStep(connectIndex, StepStatus.COMPLETED, context.getString(R.string.connection_success))
                            }
                            if (verifyIndex >= 0 && steps[verifyIndex].status != StepStatus.COMPLETED) {
                                updateStep(verifyIndex, StepStatus.COMPLETED, context.getString(R.string.verification_passed))
                            }
                            if (checkIndex >= 0) updateStep(checkIndex, StepStatus.RUNNING, context.getString(R.string.checking_ellipsis))
                            // 2026-11-28（用户真机反馈：服务其实已连上，UI 却一直卡在“检查现有服务”转圈）：
                            // 服务已在运行时脚本不会再输出“启动服务进程”，这里加一个看门狗，
                            // 3 秒内没有后续进度就直接推进到“等待 Binder”。
                            launch {
                                delay(3000.milliseconds)
                                val cur = _steps.value
                                val ci = cur.indexOfFirst { it.title == context.getString(R.string.check_existing_service) }
                                val si = cur.indexOfFirst { it.title == context.getString(R.string.start_service_process) }
                                val bi = cur.indexOfFirst { it.title == context.getString(R.string.wait_binder_response) }
                                if (ci >= 0 && cur[ci].status == StepStatus.RUNNING &&
                                    (bi < 0 || (cur[bi].status != StepStatus.RUNNING &&
                                            cur[bi].status != StepStatus.COMPLETED))) {
                                    updateStep(ci, StepStatus.COMPLETED, context.getString(R.string.completed))
                                    if (si >= 0) updateStep(si, StepStatus.COMPLETED, context.getString(R.string.completed))
                                    if (bi >= 0) {
                                        updateStep(bi, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                                        waitForService()
                                    }
                                }
                            }
                        }
                        output.contains("启动服务进程") -> {
                            if (checkIndex >= 0) updateStep(checkIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
                            if (startIndex >= 0) updateStep(startIndex, StepStatus.RUNNING, context.getString(R.string.starting_ellipsis))
                            // 启动超时检查，2秒后如果还没开始等待 Binder，就自动开始
                            launch {
                                delay(2000.milliseconds)
                                val currentSteps = _steps.value
                                val currentBinderIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.wait_binder_response) }
                                if (currentBinderIndex >= 0 &&
                                    currentSteps[currentBinderIndex].status != StepStatus.RUNNING &&
                                    currentSteps[currentBinderIndex].status != StepStatus.COMPLETED) {
                                    val currentStartIndex = currentSteps.indexOfFirst { it.title == context.getString(R.string.start_service_process) }
                                    if (currentStartIndex >= 0) updateStep(currentStartIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
                                    updateStep(currentBinderIndex, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                                    waitForService()
                                }
                            }
                        }
                        // 服务进程已 fork，开始等待 Binder
                        output.contains("stellar_server 进程号为") || output.contains("stellar_starter 正常退出") -> {
                            if (startIndex >= 0) updateStep(startIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
                            if (binderIndex >= 0 && steps[binderIndex].status != StepStatus.RUNNING &&
                                steps[binderIndex].status != StepStatus.COMPLETED) {
                                updateStep(binderIndex, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                                waitForService()
                            }
                        }
                    }

                    visibleOutput.lines().forEach { line ->
                        val trimmedLine = line.trim()
                        if (trimmedLine.startsWith("错误：")) {
                            val msg = trimmedLine.substringAfter("错误：").trim()
                            if (StartupLogPolicy.isRecoverableLaunchRace(msg, Stellar.pingBinder())) {
                                FullDiagnostics.log("START", "忽略已被 Binder 就绪覆盖的瞬时启动错误: $msg")
                            } else if (msg.contains("Connection reset", ignoreCase = true) ||
                                msg.contains("Connection refused", ignoreCase = true) ||
                                msg.contains("EOF", ignoreCase = true)) {
                                // 旧端口失效，清掉后重新检测。
                                detectedPort = 0
                                val pairingStepIndex = _steps.value.indexOfFirst {
                                    it.title == context.getString(R.string.wireless_debugging_pairing)
                                }
                                if (pairingStepIndex >= 0) {
                                    pairingPhase = PairingPhase.PAIRING
                                    updateStep(
                                        pairingStepIndex,
                                        StepStatus.ERROR,
                                        context.getString(R.string.pairing_failed_retry),
                                        needsUserAction = true
                                    )
                                    _errorMessage.value = null
                                } else {
                                    setError(Exception(msg), _currentStepIndex.value)
                                }
                            } else {
                                setError(Exception(msg), _currentStepIndex.value)
                            }
                        }
                    }
                }
            },
            onError = { error ->
                if (_isCompleted.value) return@startStellarViaAdb
                addOutputLine("错误：${error.message}")
                viewModelScope.launch(Dispatchers.Main) {
                    val needsPairing = error is SSLException ||
                        error is ConnectException ||
                        error is SocketTimeoutException ||
                        error is SocketException ||
                        error is EOFException ||
                        error is IllegalStateException ||
                        (error.message ?: "").contains("Connection reset", ignoreCase = true) ||
                        (error.message ?: "").contains("Connection refused", ignoreCase = true)
                    if (needsPairing) {
                        // 旧端口已失效，清掉缓存；配对完成后重新检测端口。
                        detectedPort = 0
                        // 配对失败，回到配对步骤
                        val pairingStepIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.wireless_debugging_pairing) }
                        if (pairingStepIndex >= 0) {
                            pairingPhase = PairingPhase.PAIRING
                            updateStep(pairingStepIndex, StepStatus.ERROR, context.getString(R.string.pairing_failed_retry), needsUserAction = true)
                            _errorMessage.value = null // 不显示错误卡片，让用户重试配对
                        } else {
                            val connectIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                            setError(Exception(context.getString(R.string.need_pairing_to_connect)), if (connectIndex >= 0) connectIndex else _currentStepIndex.value)
                        }
                    } else {
                        val connectIndex = _steps.value.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                        setError(error, if (connectIndex >= 0) connectIndex else _currentStepIndex.value)
                    }
                }
            },
            onSuccess = {
                viewModelScope.launch(Dispatchers.Main) {
                    val steps = _steps.value
                    val binderIndex = steps.indexOfFirst { it.title == context.getString(R.string.wait_binder_response) }
                    val connectIndex = steps.indexOfFirst { it.title == context.getString(R.string.connect_adb_service) }
                    val verifyIndex = steps.indexOfFirst { it.title == context.getString(R.string.verify_connection) }
                    val checkIndex = steps.indexOfFirst { it.title == context.getString(R.string.check_existing_service) }
                    val startIndex = steps.indexOfFirst { it.title == context.getString(R.string.start_service_process) }

                    // 2026-11-28（用户真机反馈）：只要 ADB 启动命令成功返回，就认为
                    // 连接/校验/检查/启动全部完成——即使服务本来就在运行、没有输出
                    // “启动服务进程”，也不能把“检查现有服务”永远留在 RUNNING 转圈。
                    if (connectIndex >= 0) updateStep(connectIndex, StepStatus.COMPLETED, context.getString(R.string.connection_success))
                    if (verifyIndex >= 0) updateStep(verifyIndex, StepStatus.COMPLETED, context.getString(R.string.verification_passed))
                    if (checkIndex >= 0) updateStep(checkIndex, StepStatus.COMPLETED, context.getString(R.string.completed))
                    if (startIndex >= 0) updateStep(startIndex, StepStatus.COMPLETED, context.getString(R.string.completed))

                    if (binderIndex >= 0 &&
                        steps[binderIndex].status != StepStatus.RUNNING &&
                        steps[binderIndex].status != StepStatus.COMPLETED) {
                        updateStep(binderIndex, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                    }
                    if (!_isCompleted.value) {
                        waitForService()
                    }
                }
            }
        )
    }

    private fun startRoot(forceRestart: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                launch(Dispatchers.Main) {
                    updateStep(0, StepStatus.RUNNING, context.getString(R.string.checking_root_permission))
                }

                if (!Shell.getShell().isRoot) {
                    Shell.getCachedShell()?.close()
                    if (!Shell.getShell().isRoot) {
                        launch(Dispatchers.Main) {
                            setError(NotRootedException(), 0)
                        }
                        return@launch
                    }
                }

                launch(Dispatchers.Main) {
                    updateStep(0, StepStatus.COMPLETED, context.getString(R.string.root_permission_acquired))
                    updateStep(1, StepStatus.RUNNING, context.getString(R.string.checking_ellipsis))
                }

                val rootCommand = if (forceRestart) Starter.restartCommand else Starter.internalCommand
                addOutputLine("$ $rootCommand")
                Shell.cmd(rootCommand).to(object : CallbackList<String?>() {
                    override fun onAddElement(line: String?) {
                        line?.let {
                            addOutputLine(it)
                            viewModelScope.launch(Dispatchers.Main) {
                                when {
                                    it.contains("检查现有服务") || it.contains("终止现有服务") -> {
                                        updateStep(1, StepStatus.RUNNING, context.getString(R.string.checking_ellipsis))
                                        // 2026-11-28：服务已在运行时可能没有后续输出，看门狗避免一直转圈。
                                        launch {
                                            delay(3000.milliseconds)
                                            val cur = _steps.value
                                            if (cur.size > 3 && cur[1].status == StepStatus.RUNNING &&
                                                cur[3].status != StepStatus.RUNNING &&
                                                cur[3].status != StepStatus.COMPLETED) {
                                                updateStep(1, StepStatus.COMPLETED, context.getString(R.string.completed))
                                                updateStep(2, StepStatus.COMPLETED, context.getString(R.string.completed))
                                                updateStep(3, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                                                waitForService()
                                            }
                                        }
                                    }
                                    it.contains("启动服务进程") -> {
                                        updateStep(1, StepStatus.COMPLETED, context.getString(R.string.completed))
                                        updateStep(2, StepStatus.RUNNING, context.getString(R.string.starting_ellipsis))
                                    }
                                    it.contains("stellar_starter 正常退出") -> {
                                        updateStep(2, StepStatus.COMPLETED, context.getString(R.string.completed))
                                        updateStep(3, StepStatus.RUNNING, context.getString(R.string.waiting_response))
                                        waitForService()
                                    }
                                }
                            }
                        }
                    }
                }).submit { result ->
                    if (result.code != 0) {
                        val errorMsg = getErrorMessage(result.code)
                        addOutputLine("错误：$errorMsg")
                        viewModelScope.launch(Dispatchers.Main) {
                            setError(Exception(errorMsg), 2)
                        }
                    }
                }
            } catch (e: Exception) {
                addOutputLine("Error: ${e.message}")
                launch(Dispatchers.Main) {
                    setError(e, 0)
                }
            }
        }
    }

    @SuppressLint("StringFormatInvalid")
    private fun getErrorMessage(code: Int): String = when (code) {
        9 -> context.getString(R.string.error_cannot_kill_process)
        3 -> context.getString(R.string.error_cannot_set_classpath)
        4 -> context.getString(R.string.error_cannot_create_process)
        5 -> context.getString(R.string.error_app_process_failed)
        6 -> context.getString(R.string.error_permission_insufficient)
        7 -> context.getString(R.string.error_cannot_get_app_path)
        10 -> context.getString(R.string.error_selinux_blocked)
        else -> context.getString(R.string.error_start_failed_exit_code, code)
    }

    private fun waitForService() {
        if (waitingForBinder) return
        waitingForBinder = true
        waitJob = viewModelScope.launch {
            var binderReceived = false
            val listener = object : Stellar.OnBinderReceivedListener {
                override fun onBinderReceived() {
                    if (!binderReceived) {
                        binderReceived = true
                        Stellar.removeBinderReceivedListener(this)
                        setSuccess()
                    }
                }
            }
            Stellar.addBinderReceivedListener(listener)
            try {

            if (Stellar.pingBinder()) {
                binderReceived = true
                Stellar.removeBinderReceivedListener(listener)
                setSuccess()
                return@launch
            }

            val maxWaitTime = 40000L
            val checkInterval = 300L
            var elapsed = 0L

            while (elapsed < maxWaitTime && !binderReceived) {
                delay(checkInterval.milliseconds)
                elapsed += checkInterval

                if (!binderReceived && Stellar.pingBinder()) {
                    binderReceived = true
                    Stellar.removeBinderReceivedListener(listener)
                    setSuccess()
                    return@launch
                }

                if (elapsed % 1200L == 0L || elapsed >= maxWaitTime) {
                    FullDiagnostics.log("WAIT", "elapsed=${elapsed}ms/25000ms pingBinder=${Stellar.pingBinder()}")
                }

                if (hasErrorInOutput()) {
                    Stellar.removeBinderReceivedListener(listener)
                    setError(Exception(getLastErrorMessage()), if (isRoot) 3 else 6)
                    return@launch
                }
            }

            if (!binderReceived) {
                FullDiagnostics.log("WAIT", "TIMEOUT after ${maxWaitTime}ms; adbStartAttempts=$adbStartAttempts")
                Stellar.removeBinderReceivedListener(listener)
                // 2026-11-28：先确认 ADB 端口是否还活着。部分 ROM（vivo Android 16）
                // 在重试期间会换端口/关闭无线调试，继续用旧端口只会报“端口超时”。
                val portStillOk = if (!isRoot) {
                    withContext(Dispatchers.IO) {
                        try {
                            adbWirelessHelper.hasAdbPermission(lastAdbHost, lastAdbPort)
                        } catch (_: Throwable) {
                            false
                        }
                    }
                } else true

                if (!portStillOk) {
                    addOutputLine("ADB 端口 $lastAdbPort 已不可用，重新检测端口...")
                    waitingForBinder = false
                    startDetection()
                } else if (isRoot && !_isCompleted.value && rootStartAttempts < 3) {
                    // 2026-11-30：root 路径原来超时后直接报错，僵尸服务端会一直复用。
                    // 这里补上与 ADB 相同的强制重启重试。
                    rootStartAttempts++
                    addOutputLine("等待 Binder 超时，强制重启服务端（第 $rootStartAttempts/3 次）...")
                    waitingForBinder = false
                    startRoot(forceRestart = true)
                } else if (!isRoot && !_isCompleted.value && adbStartAttempts < 3) {
                    // 2026-10-31：等待超时后自动用当前端口重试启动，最多 3 次。
                    addOutputLine("等待 Binder 超时，强制重启服务端（第 ${adbStartAttempts + 1}/3 次）...")
                    waitingForBinder = false
                    startAdbConnection(lastAdbHost, lastAdbPort, forceRestart = true)
                } else {
                    setError(Exception(context.getString(R.string.error_wait_service_timeout)), if (isRoot) 3 else 6)
                }
            }
            } finally {
                Stellar.removeBinderReceivedListener(listener)
            }
        }
    }

    private fun hasErrorInOutput(): Boolean = _outputLines.value.any {
        it.contains("错误：") || it.contains("Error:") ||
        it.contains("Exception") || it.contains("FATAL")
    }

    private fun getLastErrorMessage(): String {
        val errorLines = _outputLines.value.filter {
            it.contains("错误：") || it.contains("Error:")
        }
        return if (errorLines.isNotEmpty()) {
            errorLines.last().substringAfter("错误：").substringAfter("Error:").trim()
        } else context.getString(R.string.error_start_failed_check_logs)
    }
}

internal class StarterViewModelFactory(
    private val context: Context,
    private val isRoot: Boolean,
    private val host: String?,
    private val port: Int,
    private val hasSecureSettings: Boolean = false
) : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return StarterViewModel(context, isRoot, host, port, hasSecureSettings) as T
    }
}

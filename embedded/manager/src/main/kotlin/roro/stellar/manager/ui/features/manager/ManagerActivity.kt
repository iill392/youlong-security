package roro.stellar.manager.ui.features.manager

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import roro.stellar.manager.ui.theme.StellarTheme
import roro.stellar.manager.ui.theme.ThemePreferences

class ManagerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_ROUTE = "route"
        private const val EXTRA_IS_ROOT = "is_root"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_HAS_SECURE_SETTINGS = "has_secure_settings"
        private const val EXTRA_SHOW_MANUAL_PAIRING = "show_manual_pairing"

        fun createStarterIntent(
            context: Context,
            isRoot: Boolean,
            host: String?,
            port: Int,
            hasSecureSettings: Boolean = false
        ): Intent {
            return Intent(context, ManagerActivity::class.java).apply {
                putExtra(EXTRA_ROUTE, ManagerRoute.Starter.route)
                putExtra(EXTRA_IS_ROOT, isRoot)
                putExtra(EXTRA_HOST, host)
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_HAS_SECURE_SETTINGS, hasSecureSettings)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val route = intent.getStringExtra(EXTRA_ROUTE) ?: ManagerRoute.Starter.route
        val isRoot = intent.getBooleanExtra(EXTRA_IS_ROOT, true)
        val host = intent.getStringExtra(EXTRA_HOST)
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val hasSecureSettings = intent.getBooleanExtra(EXTRA_HAS_SECURE_SETTINGS, false)
        val showManualPairing = intent.getBooleanExtra(EXTRA_SHOW_MANUAL_PAIRING, false)

        // 2026-10-30：记录“进入内置特权界面”，由宿主 RuntimeEventReceiver 写入统一日志。
        try {
            sendBroadcast(
                Intent("com.youlong.hd.action.RUNTIME_EVENT")
                    .setPackage(packageName)
                    .putExtra("event", "进入内置特权界面")
                    .putExtra("detail", "route=$route")
            )
        } catch (_: Throwable) {
        }

        setContent {
            val themeMode = ThemePreferences.themeMode.value
            StellarTheme(themeMode = themeMode) {
                // 2026-11-01：原生背景，不再使用控制台渐变。
                androidx.compose.material3.Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ManagerNavHost(
                        startRoute = route,
                        isRoot = isRoot,
                        host = host,
                        port = port,
                        hasSecureSettings = hasSecureSettings,
                        showManualPairing = showManualPairing,
                        onClose = { finish() }
                    )
                }
            }
        }
    }
}

@Composable
private fun ManagerNavHost(
    startRoute: String,
    isRoot: Boolean,
    host: String?,
    port: Int,
    hasSecureSettings: Boolean = false,
    showManualPairing: Boolean = false,
    onClose: () -> Unit
) {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = startRoute
    ) {
        composable(ManagerRoute.Starter.route) {
            StarterScreen(
                isRoot = isRoot,
                host = host,
                port = port,
                hasSecureSettings = hasSecureSettings,
                showManualPairing = showManualPairing,
                onClose = onClose
            )
        }
    }
}

sealed class ManagerRoute(val route: String) {
    data object Logs : ManagerRoute("logs")
    data object Starter : ManagerRoute("starter")
}

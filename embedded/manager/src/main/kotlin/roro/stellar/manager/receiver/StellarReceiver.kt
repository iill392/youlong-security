package roro.stellar.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import roro.stellar.Stellar
import roro.stellar.manager.StellarSettings

class StellarReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (StellarSettings.isUserStopped(context)) return
        val forceRestart = intent.getBooleanExtra("force_restart", true)
        // 2026-12-12：强制重启用于“僵尸服务端”（Binder 还能 ping、命令全超时），
        // 这时 pingBinder() 一定是 true，旧代码在这里直接 return，等于把
        // StellarHealth.noteCommandTimeout() 的恢复路径整条废掉。
        // 普通拉起才在 Binder 已可用时跳过。
        if (!forceRestart && Stellar.pingBinder()) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (StellarSettings.isUserStopped(context)) return@launch
                StellarReceiverStarter.start(context, forceStart = true, forceRestart = forceRestart)
            } finally {
                pending.finish()
            }
        }
    }
}

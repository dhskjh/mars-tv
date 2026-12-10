package io.wren.ministream

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.wren.ministream.data.Store

/**
 * 开机自启：收到 BOOT_COMPLETED 后，只有在设置里打开过「开机自启」才拉起主界面。
 *
 * 注意几点：
 * - 必须在 Manifest 里声明 RECEIVE_BOOT_COMPLETED 权限并静态注册本接收器；
 * - Android 8+ 对后台启动 Activity 有限制，但开机广播属于豁免场景，实测机顶盒可用；
 * - 开关默认关闭，避免用户没同意就自启（国产盒子对"偷偷自启"很敏感）。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != "android.intent.action.LOCKED_BOOT_COMPLETED"
        ) return

        val enabled = runCatching { Store(context).settings.autoStart }.getOrDefault(false)
        if (!enabled) {
            Log.i(TAG, "开机自启关闭，跳过")
            return
        }
        Log.i(TAG, "开机自启：拉起 MARS TV")
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launch) }
                .onFailure { Log.w(TAG, "开机自启失败：${it.message}") }
        }
    }

    private companion object {
        const val TAG = "MARSBoot"
    }
}

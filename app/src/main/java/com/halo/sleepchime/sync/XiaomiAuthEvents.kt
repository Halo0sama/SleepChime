package com.halo.sleepchime.sync

import android.content.Context
import android.content.Intent

/**
 * 小米账号会话变化事件（登录成功 / 退出登录）。
 *
 * 推荐接线（最简方案，Lead 采用其一即可）：
 * - **主推荐**：UI 用 `registerForActivityResult(StartActivityForResult())`
 *   打开 [XiaomiLoginActivity.intent]，`result.resultCode == RESULT_OK` 后调用
 *   `repository.refreshXiaomiStatus()`（已存在的公开方法）。
 * - **补充广播**：本对象发出的包内广播给其他组件（前台服务/Widget/接收器）用，
 *   `action = [ACTION_SESSION_CHANGED]`，`setPackage()` 限定本 App。
 */
object XiaomiAuthEvents {

    /** 包内广播 action：小米账号会话发生变化。 */
    const val ACTION_SESSION_CHANGED = "com.halo.sleepchime.action.XIAOMI_SESSION_CHANGED"

    /** 最近一次会话变化时间（epoch millis），0 表示本次进程内尚未变化。 */
    @Volatile
    var lastChangedAt: Long = 0L
        private set

    /** 登录成功 / 退出登录后调用；广播失败不影响登录结果。 */
    fun notifyChanged(context: Context) {
        lastChangedAt = System.currentTimeMillis()
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(ACTION_SESSION_CHANGED).setPackage(context.packageName),
            )
        }
    }
}

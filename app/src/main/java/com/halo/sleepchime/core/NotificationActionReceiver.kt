package com.halo.sleepchime.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.halo.sleepchime.alarm.AlarmRingService

/**
 * 通知按钮与快捷操作的统一接收器（exported=false，只能来自本应用的通知）。
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val repository = AppGraph.init(context).let { AppGraph.repository }
        when (intent.action) {
            Actions.MANUAL_SLEEP -> repository.manualSleep()
            Actions.MANUAL_WAKE -> {
                repository.manualWake()
                context.stopService(Intent(context, AlarmRingService::class.java))
            }
            Actions.CANCEL_ALARM -> {
                repository.cancelAlarm()
                context.stopService(Intent(context, AlarmRingService::class.java))
            }
            Actions.SNOOZE -> {
                repository.snoozeAlarm()
                context.stopService(Intent(context, AlarmRingService::class.java))
            }
            Actions.DISMISS -> {
                repository.dismissAlarm()
                context.stopService(Intent(context, AlarmRingService::class.java))
            }
        }
    }
}

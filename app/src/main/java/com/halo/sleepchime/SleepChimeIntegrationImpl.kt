package com.halo.sleepchime

import android.content.Context
import com.halo.sleepchime.alarm.AlarmScheduler
import com.halo.sleepchime.core.SleepChimeIntegration
import com.halo.sleepchime.core.gateway.AlarmGateway
import com.halo.sleepchime.core.gateway.ShellExecutor
import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.gateway.RecommendationGateway
import com.halo.sleepchime.core.gateway.ReminderGateway
import com.halo.sleepchime.core.gateway.TimetableGateway
import com.halo.sleepchime.core.gateway.XiaomiHealthGateway
import com.halo.sleepchime.data.HealthConnectRepository
import com.halo.sleepchime.detect.SleepMonitorService
import com.halo.sleepchime.recommend.RecommendationEngineImpl
import com.halo.sleepchime.reminder.BedtimeReminderScheduler
import com.halo.sleepchime.sync.XiaomiHealthGatewayImpl
import com.halo.sleepchime.perm.ShizukuShell
import com.halo.sleepchime.timetable.TimetableGatewayImpl

/**
 * 生产接线：把平台层实现（core-dev 提供的 data/detect/perm/alarm）注册进
 * [com.halo.sleepchime.core.AppGraph]。放在 Application 初始化时调用。
 *
 * 这里故意用 lazy：首次真正用到某项能力时才实例化，避免冷启动就创建
 * HealthConnectClient / 绑定 Shizuku 等开销。
 */
class SleepChimeIntegrationImpl(context: Context) : SleepChimeIntegration {

    private val appContext = context.applicationContext

    private val healthConnect: SleepDataGateway by lazy { HealthConnectRepository(appContext) }
    private val alarmScheduler: AlarmGateway by lazy { AlarmScheduler(appContext) }
    private val shizukuShell: ShellExecutor by lazy { ShizukuShell() }
    private val timetableGateway: TimetableGateway by lazy { TimetableGatewayImpl() }
    private val recommendationEngine: RecommendationGateway by lazy { RecommendationEngineImpl() }
    private val reminderScheduler: ReminderGateway by lazy { BedtimeReminderScheduler(appContext) }
    private val xiaomiHealthGateway: XiaomiHealthGateway by lazy { XiaomiHealthGatewayImpl(appContext) }

    override fun sleepData(): SleepDataGateway = healthConnect

    override fun alarm(): AlarmGateway = alarmScheduler

    override fun shell(): ShellExecutor = shizukuShell

    override fun timetable(): TimetableGateway = timetableGateway

    override fun recommendation(): RecommendationGateway = recommendationEngine

    override fun reminder(): ReminderGateway = reminderScheduler

    override fun xiaomiHealth(): XiaomiHealthGateway = xiaomiHealthGateway

    override fun startMonitor(context: Context) {
        runCatching { SleepMonitorService.start(context) }
    }

    override fun stopMonitor(context: Context) {
        runCatching { SleepMonitorService.stop(context) }
    }
}

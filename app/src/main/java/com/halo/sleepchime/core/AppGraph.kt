package com.halo.sleepchime.core

import android.content.Context
import com.halo.sleepchime.core.gateway.AlarmGateway
import com.halo.sleepchime.core.gateway.NoAlarmGateway
import com.halo.sleepchime.core.gateway.NoRecommendationGateway
import com.halo.sleepchime.core.gateway.NoReminderGateway
import com.halo.sleepchime.core.gateway.NoShellExecutor
import com.halo.sleepchime.core.gateway.NoSleepDataGateway
import com.halo.sleepchime.core.gateway.NoTimetableGateway
import com.halo.sleepchime.core.gateway.NoXiaomiHealthGateway
import com.halo.sleepchime.core.gateway.RecommendationGateway
import com.halo.sleepchime.core.gateway.ReminderGateway
import com.halo.sleepchime.core.gateway.ShellExecutor
import com.halo.sleepchime.core.gateway.SleepDataGateway
import com.halo.sleepchime.core.gateway.TimetableGateway
import com.halo.sleepchime.core.gateway.XiaomiHealthGateway

/**
 * 真实平台能力的接线点。各能力实现后在 sleepchime 集成层注册；未注册时使用
 * no-op 实现，保证骨架可独立编译运行（例如纯 UI 预览）。
 */
object AppGraph {

    @Volatile
    private var initialized = false

    lateinit var repository: AppRepository
        private set

    lateinit var settingsStore: SettingsStore
        private set

    lateinit var notificationCenter: NotificationCenter
        private set

    lateinit var permissionCenter: PermissionCenter
        private set

    var sleepData: SleepDataGateway = NoSleepDataGateway
        private set
    var alarm: AlarmGateway = NoAlarmGateway
        private set
    var shell: ShellExecutor = NoShellExecutor
        private set
    var timetable: TimetableGateway = NoTimetableGateway
        private set
    var recommendation: RecommendationGateway = NoRecommendationGateway
        private set
    var reminder: ReminderGateway = NoReminderGateway
        private set
    var xiaomiHealth: XiaomiHealthGateway = NoXiaomiHealthGateway
        private set
    var integration: SleepChimeIntegration = SleepChimeIntegration.EMPTY
        private set

    @Synchronized
    fun install(integration: SleepChimeIntegration) {
        this.integration = integration
        this.sleepData = integration.sleepData()
        this.alarm = integration.alarm()
        this.shell = integration.shell()
        this.timetable = integration.timetable()
        this.recommendation = integration.recommendation()
        this.reminder = integration.reminder()
        this.xiaomiHealth = integration.xiaomiHealth()
    }

    @Synchronized
    fun init(context: Context): AppRepository {
        if (initialized) return repository
        val app = context.applicationContext
        settingsStore = SettingsStore(app)
        notificationCenter = NotificationCenter(app).also { it.createChannels() }
        permissionCenter = PermissionCenter(app)
        repository = AppRepository(
            context = app,
            settingsStore = settingsStore,
            notifications = notificationCenter,
            permissions = permissionCenter,
            alarmGateway = { alarm },
            sleepDataGateway = { sleepData },
            shellExecutor = { shell },
            integration = { integration },
            timetableGateway = { timetable },
            recommendationGateway = { recommendation },
            reminderGateway = { reminder },
            xiaomiGateway = { xiaomiHealth },
        )
        initialized = true
        // Any entry point (activity, receiver, service) gets a live repository.
        repository.start()
        return repository
    }
}

/**
 * 平台能力插件集合。真实实现由 SleepChimeIntegrationImpl 组装；也可保持 EMPTY
 * 用于纯 UI 预览。
 */
interface SleepChimeIntegration {
    fun sleepData(): SleepDataGateway = NoSleepDataGateway
    fun alarm(): AlarmGateway = NoAlarmGateway
    fun shell(): ShellExecutor = NoShellExecutor
    fun timetable(): TimetableGateway = NoTimetableGateway
    fun recommendation(): RecommendationGateway = NoRecommendationGateway
    fun reminder(): ReminderGateway = NoReminderGateway
    fun xiaomiHealth(): XiaomiHealthGateway = NoXiaomiHealthGateway

    /** 启动/停止常驻监测前台服务；真实实现里由 AlarmManager/前台服务负责。 */
    fun startMonitor(context: Context) = Unit
    fun stopMonitor(context: Context) = Unit

    object EMPTY : SleepChimeIntegration
}

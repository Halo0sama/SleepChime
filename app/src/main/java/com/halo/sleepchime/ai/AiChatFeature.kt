package com.halo.sleepchime.ai

import android.content.Context
import com.halo.sleepchime.BuildConfig
import com.halo.sleepchime.ai.client.DeepSeekResponsesClient
import com.halo.sleepchime.ai.tools.AiToolCatalog
import com.halo.sleepchime.ai.tools.AiToolRegistry
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.ZoneId

/**
 * AI 睡眠管家的进程级接线（UI 唯一入口）：
 *
 * ```
 * val controller = AiChatFeature.controller(context)   // 单例，跨页面/后台继续生成
 * val state by controller.state.collectAsState()
 * LaunchedEffect(Unit) { controller.ensureLoaded() }
 * controller.send("今晚几点睡？"); controller.stop(); controller.retry(); controller.clear()
 * ```
 *
 * 设置页：
 * - `AiChatFeature.saveApiKey(key)` / `clearApiKey()`（写 `settings.ai.apiKeyOverride`，空=用内置 BuildConfig key）
 * - `AiChatFeature.setEnabled(bool)`（写 `settings.ai.enabled`）
 * - `AiChatFeature.testConnection(apiKeyOverride = 输入框里的 key)` → [AiConnectionTestResult]
 *
 * 注意：本类不会打印/持久化 API key；key 只经 [AppRepository.deepSeekApiKey] 读入请求头。
 */
object AiChatFeature {

    private val appScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Default) }

    @Volatile
    private var controllerInstance: AiChatController? = null

    @Volatile
    private var clientInstance: DeepSeekResponsesClient? = null

    /** 获取（首次创建）进程级 controller；确保 AppGraph 已初始化。 */
    fun controller(context: Context): AiChatController {
        controllerInstance?.let { return it }
        synchronized(this) {
            controllerInstance?.let { return it }
            val app = context.applicationContext
            val repository = AppGraph.init(app)
            val client = ensureClient(repository)
            val instance = AiChatController(
                client = client,
                toolExecutor = AiToolRegistry(repository),
                configProvider = { buildConfig(repository) },
                sessionStore = DataStoreAiChatSessionStore(app),
                scope = appScope,
            )
            controllerInstance = instance
            return instance
        }
    }

    /** UI 侧便捷入口：聊天页是否可用（设置里启用且有 key）。 */
    fun isAvailable(context: Context): Boolean {
        val repository = AppGraph.init(context.applicationContext)
        val settings = repository.state.value.settings
        return settings.ai.enabled && runCatching { repository.deepSeekApiKey() }.getOrDefault("").isNotBlank()
    }

    /** 保存用户覆盖的 API key（空白 → 清除覆盖，回落到内置 BuildConfig key）。 */
    fun saveApiKey(key: String) {
        val repository = AppGraph.repository
        repository.updateSettings { settings ->
            settings.copy(ai = settings.ai.copy(apiKeyOverride = key.trim()))
        }
        repository.refreshAiStatus()
    }

    fun clearApiKey() = saveApiKey("")

    fun setEnabled(enabled: Boolean) {
        val repository = AppGraph.repository
        repository.updateSettings { settings ->
            settings.copy(ai = settings.ai.copy(enabled = enabled))
        }
        repository.refreshAiStatus()
    }

    fun setModel(model: String) {
        val repository = AppGraph.repository
        repository.updateSettings { settings ->
            settings.copy(ai = settings.ai.copy(model = model.trim().ifBlank { DEFAULT_MODEL }))
        }
        repository.refreshAiStatus()
    }

    /**
     * 设置页「测试连接」：最小请求验证 key/网络/模型（不抛异常）。
     * [apiKeyOverride] 用于测试还没保存进设置的新 key。
     */
    suspend fun testConnection(
        apiKeyOverride: String? = null,
        context: Context? = null,
    ): AiConnectionTestResult {
        context?.let { AppGraph.init(it.applicationContext) }
        val repository = AppGraph.repository
        val client = ensureClient(repository)
        val model = repository.state.value.settings.ai.model.ifBlank { DEFAULT_MODEL }
        return client.testConnection(model = model, apiKeyOverride = apiKeyOverride)
    }

    /** 会话缓存命中率（设置页展示；无会话数据时 null）。 */
    fun cacheHitRate(): Float? = controllerInstance?.state?.value?.cacheHitRate

    /** 会话累计用量（设置页/「用量统计」弹层）。 */
    fun sessionUsage(): AiUsage = controllerInstance?.state?.value?.sessionUsage ?: AiUsage.ZERO

    // ------------------------------------------------------------------ 内部组装

    private fun ensureClient(repository: AppRepository): DeepSeekResponsesClient {
        clientInstance?.let { return it }
        val client = DeepSeekResponsesClient(
            apiKeyProvider = {
                runCatching { repository.deepSeekApiKey() }.getOrNull()
            },
            baseUrl = BuildConfig.DEEPSEEK_BASE_URL
                .takeIf { it.isNotBlank() }
                ?: DeepSeekResponsesClient.DEFAULT_BASE_URL,
            defaultModel = repository.state.value.settings.ai.model.ifBlank { DEFAULT_MODEL },
        )
        clientInstance = client
        return client
    }

    private fun buildConfig(repository: AppRepository): AiChatConfig {
        val settings = repository.state.value.settings
        val zoneId = ZoneId.systemDefault().id
        return AiChatConfig(
            enabled = settings.ai.enabled,
            model = settings.ai.model.ifBlank { DEFAULT_MODEL },
            maxRounds = MAX_TOOL_ROUNDS,
            budget = ContextBudget(),
            stream = true,
            // 睡眠管家默认关闭思考（research §4）；复杂分析可后续加“深度模式”切 low。
            reasoningEffort = "none",
            echoReasoningItems = false,
            // 稳定前缀：只含固定时区，不含当前日期（日期放 user 消息尾部）。
            baseInstructions = AiInstructions.buildInstructions(zoneId, AiToolCatalog.toolNames),
        )
    }

    private const val DEFAULT_MODEL = "deepseek-flash"
    private const val MAX_TOOL_ROUNDS = 6
}

package com.halo.sleepchime.sync

import android.content.Context
import com.halo.sleepchime.core.gateway.XiaomiHealthGateway
import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 小米账号/云健康能力实现（v0.2.2 起接入**已验证**的 Mi Fitness 中国区云协议）。
 *
 * 能力：
 * - 账号登录态（WebView 登录得到的 `userId`/`passToken` cookie）；
 * - [syncCloud]：云端同步 sleep/steps/heart_rate → 写 App 私有缓存 `xiaomi_health_cache`；
 * - [cachedCloudSnapshot]：同步读缓存（不触网，供 UI 冷启动展示）；
 * - [fetchHealthSummary]：优先新鲜缓存（30 分钟内）→ 否则同步；失败返回诚实降级 JSON；
 * - [lastCloudError]：脱敏中文失败原因（绝不包含 cookie/token）；
 * - [logout]：清除会话**与**云端缓存。
 *
 * 并发：同一进程内 [syncCloud] 用 Mutex 串行化，避免自动同步 + 手动同步重复请求。
 * 安全：凭证只在内存/App 私有存储；本类不打印任何 cookie/token。
 *
 * 接线（Lead 负责）：`SleepChimeIntegrationImpl.override fun xiaomiHealth() = XiaomiHealthGatewayImpl(appContext)`
 */
class XiaomiHealthGatewayImpl(
    private val store: XiaomiSessionSource,
    private val cache: XiaomiCloudCacheSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val client: XiaomiCloudClient = MiFitnessCloudClient(
        sessionProvider = { store.load() },
        sessionUpdater = { store.save(it) },
    ),
) : XiaomiHealthGateway {

    constructor(context: Context) : this(XiaomiSessionStore(context), XiaomiCloudCache(context))

    private val syncMutex = Mutex()

    @Volatile
    private var lastCloudError: String? = null

    // ---------------------------------------------------------------- 账号态

    override fun isLoggedIn(): Boolean =
        runCatching { store.load().loggedIn }.getOrDefault(false)

    override fun nickname(): String? =
        runCatching { store.load().nickname }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun logout() {
        runCatching { store.clear() }
        runCatching { cache.clear() }
        lastCloudError = null
    }

    // ---------------------------------------------------------------- 云端数据

    override fun cachedCloudSnapshot(): XiaomiCloudSnapshot? = runCatching {
        if (isLoggedIn()) cache.load() else null
    }.getOrNull()

    override fun lastCloudError(): String? = lastCloudError

    /**
     * 主动同步云端健康数据。
     *
     * - `force=false`：本地缓存 30 分钟内新鲜 → 直接返回缓存（不触网，避免 DND/自动同步风暴）；
     *   缓存缺失/过期 → 网络同步；
     * - `force=true`：**绕过缓存新鲜度强制网络同步**（DND 误触发守卫等场景必须拿最新数据）；
     * - 失败返回 null 并写 [lastCloudError]（保留旧缓存不删）。
     */
    override suspend fun syncCloud(days: Int, force: Boolean): XiaomiCloudSnapshot? =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (!isLoggedIn()) {
                    lastCloudError = MiFitnessCloudClient.REASON_NOT_LOGGED_IN
                    return@withLock null
                }
                if (!force) {
                    val cached = runCatching { cache.load() }.getOrNull()
                    if (cached != null && XiaomiCloudCachePolicy.isFresh(cached, clock())) {
                        lastCloudError = null
                        return@withLock cached
                    }
                }
                val safeDays = days.coerceIn(1, 90)
                when (val result = runCatching { client.sync(safeDays) }.getOrElse {
                    MiFitnessCloudSyncResult.Failure(MiFitnessCloudClient.REASON_UNAVAILABLE)
                }) {
                    is MiFitnessCloudSyncResult.Success -> {
                        runCatching { cache.save(result.snapshot) }
                        lastCloudError = null
                        result.snapshot
                    }

                    is MiFitnessCloudSyncResult.Failure -> {
                        lastCloudError = result.reason.takeIf { it.isNotBlank() }
                            ?: MiFitnessCloudClient.REASON_UNAVAILABLE
                        null
                    }
                }
            }
        }

    /**
     * 健康摘要 JSON：
     * 1. 未登录 → notLoggedIn；
     * 2. 缓存新鲜（30 分钟内）→ 直接返回真实数据（`fromCache:true`，不触网）；
     * 3. 否则同步一次 → 成功返回真实数据（`fromCache:false`）；
     * 4. 失败 → `available:false` + 脱敏原因（绝不编造数据）。
     *
     * 绝不抛异常（AI 工具循环里不能因为网络/解析问题中断）。
     */
    override suspend fun fetchHealthSummary(days: Int): String {
        if (!isLoggedIn()) return XiaomiHealthSummary.notLoggedInJson()
        val cached = cachedCloudSnapshot()
        if (cached != null && XiaomiCloudCachePolicy.isFresh(cached, clock())) {
            return XiaomiHealthSummary.cloudJson(cached, fromCache = true)
        }
        val synced = runCatching { syncCloud(days, force = false) }.getOrNull()
        if (synced != null) {
            return XiaomiHealthSummary.cloudJson(synced, fromCache = false)
        }
        return XiaomiHealthSummary.degradedJson(lastCloudError)
    }

    // ---------------------------------------------------------------- 供 UI/QA 使用的附加信息

    /** 会话保存时间（epoch millis），未登录返回 null。 */
    fun savedAt(): Long? = runCatching {
        store.load().let { if (it.loggedIn) it.savedAt.takeIf { ts -> ts > 0L } else null }
    }.getOrNull()

    /** 脱敏会话摘要：只含字段有无/长度，供 logcat（不含 cookie 明文）。 */
    fun redactedSummary(): String =
        runCatching { XiaomiSessionCodec.redactedSummary(store.load()) }
            .getOrDefault("loggedIn=false")

    /** 脱敏诊断 JSON，供 QA/设置页展示（含缓存摘要，不含凭证）。 */
    fun statusJson(): String = runCatching {
        val cached = runCatching { cache.load() }.getOrNull()
        XiaomiHealthSummary.statusJson(store.load(), cached)
    }.getOrElse { XiaomiHealthSummary.notLoggedInJson() }

    /** 调试/QA：清空云端缓存（保留登录态）。 */
    fun clearCloudCache() {
        runCatching { cache.clear() }
    }
}

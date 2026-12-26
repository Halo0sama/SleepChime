package com.halo.sleepchime.sync

import android.content.Context
import android.content.SharedPreferences

/**
 * 会话的最小读取接口：把 Android SharedPreferences 隔离在一层薄接口后面，
 * 让 [XiaomiHealthGatewayImpl] 的降级逻辑能用 JVM 假实现做单测。
 */
interface XiaomiSessionSource {
    fun load(): XiaomiSession
    fun clear()

    /**
     * 保存会话（passToken 轮换写回等）。默认 no-op：测试里只读的假实现可不关心写入。
     * 真实实现 [XiaomiSessionStore] 会同步落盘（commit）。
     */
    fun save(session: XiaomiSession): Boolean = false
}

/**
 * 小米账号会话存储：**App 私有** SharedPreferences（MODE_PRIVATE），不写日志。
 *
 * 读取是同步的（`getString` + 一次 JSON 解析，微秒级），满足
 * [com.halo.sleepchime.core.gateway.XiaomiHealthGateway.isLoggedIn] 的同步契约。
 */
class XiaomiSessionStore(context: Context) : XiaomiSessionSource {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): XiaomiSession =
        XiaomiSessionCodec.decode(
            runCatching { prefs.getString(KEY_SESSION, null) }.getOrNull(),
        )

    /**
     * 保存并同步落盘（commit 而不是 apply）：登录 Activity 保存后马上 finish，
     * 返回给调用方时数据必须已持久化。
     */
    override fun save(session: XiaomiSession): Boolean {
        val payload = XiaomiSessionCodec.encode(session)
        return runCatching { prefs.edit().putString(KEY_SESSION, payload).commit() }
            .getOrDefault(false)
    }

    override fun clear() {
        runCatching { prefs.edit().remove(KEY_SESSION).commit() }
    }

    /** 是否已登录（同步）。 */
    val isLoggedIn: Boolean get() = load().loggedIn

    /** 昵称（同步），未登录/未知返回 null。 */
    fun nickname(): String? = load().nickname

    fun accountCookie(): String? = load().accountCookie

    fun hlthCookie(): String? = load().hlthCookie

    fun iMiCookie(): String? = load().iMiCookie

    fun savedAt(): Long = load().savedAt

    /** 脱敏摘要（不含 cookie 明文），用于调试/QA。 */
    fun redactedSummary(): String = XiaomiSessionCodec.redactedSummary(load())

    companion object {
        const val PREFS_NAME = "xiaomi_session"

        /** JSON 会话的存储键（v1：字段变化时升级 key 或保持向后兼容解析）。 */
        private const val KEY_SESSION = "session_json_v1"
    }
}

package com.halo.sleepchime.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

/** 独立的 AI 会话 DataStore（与 core 的 settings DataStore 分开，清空会话不影响设置）。 */
private val Context.aiChatDataStore by preferencesDataStore(name = "ai_chat")

/**
 * 会话持久化（DataStore Preferences 单 key 存 JSON）。
 *
 * 失败策略：读写异常一律吞掉（聊天不能因为磁盘问题崩溃），最坏情况是丢历史记录。
 */
class DataStoreAiChatSessionStore(context: Context) : AiChatSessionStore {

    private val appContext = context.applicationContext

    override suspend fun load(): AiSessionSnapshot? = runCatching {
        AiSessionCodec.decode(appContext.aiChatDataStore.data.first()[KEY_SESSION])
    }.getOrNull()

    override suspend fun save(snapshot: AiSessionSnapshot) {
        runCatching {
            appContext.aiChatDataStore.edit { prefs ->
                prefs[KEY_SESSION] = AiSessionCodec.encode(snapshot)
            }
        }
    }

    override suspend fun clear() {
        runCatching {
            appContext.aiChatDataStore.edit { prefs -> prefs.remove(KEY_SESSION) }
        }
    }

    private companion object {
        val KEY_SESSION = stringPreferencesKey("chat_session_v1")
    }
}

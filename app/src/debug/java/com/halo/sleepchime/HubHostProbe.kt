package com.halo.sleepchime
import android.content.Context
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import com.halo.sleepchime.ai.client.DeepSeekResponsesClient
import com.halo.sleepchime.ai.protocol.*
import com.halo.sleepchime.core.AppGraph
object HubHostProbe {
    @JvmStatic fun call(context: Context,p: JSONObject): JSONObject = when(p.getString("op")) {
        "ask" -> JSONObject().put("answer",runBlocking {
            DeepSeekResponsesClient({ "skylark-proxy" }).createResponse(ResponsesRequest("deepseek-flash","你是睡眠助理。",listOf(InputItem.UserText(p.getString("text"))))).output.filterIsInstance<OutputItem.Message>().joinToString("") { it.text }
        })
        "sleep.start" -> JSONObject(AppGraph.repository.toolManualSleep(0))
        "sleep.end" -> JSONObject(AppGraph.repository.toolCancelAlarm())
        else -> error("未知测试操作")
    }
}

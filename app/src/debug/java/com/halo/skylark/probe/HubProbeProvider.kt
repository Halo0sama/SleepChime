package com.halo.skylark.probe

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.halo.skylark.sdk.HubClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Only copied into an adapted app's debug source set; no release entry point. */
class HubProbeProvider : ContentProvider() {
    override fun onCreate()=true
    override fun call(method: String,arg: String?,extras: Bundle?): Bundle {
        require(Binder.getCallingUid() in setOf(0,2000))
        val p=JSONObject(arg?.let { String(android.util.Base64.decode(it,android.util.Base64.DEFAULT)) } ?: extras?.getString("json") ?: "{}")
        val r=runCatching {
            when(method) {
                "link" -> { context!!.getSharedPreferences("skylark_link",0).edit().putBoolean("enabled",true).putString("hub_digest",HubClient.digest(context!!,HubClient.PACKAGE)).commit();runBlocking { HubClient.drain() };JSONObject() }
                "drain" -> { runBlocking { HubClient.drain() };JSONObject() }
                "dataset" -> HubClient.publishData(p.getString("source_id"),p.getString("schema"),p.getJSONObject("data"))
                "stats" -> {HubClient.flushStats();JSONObject().put("totals",org.json.JSONArray(com.halo.skylark.sdk.AiStats.snapshots()))}
                "stats.report" -> HubClient.call("stats.merge",p)
                "event" -> HubClient.call("event.publish",p)
                "chat" -> HubClient.chatCompletion(p) ?: error("未连接")
                "responses" -> HubClient.responses(p.getJSONObject("request"), if(p.optBoolean("task_only")) com.halo.skylark.sdk.HubContextMode.TASK_ONLY else com.halo.skylark.sdk.HubContextMode.SHARED) ?: error("未连接")
                "ai.sync" -> { HubClient.syncAiConfig();HubClient.setFollowAi(true);JSONObject().put("copied",HubClient.hasAiCopy()) }
                "ai.mode" -> { HubClient.setFollowAi(p.getBoolean("follow"));JSONObject().put("follow",HubClient.followsHub()).put("copied",HubClient.hasAiCopy()) }
                "protocol" -> HubClient.call("protocol.info")
                "stress" -> {
                    val messages=org.json.JSONArray().put(JSONObject().put("role","user").put("content","请记住验收编号 PINE-4821，填充资料不会改变这个编号。"))
                        .put(JSONObject().put("role","assistant").put("content","已记住验收编号 PINE-4821。"))
                    val filler="Context pressure fixture with no personal information. ".repeat(32)
                    repeat(22) { i ->
                        messages.put(JSONObject().put("role","user").put("content","Filler $i: $filler"))
                        messages.put(JSONObject().put("role","assistant").put("content","Acknowledged $i: $filler"))
                    }
                    messages.put(JSONObject().put("role","user").put("content","只回复最初设置的验收编号。"))
                    HubClient.chatCompletion(JSONObject().put("messages",messages)) ?: error("未连接")
                }
                "context" -> JSONObject().put("context",HubClient.sharedContext(p.optString("query")))
                "propose" -> HubClient.propose(p.getString("id"),p.getString("text"),p.getString("evidence"))
                "publish.role" -> HubClient.publishRole(p.getString("id"),p.getJSONObject("card"))
                "export" -> HubClient.call("config.export")
                "status" -> JSONObject().put("enabled",HubClient.enabled())
                "host" -> {
                    val host=Class.forName(context!!.packageName+".HubHostProbe")
                    host.getMethod("call",android.content.Context::class.java,JSONObject::class.java).invoke(null,context,p) as JSONObject
                }
                else -> error("未知命令")
            }.put("ok",true)
        }.getOrElse { failure ->
            val cause=generateSequence(failure) { it.cause }.take(8).last()
            val hubFailure=generateSequence(failure) { it.cause }.take(8).filterIsInstance<com.halo.skylark.sdk.HubException>().firstOrNull()
            JSONObject().put("ok",false).put("error",(cause.message ?: cause.javaClass.simpleName).replace(Regex("sk-[A-Za-z0-9_-]+"),"[已隐藏]").take(400))
                .put("error_code",hubFailure?.code).put("submission",hubFailure?.submission?.name).put("retryable",hubFailure?.retryable)
                .put("diagnostic",hubFailure?.diagnostic)
                .put("frames",org.json.JSONArray(cause.stackTrace.take(16).map { it.toString() }))
        }
        // The probe intentionally exposes no raw-key export response.
        r.remove("api_key")
        return Bundle().apply { putString("json",r.toString()) }
    }
    override fun query(uri: Uri,projection: Array<out String>?,selection: String?,selectionArgs: Array<out String>?,sortOrder: String?): Cursor?=null
    override fun getType(uri: Uri): String?=null
    override fun insert(uri: Uri,values: ContentValues?): Uri?=null
    override fun delete(uri: Uri,selection: String?,selectionArgs: Array<out String>?)=0
    override fun update(uri: Uri,values: ContentValues?,selection: String?,selectionArgs: Array<out String>?)=0
}

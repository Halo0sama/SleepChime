package com.halo.sleepchime

import android.content.Context
import com.halo.skylark.sdk.HubAdapter
import com.halo.skylark.sdk.HubClient
import org.json.JSONObject

object SleepHub : HubAdapter {
    override val events=setOf("sleep.started","sleep.ended")
    override val commands=setOf("context.refresh","memory.collect")
    override fun execute(context: Context,command: String,args: JSONObject): JSONObject {
        if(command=="memory.collect") {
            val now=java.time.Instant.now();val zone=java.time.ZoneId.systemDefault()
            val cloud=com.halo.sleepchime.core.AppGraph.xiaomiHealth.cachedCloudSnapshot()
            val cached=cloud?.sleepSessions.orEmpty().filter {it.end<=now && it.start>=now.minus(java.time.Duration.ofDays(31))}
            var healthFailed=false
            val records=if(cached.isNotEmpty())cached.map {SleepPortraitData.Record(it.start,it.end,it.durationMinutes,it.isNap)} else runCatching {
                kotlinx.coroutines.runBlocking {kotlinx.coroutines.withTimeout(6000) {
                    com.halo.sleepchime.core.AppGraph.sleepData.recentSessions(now.minus(java.time.Duration.ofDays(30)),now)
                        .filter {it.end!=null && !it.sourceLabel.contains("DEMO",true)}.map {SleepPortraitData.Record(it.start,it.end!!,it.duration!!.toMinutes().toInt())}
                }}
            }.getOrElse {healthFailed=true;emptyList()}
            val data=SleepPortraitData.summarize(records,now,zone,if(cached.isNotEmpty())"眠钟 · 小米健康本地缓存" else "眠钟 · Health Connect",if(cached.isNotEmpty())cloud?.syncedAt else null)
            if(healthFailed)data.put("source_unavailable",true)
            cloud?.let {if(it.stepsTotal!=null && it.stepsDays>0)data.put("activity",JSONObject().put("recorded_days",it.stepsDays).put("average_steps",it.stepsTotal!!/it.stepsDays).put("source_synced_at",it.syncedAt.toString()))}
            HubClient.publishData("sleep_recent","sleep.summary.v1",data)
            return JSONObject().put("datasets",1).put("complete_nights",data.getInt("complete_nights")).put("memory_candidates",0).put("memory_errors",0)
        }
        require(command=="context.refresh")
        return JSONObject().put("success",true)
    }
    fun started(id: String,source: String,at: Long) = HubClient.event("sleep.started","start:$id",JSONObject().put("source",source).put("onset_at",at))
    fun ended(id: String) = HubClient.event("sleep.ended","end:$id",JSONObject())
}

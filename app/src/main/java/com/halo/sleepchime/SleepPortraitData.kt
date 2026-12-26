package com.halo.sleepchime

import org.json.JSONObject
import org.json.JSONArray
import java.time.*

/** Local aggregation only: completed records, no account credentials or medical inference. */
object SleepPortraitData {
    data class Record(val start:Instant,val end:Instant,val minutes:Int,val nap:Boolean=false)
    fun summarize(records:List<Record>,now:Instant,zone:ZoneId,source:String,syncedAt:Instant?):JSONObject {
        val start=now.atZone(zone).toLocalDate().minusDays(29)
        val valid=records.filter {it.end<=now && it.start.atZone(zone).toLocalDate()>=start && it.end>it.start && it.minutes in 1..960 && it.minutes<=Duration.between(it.start,it.end).toMinutes()+10 && Duration.between(it.start,it.end).toMinutes()<=1080}
            .distinctBy {it.start.epochSecond to it.end.epochSecond}.sortedBy {it.start}
        val nights=valid.filter {!it.nap && it.minutes>=60};val naps=valid.filter {it.nap}
        val json=JSONObject().put("source",source).put("window_start",start.toString()).put("window_end",now.atZone(zone).toLocalDate().toString())
            .put("timezone",zone.id).put("complete_nights",nights.size).put("naps",naps.size).put("available",nights.isNotEmpty())
            .put("definition","已记录的完整睡眠样本；未记录不等于未睡眠。时长采用来源记录口径，不做医学判断。")
        if(syncedAt!=null)json.put("source_synced_at",syncedAt.toString())
        fun clock(minutes:Int)="%02d:%02d".format((minutes/60)%24,minutes%60)
        fun localMinutes(time:Instant)=time.atZone(zone).let {it.hour*60+it.minute}
        if(nights.isNotEmpty()) {
            json.put("average_duration_minutes",nights.map {it.minutes}.average().toInt()).put("shortest_minutes",nights.minOf {it.minutes}).put("longest_minutes",nights.maxOf {it.minutes})
            val bed=nights.map {localMinutes(it.start).let {m ->if(m<720)m+1440 else m}}.sorted()
            val wake=nights.map {localMinutes(it.end)}.sorted()
            fun median(values:List<Int>)=if(values.size%2==1)values[values.size/2] else (values[values.size/2-1]+values[values.size/2])/2
            json.put("median_bedtime",clock(median(bed))).put("median_wake",clock(median(wake)))
            json.put("recent_nights",JSONArray(nights.takeLast(7).map {JSONObject().put("date",it.end.atZone(zone).toLocalDate().toString()).put("duration_minutes",it.minutes).put("bedtime",clock(localMinutes(it.start))).put("wake",clock(localMinutes(it.end)))}))
        }
        return json
    }
}

package com.halo.sleepchime
import org.junit.Test
import org.junit.Assert.*
import java.time.*
class SleepPortraitDataTest {
 private val zone=ZoneId.of("Asia/Shanghai");private val now=Instant.parse("2026-10-31T12:00:00Z")
 private fun r(start:String,end:String,minutes:Int,nap:Boolean=false)=SleepPortraitData.Record(Instant.parse(start),Instant.parse(end),minutes,nap)
 @Test fun duplicateOngoingInvalidAndNapRecordsDoNotDistortNightlyAverages(){val a=r("2026-10-30T16:00:00Z","2026-10-31T00:00:00Z",480);val data=SleepPortraitData.summarize(listOf(a,a,r("2026-10-31T05:00:00Z","2026-10-31T06:00:00Z",60,true),r("2026-10-31T16:00:00Z","2026-11-01T00:00:00Z",480),r("2026-10-30T16:00:00Z","2026-10-30T17:00:00Z",800)),now,zone,"fixture",null);assertEquals(1,data.getInt("complete_nights"));assertEquals(1,data.getInt("naps"));assertEquals(480,data.getInt("average_duration_minutes"))}
 @Test fun emptyAndStaleDataNeverBecomesZeroSleep(){val d=SleepPortraitData.summarize(listOf(r("2026-08-01T16:00:00Z","2026-08-02T00:00:00Z",480)),now,zone,"fixture",null);assertFalse(d.getBoolean("available"));assertFalse(d.has("average_duration_minutes"))}
 @Test fun bedtimesAcrossMidnightHaveACircularMedian(){val d=SleepPortraitData.summarize(listOf(r("2026-10-29T15:30:00Z","2026-10-29T23:30:00Z",480),r("2026-10-30T16:30:00Z","2026-10-31T00:30:00Z",480)),now,zone,"fixture",null);assertEquals("00:00",d.getString("median_bedtime"))}
}

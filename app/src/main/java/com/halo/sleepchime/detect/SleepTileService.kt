package com.halo.sleepchime.detect

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.core.model.Phase

/**
 * 快捷设置磁贴：「我睡了」/「我醒了」，白天小睡与手动兜底入口。
 */
class SleepTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val repository = AppGraph.init(this).let { AppGraph.repository }
        when (repository.state.value.phase) {
            Phase.IDLE -> repository.manualSleep()
            Phase.ARMED -> repository.manualWake()
            Phase.RINGING -> repository.dismissAlarm()
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val state = runCatching { AppGraph.init(this).let { AppGraph.repository.state.value } }.getOrNull()
        if (state == null) {
            tile.state = Tile.STATE_INACTIVE
            tile.updateTile()
            return
        }
        tile.state = when (state.phase) {
            Phase.IDLE -> Tile.STATE_INACTIVE
            Phase.ARMED, Phase.RINGING -> Tile.STATE_ACTIVE
        }
        tile.label = when (state.phase) {
            Phase.IDLE -> "我睡了"
            Phase.ARMED -> "已入睡"
            Phase.RINGING -> "该起床"
        }
        tile.contentDescription = tile.label
        tile.updateTile()
    }

    companion object {
        fun requestListening(context: android.content.Context) {
            runCatching {
                requestListeningState(
                    context,
                    android.content.ComponentName(context, SleepTileService::class.java),
                )
            }
        }

        fun openAddTile(context: android.content.Context) {
            runCatching {
                context.startActivity(Intent("android.service.quicksettings.action.QS_TILE_PREFERENCES"))
            }
        }
    }
}

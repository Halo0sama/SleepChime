package com.halo.sleepchime

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.halo.sleepchime.core.AppGraph
import com.halo.sleepchime.ui.AppRoot

/**
 * 单 Activity 宿主。产品 UI 全部在 ui/ 中，业务状态来自
 * [com.halo.sleepchime.core.AppRepository]。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppGraph.init(applicationContext)
        setContent {
            AppRoot()
        }
    }

    override fun onResume() {
        super.onResume()
        val repository = AppGraph.init(applicationContext)
        repository.refreshAiStatus()
        repository.refreshPermissionsAsync()
        // 冷启动/开机后 HC provider 可能尚未就绪：用户打开 App 时立刻再探一次，
        // 配合 AppRepository.start() 的退避重试把「未安装」误导窗口缩到最小。
        repository.refreshHealthConnectAsync()
    }
}

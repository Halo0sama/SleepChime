package com.halo.sleepchime.core

import com.halo.sleepchime.core.gateway.ShellExecutor

data class GrantLine(val label: String, val ok: Boolean, val detail: String)

data class ProvisionReport(val lines: List<GrantLine>, val allOk: Boolean)

/**
 * 通过 Shizuku(shell UID) 免手工地把本应用需要的特权权限一次配好。
 * 命令均为公开 adb 命令，失败时把原始输出带回 UI，让用户知道去哪个设置页手动补。
 */
class ShizukuProvisioner {

    suspend fun provision(packageName: String, shell: ShellExecutor): ProvisionReport {
        val commands = listOf(
            "通知权限" to "pm grant $packageName android.permission.POST_NOTIFICATIONS",
            "勿扰访问" to "cmd notification allow_dnd $packageName",
            // SCHEDULE_EXACT_ALARM 是 uid-mode appop，必须带 --uid，否则对普通应用无效。
            "精确闹钟" to "appops set --uid $packageName SCHEDULE_EXACT_ALARM allow",
            "全屏闹钟通知" to "appops set --uid $packageName USE_FULL_SCREEN_INTENT allow",
            "电池白名单" to "dumpsys deviceidle whitelist +$packageName",
            "Health Connect 睡眠读取" to "pm grant $packageName android.permission.health.READ_SLEEP",
        )
        val lines = commands.map { (label, command) ->
            val result = runCatching { shell.execute(command) }.getOrElse { error ->
                com.halo.sleepchime.core.gateway.ShellResult(-1, "", error.message ?: "error")
            }
            GrantLine(label, result.ok, result.combined.take(240))
        }.toMutableList()

        // 回读校验：这些是真正决定功能是否可用的状态。
        val appops = runCatching {
            shell.execute("appops get --uid $packageName SCHEDULE_EXACT_ALARM")
        }.getOrNull()
        if (appops != null) {
            lines += GrantLine(
                "精确闹钟回读",
                appops.combined.contains("allow"),
                appops.combined.take(120),
            )
        }
        return ProvisionReport(lines = lines, allOk = lines.all { it.ok })
    }
}

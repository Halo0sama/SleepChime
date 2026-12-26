package com.halo.sleepchime.perm

import android.content.pm.PackageManager
import android.util.Log
import com.halo.sleepchime.core.gateway.ShellExecutor
import com.halo.sleepchime.core.gateway.ShellResult
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Shizuku（shell UID）执行器：让 App 用公开 adb 命令一键给自己授权。
 *
 * 用途见 [com.halo.sleepchime.core.ShizukuProvisioner]：`pm grant POST_NOTIFICATIONS`、
 * `cmd notification allow_dnd`、`appops set --uid ... SCHEDULE_EXACT_ALARM allow`、
 * `dumpsys deviceidle whitelist +pkg`、`pm grant android.permission.health.READ_SLEEP` 等。
 *
 * ## API 兼容说明（重要，勿当公共 API 使用）
 * Shizuku 13.x（本仓库 `dev.rikka.shizuku:api:13.1.5`）把 `Shizuku.newProcess(String[],
 * String[], String)` 改成了 **private**（官方已标记 deprecated，计划在 API 14 移除，
 * 替代方案是 `transactRemote` / `bindUserService`）。本类通过反射调用旧的私有
 * `newProcess` 来创建 shell 进程——这是社区通行做法（RikkaApps/Shizuku-API#276），
 * 在 13.1.5 上仍可用（方法体内部走 `IShizukuService.newProcess`）。
 *
 * 风险与降级：
 * - 未来 Shizuku 版本若彻底删除该方法，反射失败会返回
 *   `ShellResult(-1, "", "<原因>")`，UI 会提示用户走手动授权路径（各设置页），
 *   **不会崩溃，也不会影响无 Shizuku 的纯手动路径**；
 * - 反射只针对第三方库自己的类，不涉及 Android 隐藏 API 限制；debug/release 均未开启
 *   R8（isMinifyEnabled=false），不存在被裁剪的风险。若未来开启混淆，需要 keep
 *   `rikka.shizuku.Shizuku` 的 `newProcess`。
 *
 * 线程：授权弹窗必须在主线程发起、结果也在主线程回调；执行命令放到
 * [Dispatchers.IO]，stdout/stderr 并发读取避免管道阻塞，并带超时 destroy。
 */
class ShizukuShell : ShellExecutor {

    // ---------------------------------------------------------------- 状态

    override fun isAvailable(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    override fun isAuthorized(): Boolean = runCatching {
        isAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    // ---------------------------------------------------------------- 授权

    /**
     * 触发 Shizuku 的系统级授权弹窗并等待结果。
     * 超时 / 用户拒绝 / 未运行都返回 false；授权成功后重新校验一次真实状态。
     */
    override suspend fun requestPermission(): Boolean {
        if (!isAvailable()) {
            Log.i(TAG, "requestPermission: Shizuku binder 不可用")
            return false
        }
        if (isAuthorized()) return true
        return withContext(Dispatchers.Main.immediate) {
            val result = CompletableDeferred<Int>()
            val listener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
                if (requestCode == PERMISSION_REQUEST_CODE) {
                    result.complete(grantResult)
                }
            }
            runCatching { Shizuku.addRequestPermissionResultListener(listener) }
                .onFailure { Log.w(TAG, "addRequestPermissionResultListener failed", it) }
            try {
                Log.i(TAG, "requestPermission: 请求 Shizuku 授权（code=$PERMISSION_REQUEST_CODE）")
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
                val grantResult = withTimeoutOrNull(PERMISSION_TIMEOUT_MS) { result.await() }
                if (grantResult == null) {
                    Log.w(TAG, "requestPermission: 等待用户响应超时（${PERMISSION_TIMEOUT_MS / 1000}s）")
                    // 用户可能在超时后才点允许，再读一次真实状态。
                    isAuthorized()
                } else {
                    (grantResult == PackageManager.PERMISSION_GRANTED).also {
                        Log.i(TAG, "requestPermission: grantResult=$grantResult authorized=$it")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "requestPermission failed", t)
                false
            } finally {
                runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
            }
        }
    }

    // ---------------------------------------------------------------- 执行

    override suspend fun execute(command: String): ShellResult = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext ShellResult(-1, "", "Shizuku 未运行（binder 不可用）")
        }
        if (!isAuthorized()) {
            return@withContext ShellResult(-1, "", "Shizuku 未授权：请先在应用内允许 Shizuku 授权")
        }
        val process = try {
            newShellProcess(command)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "newProcess failed", t)
            null
        } ?: return@withContext ShellResult(-1, "", "Shizuku 无法创建 shell 进程（API 兼容问题），请改用手动授权")

        // 并发读取两个输出流：命令输出较多时，先读 stdout 再读 stderr 可能互相写满管道而卡死。
        val stdout = async { runCatching { process.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("") }
        val stderr = async { runCatching { process.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("") }

        try {
            if (!waitForWithTimeout(process, COMMAND_TIMEOUT_MS)) {
                Log.w(TAG, "command timeout after ${COMMAND_TIMEOUT_MS}ms: ${command.take(120)}")
                runCatching { process.destroy() }
                closeStreamsQuietly(process)
                return@withContext ShellResult(-1, "", "命令执行超时（${COMMAND_TIMEOUT_MS / 1000}s）")
            }
            val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
            val out = withTimeoutOrNull(STREAM_DRAIN_TIMEOUT_MS) { stdout.await() } ?: ""
            val err = withTimeoutOrNull(STREAM_DRAIN_TIMEOUT_MS) { stderr.await() } ?: ""
            Log.d(TAG, "execute exit=$exitCode cmd=${command.take(120)}")
            ShellResult(exitCode, out, err)
        } catch (e: CancellationException) {
            runCatching { process.destroy() }
            closeStreamsQuietly(process)
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "execute failed: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { process.destroy() }
            ShellResult(-1, "", t.message ?: t.javaClass.simpleName)
        }
    }

    // ---------------------------------------------------------------- internals

    /** `Process` 是 ShizukuRemoteProcess（含 waitForTimeout）或普通 Process（罕见降级路径）。 */
    private fun waitForWithTimeout(process: Process, timeoutMs: Long): Boolean = try {
        if (process is ShizukuRemoteProcess) {
            process.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        } else {
            // 兜底：没有 waitForTimeout 时用守护线程 join 实现超时。
            val waiter = Thread { runCatching { process.waitFor() } }
            waiter.isDaemon = true
            waiter.start()
            waiter.join(timeoutMs)
            !waiter.isAlive
        }
    } catch (t: Throwable) {
        Log.w(TAG, "waitFor failed", t)
        false
    }

    private fun closeStreamsQuietly(process: Process) {
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
    }

    /**
     * 反射调用 `Shizuku.newProcess(["sh","-c",command], null, null)`。
     * 13.1.5 中该方法为 private（javap 核实），因此必须 setAccessible(true)。
     */
    private fun newShellProcess(command: String): Process? {
        val method = newProcessMethod
            ?: throw IllegalStateException("rikka.shizuku.Shizuku#newProcess 不存在（Shizuku API 不兼容）")
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as? Process
        if (process == null) {
            throw IllegalStateException("newProcess 返回类型不是 java.lang.Process")
        }
        return process
    }

    private companion object {
        private const val TAG = "SleepChimeShizuku"

        /** 0..65535 之间任意唯一值即可，避免与宿主其他 Shizuku 请求冲突。 */
        private const val PERMISSION_REQUEST_CODE = 31021

        /** 用户可能很慢地点授权弹窗；60s 后放弃等待但会回读真实状态。 */
        private const val PERMISSION_TIMEOUT_MS = 60_000L

        /** 授权命令都很短；10~20s 足够，超时 destroy 防止卡死 UI。 */
        private const val COMMAND_TIMEOUT_MS = 15_000L

        /** 进程已退出后，读取剩余输出的宽限时间。 */
        private const val STREAM_DRAIN_TIMEOUT_MS = 2_000L

        /** 反射缓存：只查一次方法，避免每次执行命令都做反射查找。 */
        private val newProcessMethod: Method? by lazy {
            val stringArrayClass = arrayOf<String>().javaClass
            runCatching {
                Shizuku::class.java
                    .getDeclaredMethod("newProcess", stringArrayClass, stringArrayClass, String::class.java)
                    .apply { isAccessible = true }
            }.onFailure {
                Log.w(
                    TAG,
                    "反射获取 Shizuku#newProcess 失败（13.x 已改为 private / 未来版本可能移除）；" +
                        "Shizuku 一键授权将不可用，请走手动授权路径",
                    it,
                )
            }.getOrNull()
        }
    }
}

/**
 * Shizuku 运行/授权状态的只读辅助（UI 与调试日志用，不参与业务状态机）。
 * 所有调用都做了异常保护：未运行、版本不兼容时返回保守值。
 */
object ShizukuStatus {

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isAuthorized(): Boolean = runCatching {
        isRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun serverVersion(): Int = runCatching { Shizuku.getVersion() }.getOrDefault(-1)

    /** shell uid（授权后通常为 2000/shell）。 */
    fun uid(): Int = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    /** 给 UI 展示的一句话状态。 */
    fun detail(): String = when {
        !isRunning() -> "Shizuku 未运行"
        !isAuthorized() -> "Shizuku 已运行，等待授权"
        else -> "Shizuku 已授权（uid=${uid()}，API v${serverVersion()}）"
    }
}

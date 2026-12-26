package com.halo.sleepchime.sync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.halo.sleepchime.ui.theme.SleepChimeTheme
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 小米账号登录页（Compose 外壳 + 系统 WebView）。
 *
 * 流程（参考 minote 的 Electron 实现，映射到 Android WebView）：
 * 1. 打开 `https://account.xiaomi.com/fe/service/login/qrcode`（页面内可切账号密码登录）；
 * 2. 三种方式判定登录成功（任一命中）：
 *    - 页面导航到 `https://account.xiaomi.com/fe/service/account?cUserId=...`；
 *    - CookieManager 中 account.xiaomi.com 的 cookie 同时含 `serviceToken` + `userId`
 *      （轮询兜底，覆盖「页面不跳转但登录态已种下」的情况）；
 * 3. 登录后加载 `https://hlth.io.mi.com/` 根页仅为拿该域 cookie（**不请求任何健康数据接口**）；
 * 4. 加载 `https://i.mi.com/status/lite/profile?ts=...` 读昵称（失败用「小米账号」兜底）；
 * 5. 保存会话 → `RESULT_OK` → finish；失败保留页面可重试。
 *
 * 安全：cookie 只写入私有 SharedPreferences；日志/提示里绝不输出 cookie 明文。
 * 数据抓取：v0.2 不抓取小米健康云数据（私有 MiCloud/FDS 协议，见 research 结论）。
 *
 * ## 已知兼容问题：页面空白（2026-10-18 修复）
 * 实测（真机 WebView 154 / 模拟器 WebView 145）本 App 的 WebView **布局视口高度异常为 0**
 * （`document.documentElement.getBoundingClientRect().height === 0`，`100vh` 也解析为 0，
 * 但 `window.innerHeight` 正常），导致小米登录页 `html,body{height:100%}` 的移动端布局
 * 整页被裁掉，用户只看到纯黑空白（DOM/网络/JS 实际都正常）。
 * 修复：`useWideViewPort/loadWithOverviewMode` + 页面加载后注入幂等高度兜底脚本 +
 * 白屏看门狗（见 [XiaomiWebEnvironment]）。不要再移除这段逻辑，否则登录页会再次黑屏。
 */
class XiaomiLoginActivity : ComponentActivity() {

    private enum class Stage { LOGIN, HLTH, PROFILE, DONE }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private val capture = CookieCapture()

    private var store: XiaomiSessionStore? = null
    private var webView: WebView? = null
    private var stage = Stage.LOGIN

    private var cookiePoll: Runnable? = null
    private var hlthFallback: Runnable? = null
    private var overallTimeout: Runnable? = null
    private var renderCheck: Runnable? = null

    /** 登录入口 fallback 尝试序号（扫码页 → 账号首页 → 通用登录页）。 */
    private var loginAttempt = 0

    /** WebView 渲染进程是否已崩溃（崩溃后该 WebView 不可复用，重试需重建 Activity）。 */
    private var rendererGone = false

    private var loadingProgress by mutableStateOf(0)
    private var errorMessage by mutableStateOf<String?>(null)
    private var statusHint by mutableStateOf("请使用小米账号扫码，或切换账号密码登录")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = XiaomiSessionStore(applicationContext)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val view = webView
                if (view != null && view.canGoBack()) view.goBack() else finishCancelled()
            }
        })

        setContent {
            XiaomiLoginScreen(
                loadingProgress = loadingProgress,
                errorMessage = errorMessage,
                statusHint = statusHint,
                onClose = { finishCancelled() },
                onRetry = { retry() },
                onWebViewCreated = { created ->
                    webView = created
                    configure(created)
                    created.loadUrl(XiaomiLoginDetector.loginUrlFor(loginAttempt))
                },
                onWebViewRelease = { released -> releaseWebView(released) },
            )
        }
    }

    override fun onDestroy() {
        cancelTimers()
        stopCookiePolling()
        webView?.let { releaseWebView(it) }
        super.onDestroy()
    }

    // ================================================================
    // WebView 配置与页面回调
    // ================================================================

    private fun configure(view: WebView) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        runCatching { cookies.setAcceptThirdPartyCookies(view, true) }

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            // 关键修复：按移动端页面语义处理 <meta viewport>。默认 false 时本 App 的
            // WebView 布局视口高度异常为 0，小米登录页 html/body{height:100%} 被解析成 0
            // → #root 高度 0 → 整页内容被裁掉（纯黑空白）。见 XiaomiWebEnvironment 文档。
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        // 去掉 `; wv` / `Version/4.0`：小米页面会按 UA 区分 WebView 与浏览器（防御性处理）。
        XiaomiWebEnvironment.vanillaChromeUserAgent(view.settings.userAgentString)
            ?.takeIf { it.isNotBlank() }
            ?.let { view.settings.userAgentString = it }

        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loadingProgress = if (newProgress >= 100) 100 else newProgress.coerceAtLeast(1)
            }

            /** 脱敏 console 日志：级别 + host + 行号 + 截断/遮罩后的文本，不含 cookie。 */
            override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                if (message == null) return true
                val host = runCatching { Uri.parse(message.sourceId() ?: "").host }.getOrNull()
                Log.w(
                    TAG,
                    "console level=${message.messageLevel()} host=$host line=${message.lineNumber()} " +
                        "msg=${XiaomiWebEnvironment.redactConsole(message.message())}",
                )
                return true
            }
        }

        view.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                request?.url?.let { handleExternalUrl(it) } ?: false

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                if (request != null) runCatching { captureRequestCookies(request) }
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (loadingProgress <= 0 || loadingProgress >= 100) loadingProgress = 1
            }

            /** 首次有内容可绘制时尽早补布局高度，避免先黑一下再显示。 */
            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (view != null) applyViewportGuard(view, "commit")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                loadingProgress = 100
                if (view == null) return
                applyViewportGuard(view, "finish")
                onPageCompleted(view, url)
                scheduleRenderCheck(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame != true) return
                val host = runCatching { request.url.host }.getOrNull()
                Log.w(TAG, "net error code=${error?.errorCode} host=$host")
                if (stage == Stage.LOGIN) {
                    errorMessage = "网络错误（${error?.errorCode}）：${error?.description}。请检查网络后重试。"
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                if (request?.isForMainFrame != true) return
                val status = errorResponse?.statusCode ?: 0
                val host = runCatching { request.url.host }.getOrNull()
                Log.w(TAG, "http error status=$status host=$host mainFrame=true")
                if (stage == Stage.LOGIN && status >= 500 && errorMessage == null) {
                    errorMessage = "服务器返回错误（$status），请稍后重试。"
                }
            }

            /** 渲染进程崩溃后该 WebView 已不可复用：显示错误，重试会重建 Activity。 */
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Log.e(TAG, "renderer gone didCrash=${detail?.didCrash()}")
                rendererGone = true
                errorMessage = "页面渲染进程异常退出，请点击重试重新加载。"
                return true
            }
        }

        startCookiePolling()
    }

    private fun onPageCompleted(view: WebView, url: String?) {
        if (finished.get()) return
        captureDomainCookies(url)
        when (stage) {
            Stage.LOGIN -> {
                val accountCookie = runCatching {
                    CookieManager.getInstance().getCookie(XiaomiLoginDetector.ACCOUNT_ORIGIN)
                }.getOrNull()
                if (XiaomiLoginDetector.isLoginSuccessUrl(url) ||
                    XiaomiLoginDetector.cookieHasLogin(accountCookie)
                ) {
                    onLoginDetected(accountCookie)
                } else {
                    statusHint = "请使用小米账号扫码，或切换账号密码登录"
                }
            }

            Stage.HLTH -> {
                if (url?.startsWith(XiaomiLoginDetector.HLTH_ORIGIN) == true) goProfile()
            }

            Stage.PROFILE -> {
                if (XiaomiLoginDetector.isProfileUrl(url)) {
                    readNickname(view) { nickname ->
                        if (!nickname.isNullOrBlank()) capture.nickname = nickname
                        persistAndFinish()
                    }
                } else {
                    // 被重定向回登录页（cookie 失效）：没有昵称也先把账号态保存下来
                    persistAndFinish()
                }
            }

            Stage.DONE -> Unit
        }
    }

    // ================================================================
    // 登录流程状态推进
    // ================================================================

    private fun startCookiePolling() {
        if (cookiePoll != null) return
        val poll = object : Runnable {
            override fun run() {
                if (finished.get() || stage != Stage.LOGIN) return
                val cookie = runCatching {
                    CookieManager.getInstance().getCookie(XiaomiLoginDetector.ACCOUNT_ORIGIN)
                }.getOrNull()
                if (XiaomiLoginDetector.cookieHasLogin(cookie)) {
                    capture.accountCookie = cookie
                    onLoginDetected(cookie)
                } else {
                    mainHandler.postDelayed(this, COOKIE_POLL_MS)
                }
            }
        }
        cookiePoll = poll
        mainHandler.postDelayed(poll, COOKIE_POLL_MS)
    }

    private fun stopCookiePolling() {
        cookiePoll?.let { mainHandler.removeCallbacks(it) }
        cookiePoll = null
    }

    private fun onLoginDetected(accountCookie: String?) {
        if (stage != Stage.LOGIN) return
        stage = Stage.HLTH
        statusHint = "登录成功，正在保存账号信息…"
        errorMessage = null

        val cookies = CookieManager.getInstance()
        capture.accountCookie = accountCookie
            ?: runCatching { cookies.getCookie(XiaomiLoginDetector.ACCOUNT_ORIGIN) }.getOrNull()
        capture.iMiCookie = runCatching {
            cookies.getCookie(XiaomiLoginDetector.IMI_ORIGIN)
        }.getOrNull()
        stopCookiePolling()
        scheduleOverallTimeout()

        // 加载 hlth 域根页面：只为让该域种下 cookie（不请求任何数据接口）。
        runCatching {
            webView?.loadUrl("${XiaomiLoginDetector.HLTH_ORIGIN}/")
        }.onFailure { goProfile() }

        // 部分设备对 204/空页不回调 onPageFinished，用短超时兜底进入下一步。
        hlthFallback = schedule(HLTH_WAIT_MS) {
            if (stage == Stage.HLTH) goProfile()
        }
    }

    private fun goProfile() {
        if (finished.get() || stage == Stage.PROFILE || stage == Stage.DONE) return
        stage = Stage.PROFILE
        hlthFallback?.let { mainHandler.removeCallbacks(it) }
        hlthFallback = null
        statusHint = "正在获取账号信息…"
        capture.hlthCookie = runCatching {
            CookieManager.getInstance().getCookie(XiaomiLoginDetector.HLTH_ORIGIN)
        }.getOrNull() ?: capture.hlthCookie

        val loaded = runCatching {
            webView?.loadUrl(XiaomiLoginDetector.profileUrl(System.currentTimeMillis()))
        }.isSuccess
        if (!loaded) persistAndFinish()
    }

    private fun readNickname(view: WebView, onResult: (String?) -> Unit) {
        val script = "(function(){try{return document.body?document.body.innerText:" +
            "(document.documentElement?document.documentElement.innerText:'');}catch(e){return '';}})()"
        runCatching {
            view.evaluateJavascript(script) { raw ->
                onResult(XiaomiLoginDetector.extractNickname(decodeJsResult(raw)))
            }
        }.onFailure { onResult(null) }
    }

    private fun decodeJsResult(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return ""
        if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return runCatching { JSONTokener(text).nextValue() as? String ?: text }.getOrDefault(text)
        }
        return text
    }

    // ---------------------------------------------------------------- 页面渲染自检/兜底

    /**
     * 注入幂等的「布局高度兜底」脚本（纯 DOM 尺寸修正，不读取页面内容）。
     *
     * 实测（真机 WebView 154 / 模拟器 WebView 145）：本 App 的 WebView 布局视口高度会异常为 0，
     * 小米登录页依赖 `html,body{height:100%}` 的移动端布局会整页被裁掉 → 纯黑空白。
     * 脚本仅在检测到 html 布局高度异常时把 html/body 高度撑到 innerHeight；页面正常时是 no-op。
     */
    private fun applyViewportGuard(view: WebView, label: String) {
        if (finished.get()) return
        runCatching {
            view.evaluateJavascript(XiaomiWebEnvironment.viewportFixScript()) { raw ->
                val result = decodeJsResult(raw)
                if (result.startsWith("fixed")) Log.i(TAG, "viewport guard applied ($label): $result")
            }
        }
    }

    /** 页面完成后延迟自检：布局高度仍为 0 时再兜底一次，仍空白则显示可见错误（不静默黑屏）。 */
    private fun scheduleRenderCheck(view: WebView) {
        if (finished.get() || stage != Stage.LOGIN) return
        renderCheck?.let { mainHandler.removeCallbacks(it) }
        val check = Runnable {
            if (finished.get() || stage != Stage.LOGIN) return@Runnable
            runCatching {
                view.evaluateJavascript(XiaomiWebEnvironment.layoutProbeScript()) { raw ->
                    val probe = XiaomiWebEnvironment.parseLayoutProbe(raw)
                    if (probe == null || !probe.isBroken) return@evaluateJavascript
                    // 兜底脚本可能执行得太早/被页面样式覆盖：再补一次后复检
                    applyViewportGuard(view, "watchdog")
                    mainHandler.postDelayed({
                        if (finished.get() || stage != Stage.LOGIN) return@postDelayed
                        runCatching {
                            view.evaluateJavascript(XiaomiWebEnvironment.layoutProbeScript()) { second ->
                                val again = XiaomiWebEnvironment.parseLayoutProbe(second)
                                if (again == null || again.isBroken) showBlankError()
                            }
                        }
                    }, RENDER_RECHECK_MS)
                }
            }
        }
        renderCheck = check
        mainHandler.postDelayed(check, RENDER_CHECK_MS)
    }

    private fun showBlankError() {
        if (finished.get()) return
        Log.w(TAG, "login page still blank after viewport guard")
        errorMessage = "页面未能正常显示（WebView 布局异常）。请点击重试；多次失败可稍后再试。"
    }

    private fun persistAndFinish() {
        if (finished.get()) return
        val cookies = CookieManager.getInstance()
        val accountCookie = capture.accountCookie
            ?: runCatching { cookies.getCookie(XiaomiLoginDetector.ACCOUNT_ORIGIN) }.getOrNull()

        if (accountCookie.isNullOrBlank()) {
            // 登录态没抓到（例如回调页 cookie 写入失败）：不保存半成品，允许用户重试。
            stage = Stage.LOGIN
            errorMessage = "未能获取小米账号登录凭证，请重新登录。"
            statusHint = "请重试"
            startCookiePolling()
            return
        }

        if (!finished.compareAndSet(false, true)) return
        stage = Stage.DONE
        cancelTimers()
        stopCookiePolling()

        val session = XiaomiSession(
            loggedIn = true,
            accountCookie = accountCookie,
            hlthCookie = capture.hlthCookie
                ?: runCatching { cookies.getCookie(XiaomiLoginDetector.HLTH_ORIGIN) }.getOrNull(),
            iMiCookie = capture.iMiCookie
                ?: runCatching { cookies.getCookie(XiaomiLoginDetector.IMI_ORIGIN) }.getOrNull(),
            nickname = capture.nickname?.trim()?.takeIf { it.isNotEmpty() },
            savedAt = System.currentTimeMillis(),
        )
        val saved = runCatching { store?.save(session) ?: false }.getOrDefault(false)
        if (saved) {
            XiaomiAuthEvents.notifyChanged(applicationContext)
            setResult(RESULT_OK)
        } else {
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    private fun retry() {
        if (finished.get()) return
        errorMessage = null
        loadingProgress = 0
        stage = Stage.LOGIN
        statusHint = "请使用小米账号扫码，或切换账号密码登录"
        cancelTimers()
        if (rendererGone) {
            // 渲染进程崩溃后 WebView 不可复用：重建 Activity（会重新创建 WebView 并从首选入口加载）
            Log.w(TAG, "retry requires WebView recreation after renderer crash")
            recreate()
            return
        }
        loginAttempt += 1
        startCookiePolling()
        runCatching {
            webView?.stopLoading()
            webView?.loadUrl(XiaomiLoginDetector.loginUrlFor(loginAttempt))
        }
    }

    private fun finishCancelled() {
        if (!finished.compareAndSet(false, true)) return
        cancelTimers()
        stopCookiePolling()
        setResult(RESULT_CANCELED)
        finish()
    }

    // ================================================================
    // Cookie 抓取 / 外部跳转 / 定时器 / WebView 释放
    // ================================================================

    private fun captureRequestCookies(request: WebResourceRequest) {
        val cookie = request.requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: return
        when (request.url.host) {
            XiaomiLoginDetector.ACCOUNT_HOST ->
                if (XiaomiLoginDetector.cookieHasLogin(cookie)) capture.accountCookie = cookie

            XiaomiLoginDetector.HLTH_HOST -> capture.hlthCookie = cookie
            XiaomiLoginDetector.IMI_HOST -> capture.iMiCookie = cookie
        }
    }

    private fun captureDomainCookies(url: String?) {
        val host = runCatching { url?.let { Uri.parse(it).host } }.getOrNull() ?: return
        val cookies = CookieManager.getInstance()
        when {
            XiaomiLoginDetector.isAccountHost(host) -> {
                runCatching { cookies.getCookie(XiaomiLoginDetector.ACCOUNT_ORIGIN) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { capture.accountCookie = it }
            }

            XiaomiLoginDetector.isHlthHost(host) -> {
                runCatching { cookies.getCookie(XiaomiLoginDetector.HLTH_ORIGIN) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { capture.hlthCookie = it }
            }

            XiaomiLoginDetector.isIMiHost(host) -> {
                runCatching { cookies.getCookie(XiaomiLoginDetector.IMI_ORIGIN) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { capture.iMiCookie = it }
            }
        }
    }

    /** http(s) 留在 WebView；其它 scheme（intent:// / alipay:// / weixin:// 等）交给系统。 */
    private fun handleExternalUrl(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme.isEmpty() || scheme == "http" || scheme == "https") return false
        runCatching {
            val external = if (scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            external.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(external)
        }.onFailure {
            statusHint = "已拦截外部跳转（${uri.scheme ?: "未知"}），请继续在本页完成登录"
        }
        return true
    }

    private fun schedule(delayMs: Long, action: () -> Unit): Runnable {
        val runnable = Runnable { runCatching { action() } }
        mainHandler.postDelayed(runnable, delayMs)
        return runnable
    }

    private fun scheduleOverallTimeout() {
        overallTimeout?.let { mainHandler.removeCallbacks(it) }
        overallTimeout = schedule(OVERALL_TIMEOUT_MS) {
            if (!finished.get()) persistAndFinish()
        }
    }

    private fun cancelTimers() {
        hlthFallback?.let { mainHandler.removeCallbacks(it) }
        hlthFallback = null
        overallTimeout?.let { mainHandler.removeCallbacks(it) }
        overallTimeout = null
        renderCheck?.let { mainHandler.removeCallbacks(it) }
        renderCheck = null
    }

    private fun releaseWebView(view: WebView) {
        if (webView !== view) return
        webView = null
        runCatching {
            view.stopLoading()
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
    }

    private class CookieCapture {
        @Volatile var accountCookie: String? = null
        @Volatile var hlthCookie: String? = null
        @Volatile var iMiCookie: String? = null
        @Volatile var nickname: String? = null
    }

    companion object {
        private const val TAG = "XiaomiLogin"
        private const val COOKIE_POLL_MS = 1_200L
        private const val HLTH_WAIT_MS = 3_500L
        private const val OVERALL_TIMEOUT_MS = 9_000L

        /** onPageFinished 后多久做渲染自检（给 React 首屏渲染留时间）。 */
        private const val RENDER_CHECK_MS = 1_500L

        /** 兜底脚本执行后复检间隔。 */
        private const val RENDER_RECHECK_MS = 800L

        /** UI 调用：`registerForActivityResult(StartActivityForResult()) { ... }` 启动登录页。 */
        @JvmStatic
        fun intent(context: Context): Intent = Intent(context, XiaomiLoginActivity::class.java)
    }
}

// ====================================================================
// Compose 外壳：顶部栏 + 进度 + WebView + 错误重试面板
// ====================================================================

@Composable
private fun XiaomiLoginScreen(
    loadingProgress: Int,
    errorMessage: String?,
    statusHint: String,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onWebViewCreated: (WebView) -> Unit,
    onWebViewRelease: (WebView) -> Unit,
) {
    SleepChimeTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 12.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("登录小米账号", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = statusHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (errorMessage != null) {
                        TextButton(onClick = onRetry) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("重试")
                        }
                    }
                }

                if (loadingProgress in 1..99) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Spacer(Modifier.height(4.dp))
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        factory = { context -> WebView(context).also(onWebViewCreated) },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = onWebViewRelease,
                    )

                    if (errorMessage != null) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background.copy(alpha = 0.97f),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("登录未完成", style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(20.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = onRetry) { Text("重新登录") }
                                    TextButton(onClick = onClose) { Text("取消") }
                                }
                            }
                        }
                    }
                }

                Text(
                    text = "登录仅用于识别小米账号身份；健康数据仍以本机 Health Connect 为准，" +
                        "本版本不会上传任何数据。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

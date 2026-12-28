package com.example.android_logininternet.background

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.android_logininternet.portal.PortalAutofill
import com.example.android_logininternet.vm.LoginViewModel

/** 一轮后台认证。WebView 在主线程运行，不挂到任何窗口。 */
@SuppressLint("SetJavaScriptEnabled")
internal class BackgroundPortal(
    context: Context,
    private val handler: Handler,
    account: String,
    password: String,
    private val onResult: (Result) -> Unit
) {
    enum class Result { SUCCESS, OFF_HOURS, FAILED }

    private val fillScript = PortalAutofill.script(account, password, 1)
    private var closed = false
    private var rendererGone = false
    private val timeout = Runnable { finish(Result.FAILED) }
    private val poll = Runnable { pollPage() }

    private val web = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.userAgentString += " XtuAutoLogin/1.0"

        webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finish(Result.FAILED)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                rendererGone = true
                finish(Result.FAILED)
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                result.confirm()
                if (PortalAutofill.isTrustedPage(url) && message.contains("不在认证时段内")) {
                    finish(Result.OFF_HOURS)
                }
                return true
            }
        }
    }

    fun start() {
        handler.postDelayed(timeout, 45_000)
        web.loadUrl(LoginViewModel.AUTH_URL)
        handler.post(poll)
    }

    private fun pollPage() {
        if (closed) return
        if (!PortalAutofill.isTrustedPage(web.url)) {
            handler.postDelayed(poll, 1000)
            return
        }
        web.evaluateJavascript(STATUS_SCRIPT) { result ->
            if (closed) return@evaluateJavascript
            if (PortalAutofill.isTrustedPage(web.url)) {
                when (result) {
                    "\"success\"" -> {
                        finish(Result.SUCCESS)
                        return@evaluateJavascript
                    }
                    "\"offHours\"" -> {
                        finish(Result.OFF_HOURS)
                        return@evaluateJavascript
                    }
                    else -> web.evaluateJavascript(fillScript, null)
                }
            }
            handler.postDelayed(poll, 1000)
        }
    }

    private fun finish(result: Result) {
        if (!closed) onResult(result)
    }

    fun close() {
        closed = true
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(poll)
        if (!rendererGone) web.stopLoading()
        web.destroy()
    }

    private companion object {
        // 通过 evaluateJavascript 的返回值读取状态，无需暴露 Android JS 接口。
        val STATUS_SCRIPT = """
            (function () {
                if (location.origin !== "https://zz.xtu.edu.cn") return;
                var documents = [document];
                var frames = document.querySelectorAll("iframe");
                for (var i = 0; i < frames.length; i++) {
                    try {
                        var frameDocument = frames[i].contentDocument;
                        if (frameDocument) documents.push(frameDocument);
                    } catch (e) {}
                }
                for (var j = 0; j < documents.length; j++) {
                    var body = documents[j].body;
                    var text = body ? body.innerText : "";
                    if (text.indexOf("不在认证时段内") !== -1) return "offHours";
                    if (text.indexOf("${PortalAutofill.SUCCESS_MARK}") !== -1) return "success";
                }
                return "pending";
            })();
        """.trimIndent()
    }
}

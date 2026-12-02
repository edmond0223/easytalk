package com.edmondxu.easytalk

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * In-app sign-in page. When ChatGPT redirects to the loopback callback, the
 * navigation is stopped and the code is read straight from the URL.
 */
class SignInActivity : ComponentActivity() {
    private var finished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null) {
            done(null)
            return
        }
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.setSupportMultipleWindows(false)  // pop-ups open in the same view
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                intercept(request.url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (intercept(Uri.parse(url))) view.stopLoading()
            }
        }
        setContentView(web)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else done(null)
            }
        })
        web.loadUrl(url)
    }

    /** True when this is the callback: hand its parameters over and close. */
    private fun intercept(uri: Uri): Boolean {
        if (uri.host != "127.0.0.1" || uri.path != ChatGPT.CALLBACK_PATH) return false
        val params = HashMap<String, String>()
        for (name in uri.queryParameterNames) params[name] = uri.getQueryParameter(name) ?: ""
        done(params)
        return true
    }

    private fun done(params: Map<String, String>?) {
        if (finished) return
        finished = true
        ChatGPTAuth.deliver(params)
        finish()
    }

    override fun onDestroy() {
        if (!finished) {
            finished = true
            ChatGPTAuth.deliver(null)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}

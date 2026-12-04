package app.aaps.pump.omnipod.common.ui

import android.annotation.SuppressLint
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Opens the key manager and accepts its certificate callback from the top-level page. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun O5CredentialWebViewScreen(
    onCredentialReceived: (String) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val receiveCredential by rememberUpdatedState(onCredentialReceived)
    val reportError by rememberUpdatedState(onError)

    AndroidView(
        modifier = modifier,
        onRelease = { it.destroy() },
        factory = { context ->
            WebView(context).apply {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    reportError("This WebView cannot receive certificates. Open the store in a browser and import the file.")
                    return@apply
                }

                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.setSupportMultipleWindows(true)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.scheme != "https"
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                        // Relay the identity provider's popup into the view that owns the bridge.
                        val relay = WebView(view.context)
                        relay.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(webView: WebView, request: WebResourceRequest): Boolean {
                                if (request.url.scheme == "https") view.loadUrl(request.url.toString())
                                relay.destroy()
                                return true
                            }
                        }
                        transport.webView = relay
                        resultMsg.sendToTarget()
                        return true
                    }
                }

                WebViewCompat.addWebMessageListener(
                    this, "aapsKeymanagerBridge", setOf(O5CredentialStores.KEY_MANAGER_ORIGIN)
                ) { _, message, origin, isMainFrame, _ ->
                    if (O5CredentialStores.acceptsKeyManagerMessage(origin.toString(), isMainFrame) && message.type == WebMessageCompat.TYPE_STRING) {
                        message.data?.let(receiveCredential)
                    }
                }
                loadUrl(O5CredentialStores.KEY_MANAGER_START_URL)
            }
        }
    )
}

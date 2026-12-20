package app.aaps.pump.omnipod.common.ui

import android.annotation.SuppressLint
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal sealed interface O5CredentialPageFailure {
    data object Connection : O5CredentialPageFailure
    data class Http(val statusCode: Int) : O5CredentialPageFailure
}

internal typealias O5CredentialPage = @Composable (
    onCredentialReceived: (String) -> Unit,
    onLoadError: (O5CredentialPageFailure) -> Unit,
    onUnsupported: (String) -> Unit,
    modifier: Modifier
) -> Unit

@Composable
internal fun O5CredentialWebViewScreen(
    onCredentialReceived: (String) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier,
    webPage: O5CredentialPage
) {
    var loadError by remember { mutableStateOf<O5CredentialPageFailure?>(null) }
    val failure = loadError
    if (failure == null) {
        webPage(onCredentialReceived, { loadError = it }, onError, modifier)
    } else {
        Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val message = when (failure) {
                O5CredentialPageFailure.Connection -> "Could not load the AAPS certificate store. Check your internet connection and try again."
                is O5CredentialPageFailure.Http    -> "The AAPS certificate store could not load the page (HTTP ${failure.statusCode})."
            }
            Text(message, color = MaterialTheme.colorScheme.error)
            // Leaving the error branch creates a new WebView at the store's start URL.
            Button(onClick = { loadError = null }) { Text("Try again") }
        }
    }
}

/** Opens the key manager and accepts its certificate callback from the top-level page. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun O5CredentialWebPage(
    onCredentialReceived: (String) -> Unit,
    onLoadError: (O5CredentialPageFailure) -> Unit,
    onUnsupported: (String) -> Unit,
    modifier: Modifier
) {
    val receiveCredential by rememberUpdatedState(onCredentialReceived)
    val reportLoadError by rememberUpdatedState(onLoadError)
    val reportUnsupported by rememberUpdatedState(onUnsupported)

    AndroidView(
        modifier = modifier,
        onRelease = { it.destroy() },
        factory = { context ->
            WebView(context).apply {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    reportUnsupported("This WebView cannot receive certificates. Open the store in a browser and import the file.")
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

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            reportLoadError(O5CredentialPageFailure.Connection)
                        }
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                        if (request.isForMainFrame) {
                            reportLoadError(O5CredentialPageFailure.Http(errorResponse.statusCode))
                        }
                    }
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

package it.droidian.desktop

import android.annotation.SuppressLint
import android.os.Bundle
import android.hardware.display.DisplayManager
import android.app.Presentation
import android.view.Display
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** noVNC client for the loopback-only TigerVNC server inside the Debian rootfs. */
class DesktopActivity : ComponentActivity() {
    private var externalPresentation: Presentation? = null
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
        val displayManager = getSystemService(DisplayManager::class.java)
        displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()?.let { display ->
            externalPresentation = ExternalDesktopPresentation(this, display).also { runCatching { it.show() } }
        }
        setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    Text("XFCE · Debian ARM64", modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    if (password.isNotEmpty()) {
                        Text("Password VNC: $password", modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    }
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxSize(),
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webChromeClient = WebChromeClient()
                                webViewClient = WebViewClient()
                                loadUrl("http://127.0.0.1:6080/vnc.html?host=127.0.0.1&port=6080&path=websockify&autoconnect=true&resize=scale")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        externalPresentation?.dismiss()
        externalPresentation = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PASSWORD = "vnc_password"
    }
}

private class ExternalDesktopPresentation(
    context: android.content.Context,
    display: Display
) : Presentation(context, display) {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            loadUrl("http://127.0.0.1:6080/vnc.html?host=127.0.0.1&port=6080&path=websockify&autoconnect=true&resize=scale")
        }
        setContentView(web)
    }
}

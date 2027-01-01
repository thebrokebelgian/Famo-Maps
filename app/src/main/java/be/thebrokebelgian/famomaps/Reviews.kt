package be.thebrokebelgian.famomaps

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale

/**
 * De pagina van een zaak op Google Maps, zoals Google ze zelf toont, geopend op de reviews.
 * De app leest er niets uit en bewaart er niets van: het is een gewoon browservenster. Vraagt Google eerst om cookies, dan kies je zelf.
 */
@Composable
fun GoogleReviews(p: Place, modifier: Modifier) {
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    Box(modifier.clip(RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
        if (failed) Detail("De reviews van Google laden nu niet.")
        else AndroidView({ c -> ReviewPage(c, page(p), { busy = false }) { failed = true } }, Modifier.fillMaxSize(), onRelease = { it.close() })
        if (busy && !failed) CircularProgressIndicator()
    }
}

private fun page(p: Place) = "https://www.google.com/maps/search/${Uri.encode(p.name)}/@%.6f,%.6f,18z?hl=nl".format(Locale.ROOT, p.at.lat, p.at.lon)

fun openLink(context: Context, uri: String): Boolean =
    try { context.startActivity(Intent(if (uri.startsWith("tel:")) Intent.ACTION_DIAL else Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false }

/** Het paneel van Google is 412 punten breed. Op een smaller scherm verkleinen we het venster, zodat er niets afvalt. */
@SuppressLint("ViewConstructor")
private class ReviewPage(context: Context, url: String, ready: () -> Unit, fail: () -> Unit) : FrameLayout(context) {
    private var web: WebView? = null
    private val inner = Math.round(412 * context.resources.displayMetrics.density)

    init {
        // Zonder WebView op het toestel zijn er geen reviews, maar de rest van de app werkt gewoon.
        try { web = make(context, ready, fail).also { addView(it, ViewGroup.LayoutParams(inner, inner)); it.loadUrl(url) } } catch (_: RuntimeException) { post(fail) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(context: Context, ready: () -> Unit, fail: () -> Unit) = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // Bureaubladweergave: de mobiele pagina schakelt meteen door naar de app van Google.
        settings.userAgentString = WebSettings.getDefaultUserAgent(context).replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace("Version/4.0 ", "").replace(" Mobile", "")
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { ready(); view.evaluateJavascript(TO_REVIEWS, null) }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { if (request.isForMainFrame) fail() }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { close(); fail(); return true }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host.orEmpty()
                val google = Regex("(^|\\.)google\\.[a-z.]{2,6}$").containsMatchIn(host) && !host.startsWith("accounts.")
                if (!request.isForMainFrame || request.url.scheme == "https" && google) return false
                // Websites, telefoonnummers en aanmelden openen buiten de app.
                if (request.url.scheme in listOf("http", "https", "tel", "mailto")) openLink(context, request.url.toString())
                return true
            }
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec); val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        val s = (w / inner.toFloat()).coerceAtLeast(.1f)
        web?.apply {
            pivotX = 0f; pivotY = 0f; scaleX = s; scaleY = s
            measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.round(h / s), MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { web?.let { it.layout(0, 0, it.measuredWidth, it.measuredHeight) } }

    fun close() { web?.let { web = null; removeView(it); it.destroy() } }

    private companion object {
        /** Opent het tabblad Reviews, één keer, zoals je er zelf op zou tikken. */
        const val TO_REVIEWS = "(function(){if(window.famo)return;window.famo=1;var n=0,t=setInterval(function(){var b=Array.from(document.querySelectorAll('[role=tab]')).find(function(e){return /^Reviews/.test(e.getAttribute('aria-label')||e.textContent.trim())});" +
            "if(b){clearInterval(t);b.click()}else if(++n>60)clearInterval(t)},250)})()"
    }
}

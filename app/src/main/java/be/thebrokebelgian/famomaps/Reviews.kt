package be.thebrokebelgian.famomaps

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull

enum class GoogleTab(val label: String) { HOURS("Openingsuren"), REVIEWS("Reviews") }

/**
 * De pagina van een zaak op Google Maps, zoals Google ze zelf toont, geopend op de openingsuren of de reviews.
 * De app leest er niets uit en bewaart er niets van: het is een gewoon browservenster. Vraagt Google eerst om cookies, dan kies je zelf.
 */
@Composable
fun GooglePage(p: Place, tab: GoogleTab, area: suspend (Place) -> String?, modifier: Modifier, onLost: () -> Unit, onFail: () -> Unit) {
    var busy by remember { mutableStateOf(true) }
    var pages by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) { pages = googlePages(p, withTimeoutOrNull(5000) { area(p) }) }
    Box(modifier.clip(RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
        pages?.let { all -> AndroidView({ c -> ReviewPage(c, all, p.at, tab, { busy = false }, onLost, onFail) }, Modifier.fillMaxSize(), onRelease = { it.close() }) { it.show(tab) } }
        if (busy) CircularProgressIndicator()
    }
}

/** De naam staat los van de opmaak van de coördinaten: gecodeerd bevat hij zelf procenttekens. */
fun googlePage(p: Place, area: String? = null): String = "https://www.google.com/maps/search/" + java.net.URLEncoder.encode(listOfNotNull(p.own ?: p.name, area).joinToString(", "), "UTF-8") + "/@" + "%.6f,%.6f".format(Locale.ROOT, p.at.lat, p.at.lon) + ",18z?hl=nl"

/** Wat we na elkaar proberen. Met de straat erbij vindt Google de juiste vestiging van een keten; kent hij de straat anders, dan enkel de naam rond deze plek. */
fun googlePages(p: Place, area: String?): List<String> = listOfNotNull(area?.let { googlePage(p, it) }, googlePage(p))

private val PIN_IN_URL = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)")
/** Waar de zaak ligt die Google toont, volgens het adres van de pagina. Null zolang er geen zaak gekozen is. */
fun googleSpot(url: String): Point? = if ("/maps/place/" !in url) null else PIN_IN_URL.findAll(url).lastOrNull()?.let { Point(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }

fun openLink(context: Context, uri: String): Boolean =
    try { context.startActivity(Intent(if (uri.startsWith("tel:")) Intent.ACTION_DIAL else Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false }

/** Het paneel van Google is 412 punten breed. Op een smaller scherm verkleinen we het venster, zodat er niets afvalt. */
@SuppressLint("ViewConstructor")
private class ReviewPage(context: Context, private val pages: List<String>, private val at: Point, private var tab: GoogleTab, private val ready: () -> Unit, private val lost: () -> Unit, private val fail: () -> Unit) : FrameLayout(context) {
    private var web: WebView? = null
    private val inner = Math.round(412 * context.resources.displayMetrics.density)

    init {
        // Zonder WebView op het toestel zijn er geen reviews, maar de rest van de app werkt gewoon.
        Store(context).googleOpen = true
        try { web = make(context).also { addView(it, ViewGroup.LayoutParams(inner, inner)); it.loadUrl(pages[0]) } } catch (_: RuntimeException) { post(fail) }
    }

    private var turn = 0
    private var ticks = 0
    /** Toont de pagina pas als Google een zaak koos die hier ook echt ligt. Anders de volgende zoekopdracht, en als niets klopt liever geen pagina dan een andere zaak. */
    private val check = object : Runnable {
        override fun run() {
            val view = web ?: return
            val spot = googleSpot(view.url.orEmpty())
            if (spot != null && Geo.metres(spot, at) < NEAR) { android.util.Log.i("FamoGoogle", "poging ${turn + 1}: op ${Geo.metres(spot, at).toInt()} m"); view.alpha = 1f; ready(); return }
            if (spot == null && ++ticks < 30) { postDelayed(this, 300); return }
            android.util.Log.i("FamoGoogle", "poging ${turn + 1}: " + if (spot == null) "geen zaak gevonden" else "verkeerde zaak, op ${Geo.metres(spot, at).toInt()} m")
            if (++turn < pages.size) { view.alpha = 0f; view.loadUrl(pages[turn]) } else { close(); lost() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(context: Context) = WebView(context).apply {
        // Onzichtbaar tot er iets staat: een leeg venster is op sommige toestellen zwart.
        alpha = 0f
        // Google tekent naast het paneel een eigen 3D-kaart. Samen met onze kaart is dat voor sommige toestellen te veel: dan stopt de hele app.
        // We tonen die kaart toch niet, dus zonder WebGL en zonder grafische chip.
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(this, NO_WEBGL, setOf("https://*.google.com", "https://*.google.be"))
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // Bureaubladweergave: de mobiele pagina schakelt meteen door naar de app van Google.
        settings.userAgentString = WebSettings.getDefaultUserAgent(context).replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace("Version/4.0 ", "").replace(" Mobile", "")
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                // De vraag over cookies beantwoord je zelf, dus die moet je zien.
                if ("/maps" !in url || "consent." in url) { view.alpha = 1f; ready(); return }
                view.evaluateJavascript("if(!window.famoStart){window.famoStart=1;${choose(at)}${go(tab)}}", null)
                ticks = 0; removeCallbacks(check); postDelayed(check, 300)
            }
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

    /** Springt op de pagina naar een onderdeel, zoals je er zelf naartoe zou tikken of scrollen. */
    fun show(t: GoogleTab) { if (t != tab) { tab = t; web?.evaluateJavascript(go(t), null) } }

    fun close() { removeCallbacks(check); Store(context).googleOpen = false; web?.let { web = null; removeView(it); it.destroy() } }

    private companion object {
        /** Zover mag de speld van Google van die van OpenStreetMap liggen: bij grote winkels staat de ene aan de deur en de andere in het midden. */
        const val NEAR = 180.0
        /** Geeft Google een lijst, dan tikken we de zaak aan die op deze plek ligt. */
        fun choose(p: Point) = "(function(a,o){var n=0,t=setInterval(function(){if(++n>32||location.pathname.indexOf('/maps/place/')==0){clearInterval(t);return}" +
            "var b=null,m=180;document.querySelectorAll('a[href*=\"/maps/place/\"]').forEach(function(l){var c=/!3d(-?[0-9.]+)!4d(-?[0-9.]+)/.exec(l.href);if(!c)return;" +
            "var d=Math.hypot((c[1]-a)*111195,(c[2]-o)*111195*Math.cos(a*Math.PI/180));if(d<m){m=d;b=l}});if(b){clearInterval(t);b.click()}},250)})(${p.lat},${p.lon});"
        const val NO_WEBGL = "(function(){var g=HTMLCanvasElement.prototype.getContext;HTMLCanvasElement.prototype.getContext=function(t){return /webgl/.test(t)?null:g.apply(this,arguments)}})()"
        // Google bouwt de pagina stap voor stap op, dus we proberen het vijftien seconden lang.
        fun go(t: GoogleTab) = "(function(w){clearInterval(window.famo);var n=0;window.famo=setInterval(function(){" +
            "var tabs=Array.from(document.querySelectorAll('[role=tab]')),tab=function(r){return tabs.find(function(e){return r.test(e.getAttribute('aria-label')||e.textContent.trim())})};" +
            "if(w=='REVIEWS'){var b=tab(/^Reviews/);if(b){clearInterval(window.famo);b.click()}}" +
            "else{var r=document.querySelector('[aria-label^=\"Informatie voor\"]');if(r){clearInterval(window.famo);var p=r.parentElement;while(p&&p.scrollHeight<=p.clientHeight+4)p=p.parentElement;if(p)p.scrollTop+=r.getBoundingClientRect().top-70}" +
            "else{var o=tab(/^Overzicht/);if(o&&o.getAttribute('aria-selected')!='true')o.click()}}" +
            "if(++n>60)clearInterval(window.famo)},250)})('${t.name}')"
    }
}

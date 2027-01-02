package be.thebrokebelgian.famomaps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** Een versie op GitHub. [code] is enkel gekend als ze in de tekst staat, zoals de werkstroom dat bij testversies doet. */
class Release(val name: String, val code: Int?, val url: String, val bytes: Long, /** SHA-256 van het bestand, zoals GitHub die geeft. */ val sha: String?, val notes: String, val test: Boolean) {
    fun newer(name: String, code: Int): Boolean = if (this.code != null) this.code > code else compare(this.name, name) > 0

    companion object {
        /** Null als er geen APK bij staat of de versie niet te lezen is. */
        fun read(json: String): Release? {
            val o = JSONObject(json)
            val files = o.optJSONArray("assets") ?: return null
            val apk = (0 until files.length()).map(files::getJSONObject).firstOrNull { it.optString("name").endsWith(".apk") && it.optString("state", "uploaded") == "uploaded" } ?: return null
            val text = o.optString("body").replace("\r", "")
            val told = Regex("Versie (\\d+(?:\\.\\d+)*) \\((\\d+)\\)").find(text)
            val name = told?.groupValues?.get(1) ?: Regex("^v?(\\d+(?:\\.\\d+)*)$").find(o.optString("tag_name"))?.groupValues?.get(1) ?: return null
            val url = apk.getString("browser_download_url").takeIf { it.startsWith("https://github.com/$REPO/releases/download/") } ?: return null
            return Release(name, told?.groupValues?.get(2)?.toIntOrNull(), url, apk.optLong("size"), apk.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }, plain(text), o.optBoolean("prerelease"))
        }
        /** Opmaak weg: in de app is het gewone tekst. */
        private fun plain(text: String) = text.lines().map { it.replace(Regex("^#+ *"), "").replace(Regex("^[-*] "), "• ").replace("**", "").replace("`", "").replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SHA-256") }.joinToString("\n")

        /** 1.10 komt na 1.9, en 1.1 is hetzelfde als 1.1.0. */
        fun compare(a: String, b: String): Int {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
            return (0 until maxOf(x.size, y.size)).map { (x.getOrElse(it) { 0 }).compareTo(y.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
        }
        const val REPO = "thebrokebelgian/Famo-Maps"
    }
}

/** Zoekt nieuwe versies op GitHub, haalt ze op en geeft ze aan Android om te installeren. Android vraagt zelf altijd nog of het mag. */
class Updates(private val app: Context, private val scope: CoroutineScope) {
    sealed interface State {
        data object Idle : State
        data object Looking : State
        data object Current : State
        data class Found(val release: Release) : State
        data class Loading(val release: Release, val share: Float) : State
        data class Installing(val release: Release) : State
        /** Android laat de app nog niet toe om te installeren. */
        data class Blocked(val release: Release) : State
        data class Failed(val text: String, val release: Release?) : State
    }
    private val store = Store(app)
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val file = File(app.cacheDir, "nieuw.apk")
    var state by mutableStateOf<State>(State.Idle); private set
    var tests by mutableStateOf(store.testVersions); private set
    private var job: Job? = null

    init { failed = { text -> state.let { s -> if (s is State.Installing) state = if (text == null) State.Found(s.release) else State.Failed(text, s.release) } } }

    fun tests(on: Boolean) { tests = on; store.testVersions = on; look() }

    /** Bij het openen, hoogstens twee keer per dag. Geeft de versie terug die een melding waard is. */
    suspend fun daily(): Release? {
        val now = System.currentTimeMillis()
        if (now - store.updateLooked in 0..12 * 3600_000L) return null
        val r = try { find() } catch (_: IOException) { return null } catch (_: JSONException) { return null }
        store.updateLooked = now
        if (r == null) return null
        state = State.Found(r)
        return r.takeIf { "${it.name} ${it.code}" != store.updateSkipped }
    }
    fun later(r: Release) { store.updateSkipped = "${r.name} ${r.code}" }

    fun look() {
        job?.cancel()
        job = scope.launch {
            state = State.Looking
            state = try { find().also { store.updateLooked = System.currentTimeMillis() }?.let(State::Found) ?: State.Current }
                catch (e: IOException) { State.Failed(if (Net.offline(e)) "Zonder internet kan ik niet kijken of er een nieuwe versie is." else "GitHub antwoordt nu niet. Probeer het straks opnieuw.", null) }
                catch (_: JSONException) { State.Failed("Het antwoord van GitHub kon niet gelezen worden.", null) }
        }
    }
    private suspend fun find(): Release? = (listOf("latest") + if (tests) listOf("tags/test") else emptyList()).mapNotNull { which -> get("https://api.github.com/repos/${Release.REPO}/releases/$which")?.let(Release::read) }
        .filter { it.newer(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) }.maxWithOrNull { a, b -> Release.compare(a.name, b.name).takeIf { it != 0 } ?: (a.code ?: 0).compareTo(b.code ?: 0) }
    private suspend fun get(url: String): String? = runInterruptible(Dispatchers.IO) {
        net.newCall(Request.Builder().url(url).header("User-Agent", Tiles.AGENT).header("Accept", "application/vnd.github+json").build()).execute().use { if (it.code == 404) null else if (!it.isSuccessful) throw BusyError("HTTP ${it.code}") else it.body!!.string() }
    }

    fun take(r: Release) {
        if (job?.isActive == true && state is State.Loading) return
        job?.cancel()
        job = scope.launch {
            try {
                if (!ready(r)) fetch(r)
                if (!app.packageManager.canRequestPackageInstalls()) { state = State.Blocked(r); return@launch }
                state = State.Installing(r)
                withContext(Dispatchers.IO) { install(app, file) }
            } catch (e: RouteError) { file.delete(); state = State.Failed(e.message!!, r) }
            catch (e: IOException) { state = State.Failed(if (Net.offline(e)) "De verbinding viel weg. Probeer het opnieuw." else "Downloaden lukte niet. Probeer het straks opnieuw.", r) }
        }
    }
    fun stop() { job?.cancel(); (state as? State.Loading)?.let { state = State.Found(it.release) } }
    /** Opent de instelling waar je installeren vanuit deze app toelaat. */
    fun allow() { try { app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: android.content.ActivityNotFoundException) { } }
    /** Terug in de app: mag het intussen wel, dan gaat de installatie verder. */
    fun back() { (state as? State.Blocked)?.let { if (app.packageManager.canRequestPackageInstalls()) take(it.release) } }

    private suspend fun ready(r: Release) = withContext(Dispatchers.IO) { file.length() == r.bytes && try { check(r); true } catch (_: RouteError) { false } }

    private suspend fun fetch(r: Release) {
        state = State.Loading(r, 0f)
        if (app.cacheDir.usableSpace < r.bytes * 5 / 2) throw RouteError("Er is niet genoeg vrije ruimte voor de nieuwe versie.")
        withContext(Dispatchers.IO) {
            net.newCall(Request.Builder().url(r.url).header("User-Agent", Tiles.AGENT).build()).execute().use { a ->
                if (!a.isSuccessful) throw BusyError("HTTP ${a.code}")
                var got = 0L; var told = -1
                a.body!!.byteStream().use { input -> file.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer); if (n < 0) break
                        out.write(buffer, 0, n); got += n
                        val step = (got * 100 / r.bytes.coerceAtLeast(1)).toInt()
                        if (step != told) { told = step; withContext(Dispatchers.Main) { state = State.Loading(r, step / 100f) } }
                    }
                } }
            }
            check(r)
        }
    }

    /** Is het wel helemaal binnen, wel deze app, wel nieuwer en wel van dezelfde maker? Android weigert het anders ook, maar zegt dan niet waarom. */
    private fun check(r: Release) {
        if (r.sha != null && sha(file) != r.sha) throw RouteError("De download is beschadigd. Probeer het opnieuw.")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
        val new = app.packageManager.getPackageArchiveInfo(file.path, flags) ?: throw RouteError("De download is geen geldige app.")
        if (new.packageName != app.packageName) throw RouteError("De download is niet Famo Maps.")
        @Suppress("DEPRECATION") if ((if (Build.VERSION.SDK_INT >= 28) new.longVersionCode else new.versionCode.toLong()) <= BuildConfig.VERSION_CODE) throw RouteError("Deze versie is niet nieuwer dan wat je al hebt.")
        if (Build.VERSION.SDK_INT >= 28) {
            val mine = app.packageManager.getPackageInfo(app.packageName, flags).signingInfo?.apkContentsSigners?.toSet()
            val theirs = new.signingInfo?.apkContentsSigners?.toSet()
            if (theirs != null && mine != theirs) throw RouteError("Deze versie is met een andere sleutel getekend en kan niet over de jouwe.")
        }
    }

    companion object {
        /** Zet de melding van Android op het scherm; null betekent dat je zelf annuleerde. */
        internal var failed: (String?) -> Unit = {}
        fun sha(f: File): String = MessageDigest.getInstance("SHA-256").let { d -> f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }; d.digest().joinToString("") { "%02x".format(it) } }

        fun install(app: Context, file: File) {
            val installer = app.packageManager.packageInstaller
            val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName); setSize(file.length()) })
            installer.openSession(id).use { s ->
                s.openWrite("famomaps", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) }; s.fsync(out) }
                // Android vult zelf in hoe het afliep, dus dit bericht moet wijzigbaar zijn. Het gaat enkel naar onze eigen ontvanger.
                s.commit(PendingIntent.getBroadcast(app, id, Intent(app, InstallReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
            }
        }
    }
}

/** Hoort van Android hoe de installatie verloopt. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (ask != null) context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.failed(null)
            PackageInstaller.STATUS_FAILURE_STORAGE -> Updates.failed("Er is niet genoeg vrije ruimte voor de nieuwe versie.")
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Updates.failed("Android kan deze versie niet over de jouwe zetten.")
            else -> Updates.failed("Installeren lukte niet.")
        }
    }
}

@Composable
fun UpdateCard(ui: Ui) {
    val u = ui.updates
    val s = u.state
    GlassCard {
        Text("Je hebt versie ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
        when (s) {
            Updates.State.Idle, Updates.State.Looking, Updates.State.Current -> {
                Detail(if (s == Updates.State.Looking) "Kijken op GitHub" else if (s == Updates.State.Current) "Dit is de nieuwste versie." else "De app kijkt twee keer per dag op GitHub of er een nieuwe versie is.")
                FormButton("Nu kijken", Modifier.fillMaxWidth(), enabled = s != Updates.State.Looking) { u.look() }
            }
            else -> UpdateBody(u, s, false)
        }
        ToggleRow("Ook testversies", u.tests, "Nieuwer, maar minder uitgeprobeerd", framed = false, onChange = u::tests)
    }
}

@Composable
private fun ColumnScope.UpdateBody(u: Updates, s: Updates.State, notes: Boolean) {
    when (s) {
        is Updates.State.Found -> { Detail("Versie ${s.release.name}${if (s.release.test) " (testversie)" else ""} is er, ${size(s.release.bytes)}."); if (notes) Text(s.release.notes.take(1500), style = MaterialTheme.typography.bodyMedium) else FormButton("Bijwerken", Modifier.fillMaxWidth(), primary = true) { u.take(s.release) } }
        is Updates.State.Loading -> { Detail("Versie ${s.release.name} downloaden, ${(s.share * 100).toInt()} % van ${size(s.release.bytes)}"); ProgressBar(s.share); FormButton("Stoppen", Modifier.fillMaxWidth()) { u.stop() } }
        is Updates.State.Installing -> { Detail("Android vraagt zo of je versie ${s.release.name} wil installeren. De app sluit daarna even; open ze gewoon opnieuw.")
            // Veeg je die vraag weg, dan hoort de app daar niets van.
            FormButton("Vraag opnieuw tonen", Modifier.fillMaxWidth()) { u.take(s.release) } }
        is Updates.State.Blocked -> { Detail("Android moet eerst toelaten dat Famo Maps updates installeert. Zet de schakelaar aan en kom terug, dan gaat het vanzelf verder."); FormButton("Toelaten", Modifier.fillMaxWidth(), primary = true) { u.allow() } }
        is Updates.State.Failed -> { Text(s.text, color = late); FormButton("Opnieuw", Modifier.fillMaxWidth(), primary = true) { s.release?.let(u::take) ?: u.look() } }
        else -> Unit
    }
}

/** Vraagt bij het openen of je wil bijwerken. */
@Composable
fun UpdateModal(ui: Ui, r: Release, onClose: () -> Unit) {
    val u = ui.updates
    // De knop staat vast onderaan: achter een lange lijst met nieuwigheden vindt niemand hem.
    val found = (u.state as? Updates.State.Found)?.release
    LiquidModal("Nieuwe versie", { u.later(r); onClose() }, if (found != null) "Bijwerken" else null, { found?.let(u::take) }, dismiss = if (found != null) "Later" else "Sluiten") { UpdateBody(u, u.state, true) }
}

package tt.byso.expose

import android.os.Bundle
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import org.json.JSONObject
import org.json.JSONArray
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import tt.byso.expose.ui.Bg
import tt.byso.expose.ui.Tray
import tt.byso.expose.ui.Teal
import tt.byso.expose.ui.Tangerine
import tt.byso.expose.ui.Ink
import tt.byso.expose.ui.Muted
import tt.byso.expose.ui.Ok
import tt.byso.expose.ui.Danger

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal, secondary = Tangerine,
                background = Bg, surface = Color.White, onSurface = Ink)) { GuidedExposure() }
        }
    }
}

private val filterNames = linkedMapOf("port" to "Port", "product" to "Product", "org" to "Organization",
    "isp" to "ISP", "hostname" to "Hostname", "os" to "OS", "transport" to "Protocol",
    "region" to "Region", "before" to "Before", "after" to "After", "version" to "Version")
private val countryCodes = listOf("" to "All countries") + Locale.getISOCountries().map {
    it to Locale("", it).getDisplayCountry(Locale.ENGLISH)
}.sortedBy { it.second }

private data class SearchSettings(val ip: String = "", val country: String = "", val city: String = "",
    val keyword: String = "", val filters: Map<String,String> = emptyMap()) {
    fun json(): JSONObject = JSONObject().put("ip",ip).put("country",country).put("city",city)
        .put("keyword",keyword).put("filters",JSONObject(filters))
    companion object {
        fun parse(o: JSONObject): SearchSettings {
            val f = o.optJSONObject("filters") ?: JSONObject()
            return SearchSettings(o.optString("ip"),o.optString("country"),o.optString("city"),
                o.optString("keyword"),f.keys().asSequence().filter { it in filterNames }
                    .associateWith { f.optString(it) })
        }
    }
}

private fun validPublicIp(s: String): Boolean {
    if (!s.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) return false
    val a = s.split('.').map { it.toInt() }
    return a.all { it in 0..255 } && a[0] in 1..223 && a[0] !in listOf(10,127) &&
        !(a[0] == 169 && a[1] == 254) && !(a[0] == 172 && a[1] in 16..31) &&
        !(a[0] == 192 && a[1] == 168) && !(a[0] == 100 && a[1] in 64..127)
}
private fun ipv4Number(s: String): Long? {
    if (!s.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) return null
    val parts = s.split('.').map { it.toInt() }
    if (parts.any { it !in 0..255 }) return null
    return parts.fold(0L) { acc, part -> (acc shl 8) or part.toLong() }
}
private fun normalizeRange(raw: String): String? {
    val pieces = raw.trim().split('/')
    if (pieces.size !in 1..2 || !validPublicIp(pieces[0])) return null
    val bits = if(pieces.size == 1) 32 else pieces[1].toIntOrNull() ?: return null
    if (bits !in 24..32) return null
    val ip = ipv4Number(pieces[0]) ?: return null
    val base = (ip shr (32-bits)) shl (32-bits)
    val text = listOf(24,16,8,0).joinToString(".") { ((base shr it) and 255).toString() }
    return text + "/" + bits
}
private fun inRange(ip:String,range:String):Boolean {
    val normalized = normalizeRange(range) ?: return false
    val parts = normalized.split('/')
    val value = ipv4Number(ip) ?: return false
    val base = ipv4Number(parts[0]) ?: return false
    val shift = 32-parts[1].toInt()
    return (value shr shift) == (base shr shift)
}
private data class MonitoredRange(val name:String,val cidr:String)
private fun plain(s: String) = s.length <= 120 && s.all { it.isLetterOrDigit() || it in " .,_-/" }
private fun buildFilterQuery(s: SearchSettings): String {
    require(s.country.isEmpty() || s.country in Locale.getISOCountries()) { "Invalid country." }
    require(plain(s.city) && plain(s.keyword)) { "Use plain text in city and keyword fields." }
    val q = mutableListOf<String>()
    if(s.country.isNotEmpty()) q.add("country:" + s.country)
    if(s.city.isNotBlank()) q.add("city:\"" + s.city.trim() + "\"")
    for((k,v0) in s.filters) {
        val v = v0.trim()
        if(v.isBlank()) continue
        require(k in filterNames && plain(v)) { "Check " + k + "." }
        when(k) {
            "port" -> { require((v.toIntOrNull() ?: 0) in 1..65535) { "Invalid port." }; q.add("port:" + v.toInt()) }
            "transport" -> { require(v in listOf("tcp","udp")) { "Choose TCP or UDP." }; q.add("transport:" + v) }
            "before","after" -> { require(v.matches(Regex("\\d{2}/\\d{2}/\\d{4}"))) { "Use DD/MM/YYYY." }; q.add(k + ":" + v) }
            else -> q.add(k + ":\"" + v + "\"")
        }
    }
    if(s.keyword.isNotBlank()) q.add("\"" + s.keyword.trim() + "\"")
    return q.joinToString(" ")
}
private fun buildScopedQuery(s: SearchSettings): String {
    val range = normalizeRange(s.ip) ?: error("Select a registered network.")
    return listOf("net:" + range, buildFilterQuery(s)).filter { it.isNotBlank() }.joinToString(" ")
}

private class GuidedClient {
    private val keys = listOf(BuildConfig.SHODAN_KEY_1, BuildConfig.SHODAN_KEY_2).filter { it.isNotBlank() }
    private val http = OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS).callTimeout(30,TimeUnit.SECONDS).build()
    @Volatile private var active: Call? = null
    fun cancel() { active?.cancel() }
    private fun getRaw(path:String,params:Map<String,String> = emptyMap()):String {
        val key = keys.firstOrNull() ?: error("No Shodan key configured in this build.")
        val b = HttpUrl.Builder().scheme("https").host("api.shodan.io").addPathSegments(path)
            .addQueryParameter("key",key)
        params.forEach { (k,v) -> b.addQueryParameter(k,v) }
        val call = http.newCall(Request.Builder().url(b.build()).build())
        active = call
        try {
            call.execute().use { r ->
                if(!r.isSuccessful) error("Shodan HTTP " + r.code + ". Check your API key and plan.")
                return r.body?.string().orEmpty()
            }
        } finally { active = null }
    }
    fun monitoredRanges():List<MonitoredRange> {
        val alerts = JSONArray(getRaw("shodan/alert/info"))
        val out = mutableListOf<MonitoredRange>()
        for(i in 0 until alerts.length()) {
            val alert = alerts.optJSONObject(i) ?: continue
            val ips = alert.optJSONObject("filters")?.optJSONArray("ip") ?: continue
            for(j in 0 until ips.length()) {
                val cidr = normalizeRange(ips.optString(j)) ?: continue
                out.add(MonitoredRange(alert.optString("name","Registered network"),cidr))
            }
        }
        return out.distinctBy { it.cidr }.sortedBy { it.name }
    }
    private fun verify(s:SearchSettings) {
        require(monitoredRanges().any { it.cidr == s.ip }) {
            "Select an active registered network in Shodan Monitor."
        }
    }
    fun count(s:SearchSettings):Pair<SearchSettings,Int> {
        val q = buildScopedQuery(s)
        verify(s)
        return s to JSONObject(getRaw("shodan/host/count",mapOf("query" to q))).getInt("total").coerceAtLeast(0)
    }
    fun page(s:SearchSettings,n:Int):List<IndexedService> {
        val q = buildScopedQuery(s)
        verify(s)
        val a = JSONObject(getRaw("shodan/host/search",mapOf("query" to q,"page" to n.toString()))).optJSONArray("matches") ?: JSONArray()
        return (0 until a.length()).mapNotNull { i ->
            val m = a.optJSONObject(i) ?: return@mapNotNull null
            val ip = m.optString("ip_str")
            if(!inRange(ip,s.ip)) return@mapNotNull null
            IndexedService(ip,m.optInt("port"),m.optString("transport"),m.optString("product"),
                m.optString("version"),m.optString("timestamp"))
        }
    }
}
private data class IndexedService(val ip:String,val port:Int,val transport:String,val product:String,
    val version:String,val time:String) {
    val id get() = ip + "|" + port + "|" + transport
    fun json() = JSONObject().put("ip",ip).put("port",port).put("transport",transport)
        .put("product",product).put("version",version).put("timestamp",time)
}
private data class LocalPhoto(val uri: Uri,val bitmap: Bitmap,val hash: String,val flagged: Boolean)
private fun loadPhoto(context:Context,uri:Uri,detect:Boolean): LocalPhoto? = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while(true) {
            val n = stream.read(buffer)
            if(n < 0) break
            total += n
            require(total <= 20 * 1024 * 1024)
            out.write(buffer,0,n)
        }
        out.toByteArray()
    } ?: return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
    require(options.outWidth > 0 && options.outHeight > 0)
    val decode = BitmapFactory.Options().apply {
        inSampleSize = generateSequence(1) { it * 2 }.first {
            options.outWidth / it <= 1000 && options.outHeight / it <= 1000
        }
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size,decode) ?: return null
    val sample = Bitmap.createScaledBitmap(bitmap,64,64,true)
    val pixels = IntArray(4096)
    sample.getPixels(pixels,0,64,0,0,64,64)
    val histogram = pixels.asIterable().groupingBy { it and 0xFFFFFF }.eachCount()
    val dark = pixels.count { ((it shr 16 and 255) + (it shr 8 and 255) + (it and 255)) / 3 < 20 }
    val bad = detect && (dark > 4014 || histogram.size < 15 || (histogram.values.maxOrNull() ?: 0) > 1638)
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    LocalPhoto(uri,bitmap,hash,bad)
}.getOrNull()

@Composable
private fun GuidedExposure() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("guided_exposure",Context.MODE_PRIVATE) }
    val client = remember { GuidedClient() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var step by remember { mutableIntStateOf(1) }
    var tab by remember { mutableStateOf("New search") }
    var settings by remember { mutableStateOf(runCatching { SearchSettings.parse(JSONObject(prefs.getString("last","{}") ?: "{}")) }.getOrDefault(SearchSettings()).copy(ip="")) }
    var history by remember { mutableStateOf(readSettings(prefs.getString("history","[]"))) }
    var favourites by remember { mutableStateOf(readSettings(prefs.getString("favourites","[]"))) }
    var selected by remember { mutableStateOf(settings.filters.keys.toSet()) }
    var rememberSearch by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var monitored by remember { mutableStateOf<List<MonitoredRange>>(emptyList()) }
    var monitorStatus by remember { mutableStateOf("Loading registered networks…") }
    var monitorBusy by remember { mutableStateOf(false) }
    var authorized by remember { mutableStateOf(false) }
    var count by remember { mutableStateOf<Int?>(null) }
    var pages by remember { mutableIntStateOf(1) }
    var limit by remember { mutableStateOf("100") }
    var delayMs by remember { mutableStateOf("1500") }
    var threshold by remember { mutableStateOf("85") }
    var duplicates by remember { mutableStateOf(true) }
    var stopRepeats by remember { mutableStateOf(true) }
    var importImages by remember { mutableStateOf(true) }
    var detect by remember { mutableStateOf(true) }
    var imageDuplicates by remember { mutableStateOf(true) }
    var job by remember { mutableStateOf<Job?>(null) }
    var results by remember { mutableStateOf<List<IndexedService>>(emptyList()) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    var completed by remember { mutableIntStateOf(0) }
    var repeatHits by remember { mutableIntStateOf(0) }
    var received by remember { mutableIntStateOf(0) }
    var finished by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf<List<LocalPhoto>>(emptyList()) }
    var photoNote by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<LocalPhoto?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { uris.take(20).mapNotNull { loadPhoto(context,it,detect) } }
            photos = if(imageDuplicates) (photos + loaded).distinctBy { it.hash } else photos + loaded
            photoNote = if(loaded.size < uris.size) "Some images could not be loaded or exceeded limits." else "Images imported."
        }
    }
    fun persist() {
        prefs.edit().putString("history",JSONArray(history.map { it.json() }).toString())
            .putString("favourites",JSONArray(favourites.map { it.json() }).toString()).apply()
    }
    fun invalidate(new:SearchSettings) { settings = new; count = null; status = "" }
    fun refreshNetworks() {
        if(monitorBusy || busy) return
        monitorBusy = true; authorized = false; count = null; status = ""; monitored = emptyList()
        monitorStatus = "Loading registered networks…"
        scope.launch {
            try {
                val networks = withContext(Dispatchers.IO) { client.monitoredRanges() }
                monitored = networks
                if(networks.none { it.cidr == settings.ip }) settings = settings.copy(ip="")
                monitorStatus = if(networks.isEmpty()) "No eligible registered IPv4 networks. Add your authorized assets in Shodan Monitor (single IP or /24–/32), then refresh." else "Select a registered network."
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) { monitorStatus = e.message ?: "Could not load registered networks." }
            finally { monitorBusy = false }
        }
    }
    LaunchedEffect(Unit) { refreshNetworks() }
    fun choose(s:SearchSettings) { invalidate(s.copy(ip=settings.ip)); selected = s.filters.keys; tab = "New search" }
    fun save() {
        if(rememberSearch) {
            val preset = settings.copy(ip="")
            history = (listOf(preset) + history.filterNot { it == preset }).take(50)
            prefs.edit().putString("last",preset.json().toString()).apply()
            persist()
        }
    }
    fun share(json:Boolean) {
        val payload = if(json) JSONObject().put("query",runCatching { buildScopedQuery(settings) }.getOrDefault(""))
            .put("pages",completed).put("repeatHits",repeatHits).put("received",received)
            .put("results",JSONArray(results.map { it.json() })).toString(2)
        else "ip,port,transport,product,version,timestamp\n" + results.joinToString("\n") { r ->
            listOf(r.ip,r.port.toString(),r.transport,r.product,r.version,r.time).joinToString(",") { v ->
                val safe = if(v.firstOrNull() in listOf('=','+','-','@','\t','\r')) "'" + v else v
                "\"" + safe.replace("\"","\"\"") + "\""
            }
        }
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT,payload)
        },"Export report"))
    }
    fun start() {
        if(busy) return
        busy = true; finished = false; completed = 0; repeatHits = 0; received = 0
        results = emptyList(); logs = listOf("Starting registered-network indexed search.")
        val snapshot = settings
        val maxRows = (limit.toIntOrNull() ?: 100).coerceIn(1,1000)
        val wait = (delayMs.toLongOrNull() ?: 1500).coerceIn(1000,30000)
        val stopAt = (threshold.toIntOrNull() ?: 85).coerceIn(1,100)
        job = scope.launch {
            val seen = mutableSetOf<String>()
            try {
                for(p in 1..pages) {
                    ensureActive()
                    logs = logs + ("Requesting page " + p)
                    val rows = withContext(Dispatchers.IO) { client.page(snapshot,p) }
                    ensureActive()
                    completed = p
                    var repeats = 0
                    for(row in rows) {
                        received++
                        val fresh = seen.add(row.id)
                        if(!fresh) { repeatHits++; repeats++ }
                        if((fresh || !duplicates) && results.size < maxRows) results = results + row
                    }
                    logs = logs + ("Page " + p + ": " + rows.size + " records, " + repeats + " repeats.")
                    if(rows.isEmpty() || results.size >= maxRows) break
                    if(stopRepeats && repeats * 100.0 / rows.size >= stopAt) {
                        logs = logs + "Repeat threshold reached."; break
                    }
                    if(p < pages) delay(wait)
                }
                logs = logs + "Processing complete."
            } catch(e: CancellationException) { logs = logs + "Stopped by user."; throw e }
              catch(e: Exception) { logs = logs + (e.message?.take(180) ?: "Request failed.") }
            finally { busy = false; finished = true }
        }
    }
    val titles = listOf("Search builder","Search configuration","Device & image options","Live processing","Results & gallery","Final report")
    val available = count?.let { (it.toLong() + 99L).div(100L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() } ?: 0
    val maxPages = available.coerceIn(1,10)
    val filtersPreview = runCatching { buildFilterQuery(settings) }.getOrNull()
    val query = runCatching { buildScopedQuery(settings) }.getOrNull()
    val scroll = rememberScrollState()
    LaunchedEffect(step) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize().background(Bg).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Surface(shape=RoundedCornerShape(22.dp),color=Teal,shadowElevation=10.dp,modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Exposure Check",color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Bold)
                Text("Step " + step + " of 6  ·  " + titles[step-1],color=Color(0xFFCFEFF1),fontSize=14.sp)
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    (1..6).forEach { n -> Box(Modifier.weight(1f).height(4.dp).background(
                        if(n<=step) Tangerine else Color.White.copy(alpha=.3f),RoundedCornerShape(4.dp))) }
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            when(step) {
                1 -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf("New search","History","Favourites").forEach { t ->
                            FilterChip(selected=tab==t,enabled=!busy,onClick={tab=t},label={Text(t,fontSize=12.sp)},
                                colors=FilterChipDefaults.filterChipColors(selectedContainerColor=Teal,selectedLabelColor=Color.White),
                                modifier=Modifier.weight(1f))
                        }
                    }
                    if(tab!="New search") {
                        val items=if(tab=="History") history else favourites
                        Panel {
                            Text(tab,fontSize=20.sp,fontWeight=FontWeight.Bold)
                            if(items.isEmpty()) Text("Nothing saved yet.",color=Muted)
                            items.forEach { s ->
                                Text(listOf(s.country,s.city,s.keyword,s.filters.entries.joinToString(" · ") { (k,v) -> (filterNames[k] ?: k) + ": " + v }).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "All services in authorized scope" },color=Ink)
                                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(enabled=!busy,onClick={choose(s)}) { Text("Use") }
                                    OutlinedButton(onClick={favourites=if(s in favourites) favourites-s else favourites+s;persist()}) { Text(if(s in favourites) "Unstar" else "Star") }
                                    OutlinedButton(onClick={if(tab=="History") history=history-s else favourites=favourites-s;persist()}) { Text("Delete") }
                                }
                                HorizontalDivider(color=Tray)
                            }
                        }
                    } else {
                        Panel {
                            StepHeading(1,"Build your search")
                            Text("Registered network",fontWeight=FontWeight.Bold)
                            Text(monitorStatus,color=Muted,fontSize=12.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled=!monitorBusy&&!busy,onClick={refreshNetworks()},modifier=Modifier.weight(1f)) { Text("Refresh networks") }
                                OutlinedButton(enabled=!busy,onClick={runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://monitor.shodan.io/"))) }.onFailure { monitorStatus="Open Shodan Monitor in your browser." }},modifier=Modifier.weight(1f)) { Text("Manage networks") }
                            }
                            var rangeOpen by remember { mutableStateOf(false) }
                            Box {
                                OutlinedButton(enabled=monitored.isNotEmpty()&&!busy&&!monitorBusy,onClick={rangeOpen=true},modifier=Modifier.fillMaxWidth()) {
                                    Text(monitored.firstOrNull { it.cidr==settings.ip }?.let { it.name + " · " + it.cidr } ?: "Select network")
                                }
                                DropdownMenu(expanded=rangeOpen,onDismissRequest={rangeOpen=false},modifier=Modifier.heightIn(max=300.dp)) {
                                    monitored.forEach { r -> DropdownMenuItem(text={Text(r.name+" · "+r.cidr)},onClick={
                                        authorized=false; invalidate(settings.copy(ip=r.cidr)); rangeOpen=false
                                    }) }
                                }
                            }
                            if(settings.ip.isNotBlank()) Row(verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(authorized,{authorized=it;count=null;status=""},enabled=!busy&&!monitorBusy)
                                Text("I own or have permission to assess this network",fontSize=14.sp)
                            }
                            CountryPicker(settings.country,busy) { invalidate(settings.copy(country=it,city="")) }
                            RememberField("City (optional)",settings.city,history.map { it.city },busy) { invalidate(settings.copy(city=it)) }
                            Text("Tap to add filters",fontWeight=FontWeight.Bold)
                            filterNames.entries.chunked(2).forEach { group ->
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    group.forEach { (k,n) ->
                                        FilterChip(selected=k in selected,enabled=!busy,onClick={
                                            if(k in selected) { selected=selected-k;invalidate(settings.copy(filters=settings.filters-k)) }
                                            else selected=selected+k
                                        },label={Text(n,fontSize=13.sp)},modifier=Modifier.weight(1f),
                                            colors=FilterChipDefaults.filterChipColors(selectedContainerColor=Teal,selectedLabelColor=Color.White))
                                    }
                                    if(group.size==1) Spacer(Modifier.weight(1f))
                                }
                            }
                            selected.forEach { k ->
                                if(k=="transport") {
                                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        listOf("tcp","udp").forEach { v ->
                                            FilterChip(selected=settings.filters[k]==v,enabled=!busy,onClick={invalidate(settings.copy(filters=settings.filters+(k to v)))},label={Text(v.uppercase())})
                                        }
                                    }
                                } else RememberField(filterNames[k] ?: k,settings.filters[k].orEmpty(),history.map { it.filters[k].orEmpty() },busy) {
                                    invalidate(settings.copy(filters=settings.filters+(k to it)))
                                }
                            }
                            RememberField("Keyword / phrase",settings.keyword,history.map { it.keyword },busy) { invalidate(settings.copy(keyword=it)) }
                        }
                        Panel {
                            Text("Generated URL",fontWeight=FontWeight.Bold)
                            val url = query?.let { HttpUrl.Builder().scheme("https").host("www.shodan.io").addPathSegment("search").addQueryParameter("query",it).build().toString() }
                            Surface(shape=RoundedCornerShape(12.dp),color=Tray) {
                                Text(url ?: filtersPreview?.let { if(it.isBlank()) "No optional filters selected." else it } ?: "Check the filter values.",Modifier.padding(12.dp),fontSize=12.sp,color=Ink)
                            }
                            if(url==null) Text("Select a registered network to generate the URL.",color=Muted,fontSize=12.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled=url!=null&&!busy,onClick={url?.let { clipboard.setText(AnnotatedString(it)) }},modifier=Modifier.weight(1f)) { Text("Copy URL") }
                                OutlinedButton(enabled=!busy,onClick={invalidate(SearchSettings());selected=emptySet();authorized=false},modifier=Modifier.weight(1f)) { Text("Reset") }
                            }
                            OutlinedButton(enabled=query!=null&&authorized&&!busy&&!monitorBusy,onClick={
                                val s=settings; busy=true;count=null;status="Checking syntax and count…"
                                scope.launch {
                                    try { val (scoped,n)=withContext(Dispatchers.IO){client.count(s)};settings=scoped;count=n;pages=1;status="Query accepted by Shodan." }
                                    catch(e:Exception){status=e.message ?: "Could not count results."}
                                    finally {busy=false}
                                }
                            },modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp)) { Text(if(busy) "Checking…" else "Validate & count results") }
                            count?.let { Text(it.toString()+" matching records · "+available+" pages · count uses 0 query credits",color=Ok,fontWeight=FontWeight.Bold) }
                            if(status.isNotBlank()) Text(status,color=Muted,fontSize=13.sp)
                            CheckLine("Remember search configuration",rememberSearch){rememberSearch=it}
                            OutlinedButton(enabled=filtersPreview!=null&&!busy,onClick={val preset=settings.copy(ip="");favourites=(listOf(preset)+favourites.filterNot { it==preset }).take(50);persist()}) { Text("Save favourite") }
                        }
                    }
                }
                2 -> Panel {
                    StepHeading(2,"Search configuration")
                    Text((count ?: 0).toString()+" matching records · "+available+" estimated pages",color=Teal,fontWeight=FontWeight.Bold)
                    Text("Number of pages to retrieve (maximum "+maxPages+" in this build)",color=Muted)
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick={pages=(pages-1).coerceAtLeast(1)}){Text("−")}
                        Text(pages.toString(),fontSize=28.sp,fontWeight=FontWeight.Bold,color=Teal,modifier=Modifier.weight(1f))
                        OutlinedButton(onClick={pages=(pages+1).coerceAtMost(maxPages)}){Text("+")}
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf(1,3,5,maxPages).distinct().filter { it<=maxPages }.forEach { p ->
                            FilterChip(selected=pages==p,onClick={pages=p},label={Text(p.toString())})
                        }
                    }
                    Text("Estimated upper credit cost: "+pages+" query credits",color=Muted)
                    RememberField("Result limit (1–1000)",limit,emptyList(),false){limit=it}
                    RememberField("Request delay (1000–30000 ms)",delayMs,emptyList(),false){delayMs=it}
                    CheckLine("Remove duplicate services",duplicates){duplicates=it}
                    CheckLine("Stop at repeat threshold",stopRepeats){stopRepeats=it}
                    if(stopRepeats) RememberField("Repeat threshold (%)",threshold,emptyList(),false){threshold=it}
                }
                3 -> Panel {
                    StepHeading(3,"Device & image options")
                    Text("Indexed metadata only. Import snapshots you already have permission to view. This app does not log into discovered devices.",color=Muted,fontSize=14.sp)
                    CheckLine("Enable local snapshot gallery",importImages){importImages=it}
                    if(importImages) {
                        CheckLine("Remove identical images",imageDuplicates){imageDuplicates=it}
                        CheckLine("Flag blank, flat or very dark images",detect){detect=it}
                    }
                    Text("Image flags are estimates. Review before deleting.",color=Muted,fontSize=12.sp)
                }
                4 -> Panel {
                    StepHeading(4,"Live processing")
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Stat("Pages",completed.toString()+"/"+pages,Modifier.weight(1f))
                        Stat("Unique services",results.distinctBy { it.id }.size.toString(),Modifier.weight(1f))
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Stat("Repeat hits",repeatHits.toString(),Modifier.weight(1f))
                        Stat("Records",received.toString(),Modifier.weight(1f))
                    }
                    LinearProgressIndicator(progress={completed.toFloat()/pages},modifier=Modifier.fillMaxWidth(),color=Teal,trackColor=Tray)
                    Text("System logs",fontWeight=FontWeight.Bold)
                    Surface(shape=RoundedCornerShape(12.dp),color=Tray,modifier=Modifier.fillMaxWidth()) {
                        Text(logs.joinToString("\n").ifBlank { "Ready. Press Start." },Modifier.padding(12.dp),color=Ink,fontSize=13.sp)
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Button(enabled=!busy,onClick={start()},modifier=Modifier.weight(1f)){Text("Start")}
                        OutlinedButton(enabled=busy,onClick={job?.cancel();client.cancel()},modifier=Modifier.weight(1f)){Text("Abort")}
                    }
                }
                5 -> {
                    Panel {
                        StepHeading(5,"Indexed results")
                        Text("Records describe Shodan's index, not a guarantee of current reachability.",color=Muted,fontSize=12.sp)
                        if(results.isEmpty()) Text("No results retained.",color=Muted)
                        results.forEach { r ->
                            Surface(shape=RoundedCornerShape(12.dp),color=Tray,modifier=Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(r.ip+" · "+r.transport+"/"+r.port,fontWeight=FontWeight.Bold)
                                    Text(listOf(r.product,r.version,r.time).filter { it.isNotBlank() }.joinToString(" · "),color=Muted,fontSize=12.sp)
                                }
                            }
                        }
                    }
                    if(importImages) Panel {
                        Text("Local snapshot gallery",fontSize=18.sp,fontWeight=FontWeight.Bold)
                        OutlinedButton(onClick={picker.launch("image/*")},modifier=Modifier.fillMaxWidth()){Text("Import images")}
                        if(photoNote.isNotBlank()) Text(photoNote,color=Muted,fontSize=12.sp)
                        photos.forEach { p ->
                            Image(p.bitmap.asImageBitmap(),contentDescription="Imported image",modifier=Modifier.fillMaxWidth().height(150.dp))
                            Text(if(p.flagged) "Flagged — review" else "Image retained",color=if(p.flagged) Danger else Ok)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick={preview=p;zoom=1f}){Text("Preview")}
                                OutlinedButton(onClick={photos=photos.filterNot { it===p }}){Text("Remove")}
                            }
                        }
                        if(photos.any { it.flagged }) OutlinedButton(onClick={photos=photos.filterNot { it.flagged }}) { Text("Remove all flagged") }
                        Text("Removing an image clears it from this session, not your original file.",color=Muted,fontSize=12.sp)
                    }
                }
                6 -> Panel {
                    StepHeading(6,"Final report")
                    Text("Session finished",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Teal)
                    Text("Pages processed: "+completed+"\nRecords received: "+received+"\nUnique services: "+results.distinctBy { it.id }.size+"\nRepeat hits: "+repeatHits+"\nLocal images retained: "+photos.size)
                    Text(logs.lastOrNull().orEmpty(),color=Muted)
                    OutlinedButton(onClick={share(false)},modifier=Modifier.fillMaxWidth()){Text("Share CSV")}
                    OutlinedButton(onClick={share(true)},modifier=Modifier.fillMaxWidth()){Text("Share JSON")}
                    Text("Reports contain metadata only; imported photos are not included.",color=Muted,fontSize=12.sp)
                }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(step>1) OutlinedButton(enabled=!busy,onClick={step--},shape=RoundedCornerShape(14.dp),modifier=Modifier.height(56.dp)){Text("Back")}
            Button(enabled=!busy && when(step){1->count!=null && count!!>0 && authorized && tab=="New search";4->finished;else->true},
                onClick={
                    if(step==1) save()
                    if(step==3) finished=false
                    if(step==6) {step=1;authorized=false;count=null;status="";photos=emptyList();results=emptyList();finished=false;tab="New search"}
                    else step++
                },shape=RoundedCornerShape(16.dp),modifier=Modifier.weight(1f).height(56.dp),
                colors=ButtonDefaults.buttonColors(containerColor=Tangerine,contentColor=Color(0xFF2A1100))) {
                Text(when(step){4->"Review results";5->"Final report";6->"New session";else->"Approve & continue"},fontSize=16.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
    preview?.let { p ->
        AlertDialog(onDismissRequest={preview=null},title={Text("Image preview")},text={
            Column {
                Box(Modifier.fillMaxWidth().height(230.dp).verticalScroll(rememberScrollState())) {
                    Image(p.bitmap.asImageBitmap(),contentDescription="Image preview",modifier=Modifier.fillMaxWidth().height((230*zoom).dp))
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(onClick={zoom=(zoom-.25f).coerceAtLeast(1f)}){Text("−")}
                    OutlinedButton(onClick={zoom=(zoom+.25f).coerceAtMost(3f)}){Text("+")}
                    OutlinedButton(onClick={zoom=1f}){Text("Reset")}
                }
            }
        },confirmButton={TextButton(onClick={preview=null}){Text("Close")}})
    }
}

private fun readSettings(raw:String?):List<SearchSettings> = runCatching {
    val a=JSONArray(raw ?: "[]")
    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> SearchSettings.parse(o).copy(ip="") } }
}.getOrDefault(emptyList())

@Composable private fun Panel(content:@Composable ColumnScope.()->Unit) {
    Surface(shape=RoundedCornerShape(20.dp),color=Color.White,shadowElevation=8.dp,modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
    }
}
@Composable private fun StepHeading(n:Int,label:String) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Surface(shape=RoundedCornerShape(8.dp),color=Tangerine){Text(n.toString(),Modifier.padding(horizontal=9.dp,vertical=4.dp),fontWeight=FontWeight.Bold,color=Color(0xFF2A1100))}
        Text(label,fontSize=18.sp,fontWeight=FontWeight.Bold,color=Ink)
    }
}
@Composable private fun CheckLine(label:String,checked:Boolean,onChange:(Boolean)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(checked,onChange);Text(label,Modifier.weight(1f),fontSize=14.sp) }
}
@Composable private fun RememberField(label:String,value:String,previous:List<String>,busy:Boolean,onChange:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedTextField(value,onValueChange={onChange(it.take(120))},label={Text(label)},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth(),
        colors=OutlinedTextFieldDefaults.colors(focusedBorderColor=Teal,focusedLabelColor=Teal,cursorColor=Teal))
    val matches=previous.filter { it.isNotBlank() && it!=value && it.contains(value,true) }.distinct().take(8)
    if(matches.isNotEmpty()) Box {
        TextButton(enabled=!busy,onClick={open=true}){Text("Previous values ("+matches.size+")")}
        DropdownMenu(expanded=open,onDismissRequest={open=false}){matches.forEach{v->DropdownMenuItem(text={Text(v)},onClick={onChange(v);open=false})}}
    }
}
@Composable private fun CountryPicker(code:String,busy:Boolean,change:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    Box {
        OutlinedButton(enabled=!busy,onClick={search="";open=true},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp)) {
            Text(countryCodes.firstOrNull { it.first==code }?.second ?: "All countries")
        }
        DropdownMenu(expanded=open,onDismissRequest={open=false},modifier=Modifier.heightIn(max=350.dp)) {
            OutlinedTextField(search,{search=it},placeholder={Text("Find country")},singleLine=true,modifier=Modifier.padding(8.dp))
            countryCodes.filter{it.second.contains(search,true)||it.first.equals(search,true)}.forEach{(c,n)->
                DropdownMenuItem(text={Text(n)},onClick={change(c);open=false})
            }
        }
    }
}
@Composable private fun Stat(label:String,value:String,modifier:Modifier) {
    Surface(shape=RoundedCornerShape(12.dp),color=Tray,modifier=modifier) {
        Column(Modifier.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text(value,fontSize=24.sp,color=Teal,fontWeight=FontWeight.Bold)
            Text(label,color=Muted,fontSize=12.sp)
        }
    }
}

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

private data class SearchSettings(val country:String="",val city:String="",val keyword:String="",val filters:Map<String,String> = emptyMap()) {
    fun json():JSONObject = JSONObject().put("country",country).put("city",city).put("keyword",keyword).put("filters",JSONObject(filters))
    companion object {
        fun parse(o:JSONObject):SearchSettings {
            val f=o.optJSONObject("filters") ?: JSONObject()
            return SearchSettings(o.optString("country"),o.optString("city"),o.optString("keyword"),
                f.keys().asSequence().filter { it in filterNames }.associateWith { f.optString(it) })
        }
    }
}
private fun plain(s: String) = s.length <= 120 && s.all { it.isLetterOrDigit() || it in " .,_-/" }
private fun buildFilterQuery(s: SearchSettings): String {
    require(s.country.isEmpty() || s.country in Locale.getISOCountries()) { "Invalid country. Select a country again." }
    require(plain(s.city.trim())) { "City contains unsupported characters. Clear or edit the city field." }
    require(plain(s.keyword.trim())) { "Keyword contains unsupported characters. Check for pasted punctuation or invisible characters." }
    val q = mutableListOf<String>()
    if(s.country.isNotEmpty()) q.add("country:" + s.country)
    if(s.city.isNotBlank()) q.add("city:\"" + s.city.trim() + "\"")
    for((k,v0) in s.filters) {
        val v = v0.trim()
        if(v.isBlank()) continue
        require(k in filterNames && plain(v)) { (filterNames[k] ?: k) + " contains unsupported characters." }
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
private fun parseSearchText(raw:String):SearchSettings {
    val input=raw.trim()
    val q=if(input.startsWith("https://")||input.startsWith("http://")) {
        val uri=Uri.parse(input)
        require(uri.host in listOf("www.shodan.io","shodan.io") && uri.path=="/search") { "Paste a Shodan search URL." }
        uri.getQueryParameter("query") ?: error("URL has no query.")
    } else input
    require(q.length in 1..1500) { "Enter a readable query." }
    val tokens=Regex("""(?:[A-Za-z]+:)?(?:"[^"]*"|[^\s"]+)""").findAll(q).map { it.value }.toList()
    require(tokens.joinToString(" ").replace(Regex("\\s+")," ") == q.trim().replace(Regex("\\s+")," ")) { "Unsupported query syntax." }
    var s=SearchSettings()
    val words=mutableListOf<String>()
    val filters=linkedMapOf<String,String>()
    for(t in tokens) {
        val colon=t.indexOf(':')
        if(colon>0 && !t.startsWith("\"")) {
            val k=t.substring(0,colon).lowercase(Locale.ROOT)
            val v=t.substring(colon+1).removeSurrounding("\"")
            when(k) {
                "country" -> s=s.copy(country=v.uppercase(Locale.ROOT))
                "city" -> s=s.copy(city=v)
                in filterNames -> { require(k !in filters) { "Repeated filters are not supported." };filters[k]=v }
                else -> error("Unsupported filter: "+k)
            }
        } else words.add(t.removeSurrounding("\""))
    }
    require(words.size<=1) { "Use one keyword or quoted phrase." }
    s=s.copy(keyword=words.firstOrNull().orEmpty(),filters=filters)
    buildFilterQuery(s)
    return s
}
private data class NamedPreset(val name:String,val search:SearchSettings,val pages:String) {
    fun json()=JSONObject().put("name",name).put("search",search.json()).put("pages",pages)
}
private data class CountEntry(val query:String,val total:Int,val time:Long) {
    fun json()=JSONObject().put("query",query).put("total",total).put("time",time)
}
private fun readObjects(raw:String?):List<JSONObject> = runCatching {
    val arr=JSONArray(raw ?: "[]");(0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
}.getOrDefault(emptyList())
private fun dateLabel(time:Long):String = if(time<=0) "Not checked yet" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time))
private data class ApiStatus(val slot:Int,val configured:Boolean,val plan:String="",val credits:Int?=null,val error:String="")
private fun estimatedPages(total:Int):Int = ((total.coerceAtLeast(0).toLong()+99L)/100L).toInt()
private fun chosenPages(raw:String,total:Int):Int {
    val maximum=estimatedPages(total)
    return if(maximum==0) 0 else (raw.toIntOrNull() ?: 1).coerceIn(1,maximum)
}
private fun estimatedRecords(total:Int,pages:Int):Int =
    minOf(total.coerceAtLeast(0).toLong(),pages.coerceAtLeast(0).toLong()*100L).toInt()
private fun formatted(n:Int):String = java.text.NumberFormat.getIntegerInstance().format(n)

private class GuidedClient {
    private val keys = listOf(BuildConfig.SHODAN_KEY_1,BuildConfig.SHODAN_KEY_2)
    private val http = OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS).callTimeout(30,TimeUnit.SECONDS).build()
    @Volatile private var active:Call? = null
    fun cancel() { active?.cancel() }
    fun configured(slot:Int)=keys.getOrNull(slot)?.isNotBlank()==true
    @Volatile var lastCountTrace:String = "No count request in this session."
        private set
    fun redactDiagnostic(value:String):String = safeText(value)
    private fun safeText(value:String):String {
        var clean=value
        for(key in keys.filter { it.isNotBlank() }) clean=clean.replace(key,"[REDACTED]")
        return clean
    }
    private fun request(slot:Int,path:String,query:String?=null,trace:MutableList<String>?=null):JSONObject {
        trace?.add("Endpoint: /"+path+" · API "+(slot+1))
        val key=keys.getOrNull(slot).orEmpty()
        require(key.isNotBlank()) { "Selected API account is not configured." }
        val builder=HttpUrl.Builder().scheme("https").host("api.shodan.io").addPathSegments(path).addQueryParameter("key",key)
        if(query!=null) builder.addQueryParameter("query",query)
        val call=http.newCall(Request.Builder().url(builder.build()).build())
        val started=System.nanoTime()
        active=call
        try {
            call.execute().use { r ->
                trace?.add("HTTP status: "+r.code)
                trace?.add("Elapsed: "+((System.nanoTime()-started)/1_000_000L)+" ms")
                if(!r.isSuccessful) {
                    val hint=when(r.code) {
                        400 -> "Query or request rejected"
                        401 -> "API authentication failed"
                        403 -> "Access denied by API"
                        429 -> "Rate limit or quota restriction"
                        in 500..599 -> "Shodan service error"
                        else -> "Unexpected HTTP response"
                    }
                    trace?.add("Explanation: "+hint)
                    error("Shodan HTTP "+r.code+": "+hint+".")
                }
                return JSONObject(r.body?.string().orEmpty())
            }
        } catch(e:java.io.IOException) {
            val hint=when(e) {
                is java.net.UnknownHostException -> "DNS lookup failed"
                is java.net.SocketTimeoutException -> "Connection or response timed out"
                is javax.net.ssl.SSLException -> "TLS certificate or handshake failed"
                is java.net.ConnectException -> "Connection could not be established"
                else -> "Network I/O failed ("+e.javaClass.simpleName+")"
            }
            trace?.add("Network error: "+hint)
            trace?.add("Elapsed: "+((System.nanoTime()-started)/1_000_000L)+" ms")
            error(hint+".")
        }
        finally { active=null }
    }
    fun count(s:SearchSettings,slot:Int):Int {
        val trace=mutableListOf("Count request: "+dateLabel(System.currentTimeMillis()))
        try {
            val query=buildFilterQuery(s)
            trace.add("Query syntax: "+if(query.isBlank()) "empty" else "locally valid")
            require(query.isNotBlank()) { "Select at least one filter or enter a keyword." }
            val data=request(slot,"shodan/host/count",query,trace)
            val n=data.getInt("total").coerceAtLeast(0)
            trace.add("Matching records: "+n)
            return n
        } catch(e:Exception) {
            trace.add("Result: "+safeText(e.message ?: e.javaClass.simpleName).take(300))
            throw e
        } finally { lastCountTrace=safeText(trace.joinToString("\n")) }
    }
    fun diagnostic(s:SearchSettings,slot:Int,previous:Int?,previousTime:Long):String {
        val lines=mutableListOf("EXPOSURE CHECK DIAGNOSTIC","Generated: "+dateLabel(System.currentTimeMillis()),
            "App version: "+BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+")",
            "Android: "+android.os.Build.VERSION.RELEASE+" · SDK "+android.os.Build.VERSION.SDK_INT,
            "Selected account: API "+(slot+1))
        for(i in keys.indices) lines.add("API "+(i+1)+": "+if(configured(i)) "configured" else "not configured")
        lines.add("Previous displayed count: "+(previous?.toString() ?: "none"))
        lines.add("Previous check: "+dateLabel(previousTime))
        val validation=runCatching { buildFilterQuery(s) }
        lines.add("Query length: "+(validation.getOrNull()?.length ?: 0))
        lines.add("Local validation: "+(validation.exceptionOrNull()?.message ?: "Passed"))
        lines.add("City filter: "+if(s.city.isBlank()) "not applied" else "applied")
        lines.add("Selected filter names: "+(listOfNotNull("country".takeIf { s.country.isNotBlank() },"city".takeIf { s.city.isNotBlank() })+s.filters.keys).joinToString(", ").ifBlank { "none" })
        lines.add("Keyword present: "+s.keyword.isNotBlank())
        lines.add("\nPrevious count request:\n"+lastCountTrace)
        val accountInfo=info(slot)
        lines.add("\nSelected API status: "+if(!accountInfo.configured) "not configured" else if(accountInfo.error.isNotBlank()) accountInfo.error else "valid")
        lines.add("Plan: "+accountInfo.plan.ifBlank { "not reported" })
        lines.add("Query credits: "+(accountInfo.credits?.toString() ?: "not reported"))
        runCatching { count(s,slot) }.onSuccess { n ->
            lines.add("\nFresh count: "+n)
            if(n==0) lines.add("Shodan returned zero matching service records; this is distinct from an HTTP or connection failure.")
        }.onFailure { lines.add("\nFresh count failed: "+(it.message ?: it.javaClass.simpleName)) }
        lines.add(lastCountTrace)
        lines.add("\nNo API keys, device addresses or raw response bodies included.")
        return safeText(lines.joinToString("\n"))
    }
    fun info(slot:Int):ApiStatus {
        if(!configured(slot)) return ApiStatus(slot,false)
        return runCatching {
            val o=request(slot,"api-info")
            ApiStatus(slot,true,o.optString("plan"),if(o.has("query_credits")&&!o.isNull("query_credits")) o.optInt("query_credits") else null)
        }.getOrElse { ApiStatus(slot,true,error=it.message ?: "Account check failed.") }
    }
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
    val balanceClient = remember { GuidedClient() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val restored=remember { runCatching { JSONObject(prefs.getString("session","{}") ?: "{}") }.getOrDefault(JSONObject()) }
    var step by remember { mutableIntStateOf(if(restored.has("cityEnabled")) restored.optInt("step",1).coerceIn(1,3) else 1) }
    var tab by remember { mutableStateOf("New search") }
    var settings by remember { mutableStateOf(runCatching { SearchSettings.parse(restored.optJSONObject("search") ?: JSONObject(prefs.getString("last","{}") ?: "{}")).let { if(restored.optBoolean("cityEnabled",false)) it else it.copy(city="") } }.getOrDefault(SearchSettings())) }
    var cityEnabled by remember { mutableStateOf(restored.optBoolean("cityEnabled",false)) }
    var history by remember { mutableStateOf(readSettings(prefs.getString("history","[]"))) }
    var favourites by remember { mutableStateOf(readSettings(prefs.getString("favourites","[]"))) }
    var selected by remember { mutableStateOf(settings.filters.keys.toSet()) }
    var rememberSearch by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var count by remember { mutableStateOf<Int?>(if(restored.has("cityEnabled")&&restored.has("count")&&!restored.isNull("count")) restored.optInt("count") else null) }
    var lastChecked by remember { mutableLongStateOf(if(restored.has("cityEnabled")) restored.optLong("checked",0L) else 0L) }
    var account by remember { mutableIntStateOf(prefs.getInt("account",0).coerceIn(0,1)) }
    var apiStatuses by remember { mutableStateOf(List(2){ApiStatus(it,client.configured(it))}) }
    var creditsLoading by remember { mutableStateOf(true) }
    var creditChecked by remember { mutableLongStateOf(0L) }
    var creditRefresh by remember { mutableIntStateOf(0) }
    var diagnosticOpen by remember { mutableStateOf(false) }
    var diagnosticAll by remember { mutableStateOf(false) }
    var diagnosticRunning by remember { mutableStateOf(false) }
    var diagnosticNetwork by remember { mutableStateOf("") }
    var diagnosticPage by remember { mutableIntStateOf(1) }
    LaunchedEffect(creditRefresh,step) {
        if(step==1) {
            creditsLoading=true
            try {
                apiStatuses=withContext(Dispatchers.IO) { (0..1).map { balanceClient.info(it) } }
                creditChecked=System.currentTimeMillis()
            } finally { creditsLoading=false }
        }
    }
    var extrasOpen by remember { mutableStateOf(false) }
    var editMode by remember { mutableStateOf("") }
    var editText by remember { mutableStateOf("") }
    var editError by remember { mutableStateOf("") }
    var presetName by remember { mutableStateOf("") }
    var namedPresets by remember { mutableStateOf(readObjects(prefs.getString("named","[]")).mapNotNull { o -> o.optJSONObject("search")?.let { NamedPreset(o.optString("name"),SearchSettings.parse(it),o.optString("pages","5")) } }) }
    var counts by remember { mutableStateOf(readObjects(prefs.getString("counts","[]")).map { CountEntry(it.optString("query"),it.optInt("total"),it.optLong("time")) }.filter { it.query.isNotBlank() }) }
    var compareA by remember { mutableIntStateOf(0) }
    var compareB by remember { mutableIntStateOf(1) }
    var compareOpen by remember { mutableStateOf(false) }
    var reportCount by remember { mutableStateOf<Int?>(null) }
    var inventory by remember { mutableStateOf<List<String>>(emptyList()) }
    var inventoryNote by remember { mutableStateOf("") }
    var localPages by remember { mutableStateOf("5") }
    var localLimit by remember { mutableStateOf("100") }
    var localDelay by remember { mutableStateOf("0") }
    var dedupeRows by remember { mutableStateOf(true) }
    var localResults by remember { mutableStateOf<List<String>>(emptyList()) }
    var processedRows by remember { mutableIntStateOf(0) }
    var duplicateRows by remember { mutableIntStateOf(0) }
    var processedPages by remember { mutableIntStateOf(0) }
    var plannedPages by remember { mutableIntStateOf(0) }
    var plannedRows by remember { mutableIntStateOf(0) }
    var inventoryPaste by remember { mutableStateOf("") }
    var inventoryDialog by remember { mutableStateOf(false) }
    var pageInput by remember { mutableStateOf(restored.optString("pages","5")) }
    var importImages by remember { mutableStateOf(restored.optBoolean("importImages",true)) }
    var detect by remember { mutableStateOf(restored.optBoolean("detect",true)) }
    var imageDuplicates by remember { mutableStateOf(restored.optBoolean("imageDuplicates",true)) }
    var job by remember { mutableStateOf<Job?>(null) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    var finished by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf<List<LocalPhoto>>(emptyList()) }
    var photoNote by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<LocalPhoto?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    fun acceptInventory(raw:String) {
        val rows=raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.take(10001).toList()
        require(rows.size<=10000 && rows.all { it.length<=500 }) { "Maximum 10,000 entries of 500 characters each." }
        inventory=rows; localResults=emptyList();finished=false
        inventoryNote=formatted(rows.size)+" local entries loaded."
    }
    val inventoryPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null) {
            busy=true
            scope.launch {
                try {
                    val raw=withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val out=java.io.ByteArrayOutputStream()
                            val buffer=ByteArray(8192)
                            while(true) {
                                val n=stream.read(buffer);if(n<0) break
                                require(out.size()+n<=2*1024*1024) { "Inventory file exceeds 2 MB." }
                                out.write(buffer,0,n)
                            }
                            out.toString("UTF-8")
                        } ?: error("Could not read inventory.")
                    }
                    acceptInventory(raw)
                } catch(e:CancellationException){throw e}
                  catch(e:Exception){inventoryNote=e.message ?: "Could not import inventory."}
                finally {busy=false}
            }
        }
    }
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
    fun invalidate(new:SearchSettings) { settings = new; count = null; reportCount=null; lastChecked=0L; pageInput="5"; status = "" }
    fun record(s:SearchSettings,n:Int) {
        lastChecked=System.currentTimeMillis()
        counts=(listOf(CountEntry(buildFilterQuery(s),n,lastChecked))+counts).take(100)
        prefs.edit().putString("counts",JSONArray(counts.map { it.json() }).toString()).apply()
    }
    fun persistPresets() { prefs.edit().putString("named",JSONArray(namedPresets.map { it.json() }).toString()).apply() }
    LaunchedEffect(settings,step,count,pageInput,lastChecked,importImages,detect,imageDuplicates,account,rememberSearch,cityEnabled) {
        val editor=prefs.edit().putInt("account",account)
        if(rememberSearch) editor.putString("session",JSONObject().put("search",settings.json()).put("step",if(count==null) 1 else step.coerceAtMost(3))
            .put("count",count ?: JSONObject.NULL).put("pages",pageInput).put("checked",lastChecked).put("cityEnabled",cityEnabled)
            .put("importImages",importImages).put("detect",detect).put("imageDuplicates",imageDuplicates).toString())
        else editor.remove("session")
        editor.apply()
    }
    fun choose(s:SearchSettings) { cityEnabled=s.city.isNotBlank(); invalidate(s); selected=s.filters.keys; tab="New search" }
    fun save() {
        if(rememberSearch) {
            val preset = settings
            history = (listOf(preset) + history.filterNot { it == preset }).take(50)
            prefs.edit().putString("last",preset.json().toString()).apply()
            persist()
        }
    }
    fun share(json:Boolean) {
        val q=runCatching { buildFilterQuery(settings) }.getOrDefault("")
        val n=reportCount ?: count ?: 0
        val p=estimatedPages(n)
        val chosen=chosenPages(pageInput,n)
        val estimate=estimatedRecords(n,chosen)
        val payload=if(json) JSONObject().put("query",q).put("matchingRecords",n).put("estimatedPages",p)
            .put("selectedEstimatedPages",chosen).put("selectedEstimatedRecords",estimate)
            .put("localImages",photos.size).put("localEntriesExamined",processedRows).put("localDuplicates",duplicateRows)
            .put("localPagesProcessed",processedPages).put("localResults",JSONArray(localResults)).toString(2)
        else "query,matching_records,estimated_pages,selected_estimated_pages,selected_estimated_records,local_images\n\"" + q.replace("\"","\"\"") + "\"," + n + "," + p + "," + chosen + "," + estimate + "," + photos.size
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type="text/plain";putExtra(Intent.EXTRA_TEXT,payload)
        },"Export report"))
    }
    fun start() {
        if(busy) return
        val source=inventory.toList()
        val pageCap=(localPages.toIntOrNull() ?: 0).coerceIn(0,100)
        val rowCap=(localLimit.toIntOrNull() ?: 0).coerceIn(0,10000)
        val pause=(localDelay.toLongOrNull() ?: 0L).coerceIn(0L,5000L)
        val dedupe=dedupeRows
        val batches=source.take(pageCap*100).chunked(100)
        busy=true;finished=false;reportCount=count;localResults=emptyList()
        processedRows=0;duplicateRows=0;processedPages=0;plannedPages=batches.size;plannedRows=source.take(pageCap*100).size
        logs=listOf("Processing local inventory only. No remote devices contacted.")
        job=scope.launch {
            try {
                val seen=mutableSetOf<String>()
                val retained=mutableListOf<String>()
                for((i,batch) in batches.withIndex()) {
                    ensureActive()
                    for(row in batch) {
                        ensureActive()
                        if(retained.size>=rowCap) break
                        processedRows++
                        val repeat=!seen.add(row)
                        if(repeat) duplicateRows++
                        if(!dedupe || !repeat) retained.add(row)
                    }
                    processedPages=i+1
                    localResults=retained.toList()
                    logs=logs+("Local page "+processedPages+": "+processedRows+" examined, "+retained.size+" retained.")
                    if(retained.size>=rowCap) break
                    if(i<batches.lastIndex && pause>0L) delay(pause) else yield()
                }
                if(importImages && imageDuplicates) photos=photos.distinctBy { it.hash }
                logs=logs+("Finished: "+localResults.size+" local entries, "+photos.size+" imported images.")
                finished=true
            } catch(e:CancellationException){logs=logs+"Stopped by user.";throw e}
              catch(e:Exception){logs=logs+"Local processing failed."}
            finally {busy=false}
        }
    }
    val titles = listOf("Search builder","Search configuration","Device & image options","Live processing","Results & gallery","Final report")
    val localConfigValid=inventory.isEmpty() || ((localPages.toIntOrNull() ?: 0) in 1..100 &&
        (localLimit.toIntOrNull() ?: 0) in 1..10000 && (localDelay.toIntOrNull() ?: -1) in 0..5000)
    val available = estimatedPages(count ?: 0)
    val selectedPages=chosenPages(pageInput,count ?: 0)
    val recordEstimate=estimatedRecords(count ?: 0,selectedPages)
    val pageEntryValid=if(available==0) true else pageInput.toIntOrNull()?.let { it in 1..available } == true
    val validation=runCatching { buildFilterQuery(settings) }
    val filtersPreview = validation.getOrNull()
    val query = filtersPreview?.takeIf { it.isNotBlank() }
    fun stageDiagnostic(page:Int,all:Boolean):String {
        val out=mutableListOf("EXPOSURE CHECK DIAGNOSTIC",
            "Generated: "+dateLabel(System.currentTimeMillis()),
            "App: "+BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+")",
            "Android: "+android.os.Build.VERSION.RELEASE+" · SDK "+android.os.Build.VERSION.SDK_INT,
            "Current screen: "+step+" / 6 · "+titles[step-1],
            "Working: "+busy,
            "Report scope: "+if(all) "Entire session" else "Stage "+page)
        val sections=if(all) (1..6).toList() else listOf(page)
        for(n in sections) {
            out.add("\nSTAGE "+n+" — "+titles[n-1])
            when(n) {
                1 -> {
                    out.add("Selected account: API "+(account+1))
                    apiStatuses.forEach { a ->
                        out.add("API "+(a.slot+1)+": "+if(!a.configured) "not configured" else if(creditsLoading) "checking" else if(a.error.isNotBlank()) "check failed" else (a.credits?.toString() ?: "not reported")+" credits")
                    }
                    out.add("Balance checked: "+dateLabel(creditChecked))
                    out.add("Validation: "+(validation.exceptionOrNull()?.message ?: if(query==null) "No query" else "Passed"))
                    out.add("Applied filter names: "+(listOfNotNull("country".takeIf { settings.country.isNotBlank() },"city".takeIf { settings.city.isNotBlank() })+settings.filters.filterValues { it.isNotBlank() }.keys).joinToString(", ").ifBlank { "none" })
                    out.add("City enabled: "+cityEnabled+" · applied: "+settings.city.isNotBlank())
                    out.add("Keyword present: "+settings.keyword.isNotBlank())
                    out.add("Query length: "+(query?.length ?: 0))
                    out.add("Displayed matching records: "+(count?.toString() ?: "not counted"))
                    out.add("Last checked: "+dateLabel(lastChecked))
                    out.add("Status: "+status.ifBlank { "No current status" })
                    out.add("Last count request:\n"+client.lastCountTrace)
                    if(diagnosticNetwork.isNotBlank()) out.add("\nExplicit fresh API check:\n"+diagnosticNetwork)
                }
                2 -> {
                    out.add("Shodan matching records: "+(count?.toString() ?: "not counted"))
                    out.add("Estimated available pages: "+available)
                    out.add("Selected estimated pages: "+selectedPages)
                    out.add("Estimated records: "+recordEstimate)
                    out.add("Page estimate valid: "+pageEntryValid)
                    out.add("Local inventory entries: "+inventory.size)
                    out.add("Local available pages: "+estimatedPages(inventory.size))
                    out.add("Local page limit: "+(localPages.toIntOrNull()?.toString() ?: "invalid"))
                    out.add("Local result limit: "+(localLimit.toIntOrNull()?.toString() ?: "invalid"))
                    out.add("Local delay (ms): "+(localDelay.toIntOrNull()?.toString() ?: "invalid"))
                    out.add("Remove exact duplicate entries: "+dedupeRows)
                    out.add("Local configuration valid: "+localConfigValid)
                    out.add("Inventory status: "+inventoryNote.ifBlank { "No inventory imported" })
                    out.add("Shodan pages are estimates; only imported records are processed.")
                }
                3 -> {
                    out.add("Local gallery enabled: "+importImages)
                    out.add("Exact image deduplication: "+imageDuplicates)
                    out.add("Blank / flat / dark detection: "+detect)
                    out.add("Imported images retained: "+photos.size)
                    out.add("Flagged images: "+photos.count { it.flagged })
                    out.add("Identical image copies retained: "+(photos.size-photos.distinctBy { it.hash }.size))
                    out.add("Image import status: "+photoNote.ifBlank { "No images imported" })
                    out.add("No remote authentication or snapshot requests.")
                }
                4 -> {
                    out.add("Processing state: "+if(busy) "Working" else if(finished) "Completed" else if(logs.lastOrNull()=="Stopped by user.") "Aborted" else if(logs.lastOrNull()=="Local processing failed.") "Failed" else "Not completed")
                    out.add("Local planned pages: "+plannedPages+" · processed: "+processedPages)
                    out.add("Local planned rows: "+plannedRows+" · examined: "+processedRows)
                    out.add("Retained entries: "+localResults.size)
                    out.add("Duplicate entries: "+duplicateRows)
                    out.add("Recent processing log:\n"+logs.takeLast(100).joinToString("\n").ifBlank { "No processing started" })
                }
                5 -> {
                    out.add("Aggregate Shodan count: "+((reportCount ?: count)?.toString() ?: "not counted"))
                    out.add("Local records retained: "+localResults.size)
                    out.add("Records examined: "+processedRows)
                    out.add("Duplicate entries: "+duplicateRows)
                    out.add("Images retained: "+photos.size)
                    out.add("Images flagged: "+photos.count { it.flagged })
                    out.add("Gallery enabled: "+importImages)
                    out.add("Results display limit: first 100 local records; full local list in JSON.")
                }
                6 -> {
                    out.add("Session completed: "+finished)
                    out.add("Aggregate matching records: "+((reportCount ?: count)?.toString() ?: "not counted"))
                    out.add("Estimated pages: "+available+" · selected: "+selectedPages)
                    out.add("Selected estimated records: "+recordEstimate)
                    out.add("Local pages processed: "+processedPages)
                    out.add("Local entries examined: "+processedRows+" · retained: "+localResults.size+" · duplicates: "+duplicateRows)
                    out.add("Local images retained: "+photos.size)
                    out.add("CSV: aggregate summary. JSON: summary and imported local results.")
                    out.add("Last processing status: "+logs.lastOrNull().orEmpty().ifBlank { "No processing started" })
                }
            }
        }
        out.add("\nNo API keys, raw queries, inventory entries, image contents or raw API response bodies included.")
        return client.redactDiagnostic(out.joinToString("\n"))
    }
    val scroll = rememberScrollState()
    LaunchedEffect(step) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize().background(Bg).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Surface(shape=RoundedCornerShape(22.dp),color=Teal,shadowElevation=10.dp,modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Exposure Check",color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Bold)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Step " + step + " of 6  ·  " + titles[step-1],color=Color(0xFFCFEFF1),fontSize=14.sp,modifier=Modifier.weight(1f))
                    TextButton(onClick={
                        diagnosticPage=step;diagnosticAll=false;diagnosticNetwork="";diagnosticOpen=true
                    },contentPadding=PaddingValues(horizontal=6.dp,vertical=0.dp),modifier=Modifier.height(36.dp)){
                        Text("Diagnostics",color=Color.White,fontWeight=FontWeight.Bold,fontSize=12.sp)
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    (1..6).forEach { n -> Box(Modifier.weight(1f).height(4.dp).background(
                        if(n<=step) Tangerine else Color.White.copy(alpha=.3f),RoundedCornerShape(4.dp))) }
                }
            }
        }
        if(step==1) Surface(shape=RoundedCornerShape(14.dp),color=Color.White,shadowElevation=4.dp,modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal=10.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    apiStatuses.forEach { a ->
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected=account==a.slot,enabled=a.configured&&!busy,onClick={account=a.slot},
                                    modifier=Modifier.size(32.dp))
                                Text("API "+(a.slot+1),fontWeight=FontWeight.Bold,fontSize=13.sp)
                            }
                            Text(if(!a.configured) "Not configured" else if(creditsLoading) "Checking…" else if(a.error.isNotBlank()) "Check failed" else if(a.credits==null) "Not reported" else formatted(a.credits)+" credits",
                                color=if(a.error.isNotBlank()||a.credits==0) Danger else Teal,fontWeight=FontWeight.Bold,fontSize=13.sp)
                        }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(if(creditsLoading) "Refreshing balances" else if(creditChecked>0L) "Balances checked" else "Balances unavailable",color=Muted,fontSize=11.sp,modifier=Modifier.weight(1f))
                    TextButton(enabled=!creditsLoading,onClick={creditRefresh++},contentPadding=PaddingValues(horizontal=6.dp,vertical=0.dp),modifier=Modifier.height(32.dp)){Text("Refresh",fontSize=12.sp)}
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
                                Text(listOf(s.country,s.city,s.keyword,s.filters.entries.joinToString(" · ") { (k,v) -> (filterNames[k] ?: k) + ": " + v }).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Search preset" },color=Ink)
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
                            OutlinedButton(enabled=!busy,onClick={extrasOpen=!extrasOpen},modifier=Modifier.fillMaxWidth()){Text("Search tools")}
                            if(extrasOpen) {
                                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    OutlinedButton(enabled=!busy,onClick={editMode="Import URL";editText="";editError=""},modifier=Modifier.weight(1f)){Text("Import URL")}
                                    OutlinedButton(enabled=!busy,onClick={editMode="Edit query";editText=runCatching{buildFilterQuery(settings)}.getOrDefault("");editError=""},modifier=Modifier.weight(1f)){Text("Edit query")}
                                }
                                OutlinedButton(enabled=!busy&&query!=null,onClick={editMode="Save named preset";presetName="";editError=""},modifier=Modifier.fillMaxWidth()){Text("Save named preset")}
                                if(namedPresets.isNotEmpty()) {
                                    Text("Named presets",fontWeight=FontWeight.Bold)
                                    namedPresets.forEach { n ->
                                        Text(n.name,fontWeight=FontWeight.Medium)
                                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                            OutlinedButton(enabled=!busy,onClick={choose(n.search);pageInput=n.pages}){Text("Load")}
                                            OutlinedButton(enabled=!busy,onClick={namedPresets=namedPresets-n;persistPresets()}){Text("Delete")}
                                        }
                                    }
                                }
                                OutlinedButton(enabled=!busy,onClick={compareOpen=!compareOpen},modifier=Modifier.fillMaxWidth()){Text("Count history & comparison")}
                                if(compareOpen) {
                                    if(counts.isEmpty()) Text("No saved counts yet.",color=Muted)
                                    counts.take(12).forEachIndexed { i,e ->
                                        Text(formatted(e.total)+" · "+dateLabel(e.time),fontWeight=FontWeight.Bold,fontSize=13.sp)
                                        Text(e.query,color=Muted,fontSize=12.sp)
                                        Row {
                                            FilterChip(selected=compareA==i,onClick={compareA=i},label={Text("A")})
                                            Spacer(Modifier.width(6.dp))
                                            FilterChip(selected=compareB==i,onClick={compareB=i},label={Text("B")})
                                        }
                                    }
                                    val aa=counts.getOrNull(compareA);val bb=counts.getOrNull(compareB)
                                    if(aa!=null&&bb!=null&&compareA!=compareB) Text("A: "+formatted(aa.total)+" · B: "+formatted(bb.total)+" · Difference: "+formatted(bb.total-aa.total),color=Teal,fontWeight=FontWeight.Bold)
                                }
                            }
                            CountryPicker(settings.country,busy) { cityEnabled=false; invalidate(settings.copy(country=it,city="")) }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(checked=cityEnabled,onCheckedChange={ enabled -> cityEnabled=enabled; if(!enabled) invalidate(settings.copy(city="")) },enabled=!busy)
                                Text("Include city filter",fontSize=14.sp)
                            }
                            if(cityEnabled) RememberField("City (optional)",settings.city,history.map { it.city },busy) { invalidate(settings.copy(city=it)) }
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
                                Text(url ?: filtersPreview?.let { if(it.isBlank()) "No optional filters selected." else it } ?: (validation.exceptionOrNull()?.message ?: "Check the filter values."),Modifier.padding(12.dp),fontSize=12.sp,color=if(validation.isFailure) Danger else Ink)
                            }
                            if(url==null && validation.isSuccess) Text("Select a filter or enter a keyword to generate the URL.",color=Muted,fontSize=12.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled=url!=null&&!busy,onClick={url?.let { clipboard.setText(AnnotatedString(it)) }},modifier=Modifier.weight(1f)) { Text("Copy URL") }
                                OutlinedButton(enabled=!busy,onClick={invalidate(SearchSettings());selected=emptySet();cityEnabled=false},modifier=Modifier.weight(1f)) { Text("Reset") }
                            }
                            OutlinedButton(enabled=query!=null&&!busy,onClick={
                                val s=settings; busy=true;count=null;status="Checking syntax and count…"
                                scope.launch {
                                    try { val n=withContext(Dispatchers.IO){client.count(s,account)};count=n;record(s,n);reportCount=null;pageInput=chosenPages(pageInput,n).toString();status="Query accepted by Shodan." }
                                    catch(e:Exception){status=e.message ?: "Could not count results."}
                                    finally {busy=false}
                                }
                            },modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp)) { Text(if(busy) "Checking…" else "Validate & count results") }
                            count?.let { Text(it.toString()+" matching records · "+available+" pages · count uses 0 query credits",color=Ok,fontWeight=FontWeight.Bold) }
                            if(lastChecked>0L) Text("Last checked: "+dateLabel(lastChecked),color=Muted,fontSize=12.sp)
                            if(status.isNotBlank()) Text(status,color=Muted,fontSize=13.sp)
                            CheckLine("Remember search configuration",rememberSearch){rememberSearch=it}
                            OutlinedButton(enabled=query!=null&&!busy,onClick={val preset=settings;favourites=(listOf(preset)+favourites.filterNot { it==preset }).take(50);persist()}) { Text("Save favourite") }
                        }
                    }
                }
                2 -> Panel {
                    StepHeading(2,"Search configuration")
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Stat("Matching records",formatted(count ?: 0),Modifier.weight(1f))
                        Stat("Estimated pages",formatted(available),Modifier.weight(1f))
                    }
                    Text("Page estimate calculator",fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text("Select an estimated number of pages (up to 100 records per page).",color=Muted,fontSize=13.sp)
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=selectedPages>1,onClick={pageInput=(selectedPages-1).toString()}){Text("−")}
                        OutlinedTextField(value=pageInput,onValueChange={v->
                            if(v.length<=9 && v.all { it.isDigit() }) pageInput=v
                        },label={Text("Pages")},singleLine=true,enabled=available>0,isError=!pageEntryValid,
                            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number),
                            modifier=Modifier.weight(1f))
                        OutlinedButton(enabled=selectedPages<available,onClick={pageInput=(selectedPages+1).toString()}){Text("+")}
                    }
                    if(!pageEntryValid) Text("Enter a number from 1 to "+formatted(available)+".",color=Danger,fontSize=12.sp)
                    listOf(1,5,10,25,50,100).filter { it<=available }.chunked(3).forEach { group ->
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            group.forEach { p ->
                                FilterChip(selected=pageEntryValid && selectedPages==p,onClick={pageInput=p.toString()},label={Text(p.toString())},modifier=Modifier.weight(1f),
                                    colors=FilterChipDefaults.filterChipColors(selectedContainerColor=Teal,selectedLabelColor=Color.White))
                            }
                            repeat(3-group.size){Spacer(Modifier.weight(1f))}
                        }
                    }
                    OutlinedButton(enabled=available>0,onClick={pageInput=available.toString()},modifier=Modifier.fillMaxWidth()){Text("All estimated pages")}
                    Surface(shape=RoundedCornerShape(12.dp),color=Tray,modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text("Estimated matching records",color=Muted,fontSize=14.sp)
                            Text(if(pageEntryValid) formatted(recordEstimate) else "—",color=Teal,fontWeight=FontWeight.Bold,fontSize=30.sp)
                            Text("Of "+formatted(count ?: 0)+" total records",color=Muted,fontSize=12.sp)
                            LinearProgressIndicator(progress={if((count ?: 0)>0 && pageEntryValid) recordEstimate.toFloat()/(count ?: 1) else 0f},
                                modifier=Modifier.fillMaxWidth(),color=Tangerine,trackColor=Color.White)
                        }
                    }
                    Text("Query credits for aggregate counts: 0",color=Ok,fontWeight=FontWeight.Bold)
                    Text("Shodan totals are planning estimates only.",color=Muted,fontSize=13.sp)
                    HorizontalDivider(color=Tray)
                    Text("Local inventory processing",fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text("Import an existing authorized inventory. One entry per line. Processing stays on this phone.",color=Muted,fontSize=13.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=!busy,onClick={inventoryPicker.launch("text/plain")},modifier=Modifier.weight(1f)){Text("Import list")}
                        OutlinedButton(enabled=!busy,onClick={inventoryDialog=true;inventoryPaste=""},modifier=Modifier.weight(1f)){Text("Paste list")}
                    }
                    Text(inventoryNote.ifBlank { "No local inventory imported." },color=Muted,fontSize=13.sp)
                    if(inventory.isNotEmpty()) {
                        Text(formatted(inventory.size)+" entries · "+estimatedPages(inventory.size)+" local pages",color=Teal,fontWeight=FontWeight.Bold)
                        OutlinedButton(onClick={inventory=emptyList();localResults=emptyList();inventoryNote="Inventory cleared.";finished=false}){Text("Clear list")}
                        RememberField("Local page limit (1–100)",localPages,emptyList(),false){localPages=it.filter { ch->ch.isDigit() }.take(3)}
                        RememberField("Local result limit (1–10,000)",localLimit,emptyList(),false){localLimit=it.filter { ch->ch.isDigit() }.take(5)}
                        RememberField("Delay between local pages (0–5000 ms)",localDelay,emptyList(),false){localDelay=it.filter { ch->ch.isDigit() }.take(4)}
                        CheckLine("Remove duplicate local entries",dedupeRows){dedupeRows=it}
                        if(!localConfigValid) Text("Enter valid local limits before continuing.",color=Danger,fontSize=12.sp)
                    }
                }
                3 -> Panel {
                    StepHeading(3,"Device & image options")
                    Text("Import images you already have permission to view.",color=Muted,fontSize=14.sp)
                    CheckLine("Enable local snapshot gallery",importImages){importImages=it}
                    if(importImages) {
                        CheckLine("Remove identical images",imageDuplicates){imageDuplicates=it}
                        CheckLine("Flag blank, flat or very dark images",detect){detect=it}
                        OutlinedButton(onClick={picker.launch("image/*")},modifier=Modifier.fillMaxWidth()){Text("Import local images")}
                        Text(formatted(photos.size)+" images loaded",color=Muted,fontSize=13.sp)
                        if(photoNote.isNotBlank()) Text(photoNote,color=Muted,fontSize=12.sp)
                    }
                    Text("Image flags are estimates. Review before deleting.",color=Muted,fontSize=12.sp)
                }
                4 -> Panel {
                    StepHeading(4,"Live processing")
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Stat("Local entries read",formatted(processedRows),Modifier.weight(1f))
                        Stat("Local pages",processedPages.toString()+"/"+plannedPages,Modifier.weight(1f))
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Stat("Retained",formatted(localResults.size),Modifier.weight(1f))
                        Stat("Duplicates",formatted(duplicateRows),Modifier.weight(1f))
                    }
                    LinearProgressIndicator(progress={if(finished) 1f else if(plannedRows>0) processedRows.toFloat()/plannedRows else 0f},modifier=Modifier.fillMaxWidth(),color=Teal,trackColor=Tray)
                    Text("Local inventory and imported images only. Shodan count is shown separately in the report.",color=Muted,fontSize=12.sp)
                    Text("System logs",fontWeight=FontWeight.Bold)
                    Surface(shape=RoundedCornerShape(12.dp),color=Tray,modifier=Modifier.fillMaxWidth()) {
                        Text(logs.joinToString("\n").ifBlank { "Ready. Press Start." },Modifier.padding(12.dp),color=Ink,fontSize=13.sp)
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Button(enabled=!busy&&localConfigValid,onClick={start()},modifier=Modifier.weight(1f)){Text("Start")}
                        OutlinedButton(enabled=busy,onClick={job?.cancel();client.cancel()},modifier=Modifier.weight(1f)){Text("Abort")}
                    }
                }
                5 -> {
                    Panel {
                        StepHeading(5,"Search results")
                        Text("Matching service records: "+(reportCount ?: count ?: 0),fontSize=20.sp,fontWeight=FontWeight.Bold,color=Teal)
                        Text("Estimated pages: "+available,color=Muted)
                        Text("Selected estimate: "+formatted(selectedPages)+" pages · "+formatted(recordEstimate)+" records",color=Teal)
                        Text("Shodan totals are aggregate counts. Local inventory results are shown below.",color=Muted,fontSize=12.sp)
                        HorizontalDivider(color=Tray)
                        Text("Local inventory results: "+formatted(localResults.size),fontWeight=FontWeight.Bold)
                        localResults.take(100).forEach { Text(it,color=Ink,fontSize=13.sp) }
                        if(localResults.size>100) Text("Showing first 100. Full local results in JSON export.",color=Muted,fontSize=12.sp)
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
                    Text("Matching records: "+(reportCount ?: count ?: 0)+"\nEstimated pages: "+available+"\nSelected estimated pages: "+selectedPages+"\nSelected estimated records: "+recordEstimate+"\nLocal images retained: "+photos.size)
                    Text(logs.lastOrNull().orEmpty(),color=Muted)
                    OutlinedButton(onClick={share(false)},modifier=Modifier.fillMaxWidth()){Text("Share CSV")}
                    OutlinedButton(onClick={share(true)},modifier=Modifier.fillMaxWidth()){Text("Share JSON")}
                    Text("Local entries examined: "+processedRows+" · retained: "+localResults.size+" · duplicates: "+duplicateRows+" · pages: "+processedPages,color=Teal)
                    Text("JSON includes local inventory results. CSV contains the aggregate summary. Imported photos are not included.",color=Muted,fontSize=12.sp)
                }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(step>1) OutlinedButton(enabled=!busy,onClick={step--},shape=RoundedCornerShape(14.dp),modifier=Modifier.height(56.dp)){Text("Back")}
            Button(enabled=!busy && when(step){1->count!=null && tab=="New search";2->pageEntryValid&&localConfigValid;4->finished;else->true},
                onClick={
                    if(step==1) save()
                    if(step==3) finished=false
                    if(step==6) {step=1;count=null;reportCount=null;lastChecked=0L;pageInput="5";status="";photos=emptyList();inventory=emptyList();localResults=emptyList();inventoryNote="";processedRows=0;duplicateRows=0;processedPages=0;plannedPages=0;plannedRows=0;finished=false;tab="New search"}
                    else step++
                },shape=RoundedCornerShape(16.dp),modifier=Modifier.weight(1f).height(56.dp),
                colors=ButtonDefaults.buttonColors(containerColor=Tangerine,contentColor=Color(0xFF2A1100))) {
                Text(when(step){4->"Review results";5->"Final report";6->"New session";else->"Approve & continue"},fontSize=16.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
    if(inventoryDialog) AlertDialog(onDismissRequest={inventoryDialog=false},title={Text("Paste authorized inventory")},text={
        OutlinedTextField(inventoryPaste,{inventoryPaste=it.take(500000)},label={Text("One local record per line")},minLines=5,maxLines=10)
    },confirmButton={TextButton(onClick={
        runCatching { acceptInventory(inventoryPaste) }.onFailure { inventoryNote=it.message ?: "Invalid inventory." }
        inventoryDialog=false
    }){Text("Import")}},dismissButton={TextButton(onClick={inventoryDialog=false}){Text("Cancel")}})
    if(diagnosticOpen) {
        val currentReport=stageDiagnostic(diagnosticPage,diagnosticAll)
        AlertDialog(onDismissRequest={diagnosticOpen=false},title={Text(if(diagnosticAll) "Session diagnostics" else "Stage "+diagnosticPage+" diagnostics")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Live state. Copy the current report to share. Sensitive values are excluded.",fontSize=12.sp,color=Muted)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected=!diagnosticAll,onClick={diagnosticAll=false},label={Text("This page")})
                    FilterChip(selected=diagnosticAll,onClick={diagnosticAll=true},label={Text("All pages")})
                }
                if(diagnosticPage==1 || diagnosticAll) OutlinedButton(enabled=!busy&&!diagnosticRunning,onClick={
                    val s=settings;val slot=account;val oldCount=count;val oldTime=lastChecked
                    diagnosticRunning=true;busy=true
                    scope.launch {
                        try { diagnosticNetwork=withContext(Dispatchers.IO){client.diagnostic(s,slot,oldCount,oldTime)} }
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){diagnosticNetwork="Fresh API check could not complete."}
                        finally {diagnosticRunning=false;busy=false}
                    }
                },modifier=Modifier.fillMaxWidth()){Text(if(diagnosticRunning) "Checking API…" else "Test selected API")}
                Column(Modifier.heightIn(max=340.dp).verticalScroll(rememberScrollState())) {
                    Text(currentReport,fontSize=12.sp)
                }
            }
        },confirmButton={TextButton(onClick={clipboard.setText(AnnotatedString(currentReport))}){Text("Copy report")}},
            dismissButton={TextButton(onClick={diagnosticOpen=false}){Text("Close")}})
    }
    if(editMode.isNotBlank()) AlertDialog(onDismissRequest={editMode=""},title={Text(editMode)},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(editMode=="Save named preset") OutlinedTextField(presetName,{presetName=it.take(80)},label={Text("Preset name")},singleLine=true)
            else OutlinedTextField(editText,{editText=it.take(2000)},label={Text(if(editMode=="Import URL") "Shodan search URL" else "Readable query")},minLines=3,maxLines=6)
            if(editError.isNotBlank()) Text(editError,color=Danger,fontSize=12.sp)
        }
    },confirmButton={TextButton(onClick={
        runCatching {
            if(editMode=="Save named preset") {
                require(presetName.trim().isNotEmpty()) { "Enter a name." }
                val name=presetName.trim()
                namedPresets=(listOf(NamedPreset(name,settings,pageInput))+namedPresets.filterNot { it.name.equals(name,true) }).take(50)
                persistPresets()
            } else choose(parseSearchText(editText))
            editMode=""
        }.onFailure { editError=it.message ?: "Could not apply input." }
    }){Text("Apply")}},dismissButton={TextButton(onClick={editMode=""}){Text("Cancel")}})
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
    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> SearchSettings.parse(o) } }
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

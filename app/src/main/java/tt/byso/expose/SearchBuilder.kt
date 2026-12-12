package tt.byso.expose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import tt.byso.expose.ui.*

private val fields = listOf("Port" to "port", "Product" to "product", "Organization" to "org",
    "ISP" to "isp", "Hostname" to "hostname", "OS" to "os", "Protocol" to "transport",
    "Region" to "region", "Before" to "before", "After" to "after", "Version" to "version")
private val cities = listOf("Port of Spain","Arima","San Fernando","Chaguanas","Sangre Grande",
    "Scarborough","Couva","Tunapuna","Marabella","Point Fortin")
private val countries = listOf("" to "All countries", "TT" to "Trinidad and Tobago") +
    Locale.getISOCountries().filter { it != "TT" }.map { it to Locale("",it).getDisplayCountry(Locale.ENGLISH) }
        .sortedBy { it.second }

private fun validIp(s: String): Boolean {
    if (!s.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) return false
    val a = s.split('.').map { it.toInt() }
    return a.all { it in 0..255 } && a[0] in 1..223 && a[0] != 10 && a[0] != 127 &&
        !(a[0] == 169 && a[1] == 254) && !(a[0] == 172 && a[1] in 16..31) &&
        !(a[0] == 192 && a[1] == 168) && !(a[0] == 100 && a[1] in 64..127)
}
private fun plain(s: String) = s.length <= 120 && s.all { it.isLetterOrDigit() || it in " .,_-/" }
private fun quoted(s: String) = "\"" + s.trim() + "\""
private fun buildQuery(ip: String, country: String, city: String, selected: Map<String,String>, desc: String): String {
    require(validIp(ip))
    require(country.isEmpty() || country in Locale.getISOCountries())
    require(plain(city) && plain(desc))
    val q = mutableListOf("net:$ip/32")
    if (country.isNotEmpty()) q.add("country:$country")
    if (city.isNotBlank()) q.add("city:" + quoted(city))
    fields.forEach { (_, k) ->
        val v = selected[k].orEmpty().trim()
        if (v.isNotEmpty()) {
            require(plain(v))
            when(k) {
                "port" -> { require((v.toIntOrNull() ?: 0) in 1..65535); q.add("port:" + v.toInt()) }
                "transport" -> { require(v in listOf("tcp","udp")); q.add("transport:$v") }
                else -> q.add(k + ":" + quoted(v))
            }
        }
    }
    if (desc.isNotBlank()) q.add(quoted(desc))
    return q.joinToString(" ")
}
private fun searchUrl(q: String) = HttpUrl.Builder().scheme("https").host("www.shodan.io")
    .addPathSegment("search").addQueryParameter("query",q).build().toString()

private data class BuilderResult(val message: String, val rows: List<String> = emptyList())
private class BuilderClient {
    private val keys = listOf(BuildConfig.SHODAN_KEY_1,BuildConfig.SHODAN_KEY_2).filter { it.isNotBlank() }
    private val http = OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS).build()
    fun detect() = ShodanClient(keys).myIp()?.takeIf(::validIp)
    fun search(ip: String, country: String, city: String, selected: Map<String,String>, desc: String): BuilderResult {
        if (detect() != ip || !validIp(ip)) return BuilderResult("Public IP could not be confirmed. Detect again.")
        val q = runCatching { buildQuery(ip,country,city,selected,desc) }.getOrNull()
            ?: return BuilderResult("Check filter values.")
        var error = "No API key or network connection."
        for (key in keys) {
            val url = HttpUrl.Builder().scheme("https").host("api.shodan.io")
                .addPathSegments("shodan/host/search").addQueryParameter("query",q).addQueryParameter("key",key).build()
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (response.isSuccessful) {
                        val a = JSONObject(response.body?.string().orEmpty()).optJSONArray("matches")
                        val rows = mutableListOf<String>()
                        if (a != null) for (i in 0 until a.length()) {
                            val m = a.optJSONObject(i) ?: continue
                            if (m.optString("ip_str") != ip) continue
                            val loc = m.optJSONObject("location")
                            rows.add(listOf(ip, m.optString("transport") + "/" + m.optInt("port"),
                                m.optString("product"),m.optString("version"),m.optString("org"),m.optString("isp"),
                                loc?.optString("city").orEmpty(),loc?.optString("country_name").orEmpty(),
                                m.optString("timestamp")).filter { it.isNotBlank() }.joinToString("\n"))
                        }
                        return BuilderResult(if (rows.isEmpty()) "No indexed matches. This does not confirm security."
                            else rows.size.toString() + " matching service(s) recorded by Shodan.",rows)
                    }
                    error = when(response.code) {
                        401,403 -> "Key or plan rejected. Filtered search may require a paid Shodan plan."
                        429 -> "Shodan rate or credit limit reached."
                        else -> "Shodan HTTP " + response.code + ". Check filters."
                    }
                    if (response.code !in listOf(401,403,429)) return BuilderResult(error)
                }
            } catch (_: Exception) { error = "Could not complete the Shodan request." }
        }
        return BuilderResult(error)
    }
}

@Composable
fun SearchBuilderCard() {
    var country by rememberSaveable { mutableStateOf("TT") }
    var city by rememberSaveable { mutableStateOf("") }
    var desc by rememberSaveable { mutableStateOf("") }
    var ip by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    val values = remember { mutableStateMapOf<String,String>() }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BuilderResult?>(null) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val client = remember { BuilderClient() }
    val clipboard = LocalClipboardManager.current
    val active = selected.associateWith { values[it].orEmpty() }
    val query = runCatching { buildQuery(ip,country,city,active,desc) }.getOrNull()
    val url = query?.let(::searchUrl)
    val fc = OutlinedTextFieldDefaults.colors(focusedBorderColor = Teal,focusedLabelColor = Teal,cursorColor = Teal)
    fun changed() { result = null; note = "" }
    androidx.compose.material3.Surface(shape = RoundedCornerShape(20.dp),color = tt.byso.expose.ui.Surface,
        shadowElevation = 8.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Shodan search builder",color = Ink,fontSize = 20.sp,fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your public IP",color = Muted,fontSize = 12.sp)
                    Text(ip.ifBlank { "Not detected" },color = Ink,fontWeight = FontWeight.Bold)
                }
                OutlinedButton(enabled = !busy,onClick = {
                    busy = true; changed()
                    scope.launch {
                        ip = withContext(Dispatchers.IO) { client.detect() }.orEmpty()
                        if (ip.isBlank()) note = "Could not detect public IPv4."
                        busy = false
                    }
                },border = BorderStroke(1.dp,Teal),shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal)) { Text("Detect my IP") }
            }
            BuilderMenu("Country",countries,country,!busy) { country = it; city = ""; changed() }
            if (country == "TT") BuilderMenu("City preset",listOf("" to "All cities") + cities.map { it to it },
                if (city in cities) city else "",!busy) { city = it; changed() }
            OutlinedTextField(value = city,onValueChange = { city = it.take(120); changed() },
                label = { Text("City (optional)") },enabled = !busy,singleLine = true,colors = fc,modifier = Modifier.fillMaxWidth())
            Text("Tap to add filters",color = Ink,fontWeight = FontWeight.Bold,fontSize = 15.sp)
            fields.chunked(2).forEach { group ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { (label,key) ->
                        FilterChip(selected = key in selected,enabled = !busy,onClick = {
                            selected = if (key in selected) selected - key else selected + key; changed()
                        },label = { Text(label,fontSize = 13.sp) },modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Teal,selectedLabelColor = Color.White))
                    }
                    if (group.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            fields.filter { it.second in selected }.forEach { (label,key) ->
                if (key == "transport") BuilderMenu(label,listOf("" to "Any","tcp" to "TCP","udp" to "UDP"),
                    values[key].orEmpty(),!busy) { values[key] = it; changed() }
                else OutlinedTextField(value = values[key].orEmpty(),onValueChange = { values[key] = it.take(120); changed() },
                    label = { Text(label) },enabled = !busy,singleLine = true,
                    placeholder = { if (key == "before" || key == "after") Text("DD/MM/YYYY") },
                    colors = fc,modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(value = desc,onValueChange = { desc = it.take(120); changed() },
                label = { Text("Search description") },placeholder = { Text("Keyword or phrase") },
                minLines = 2,enabled = !busy,colors = fc,modifier = Modifier.fillMaxWidth())
            Text("Generated URL",color = Ink,fontWeight = FontWeight.Bold,fontSize = 15.sp)
            androidx.compose.material3.Surface(shape = RoundedCornerShape(12.dp),color = Tray,modifier = Modifier.fillMaxWidth()) {
                Text(url ?: if (ip.isBlank()) "Detect your public IP to generate the URL." else "Check filter values.",
                    color = Ink,fontSize = 12.sp,modifier = Modifier.padding(12.dp))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { url?.let { clipboard.setText(AnnotatedString(it)); note = "URL copied." } },
                    enabled = url != null && !busy,modifier = Modifier.weight(1f),border = BorderStroke(1.dp,Teal),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal),shape = RoundedCornerShape(14.dp)) { Text("Copy URL") }
                OutlinedButton(onClick = { country = "TT"; city = ""; desc = ""; selected = emptySet(); values.clear(); changed() },
                    enabled = !busy,modifier = Modifier.weight(1f),border = BorderStroke(1.dp,Teal),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal),shape = RoundedCornerShape(14.dp)) { Text("Reset") }
            }
            Button(onClick = {
                val a = ip; val b = country; val c = city; val d = active.toMap(); val e = desc
                busy = true; changed()
                scope.launch {
                    result = withContext(Dispatchers.IO) { client.search(a,b,c,d,e) }
                    busy = false
                }
            },enabled = url != null && !busy,modifier = Modifier.fillMaxWidth().height(56.dp),shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Tangerine,contentColor = Color(0xFF2A1100))) {
                Text(if (busy) "Working…" else "Approve & search Shodan",fontSize = 16.sp,fontWeight = FontWeight.Bold)
            }
            if (note.isNotBlank()) Text(note,color = Muted,fontSize = 12.sp)
            HorizontalDivider(color = Tray)
            Text("Search results",color = Ink,fontWeight = FontWeight.Bold,fontSize = 16.sp)
            Text(result?.message ?: "Results appear here.",color = Muted,fontSize = 13.sp)
            result?.rows?.forEach { row ->
                androidx.compose.material3.Surface(shape = RoundedCornerShape(12.dp),color = Tray,modifier = Modifier.fillMaxWidth()) {
                    Text(row,color = Ink,fontSize = 13.sp,modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}
@Composable
private fun BuilderMenu(label: String, options: List<Pair<String,String>>, value: String, enabled: Boolean, change: (String)->Unit) {
    var open by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    Column {
        Text(label,color = Ink,fontSize = 13.sp,fontWeight = FontWeight.Bold)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { search = ""; open = true },enabled = enabled,modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),border = BorderStroke(1.dp,Teal),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal)) {
                Text(options.firstOrNull { it.first == value }?.second ?: "Select",modifier = Modifier.weight(1f))
                Text("▾")
            }
            DropdownMenu(expanded = open,onDismissRequest = { open = false },modifier = Modifier.heightIn(max = 360.dp)) {
                if (options.size > 20) OutlinedTextField(value = search,onValueChange = { search = it },
                    singleLine = true,label = { Text("Find country") },modifier = Modifier.padding(8.dp))
                options.filter { it.first.contains(search,true) || it.second.contains(search,true) }.forEach { (key,name) ->
                    DropdownMenuItem(text = { Text(name) },onClick = { change(key); open = false })
                }
            }
        }
    }
}

package tt.byso.expose

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tt.byso.expose.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Screen() }
    }
}

@Composable
fun Screen(vm: MainViewModel = viewModel()) {
    val s by vm.state.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Header()

        TabBar(s.tab, vm::setTab)

        if (s.tab == Tab.HISTORY) {
            HistoryList(s.history, vm::clearHistory)
            return@Column
        }

        if (!vm.hasKey) {
            Card(containerColor = Color(0xFFFFF4E5)) {
                Text(
                    "No Shodan API key is built in. Add SHODAN_KEY_1 (and optionally SHODAN_KEY_2) and rebuild.",
                    color = Ink, fontSize = 14.sp, modifier = Modifier.padding(14.dp)
                )
            }
        }

        SearchBuilderCard()

        // Existing IP check
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StepTitle(1, "Which device")
                OutlinedTextField(
                    value = s.ip,
                    onValueChange = vm::setIp,
                    label = { Text("Public IP address") },
                    placeholder = { Text("e.g. 203.0.113.14") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Teal, focusedLabelColor = Teal, cursorColor = Teal
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                SoftButton(
                    text = if (s.busy) "Working…" else "Detect my IP",
                    filled = false,
                    enabled = !s.busy,
                    onClick = vm::detectMyIp
                )
                Text(
                    "Your camera shares your internet connection's public IP, so this checks what the outside world can see on it.",
                    color = Muted, fontSize = 12.sp
                )
            }
        }

        SoftButton(
            text = if (s.busy) "Checking…" else "Check exposure",
            filled = true,
            enabled = !s.busy,
            onClick = vm::check
        )

        if (s.note.isNotEmpty()) {
            Text(s.note, color = Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }

        when (val o = s.outcome) {
            is LookupOutcome.NotIndexed -> ResultCard(
                title = "No indexed results",
                tint = Tangerine,
                body = "Shodan has no record of this IP. This does not confirm security."
            )
            is LookupOutcome.Error -> ResultCard(
                title = "Couldn't check",
                tint = Danger,
                body = o.message
            )
            is LookupOutcome.Found -> FoundCard(o.result)
            null -> {}
        }

        LiveCheckCard(s, vm)

        Spacer(Modifier.height(8.dp))
        Text(
            "Only check devices and networks you own or are allowed to test.",
            color = Muted, fontSize = 11.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun Header() {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Teal,
        shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(18.dp)) {
            Text("Exposure Check", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("Is your camera open to the internet?", color = Color(0xFFCFEFF1), fontSize = 14.sp)
        }
    }
}

@Composable
private fun LiveCheckCard(s: UiState, vm: MainViewModel) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Live check", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "Checks a port on your own connection right now. Your camera's video port is usually 554.",
                color = Muted, fontSize = 12.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = s.livePort,
                    onValueChange = vm::setLivePort,
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Teal, focusedLabelColor = Teal, cursorColor = Teal
                    ),
                    modifier = Modifier.width(120.dp)
                )
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = vm::liveCheck,
                    enabled = !s.liveBusy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Color.White),
                    modifier = Modifier.height(50.dp).weight(1f)
                ) { Text(if (s.liveBusy) "Checking…" else "Live check", fontWeight = FontWeight.Bold) }
            }
            when (val r = s.liveResult) {
                is LiveProbe.Result.Open -> LivePill("Port ${r.port} is OPEN on ${r.ip}", Danger)
                is LiveProbe.Result.Closed -> LivePill("Port ${r.port} is closed on ${r.ip}", Ok)
                is LiveProbe.Result.Failed -> LivePill(r.message, Muted)
                null -> {}
            }
        }
    }
}

@Composable
private fun LivePill(text: String, tint: Color) {
    Surface(shape = RoundedCornerShape(10.dp), color = tint) {
        Text(
            text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun TabBar(tab: Tab, onTab: (Tab) -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = Tray, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(4.dp)) {
            TabChip("Check", tab == Tab.CHECK, Modifier.weight(1f)) { onTab(Tab.CHECK) }
            TabChip("History", tab == Tab.HISTORY, Modifier.weight(1f)) { onTab(Tab.HISTORY) }
        }
    }
}

@Composable
private fun TabChip(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = if (active) Teal else Color.Transparent,
        shadowElevation = if (active) 4.dp else 0.dp,
        modifier = modifier
            .padding(2.dp)
            .height(40.dp)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = if (active) Color.White else Muted, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

@Composable
private fun HistoryList(entries: List<HistoryEntry>, onClear: () -> Unit) {
    val fmt = remember { SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()) }
    if (entries.isEmpty()) {
        Card {
            Text(
                "No checks yet. Run a check and it'll be saved here.",
                color = Muted, fontSize = 14.sp, modifier = Modifier.padding(16.dp)
            )
        }
        return
    }
    entries.forEach { e ->
        Card {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.ip, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(fmt.format(Date(e.time)), color = Muted, fontSize = 12.sp)
                }
                val (label, tint) = when {
                    e.cameraOpen -> "Possible exposure" to Danger
                    e.notIndexed -> "Not indexed" to Tangerine
                    else -> "${e.serviceCount} open" to Tangerine
                }
                Surface(shape = RoundedCornerShape(8.dp), color = tint) {
                    Text(
                        label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    OutlinedButton(
        onClick = onClear,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Danger),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger),
        modifier = Modifier.fillMaxWidth().height(48.dp)
    ) { Text("Clear history", fontWeight = FontWeight.Bold) }
}

@Composable
private fun FoundCard(r: ExposureResult) {
    val cameraOpen = r.services.any { it.isCameraPort }
    ResultCard(
        title = if (cameraOpen) "Your camera may be exposed" else "This IP is visible",
        tint = if (cameraOpen) Danger else Tangerine,
        body = buildString {
            if (r.org.isNotBlank()) append("Network: ${r.org}\n")
            if (r.city.isNotBlank() || r.country.isNotBlank()) append("Location: ${listOf(r.city, r.country).filter { it.isNotBlank() }.joinToString(", ")}\n")
            append("Open to the public: ${r.services.size} service(s)")
        }
    ) {
        Spacer(Modifier.height(10.dp))
        r.services.forEach { svc ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (svc.isCameraPort) Danger else Tray
                ) {
                    Text(
                        "${svc.transport}/${svc.port}",
                        color = if (svc.isCameraPort) Color.White else TealDeep,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    (if (svc.product.isNotBlank()) svc.product else "service") +
                        if (svc.isCameraPort) "  · camera/video" else "",
                    color = Ink, fontSize = 13.sp
                )
            }
        }
        if (cameraOpen) {
            Spacer(Modifier.height(10.dp))
            Text(
                "A video port is reachable from outside. On your router, turn off port forwarding / UPnP for the camera and change its default password.",
                color = Ink, fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun ResultCard(
    title: String,
    tint: Color,
    body: String,
    extra: @Composable (() -> Unit)? = null
) {
    Card {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = tint, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(body, color = Ink, fontSize = 14.sp)
            extra?.invoke()
        }
    }
}

// ---- Soft 3D building blocks ----

@Composable
private fun Card(containerColor: Color = Surface, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth()
    ) { content() }
}

@Composable
private fun StepTitle(n: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(8.dp), color = Tangerine) {
            Text(
                "$n", color = Color(0xFF2A1100), fontWeight = FontWeight.Bold, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SoftButton(text: String, filled: Boolean, enabled: Boolean, onClick: () -> Unit) {
    if (filled) {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Tangerine, contentColor = Color(0xFF2A1100)),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Teal),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
}

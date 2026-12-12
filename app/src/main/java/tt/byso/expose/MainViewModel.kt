package tt.byso.expose

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tab { CHECK, HISTORY }

data class UiState(
    val tab: Tab = Tab.CHECK,
    val ip: String = "",
    val busy: Boolean = false,
    val outcome: LookupOutcome? = null,
    val note: String = "",
    val history: List<HistoryEntry> = emptyList(),
    val livePort: String = "554",
    val liveBusy: Boolean = false,
    val liveResult: LiveProbe.Result? = null
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val client = ShodanClient(listOf(BuildConfig.SHODAN_KEY_1, BuildConfig.SHODAN_KEY_2))
    private val store = HistoryStore(app)

    private val _state = MutableStateFlow(UiState(history = store.load()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    val hasKey: Boolean =
        BuildConfig.SHODAN_KEY_1.isNotBlank() || BuildConfig.SHODAN_KEY_2.isNotBlank()

    fun setTab(t: Tab) {
        _state.value = _state.value.copy(tab = t)
    }

    fun setIp(v: String) {
        _state.value = _state.value.copy(ip = v)
    }

    fun detectMyIp() {
        _state.value = _state.value.copy(busy = true, note = "Finding your public IP…")
        viewModelScope.launch {
            val ip = withContext(Dispatchers.IO) { client.myIp() }
            _state.value = if (ip != null) {
                _state.value.copy(ip = ip, busy = false, note = "That's the IP your internet connection shows to the world.")
            } else {
                _state.value.copy(busy = false, note = "Couldn't detect your IP. Type it in or try again.")
            }
        }
    }

    fun check() {
        val ip = _state.value.ip.trim()
        if (ip.isEmpty()) {
            _state.value = _state.value.copy(note = "Enter an IP, or tap Detect my IP.")
            return
        }
        _state.value = _state.value.copy(busy = true, outcome = null, note = "Checking Shodan…")
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { client.lookup(ip) }
            if (outcome is LookupOutcome.Found || outcome is LookupOutcome.NotIndexed) {
                val entry = when (outcome) {
                    is LookupOutcome.Found -> HistoryEntry(
                        ip = ip,
                        time = System.currentTimeMillis(),
                        serviceCount = outcome.result.services.size,
                        cameraOpen = outcome.result.services.any { it.isCameraPort },
                        notIndexed = false
                    )
                    else -> HistoryEntry(ip, System.currentTimeMillis(), 0, false, true)
                }
                withContext(Dispatchers.IO) { store.add(entry) }
            }
            _state.value = _state.value.copy(busy = false, outcome = outcome, note = "", history = store.load())
        }
    }

    fun setLivePort(v: String) {
        _state.value = _state.value.copy(livePort = v.filter { it.isDigit() }.take(5))
    }

    /** Live check — always against this connection's own public IP, never a typed one. */
    fun liveCheck() {
        val port = _state.value.livePort.toIntOrNull()
        if (port == null || port !in 1..65535) {
            _state.value = _state.value.copy(liveResult = LiveProbe.Result.Failed("Enter a port between 1 and 65535."))
            return
        }
        _state.value = _state.value.copy(liveBusy = true, liveResult = null)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val ownIp = client.myIp()
                    ?: return@withContext LiveProbe.Result.Failed("Couldn't confirm your public IP, so the check didn't run.")
                LiveProbe.check(ownIp, port)
            }
            _state.value = _state.value.copy(liveBusy = false, liveResult = result)
        }
    }

    fun clearHistory() {
        store.clear()
        _state.value = _state.value.copy(history = emptyList())
    }
}

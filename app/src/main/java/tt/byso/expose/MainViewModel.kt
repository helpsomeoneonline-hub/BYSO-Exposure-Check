package tt.byso.expose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val ip: String = "",
    val busy: Boolean = false,
    val outcome: LookupOutcome? = null,
    val note: String = ""
)

class MainViewModel : ViewModel() {

    private val client = ShodanClient(listOf(BuildConfig.SHODAN_KEY_1, BuildConfig.SHODAN_KEY_2))

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val hasKey: Boolean =
        BuildConfig.SHODAN_KEY_1.isNotBlank() || BuildConfig.SHODAN_KEY_2.isNotBlank()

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
            _state.value = _state.value.copy(busy = false, outcome = outcome, note = "")
        }
    }
}

package io.github.lrq3000.utterlane.onboarding

import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

enum class ModelExplanation { ULTRA_Q8, ULTRA_Q4, REDUX, REDUX_TQ1, ORIGINAL, CURRENT }
data class OnboardingModel(
    val id: String, val name: String, val bytes: Long,
    val explanation: ModelExplanation, val tier: ModelTier? = null
)
enum class TransferPhase { IDLE, DOWNLOADING, IMPORTING, VERIFYING, READY, ERROR }
data class OnboardingTransfer(val phase: TransferPhase = TransferPhase.IDLE, val progress: Int = 0, val error: String? = null,
    val connecting: Boolean = false) {
    val active: Boolean get() = phase == TransferPhase.DOWNLOADING || phase == TransferPhase.IMPORTING || phase == TransferPhase.VERIFYING
}
data class OnboardingPreferences(
    val theme: String = "system", val floating: Boolean = false, val monitor: Boolean = false,
    val folders: Set<String> = emptySet(), val speakers: Boolean = false, val speakerCount: Int = 0,
    val previouslyConfigured: Boolean = false
)
data class OnboardingDeviceState(
    val initialized: Boolean = false,
    val models: List<OnboardingModel> = emptyList(),
    val selectedModelId: String = "",
    val ramBytes: Long = 0,
    val speakerBytes: Long = 0,
    val preferences: OnboardingPreferences = OnboardingPreferences(),
    val permissions: OnboardingPermissions = OnboardingPermissions(),
    val speechTransfer: OnboardingTransfer = OnboardingTransfer(),
    val speakerTransfer: OnboardingTransfer = OnboardingTransfer(),
    /** Speaker quant the card must show as active. */
    val speakerModelId: String = "",
    /** RAM-derived speaker quant, marked in the card as the automatic choice. */
    val speakerAutomaticId: String = "",
    /** Null while the automatic choice applies; a stored id is the user's override. */
    val speakerExplicitId: String? = null,
    val speakerReadiness: Map<String, io.github.lrq3000.utterlane.asr.QuantReadiness> = emptyMap(),
    val showRestrictedSettingsHelp: Boolean = false
)

/** The wizard knows capabilities, not the app's recognizer engines or Settings UI. */
interface OnboardingServices {
    fun observe(scope: CoroutineScope): StateFlow<OnboardingDeviceState>
    suspend fun initialize()
    fun refreshPermissions()
    suspend fun selectModel(id: String)
    suspend fun transfer(speakers: Boolean, folder: Uri? = null)
    suspend fun verify(speakers: Boolean): Boolean
    fun cancelTransfer(speakers: Boolean)
    /** Download (if needed), verify and enable one speaker quantization. */
    suspend fun installSpeaker(id: String): Boolean
    /** Drop the explicit override and return to the RAM-derived choice. */
    suspend fun useAutomaticSpeaker()
    suspend fun setTheme(mode: String)
    suspend fun setSpeakers(enabled: Boolean)
    suspend fun setMonitor(enabled: Boolean)
    suspend fun addFolder(path: String)
    suspend fun removeFolder(path: String)
    suspend fun enableFloating()
    fun voiceSession(scope: CoroutineScope, callbacks: OnboardingVoiceTrial.Callbacks): OnboardingTrialSession
}

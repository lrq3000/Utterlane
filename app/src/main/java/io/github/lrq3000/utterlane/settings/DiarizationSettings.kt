package io.github.lrq3000.utterlane.settings

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lrq3000.utterlane.R
import io.github.lrq3000.utterlane.UtterlaneApp
import io.github.lrq3000.utterlane.asr.DiarizationModel
import io.github.lrq3000.utterlane.asr.SpeakerModelRamp
import io.github.lrq3000.utterlane.util.DeviceMemory
import kotlinx.coroutines.launch

@Composable
fun DiarizationSettings(onPickFolder: ((Uri) -> Unit) -> Unit) {
    val app = UtterlaneApp.instance
    val repository = app.settingsRepository
    val models = app.diarizationModels
    val enabled by repository.diarizationEnabled.collectAsStateWithLifecycle(false)
    val count by repository.speakerCount.collectAsStateWithLifecycle(0)
    val state by models.downloadState.collectAsStateWithLifecycle()
    val selected by models.selected.collectAsStateWithLifecycle()
    // Null means the RAM-derived choice applies; a stored id is the user's override.
    val explicitId by repository.speakerModelId.collectAsStateWithLifecycle(null)
    val ramBytes = DeviceMemory.totalBytes(app)
    val automatic = SpeakerModelRamp.tierForDevice(ramBytes).model
    val revision by models.filesRevision.collectAsStateWithLifecycle()
    val readiness = rememberQuantReadiness(models, DiarizationModel.quants,
        readinessRefreshKey(state, selected.id) + ":" + revision)
    var chooseCount by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun run(action: suspend () -> Unit) {
        app.applicationScope.launch {
            try { error = null; action() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
        }
    }
    SettingsSection(stringResource(R.string.speaker_model_heading)) {
        Text(stringResource(R.string.speaker_quant_help), Modifier.padding(horizontal = 16.dp))
        QuantModelCard(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            title = stringResource(R.string.speaker_quant_title),
            models = DiarizationModel.quants,
            activeId = selected.id,
            readiness = readiness,
            transfer = state,
            tag = "speaker",
            subtitle = stringResource(R.string.quant_model_license, DiarizationModel.LICENSE),
            automaticId = automatic.id,
            automaticReason = SpeakerModelRamp.describe(ramBytes),
            onApply = { model ->
                run {
                    if (!app.recognizerManager.installSpeakerModel(model)) {
                        error = app.getString(R.string.quant_model_apply_failed)
                    }
                }
            },
            onCancel = { models.cancelTransfer() },
            onUseAutomatic = if (explicitId == null) null else ({ run { models.useAutomaticSelection() } }),
            onDelete = { model ->
                run {
                    if (model.id == selected.id) app.recognizerManager.deleteDiarizationModel()
                    else models.deleteVariant(model)
                }
            }
        )
        Text(if (explicitId == null) stringResource(R.string.speaker_quant_automatic)
            else stringResource(R.string.speaker_quant_chosen),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.diarization_model_info_quant, selected.remoteFileName),
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { onPickFolder { uri -> run { models.importFromFolder(uri) } } },
            Modifier.padding(horizontal = 16.dp).testTag("speaker_model_import")) {
            Text(stringResource(R.string.action_load_local))
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
    }
    SettingsSection(stringResource(R.string.diarization_title)) {
        SwitchSettingItem(stringResource(R.string.diarization_enable), stringResource(R.string.diarization_description),
            Icons.Default.RecordVoiceOver, enabled, onCheckedChange = { run { repository.setDiarizationEnabled(it) } })
        ListItem(modifier = Modifier.clickable { chooseCount = true }, headlineContent = { Text(stringResource(R.string.diarization_count)) },
            supportingContent = { Text(if (count == 0) stringResource(R.string.diarization_auto) else count.toString()) },
            trailingContent = { TextButton(onClick = { chooseCount = true }) { Text(stringResource(R.string.history_change)) } })
        Text(stringResource(R.string.diarization_count_help), Modifier.padding(horizontal = 16.dp))
    }
    if (chooseCount) AlertDialog(onDismissRequest = { chooseCount = false }, title = { Text(stringResource(R.string.diarization_count)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { (0..8).forEach { value ->
            TextButton(onClick = { run { repository.setSpeakerCount(value) }; chooseCount = false }) {
                Text((if (value == count) "✓ " else "") + if (value == 0) stringResource(R.string.diarization_auto) else value.toString())
            }
        } } }, confirmButton = { TextButton(onClick = { chooseCount = false }) { Text(stringResource(R.string.action_cancel)) } })
}

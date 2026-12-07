package io.github.lrq3000.utterlane.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lrq3000.utterlane.R
import io.github.lrq3000.utterlane.UtterlaneApp
import io.github.lrq3000.utterlane.asr.CustomModelGroup
import io.github.lrq3000.utterlane.asr.ModelDefinition
import io.github.lrq3000.utterlane.asr.ModelFamilies
import io.github.lrq3000.utterlane.hub.HubFailure
import io.github.lrq3000.utterlane.hub.HubImportPolicy
import io.github.lrq3000.utterlane.hub.HubRejectReason
import io.github.lrq3000.utterlane.hub.HubRepository
import io.github.lrq3000.utterlane.hub.HubSelection
import io.github.lrq3000.utterlane.hub.HubUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Native speech families plus user-added repositories, all rendered by the same
 * quantization card. Kept out of SettingsActivity so the page file stays a layout
 * and the model logic stays testable.
 */
@Composable
internal fun SpeechModelSection() {
    val app = UtterlaneApp.instance
    val manager = app.modelManager
    val selected by manager.selected.collectAsStateWithLifecycle()
    val transfer by manager.downloadState.collectAsStateWithLifecycle()
    val groups by manager.groups.collectAsStateWithLifecycle()
    val revision by manager.filesRevision.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var addOpen by remember { mutableStateOf(false) }

    fun install(model: ModelDefinition) {
        scope.launch {
            try {
                error = null
                if (!app.recognizerManager.installAndSelect(model)) {
                    error = app.getString(R.string.quant_model_apply_failed)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
        }
    }

    fun delete(model: ModelDefinition) {
        scope.launch {
            try {
                error = null
                // The active model goes through the recognizer so a loaded backend is
                // detached first; deleting a file under a running session is refused.
                if (model.id == selected.id) app.recognizerManager.deleteSelectedModel(model.id)
                else manager.deleteVariant(model)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
        }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        ModelFamilies.native.forEach { family ->
            key(family.id) {
                val readiness = rememberQuantReadiness(manager, family.models, readinessRefreshKey(transfer, selected.id) + ":" + revision)
                QuantModelCard(
                    title = family.title,
                    models = family.models,
                    activeId = selected.id,
                    readiness = readiness,
                    transfer = transfer,
                    tag = family.id,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    subtitle = stringResource(R.string.quant_model_license, family.license),
                    onApply = ::install,
                    onCancel = { manager.cancelTransfer() },
                    onDelete = { model -> delete(model) }
                )
            }
        }
        if (groups.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Text(stringResource(R.string.hub_user_section), Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        groups.forEach { group ->
            key(group.id) {
                val readiness = rememberQuantReadiness(manager, group.models, readinessRefreshKey(transfer, selected.id) + ":" + revision)
                QuantModelCard(
                    title = group.title,
                    models = group.models,
                    activeId = selected.id,
                    readiness = readiness,
                    transfer = transfer,
                    tag = group.id,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    subtitle = group.license?.let { stringResource(R.string.quant_model_license, it) }
                        ?: stringResource(R.string.quant_model_license_unknown),
                    badge = stringResource(R.string.quant_model_user_added),
                    onApply = ::install,
                    onCancel = { manager.cancelTransfer() },
                    onDelete = { model -> delete(model) },
                    onRemove = { scope.launch { manager.removeGroup(group) } }
                )
            }
        }
        error?.let {
            Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { addOpen = true }, modifier = Modifier.padding(horizontal = 16.dp)
            .testTag("hub_add_model")) {
            Text(stringResource(R.string.hub_add_action))
        }
    }
    if (addOpen) HubImportDialog(
        onDismiss = { addOpen = false },
        onImport = { group ->
            addOpen = false
            scope.launch {
                try {
                    CustomModelGroup.save(app, group)
                    manager.reloadUserModels()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message }
            }
        }
    )
}

/**
 * "Add model from Hugging Face": resolve a link, preview what would be stored,
 * then persist the catalog. Nothing is downloaded here — the new card's own
 * download action does that, with the same verification as a native model.
 */
@Composable
private fun HubImportDialog(onDismiss: () -> Unit, onImport: (CustomModelGroup) -> Unit) {
    val app = UtterlaneApp.instance
    val existing by app.modelManager.groups.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<HubRepository?>(null) }
    var selection by remember { mutableStateOf<HubSelection?>(null) }
    var failure by remember { mutableStateOf<HubFailure?>(null) }

    fun reset() { preview = null; selection = null; failure = null }
    fun resolve() {
        val repositoryId = HubUrl.repositoryId(input) ?: run { reset(); failure = HubFailure.InvalidUrl(); return }
        if (existing.any { it.repository.equals(repositoryId, ignoreCase = true) }) {
            reset(); failure = HubFailure.Duplicate(repositoryId); return
        }
        scope.launch {
            loading = true
            failure = null; preview = null; selection = null
            try {
                val repository = app.hub.repository(repositoryId)
                val selected = HubImportPolicy.select(repository)
                if (!selected.canImport) failure = HubFailure.Empty(repositoryId)
                else { preview = repository; selection = selected }
            } catch (e: CancellationException) { throw e }
            catch (e: HubFailure) { failure = e }
            catch (e: Exception) { failure = HubFailure.Network(e.message ?: "") }
            finally { loading = false }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hub_add_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.hub_add_body), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; reset() },
                    singleLine = true,
                    label = { Text(stringResource(R.string.hub_add_field)) },
                    placeholder = { Text("https://huggingface.co/owner/repository") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().testTag("hub_url")
                )
                TextButton(enabled = input.isNotBlank() && !loading,
                    onClick = ::resolve, modifier = Modifier.testTag("hub_resolve")) {
                    Text(stringResource(if (loading) R.string.hub_resolving else R.string.hub_resolve))
                }
                failure?.let {
                    Text(hubFailureText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                preview?.let { repository ->
                    val chosen = selection ?: return@let
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(repository.title, style = MaterialTheme.typography.titleMedium)
                    Text(repository.id, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(repository.license?.let { stringResource(R.string.hub_preview_license, it) }
                        ?: stringResource(R.string.hub_preview_license_missing),
                        style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.hub_preview_files, chosen.usable.size,
                        (chosen.totalBytes / 1_000_000).toInt()), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                    chosen.usable.forEach { file ->
                        Text("${CustomModelGroup.slug(file.name)} · ${file.bytes / 1_000_000} MB",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    chosen.rejected.forEach { rejected ->
                        Text(rejectionText(rejected.file.name, rejected.reason),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            val repository = preview
            val chosen = selection
            TextButton(enabled = repository != null && chosen != null,
                onClick = { if (repository != null && chosen != null) onImport(CustomModelGroup.create(repository, chosen)) },
                modifier = Modifier.testTag("hub_add_confirm")) {
                Text(stringResource(R.string.hub_preview_add))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
private fun hubFailureText(failure: HubFailure): String = when (failure) {
    is HubFailure.InvalidUrl -> stringResource(R.string.hub_error_invalid)
    is HubFailure.NotFound -> stringResource(R.string.hub_error_not_found)
    is HubFailure.Gated -> stringResource(R.string.hub_error_gated)
    is HubFailure.RateLimited -> stringResource(R.string.hub_error_rate_limited)
    is HubFailure.Network -> stringResource(R.string.hub_error_network)
    is HubFailure.Http -> stringResource(R.string.hub_error_http, failure.code)
    is HubFailure.Duplicate -> stringResource(R.string.hub_error_duplicate)
    is HubFailure.Empty -> stringResource(R.string.hub_error_empty)
    is HubFailure.Malformed -> stringResource(R.string.hub_error_malformed)
}

@Composable
private fun rejectionText(name: String, reason: HubRejectReason): String =
    when (reason) {
        HubRejectReason.NO_HASH -> stringResource(R.string.hub_reject_no_hash, name)
        HubRejectReason.UNKNOWN_SIZE -> stringResource(R.string.hub_reject_unknown_size, name)
        HubRejectReason.TOO_LARGE -> stringResource(R.string.hub_reject_too_large, name)
        HubRejectReason.TOO_MANY_FILES -> stringResource(R.string.hub_reject_too_many, name)
        HubRejectReason.OVER_TOTAL_BUDGET -> stringResource(R.string.hub_reject_over_budget, name)
    }

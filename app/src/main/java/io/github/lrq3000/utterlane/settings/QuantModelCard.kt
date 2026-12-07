package io.github.lrq3000.utterlane.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lrq3000.utterlane.R
import io.github.lrq3000.utterlane.asr.ModelDefinition
import io.github.lrq3000.utterlane.asr.ModelManager
import io.github.lrq3000.utterlane.asr.QuantReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coarse refresh key for [rememberQuantReadiness]: one change per transfer phase,
 * not one per progress percent. Re-verifying on every tick would keep restarting
 * the digest pass while a download runs.
 */
internal fun readinessRefreshKey(transfer: ModelManager.DownloadState, selectedId: String): String {
    val phase = when (transfer) {
        is ModelManager.DownloadState.Downloading -> "downloading"
        is ModelManager.DownloadState.Copying -> "copying"
        is ModelManager.DownloadState.Extracting -> "verifying"
        is ModelManager.DownloadState.Ready -> "ready"
        is ModelManager.DownloadState.Error -> "error:${transfer.targetId}:${transfer.type}"
        ModelManager.DownloadState.NotStarted -> "idle"
    }
    return "$phase:$selectedId"
}

/**
 * Presence is cheap (exact sizes), verification is not (a full digest), so the
 * first composition shows DOWNLOADED and a background pass upgrades it to READY.
 * A failed digest leaves the entry at DOWNLOADED, never READY, so selecting it
 * re-downloads instead of enabling unverified weights.
 */
@Composable
internal fun rememberQuantReadiness(
    manager: ModelManager,
    models: List<ModelDefinition>,
    refreshKey: Any?,
): Map<String, QuantReadiness> {
    // A handful of stat() calls, not hashing: this only answers "are the bytes here?".
    var readiness by remember(models, refreshKey) {
        mutableStateOf(models.associate { it.id to if (manager.isInstalled(it)) QuantReadiness.DOWNLOADED else QuantReadiness.MISSING })
    }
    LaunchedEffect(models, refreshKey) {
        val verified = withContext(Dispatchers.IO) {
            models.filter { manager.isInstalled(it) }.associate { model ->
                model.id to if (manager.verifyInstalled(model)) QuantReadiness.READY else QuantReadiness.DOWNLOADED
            }
        }
        readiness = readiness + verified
    }
    return readiness
}

/** The quant a user can read: the published file stem, lowercased, not the marketing name. */
internal fun quantLabel(model: ModelDefinition): String =
    model.name.substringAfterLast('·').trim().lowercase().ifBlank { model.id }

private fun sizeLabel(bytes: Long): String = "${bytes / 1_000_000} MB"

/**
 * One reusable model selector: title, a quantization dropdown and one primary
 * action that downloads or enables the selected variant.
 *
 * The card owns no surface and no colors of its own, so the same code renders
 * inside a Settings section and inside an onboarding card, in the light and dark
 * themes, without a second implementation.
 *
 * Selecting a row in the dropdown only chooses a *target*; the primary action
 * performs it. A 100 MB–1.3 GB download must never start from a mis-tap on a
 * menu row, and the action label always states what will happen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuantModelCard(
    title: String,
    models: List<ModelDefinition>,
    activeId: String,
    readiness: Map<String, QuantReadiness>,
    transfer: ModelManager.DownloadState,
    tag: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: String? = null,
    automaticId: String? = null,
    automaticReason: String? = null,
    enabled: Boolean = true,
    onApply: (ModelDefinition) -> Unit,
    onCancel: () -> Unit = {},
    onUseAutomatic: (() -> Unit)? = null,
    onDelete: ((ModelDefinition) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    if (models.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    var chosenId by rememberSaveable(tag) { mutableStateOf(activeId) }
    var previousActive by rememberSaveable(tag) { mutableStateOf(activeId) }
    var pendingDelete by remember { mutableStateOf<ModelDefinition?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    // A successful switch, a removed group or a restored automatic choice must be
    // reflected here. A pending manual selection survives while activeId is stable,
    // which is what makes "pick, then confirm" possible.
    LaunchedEffect(activeId) {
        if (activeId != previousActive) { previousActive = activeId; chosenId = activeId }
    }
    LaunchedEffect(models) {
        if (models.none { it.id == chosenId }) chosenId = activeId
    }
    val chosen = models.firstOrNull { it.id == chosenId }
        ?: models.firstOrNull { it.id == activeId } ?: models.first()
    val chosenReadiness = readiness[chosen.id] ?: QuantReadiness.MISSING
    val active = chosen.id == activeId && chosenReadiness == QuantReadiness.READY
    val busy = transfer is ModelManager.DownloadState.Downloading ||
        transfer is ModelManager.DownloadState.Copying || transfer is ModelManager.DownloadState.Extracting
    val downloadingThis = busy && when (transfer) {
        is ModelManager.DownloadState.Downloading -> transfer.targetId == null || transfer.targetId == chosen.id
        is ModelManager.DownloadState.Copying -> transfer.targetId == null || transfer.targetId == chosen.id
        else -> false
    }
    val failure = (transfer as? ModelManager.DownloadState.Error)?.takeIf { it.targetId == null || it.targetId == chosen.id }
    // The card explains its own recommendation: which variant is automatic, and why.
    val isAutomatic = chosen.id == automaticId

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            badge?.let {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(it, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
        }
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.fillMaxWidth()) {
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("quant_dropdown_$tag")
                    .clickable(enabled = enabled && !busy) { expanded = true },
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.quant_model_quantization), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${quantLabel(chosen)} (${stateLabel(chosenReadiness)}) · ${sizeLabel(chosen.downloadBytes)}",
                            style = MaterialTheme.typography.bodyLarge)
                        if (isAutomatic && automaticReason != null) {
                            Text(stringResource(R.string.quant_model_automatic_reason, automaticReason),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.quant_model_expand), Modifier.size(24.dp))
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                models.forEach { model ->
                    val state = readiness[model.id] ?: QuantReadiness.MISSING
                    DropdownMenuItem(
                        modifier = Modifier.testTag("quant_option_${tag}_${model.id}"),
                        text = { Text("${quantLabel(model)} (${stateLabel(state)})") },
                        leadingIcon = if (model.id == activeId) ({ Icon(Icons.Default.Check, null) }) else null,
                        trailingIcon = { Text(sizeLabel(model.downloadBytes), style = MaterialTheme.typography.labelMedium) },
                        onClick = { chosenId = model.id; expanded = false }
                    )
                }
            }
        }
        if (downloadingThis) {
            val progress = when (transfer) {
                is ModelManager.DownloadState.Downloading -> transfer.progress
                is ModelManager.DownloadState.Copying -> transfer.progress
                else -> 0
            }
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.model_downloading, progress), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        failure?.let {
            Text(when (it.type) {
                ModelManager.ErrorType.ARCHITECTURE -> stringResource(R.string.quant_model_architecture_error, it.details.orEmpty())
                ModelManager.ErrorType.CHECKSUM_MISMATCH -> stringResource(R.string.model_error_checksum)
                ModelManager.ErrorType.NETWORK -> stringResource(R.string.model_error_network)
                ModelManager.ErrorType.STORAGE -> stringResource(R.string.model_error_storage)
                ModelManager.ErrorType.MISSING_FILE -> stringResource(R.string.model_error_missing_file, it.details.orEmpty())
                ModelManager.ErrorType.FOLDER_ACCESS -> stringResource(R.string.model_error_folder_access)
                ModelManager.ErrorType.UNKNOWN -> stringResource(R.string.model_error, it.details.orEmpty())
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(
                onClick = { onApply(chosen) },
                enabled = enabled && !busy && !active,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag("quant_apply_$tag")
            ) {
                Text(when {
                    active -> stringResource(R.string.quant_model_action_in_use)
                    chosenReadiness == QuantReadiness.READY -> stringResource(R.string.quant_model_action_use)
                    chosenReadiness == QuantReadiness.DOWNLOADED -> stringResource(R.string.quant_model_action_verify)
                    else -> stringResource(R.string.quant_model_action_download)
                })
            }
            if (onUseAutomatic != null && automaticId != null && chosen.id != automaticId) {
                TextButton(onClick = onUseAutomatic, enabled = enabled && !busy, modifier = Modifier.testTag("quant_automatic_$tag")) {
                    Text(stringResource(R.string.quant_model_use_automatic))
                }
            }
            if (onDelete != null && chosenReadiness != QuantReadiness.MISSING && !busy) {
                TextButton(onClick = { pendingDelete = chosen }, enabled = enabled,
                    modifier = Modifier.testTag("quant_delete_$tag")) {
                    Text(stringResource(R.string.quant_model_delete_file))
                }
            }
            if (onRemove != null) {
                TextButton(onClick = { confirmRemove = true }, enabled = enabled && !busy,
                    modifier = Modifier.testTag("quant_remove_$tag")) {
                    Text(stringResource(R.string.quant_model_remove))
                }
            }
        }
    }

    pendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.quant_model_delete_title)) },
            text = { Text(stringResource(R.string.quant_model_delete_body, quantLabel(model))) },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null; onDelete?.invoke(model) }) {
                    Text(stringResource(R.string.model_delete_button))
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text(stringResource(R.string.quant_model_remove_title)) },
        text = { Text(stringResource(R.string.quant_model_remove_body, title)) },
        confirmButton = {
            TextButton(onClick = { confirmRemove = false; onRemove?.invoke() }) {
                Text(stringResource(R.string.quant_model_remove))
            }
        },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
private fun stateLabel(readiness: QuantReadiness): String = stringResource(when (readiness) {
    QuantReadiness.READY -> R.string.quant_model_state_ready
    QuantReadiness.DOWNLOADED -> R.string.quant_model_state_downloaded
    QuantReadiness.MISSING -> R.string.quant_model_state_missing
})

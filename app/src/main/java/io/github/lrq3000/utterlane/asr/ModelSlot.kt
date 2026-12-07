package io.github.lrq3000.utterlane.asr

/**
 * Which DataStore preference records an explicit variant choice for a slot.
 * A slot owns one installed variant at a time; the preference is what turns an
 * automatic (RAM-derived) choice into a durable user decision.
 */
enum class ModelSlotPreference { SPEECH, SPEAKER }

/**
 * A model family installed one variant at a time (for example the Nemotron
 * speaker ladder). [automatic] is resolved once by the caller — RAM does not
 * change during a process — and [preference] names the key that stores an
 * explicit choice overriding it.
 */
class ModelSlot(
    val models: List<ModelDefinition>,
    val automatic: ModelDefinition,
    val preference: ModelSlotPreference,
) {
    init {
        require(models.isNotEmpty())
        require(models.any { it.id == automatic.id }) { "Automatic choice is outside the slot catalog" }
    }

    fun accepts(model: ModelDefinition): Boolean = models.any { it.id == model.id }

    /** A stored id that is no longer part of the catalog degrades to automatic. */
    fun resolve(preferredId: String?): ModelDefinition =
        models.firstOrNull { it.id == preferredId } ?: automatic
}

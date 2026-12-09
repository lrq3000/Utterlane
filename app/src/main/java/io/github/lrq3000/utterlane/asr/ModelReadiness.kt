package io.github.lrq3000.utterlane.asr

/**
 * How far an installed variant has been checked, from cheapest to strongest
 * evidence:
 *
 * - [MISSING] — the exact bytes are not all present.
 * - [DOWNLOADED] — every file has the published size, but its digest has not been
 *   confirmed (or did not match), so it must not be treated as ready.
 * - [READY] — the published SHA-256 was recomputed and matches.
 *
 * This lives outside the Compose layer so the storage code and every selector
 * share one vocabulary.
 */
enum class QuantReadiness { MISSING, DOWNLOADED, READY }

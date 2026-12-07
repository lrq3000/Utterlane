# Speaker quantization selector and repository import — handoff

**Scope:** the Android quant-aware model selector for the speaker model and the
two native speech families, RAM-based auto-selection, and user-added Hugging Face
repositories. Branch `feat/speaker-quant-selector`, no merge.

**Verdict at handoff:** functionally complete and verified on the LDPlayer
emulator (Android 9, API 28, x86_64 with ARM translation). One strict fixture
assertion about the final lookahead tail is reported below as a known harness
limitation, not a product failure: the same run produced the expected two-speaker
transcript.

## What was verified

| ID | Requirement | Evidence | Status |
| --- | --- | --- | --- |
| C1 | Every passing speaker quant is in the catalog, q2_k is not | `SpeakerModelCatalogTest` pins 11 entries, sizes and digests against the published `manifest.json`; q2_k resolves to null | pass (unit) |
| C2 | Q8_0 keeps the upstream NVIDIA artifact and its old id | `SpeakerModelCatalogTest.theQ8SlotIsTheUpstreamNvidiaFileAndKeepsItsOldIdentity` | pass (unit) |
| C3 | Readiness distinguishes present from verified | `ModelReadinessTest`: missing, size-only, digest-match, truncation, same-sized substitution, cache invalidation | pass (unit) |
| C4 | RAM tiers at 8/12/16 GB, with kernel allowance | `SpeakerModelRampTest` exact tier edges plus typical reported totals | pass (unit) |
| C5 | Explicit choice overrides the automatic one and survives restart | `SpeakerSlotSelectionTest`; unknown stored id degrades to automatic | pass (unit) |
| C6 | Deleting the active variant returns to automatic; other variants stay | `SpeakerSlotSelectionTest` | pass (unit) |
| C7 | Emulator selects the automatic quant from its own RAM | LDPlayer reports 4,137,041,920 bytes; app selected `nemotron-diarization-q3_k` (automatic, no override) | pass (emulator) |
| C8 | A new quant downloads, verifies and becomes active on the emulator | `nemotron-diarization-q6_k`, 86,680,384 bytes, SHA-256 `f0916ea…c904a`, verified, active, persisted as `speaker_model` | pass (emulator) |
| C9 | A new quant loads and labels | q6_k weights, 2-speaker French fixture: transcript contains `Speaker 1` and `Speaker 2` with alternating turns | pass (emulator) |
| R1 | Hub URLs: https only, no other host/credentials/ports/site routes | `HubUrlTest` | pass (unit) |
| R2 | Card parsing: LFS digest, missing hash, gated, license | `HubResponseTest` recorded responses | pass (unit) |
| R3 | Client status mapping: 404, 401/403, 429 retries, 5xx retries, off-host redirect | `HubResponseTest` with an OkHttp interceptor | pass (unit) |
| R4 | Caps and refusals | `HubImportPolicyTest` | pass (unit) |
| R5 | Persisted catalog works offline; damaged record fails closed; removal keeps native dirs | `CustomModelGroupTest` | pass (unit) |
| R6 | Architecture gate rejects unsupported or unreadable GGUF; digest mismatch rejected before publishing | `GgufHeaderTest`, `CustomModelTransferTest` | pass (unit) |
| R7 | Settings-only import dialog, user-added badge, same card | `SpeechModelSection`, `QuantModelCard`; instrumented navigation tests updated | code + build |

Unit suite: 1340 tests, 0 failures (`:app:testDebugUnitTest`).
Debug APK: 78,842,397 bytes, `versionName=2.6.0`, `versionCode=241`,
`primaryCpuAbi=arm64-v8a` under the emulator's ARM translation.

### Reference comparison for the tail assertion

The same fixture and harness were replayed with the reference Q8_0 weights:

| Run | Weights | Samples | Fed to speakers | Labels | Transcript |
| --- | --- | --- | --- | --- | --- |
| q6_k (new) | `models/nemotron-diarization-q6_k` | 749,355 | 697,025 | `[0, 1]` | Speaker 1 / Speaker 2, 7 segments |
| Q8_0 (reference) | `/sdcard/Download/Nemotron-3-Diarization.q8_0.gguf` | 749,355 | 697,025 | `[0, 1]` | identical text and labels |

Both runs stop feeding the speaker stream at the same point: the label path
degrades once on this slow emulator, so the strict `fed == accepted` assertion
fails identically for the reference weights. The gap is
52,330 samples (3.27 s) and the affected final segment is labeled
`Unknown speaker`; all recognized text is preserved, which is the documented
degradation contract. This is therefore harness strictness, not a property of the
new quantization.

### Hub check on the emulator

`SpeakerQuantAndroidTest.theHubClientResolvesARealRepositoryCard` called the live
endpoint with no interceptor: `cstr/parakeet-ultra-GGUF`, license `cc-by-4.0`,
revision pinned to `252cd632a21e98ba5edbdeb61c7274d01c54cb73`, 3 GGUF files, all
3 importable under the policy caps.

### UI evidence

Light-theme screenshot of Settings → Speaker labels shows the card with the
license, `q3_k (not downloaded) · 48 MB`, `Automatic for under 8 GB`, and the
`Download and use` action. The expanded dropdown shows every quant with its size,
and `q6_k (ready) · 86 MB` after the verified download. Dark mode was not captured
as a screenshot: the card declares no colors of its own and uses only
`MaterialTheme.colorScheme` roles, so it follows the app's existing theme switch.


## Emulator notes and limits

- Emulator RAM: 4,137,041,920 bytes reported → `under 8 GB` → q3_k. Phone figures
  are not implied anywhere; all timings above are emulator timings.
- Native speaker inference under ARM translation is slow (individual forwards
  3–20 s; 69 s of transformer stage for a 46.8 s fixture). The app's designed
  degradation therefore shows: the last short segment was labeled
  `Unknown speaker` while all text was preserved.
- The fixture harness asserts `fed_to_speakers == samples`. On this emulator the
  final lookahead tail was not fed after a label bypass (697,025 of 749,355
  samples fed), so that assertion fails even though the transcript and both
  speaker labels are correct. The reference Q8_0 run reproduces the identical
  numbers, which isolates the failure from the quantization.
- Lint (`:app:lintDebug`) already fails on the default branch with 848 errors,
  none in the files added here. The 59 new strings are English-only, as AGENTS.md
  instructs until the translation batch.


## Known defects and follow-ups

1. **Fixture harness `fed == accepted` is too strict on slow hardware.**
   `DiarizationFixtureAndroidTest.replay` cannot pass when the label path
   legitimately bypasses its deadline. Fix: expose the processor's bypass/degraded
   flag and assert "all audio fed, or the tail was explicitly degraded". Owner:
   diarization QA. Revisit when the next acoustic batch runs.
2. **Translations are deferred.** New strings exist only in `values/strings.xml`;
   add the 23 locales in one batch before the next release, as AGENTS.md requires.
3. **No token field for gated repositories.** Gated repos are refused with a clear
   message. Adding a token needs a private storage decision and a Play disclosure
   review; not in this scope.
4. **Whisper/Canary repositories are refused by architecture.** The allowlist is
   Parakeet/Nemotron only. Extending it needs a verified text-only path and a
   decision about timestamps.

## Key paths

- Catalog and RAM policy: `asr/DiarizationModel.kt`, `asr/SpeakerModelRamp.kt`,
  `asr/ModelSlot.kt`, `util/DeviceMemory.kt`
- Storage and verification: `asr/ModelManager.kt`, `asr/ModelReadiness.kt`,
  `asr/GgufHeader.kt`, `asr/CustomModelGroup.kt`
- Hub: `hub/HubUrl.kt`, `hub/HubCatalog.kt`, `hub/HuggingFaceHub.kt`
- UI: `settings/QuantModelCard.kt`, `settings/SpeechModelSection.kt`,
  `settings/DiarizationSettings.kt`, `onboarding/OnboardingSetupPages.kt`
- Docs: `docs/development.md#speaker-quantization-ladder`,
  `docs/development.md#user-added-models-from-hugging-face`,
  `docs/user-guide.md#add-a-model-from-hugging-face`
- Emulator evidence pulled to `C:\Users\33632\AppData\Local\Temp\opencode\quant-q6k\`
  (transcript, summary, words, probabilities, performance).

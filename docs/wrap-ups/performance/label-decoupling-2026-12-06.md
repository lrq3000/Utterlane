# Label decoupling task report — 2026-12-06

Branch: `fix/label-decoupling`
Worktree: `C:\git\TranSlander\.worktrees\label-decoupling`
Base: `main` at `23bcd551` (v2.5.2), created from local refs with no network access
Design: [label publication decoupling](../../superpowers/specs/2026-12-06-label-decoupling-design.md)

## Outcome

**Stopped before implementation, by design.** The requested model — plain text published at ASR time, with labels added progressively to the same text — crosses the transcript's publication contract. The app writes inline-labelled text to an append-only store; labels are not metadata, and `TranscriptStore` has no rewrite. Implementing the request needs either a mutable transcript (new crash-recovery and reader semantics) or a label annotation side channel plus UI/export/history work. Both are larger than a minimal decoupling, so the task stops with the design and the exact blocker instead of forcing an unsafe rewrite.

No application code, model, setting or device was changed. The only repository change is this report and the linked design document.

## What was verified

- The isolated worktree was created from `main` at `23bcd551`, on a new branch `fix/label-decoupling`.
- The labelled path was read end to end:
  - `TranscriptionSession` chooses `decodeSpeakers(window)` instead of `decode(window)` when labels are on (`TranscriptionSession.kt` lines 39-53).
  - `RecognizerManager` wires `decodeSpeakers` to `transcribeSpeakers` (line 335).
  - `RecognitionWorkerService.speakerWindow` calls `DiarizedWindowProcessor.process` (lines 149-169).
  - `DiarizedWindowProcessor.process` runs ASR at line 62, then the synchronous speaker push at lines 69-74, then drains labels at line 77.
  - `SpeakerText.format` writes `Speaker N: ` inline (`SpeakerText.kt` line 48); `TranscriptionSession.append` calls `TranscriptStore.append` (`TranscriptStore.kt` line 93), which only appends.
- The same path already satisfies "no second ASR decode" and "speaker failure degrades labels only": the processor reuses the one ASR result, feeds only fresh audio to the speaker stream, and sets `speakerBypassed` on failure. The missing property is publication order, not label computation.

## Baseline tests

Focused JVM baseline in the new worktree (the classes that own this contract):

```text
:app:testDebugUnitTest --offline
  DiarizedWindowProcessorTest
  TranscriptionSessionLifecycleTest
  DiarizationParityTest
  TranscriptStoreTest
  SpeakerTextTest
  WorkerSpeakerFinalizationTest
  WorkerSpeakerStreamTest
```

Result of the focused baseline: **71 tests passed, 0 failures, 0 errors, 0 skipped** (nearest test classes: 32 `DiarizedWindowProcessorTest`, 15 `TranscriptionSessionLifecycleTest`, 14 `SpeakerTextTest`, 5 `WorkerSpeakerFinalizationTest`, 2 `TranscriptStoreTest`, 2 `WorkerSpeakerStreamTest`, 1 `DiarizationParityTest`).

Full `:app:testDebugUnitTest` (no filter): **165 suites, 1,256 tests, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESSFUL in 1m 38s`).

## Benchmark

No before/after benchmark was run:

- No code changed, so there is no candidate to measure.
- The only end-to-end label benchmark available is the Android fixture runner with the Nemotron-3-Diarization Q8_0 model. That model is not present in this worktree or in the local temp evidence; the retained LDPlayer instances would need a separate ownership/readiness check, and network downloads or installs are not authorized.
- `utterlane-mobile-audit-trials` is a Windows x64 Desktop harness. It shares the scheduling design but not the mobile worker/JNI path, so it cannot measure this change.

The design records the expected Option A effect from the previously measured Android run (arm B wall 347.173 s / RTF 3.706; ASR 225.367 s / RTF 2.406; speaker 119.783 s / RTF 1.279): an ideal overlap is ASR-bound at about 227 s / RTF 2.43, and first text moves from about 51.5 s to about 37.5 s in continuous speech. These are derived expectations, not measurements of a candidate.

## Exact blocker

The maintainer must choose the transcript representation:

1. **Inline labels with a mutable transcript.** Requires a new storage contract (bounded last-segment rewrite), crash-safe commit, reader/lease behaviour, checkpoint/resume proof and migration. High risk to CORE_VALUES §4.
2. **Plain text plus a label sidecar/annotation.** Requires UI rendering, export/sharing, history metadata, partial-label semantics and migration for existing inline-labelled transcripts. The correction pipeline already carries per-character owners, so the mapping is feasible, but the surfaces are broad.

Without that choice, "plain text first, labels later" either leaves already-published words unlabelled forever, assigns a guessed label that cannot be corrected, or rewrites committed text.

A narrower blocker applies to the smallest latency-only option (concurrent speaker push): `activeProgress` in `RecognitionWorkerService` is documented as executor-confined (line 31), and moving native speaker inference to a second thread needs a reviewed concurrency change and a bounded in-flight/backlog policy. It is implementable, but it is not a drive-by edit.

## Recommended next step

- **If latency is the priority:** approve Option A (bounded concurrent speaker push). It is the smallest safe change, keeps the transcript format, and can be measured with the existing fixture runner once the speaker model is available. It is also the infrastructure the full design needs.
- **If the stated model is the priority:** approve Option C (plain text plus a label annotation channel). Option B (two-call ASR then labels with a live plain preview) improves perceived text latency but does not deliver progressive labels and adds a second text representation, so it is not recommended as the final design.

After the choice, the first failing tests are specified in the design: pre-label plain publication, label failure isolation, no second ASR decode, late-label stop behaviour, and corrected-range label mapping.

## Preserved work

- The `fix/ram-default-model` worktree at `C:\Users\33632\.local\share\opencode\worktree\603da3cf94ed20b920b416c5c9b31f9d81caa88b\ram-default-fix` was not modified. Its commit `f0403254` and its untracked `docs/wrap-ups/performance/` report remain in place.
- The main checkout's untracked two-speaker fixtures under `test_material/streaming_diarization_accuracy/` were not touched.

## Evidence paths

- Design: `docs/superpowers/specs/2026-12-06-label-decoupling-design.md`.
- Baseline log: `C:\Users\33632\AppData\Local\Temp\opencode\label-decoupling-baseline-tests.log`.
- Prior Android measurements: `docs/qa/diarization-speed-20261008.md` and `.csv`.
- Prior performance report: `docs/wrap-ups/performance/mobile-transcription-throughput-2026-12-06.md` in the `ram-default-fix` worktree.

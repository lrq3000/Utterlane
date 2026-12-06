# Label publication decoupling: design and feasibility boundary

Date: 2026-12-06
Branch: `fix/label-decoupling`
Worktree: `C:\git\TranSlander\.worktrees\label-decoupling`
Base: `main` at `23bcd551` (v2.5.2)
Status: **design complete; Option A approved and implemented on this branch. Tests and benchmark are deferred until the host-free signal. Option C remains a product decision.**

## 1. Intent

The requested behaviour is:

1. Plain text is published as soon as ASR accepts words.
2. Diarization consumes the same word clock and updates labels progressively.
3. There is no second ASR decode.
4. A speaker-model failure or hang degrades labels only.

The first two requirements cannot both be met by the current transcript format without a product-level change. This document records the exact call path, the invariant that blocks it, three viable designs with their costs, and the smallest safe subset that can be implemented without changing what users receive.

## 2. How the labelled path works today

### 2.1 Client side

`AudioSegmenter` emits one `AudioWindow` per owned interval. `TranscriptionSession` handles it in one branch (`TranscriptionSession.kt` lines 39-53):

```text
if speakerText != null:                 // labels enabled
    spans = decodeSpeakers(window)      // one suspend call
    emission = SpeakerText.format(spans) // "Speaker N: ..." inline
else:                                   // labels disabled
    text = decode(window)               // ASR only
```

`decodeSpeakers` is `RecognizerManager.kt` line 335:

```kotlin
decodeSpeakers = if (hasSpeakerDecoder) { window ->
    invokeBackend { it.transcribeSpeakers(id, window, count, options) }
} else null
```

The same `invokeBackend` path also carries `decode`, so labels-off and labels-on use the same scheduling queue.

### 2.2 Worker side

`RecognitionWorkerService` owns a **single-thread executor** (`RecognitionWorkerService.kt` line 28). Its `speakers` operation (`lines 139-147`) calls `speakerWindow` (`lines 149-169`), which creates or reuses a session-scoped `DiarizedWindowProcessor` and returns `processor.process(window)`.

`DiarizedWindowProcessor.process` (`DiarizedWindowProcessor.kt` lines 45-102) does the whole window in one call:

```text
result = backend.transcribeWindow(recognitionWindow.samples)   // line 62: ASR
words  = WindowText.ownedWords(...)                             // line 63-67
pushProbabilities(fresh, final, ownedEnd)                       // lines 69-74: speaker inference
drain(output)                                                   // line 77: emit label-ready words
```

`pushProbabilities` calls `stream.push(...)` synchronously (`lines 116-129`). The speaker model therefore runs **after** ASR, on the same worker thread, and the Binder reply carries both the words and their labels.

### 2.3 Publication

`TranscriptionSession.emit` appends to the store and calls `onSegment` (`lines 163-167`). `append` writes `SpeakerText.Emission.text` to `TranscriptStore.append` (`TranscriptStore.kt` line 93). That method only appends bytes:

```kotlin
@Synchronized fun append(text: String) { ... file.appendText(delta) ... segments++ }
```

There is no truncate, replace, or annotation method. `preview()` (`line 102`), `page()` (`line 142`) and `snapshot()` all read the same append-only file. `MicrophoneSession` publishes the delta and the store to the UI (`lines 234-235`), and `TranscriptionDialogModel` refreshes its document from `store.preview()`.

Labels are inline text, not metadata. `SpeakerText.format` inserts `label(span.speaker) + ": "` at every speaker change (`SpeakerText.kt` line 48). `hasSpeakerLabels` becomes true only after a labelled append commits (`TranscriptionSession.kt` line 176), and history/export treat that flag as "this transcript contains labels".

### 2.4 What is already decoupled

- The speaker stream is fed only **fresh** audio, never the ASR overlap (`DiarizedWindowProcessor.kt` lines 69-74).
- The processor keeps its own bounded probability timeline and pending-word queue; it never re-recognizes audio.
- A speaker failure sets `speakerBypassed` and emits the remaining words as `UNLABELED` (`lines 116-129`, `131-133`).
- Fixed-one mode never constructs the native stream (`RecognitionWorkerService.kt` lines 222-233).

These are the right foundations. The missing piece is publication order, not label computation.

## 3. The blocking invariant

The requested sequence is:

```text
ASR words accepted
    -> plain text appended to the transcript
    -> speaker model computes labels for those same words
    -> labels appear on that text
```

Once plain words are appended, the only way to add a label **prefix** to them is to rewrite the already-written bytes. The current contract forbids that:

1. `TranscriptStore` is append-only by design; every recovery, preview, page and export path assumes bytes never change.
2. The UI reads the live file through `TranscriptDocument`/`preview`; a truncate-and-rewrite can expose a partial segment or an old inode.
3. Checkpointing and resume bind a committed byte offset to an audio position (`checkpointFileWindows`, `sealInterruptedFilePrefix`). Rewriting earlier bytes invalidates that proof.
4. `hasSpeakerLabels` is set when a labelled emission commits; a plain emission followed by a label update would need a separate state and migration.
5. The dictionary pipeline (`StreamingCorrections`) owns wording and a bounded trailing buffer; labels are attached after corrections, so a late label map must refer to the corrected text, not the raw ASR text.

The existing tests enforce these properties (`TranscriptStoreTest`, `DiarizationParityTest`, `DiarizedWindowProcessorTest`, `DiarizedFinalizationTest`). Adding a rewrite would be a new storage contract, not a small change.

## 4. Options

### Option A — bounded concurrent speaker push (smallest safe latency change)

Keep the text flow and inline labels exactly as they are. Inside `DiarizedWindowProcessor.process`, submit the window's `fresh` audio to the speaker stream on a dedicated single-thread executor **before** running ASR, then run ASR on the calling thread. After ASR, apply any probabilities already produced; if the speaker hasn't caught up within a bounded wait, emit the unresolved words as `Unknown` and continue. The stream keeps consuming audio in order; a failed or timed-out push never blocks text.

Effect on the measured emulator run (93.669 s, ASR RTF 2.406, speaker RTF 1.279):

| Metric | Today | Option A (ideal overlap) |
|---|---:|---:|
| Arm B wall | 347.173 s | ≈ 227 s (ASR-bound) |
| Arm B RTF | 3.706 | ≈ 2.43 |
| First text (continuous speech, derived) | ≈ 11 s + 26.5 s + 14 s ≈ 51.5 s | ≈ 11 s + 26.5 s ≈ 37.5 s |
| First label (derived) | after the same call plus the 1 s hold | first text plus the existing 1 s hold (0.3 s when committed) |
| Label coverage | all words labelled | all words when speaker ≤ ASR; `Unknown` tail when behind |

Cost: one new executor and lifecycle in the worker, a thread-safe progress observer, a bounded in-flight push, exact-once PCM ordering, and new tests for overlap, timeout, failure, finish and close. This is the **smallest change that produces a measured latency win without changing the transcript format**, but it does **not** meet requirement 1: text still waits for the slower of ASR and speaker. It is a stepping stone, not the requested model. On a phone whose sustained CPU, not latency, is the constraint, overlap reduces the wait but not the total work; the wall gain is smaller if both models together saturate the cores.

### Option B — two-call worker protocol with a live plain preview

Add a worker operation that returns the ASR words for a window, then a second operation that labels the same cached words (no second ASR). The client publishes the plain words to a **separate live preview** state immediately, then writes the labelled text to the append-only store when the label call returns. The preview is replaced by the store text when it lands; the store never sees unlabelled words unless the label call fails.

Effect: the user sees plain text at ASR time; the durable transcript is still label-gated; labels are not progressive, only the preview is early. Cost: Binder protocol, worker cache, session state, capture snapshot, UI rendering, and tests. This improves perceived latency but not first-label latency, and it adds a second representation of the same text.

### Option C — plain text plus a label annotation channel

Make plain text authoritative and write it immediately. Emit labels as a separate annotation stream keyed to word ordinals (or character ranges in the corrected text), update it as the speaker stream produces evidence, and let the UI/export compose labels onto the text. This is the only option that satisfies requirements 1-3 together.

The correction pipeline already carries the needed mapping: `StreamingCorrections.AttributedText` keeps an `owners: IntArray` per character (`TranscriptionSession.kt` lines 244-305), and `acceptSpans` returns corrected `SpeechSpan`s. A label annotation can therefore refer to corrected text ranges rather than raw ASR tokens, which avoids a new alignment pass.

#### Target data flow (Option C)

```text
AudioSegmenter window
    -> ASR once: tokens, timestamps, ends, raw text
    -> WindowText.ownedWords + StreamingCorrections
    -> TranscriptStore.append(plain corrected text)          // immediate, append-only
    -> Label worker (separate thread): same fresh PCM
         -> speaker probabilities on the same 10 ms clock
         -> SpeakerTimeline -> LabelUpdate(start, end, speaker)
    -> UI composes labels over the already-written text
```

Invariants:

- The label worker never calls `transcribeWindow`; it receives word timings from the one ASR pass.
- Text bytes never change after append; labels are additive metadata.
- A label update that arrives after Stop or after a UI close is dropped, not written.
- Speaker failure or a stalled label queue leaves the plain text and the written transcript intact; labels become unavailable or `Unknown`.
- The annotation queue is bounded; when it is full, new label work is shed, not text.

This is the design that satisfies all four requirements. It is also the one that needs the publication-model decision in §6.

Cost: a sidecar or in-memory annotation store; UI rendering for live labels; export/sharing/history composition; a migration story for existing inline-labelled transcripts; metadata semantics for partial labels; and tests across those surfaces. This is a **product and storage change**, not a minimal patch.

### Option D — in-place rewrite of the last segment (rejected)

Truncate the last append and rewrite it with labels. Conceptually smallest, but it breaks the append-only recovery proof, exposes partial files to readers, races the file lease and export snapshot, and risks losing the last segment on a crash. Rejected on CORE_VALUES §4 (preserve the user's work).

## 5. Recommendation

1. **If the goal is latency now**, implement Option A first. It is contained, testable, and turns the measured arm B wall time into the ASR-bound value; it can be reviewed independently of the publication-model decision. It does not change the transcript format.
2. **If the goal is the stated model**, choose Option C. Option B is an acceptable intermediate for perceived text latency but does not deliver progressive labels and adds a second text representation, so it is not recommended as the final design.
3. Do not implement Option D.

Option A is also the infrastructure Option C needs: a speaker stream that runs independently of ASR, with a bounded queue and a failure path that never touches text. Building A first reduces the risk of C.

### Approved Option A implementation (2026-12-06)

The maintainer approved Option A first. The implementation keeps the transcript, `SpeakerText` formatting and every default unchanged.

- `DiarizedWindowProcessor.process` submits the window's fresh PCM to a dedicated single-thread executor **before** ASR.
- The executor is a `ThreadPoolExecutor` with one worker and an `ArrayBlockingQueue` capacity of one: one running push plus one buffered window. A third window sheds labels (`speakerBypassed`) instead of growing memory or blocking.
- After ASR, completed pushes are applied in submission order. This window's future is awaited for at most **250 ms**; on timeout its unresolved words are emitted as `Unknown` and text continues. The stream keeps its exact-once PCM and can label later windows when it catches up.
- A failed push sets `speakerBypassed`, preserves every word, and stops further pushes. `finish` submits the final empty drain, waits at most 250 ms, and flushes; `close` never joins a hung native push, queues the native close behind it, and lets worker-process teardown reclaim a truly stuck call.
- `RecognitionWorkerService.activeProgress` is now `@Volatile` and the `ObservedSpeakerStream` captures its thread-safe reporter once at construction. A late background push therefore never reads a cleared field; `RecognitionProgressReporter` synchronizes and no-ops after close. This replaces the previous `checkNotNull(activeProgress)` on the push path.

Files: `asr/DiarizedWindowProcessor.kt`, `asr/RecognitionWorkerService.kt`, `asr/RecognitionProgressReporterTest.kt`, and the new `asr/DiarizedWindowProcessorOverlapTest.kt`.

Test plan (red before green, deferred by the host reservation): the new tests cover submit-before-ASR, a push completing during ASR, a timed-out window followed by a recovered stream, speaker failure, bounded backlog shedding, bounded `finish`, prompt `close` with deferred native close, exact-once PCM order, and post-close background progress callbacks. The exact commands are recorded in the task report.

## 6. Exact blocker

The maintainer must choose the transcript representation before the requested change can be implemented safely:

- **Inline labels with a mutable transcript** (requires a new storage contract, crash recovery, and reader/lease changes), or
- **Plain text plus a label sidecar** (requires UI, export, sharing, history and migration work).

Without that decision, "plain text first, labels later" either loses labels on already-published words, mislabels them permanently, or rewrites committed text. Those are product outcomes, not implementation details.

A second, narrower blocker applies to Option A: moving native speaker inference off the worker executor requires the progress observer and the JNI stream to be safe on a second thread, and the `activeProgress` field is currently documented as executor-confined (`RecognitionWorkerService.kt` line 31). This is implementable, but it must be a reviewed concurrency change, not a drive-by edit.

## 7. Next step and first tests

After the maintainer chooses A or C:

1. Write the failing tests first:
   - `plainTextIsPublishedBeforeSpeakerInferenceCompletes` — a controlled speaker stream blocks; session text must be visible before release (C) or within the bounded wait (A).
   - `speakerFailureKeepsPlainTextAndMarksLabelsUnavailable` — no word loss, label state degrades.
   - `lateLabelAfterStopDoesNotBlockFinalization` — bounded drain, no hang.
   - `noSecondAsrDecodeForALabelledWindow` — one backend call per window, asserted as in `DiarizedWindowProcessorTest`.
   - `labelAnnotationMapsCorrectedRanges` — dictionary replacements still map to the right words (C only).
2. Implement the smallest slice, run the focused tests, then the full `testDebugUnitTest` suite.
3. Benchmark labels-off/on before/after on LDPlayer or the host harness, recording RTF, first text, first label, wall and RSS. Option A can be measured with the existing `DiarizationFixtureAndroidTest`; Option C additionally needs a presentation-level label timestamp.

## 8. Baseline verification

The new worktree carries the same `main` tree as v2.5.2. Focused baseline tests were started for the classes named in this design:

```text
:app:testDebugUnitTest --offline
  --tests io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorTest
  --tests io.github.lrq3000.utterlane.asr.TranscriptionSessionLifecycleTest
  --tests io.github.lrq3000.utterlane.asr.DiarizationParityTest
  --tests io.github.lrq3000.utterlane.asr.TranscriptStoreTest
  --tests io.github.lrq3000.utterlane.asr.SpeakerTextTest
  --tests io.github.lrq3000.utterlane.asr.WorkerSpeakerFinalizationTest
  --tests io.github.lrq3000.utterlane.asr.WorkerSpeakerStreamTest
```

Result is recorded in the task report at `docs/wrap-ups/performance/label-decoupling-2026-12-06.md`.

## 9. Files read for this design

- `app/src/main/java/io/github/lrq3000/utterlane/asr/TranscriptionSession.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/RecognitionWorkerService.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/DiarizedWindowProcessor.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/SpeakerText.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/SpeakerTimeline.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/TranscriptStore.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/RecognizerManager.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/MicrophoneSession.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/transcribe/TranscriptionDialogModel.kt`
- `app/src/test/java/io/github/lrq3000/utterlane/asr/{DiarizedWindowProcessorTest,DiarizedFinalizationTest,DiarizationParityTest,TranscriptionSessionLifecycleTest,TranscriptStoreTest,SpeakerTextTest}.kt`
- `AGENTS.md`, `CORE_VALUES.md`, `docs/qa/diarization-recovery.md`, `docs/qa/diarization-speed-20261008.md`

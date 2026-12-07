# Label decoupling task report — 2026-12-06

> **Consolidated optimization record:** [Utterlane Mobile optimizations](../../performance.md). The bounded-overlap optimization and its evidence now live in Common item 12; this file is retained as the dated task report, including the test sequence and the deferred benchmark plan.

Branch: `fix/label-decoupling`
Worktree: `C:\git\TranSlander\.worktrees\label-decoupling`
Base: `main` at `23bcd551` (v2.5.2), created from local refs with no network access
Design: [label publication decoupling](../../superpowers/specs/2026-12-06-label-decoupling-design.md)

## Status

**Option A implemented, compiled, red/green verified, focused green, full unit suite green, and committed on `fix/label-decoupling`.** The LDPlayer benchmark was deliberately not run; the host is reserved for the desktop triage and the separate benchmark signal is still pending.

Option C remains the approved later phase and still needs the transcript-publication decision recorded in the design.

## Option A implementation

Scope is limited to the label path; the transcript, `SpeakerText` formatting, product defaults and `RuntimeOptions` are unchanged.

- `DiarizedWindowProcessor.process` submits the window's fresh PCM to a dedicated single-thread executor before ASR.
- The executor is a `ThreadPoolExecutor` with one worker and an `ArrayBlockingQueue` of capacity one: one running push plus one buffered window. A further window sheds labels instead of growing memory or blocking text.
- After ASR, completed pushes are applied on the text thread in submission order. This window's future is awaited for at most 250 ms; on timeout the unresolved words are emitted as `Unknown` and text continues. The stream keeps exact-once PCM, so later windows can still be labelled when it catches up.
- A failed push sets `speakerBypassed`, preserves every word and stops further pushes.
- `finish` submits the final empty native drain, waits at most 250 ms and flushes; it never hangs on a stopped stream.
- `close` never joins a hung native push: it cancels queued work, queues the native close behind a running push, and lets worker-process teardown reclaim a truly stuck call.
- `RecognitionWorkerService.activeProgress` is now `@Volatile`; `ObservedSpeakerStream` captures the thread-safe reporter once at construction, and `RecognitionProgressReporter` no-ops after close. A background push can no longer read a cleared field or emit a late progress packet.

Changed files:

- `app/src/main/java/io/github/lrq3000/utterlane/asr/DiarizedWindowProcessor.kt`
- `app/src/main/java/io/github/lrq3000/utterlane/asr/RecognitionWorkerService.kt`
- `app/src/test/java/io/github/lrq3000/utterlane/asr/RecognitionProgressReporterTest.kt`
- new `app/src/test/java/io/github/lrq3000/utterlane/asr/DiarizedWindowProcessorOverlapTest.kt`

## Test evidence

The new tests cover:

1. submit-before-ASR ordering and bounded timeout;
2. a push that finishes during ASR and labels the window without a second decode;
3. a timed-out window that stays `Unknown`, followed by a recovered stream that labels the next window;
4. a speaker failure that preserves every word and is not retried;
5. bounded backlog shedding (one running plus one buffered push) without losing words;
6. bounded `finish` when the final native drain hangs;
7. prompt `close` while a push hangs, with the native close deferred until release;
8. exact-once PCM order across asynchronous windows;
9. a post-close background progress callback test for `RecognitionProgressReporter`.

**Compile:** `:app:compileDebugKotlin` succeeded on the first green run; no compile errors required a production fix.

**Red (old production code, new tests):** 13 tests, 6 failed. The six failures were the overlap, timeout, backlog, bounded-finish and prompt-close tests. The first finish fixture used a `15.5 s` timestamp outside a 1 s window, so the word was dropped; corrected to `0.95 s` and the finish test re-run alone against the old code: **2,002 ms final drain, failing the 1,500 ms bound**. The implementation was then restored and verified by SHA-256 against the saved patch.

**Focused green:** 10 suites, **88 tests, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESSFUL in 20 s`). Includes the new overlap suite and the existing processor, finalization, parity, session-lifecycle, worker-speaker, reporter, text and store classes.

**Full unit suite:** third run **166 suites, 1,265 tests, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESSFUL in 2m 23s`).

The first two full runs exposed unrelated Windows filesystem flake, not label-path failures:

- run 1: `ImportedAudioCopyTest.providerCloseFailureReleasesTheAlreadyPublishedLeaseForBothRetentionChoices` and `QueueAttemptDeletionTest.simultaneousCancellationsDoNotBothLeaveStagingForTheOtherOwner`;
- run 2: `HistoryCaptureOwnershipTest.defaultCompletionStillDeletesWithoutHistoryAndEmptyKeptAudioIsDeleted`;
- each failing class passed in isolation (`ImportedAudioCopyTest` + `QueueAttemptDeletionTest`: 13 tests, 0 failures; `HistoryCaptureOwnershipTest`: passed in 7 s);
- run 3 was clean. The prior pre-change baseline was 71 focused / 1,256 full, also green.

## Commands executed for the correctness gate

```text
# Red: old production files, new tests
git checkout -- app/src/main/java/.../DiarizedWindowProcessor.kt app/src/main/java/.../RecognitionWorkerService.kt
./gradlew.bat :app:testDebugUnitTest --offline --console=plain \
  --tests io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorOverlapTest \
  --tests io.github.lrq3000.utterlane.asr.RecognitionProgressReporterTest
# Green: re-applied the saved production patch
./gradlew.bat :app:testDebugUnitTest --offline --console=plain \
  --tests io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorOverlapTest \
  --tests io.github.lrq3000.utterlane.asr.DiarizedWindowProcessorTest \
  --tests io.github.lrq3000.utterlane.asr.DiarizedFinalizationTest \
  --tests io.github.lrq3000.utterlane.asr.DiarizationParityTest \
  --tests io.github.lrq3000.utterlane.asr.TranscriptionSessionLifecycleTest \
  --tests io.github.lrq3000.utterlane.asr.WorkerSpeakerFinalizationTest \
  --tests io.github.lrq3000.utterlane.asr.WorkerSpeakerStreamTest \
  --tests io.github.lrq3000.utterlane.asr.RecognitionProgressReporterTest \
  --tests io.github.lrq3000.utterlane.asr.SpeakerTextTest \
  --tests io.github.lrq3000.utterlane.asr.TranscriptStoreTest
# Full
./gradlew.bat :app:testDebugUnitTest --offline --console=plain
```

## Benchmark: deferred, no numbers

The LDPlayer benchmark was not run. No RTF, first-text, first-label, wall, CPU or RSS numbers for the candidate are reported, and none are estimated.

The exact reserved sequence, once the separate benchmark signal arrives and the QA instance/model are verified:

```text
# Build the QA APK from the exact before and after commits with the package the runner expects.
.\gradlew.bat assembleDebug assembleDebugAndroidTest "-PqaApplicationIdSuffix=.diarspeed" --console=plain --quiet

# Labels on, after (repeat for the before commit with --tag label-overlap-before).
python tools/qa/diarization_speed.py --serial emulator-5556 \
  --tag label-overlap-after --fixture test-1-speaker-french --repeats 3 \
  --option diarization_mode=low_latency --option diarization_batch=16 \
  --option diarization_threads=4 --option native_cache_frames=192 \
  --option native_fifo_frames=192 --option native_update_frames=160

# Labels off, after (repeat for the before commit with a distinct tag).
adb -s emulator-5556 shell am instrument -w \
  -e class io.github.lrq3000.utterlane.DiarizationFixtureAndroidTest#replay \
  -e fixture test-1-speaker-french -e tag label-overlap-off-after -e repeats 3 \
  -e diarization false \
  io.github.lrq3000.utterlane.diarspeed.test/androidx.test.runner.AndroidJUnitRunner

# Model presence check before claiming a benchmark.
adb -s emulator-5556 shell run-as io.github.lrq3000.utterlane.diarspeed \
  ls -l files/models/nemotron-diarization/model.gguf
```

`emulator-5556` is the prior dedicated QA endpoint; it will be confirmed/resolved when the benchmark is authorized. The fixture and Ultra Q8 model must be at the paths the fixture runner expects. If the Nemotron GGUF is absent and no authorized local copy exists, the benchmark is reported blocked, not estimated.

## Remaining step

Only the authorized LDPlayer before/after benchmark remains for this Option A phase. Option C stays a separate, larger phase behind the transcript-publication decision.

## Preserved work

- The `fix/ram-default-model` worktree and its untracked report were not modified.
- The main checkout's untracked two-speaker fixtures were not touched.
- No product defaults, `RuntimeOptions`, `SpeakerText`, `TranscriptStore` or `TranscriptionSession` behaviour changed.

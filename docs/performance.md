# Utterlane Mobile optimizations

This is the consolidated optimization record for Utterlane Mobile: the Android application `io.github.lrq3000.utterlane`. It keeps the measured evidence and the current platform status; the dated design and QA records behind these measurements remain the detailed evidence.

## Keeping these documents in sync

The other repository is `C:\git\Utterlane-Desktop` (the Iced application in `crates/iced-app` and the desktop backend in `crates/desktop`). Its optimization document is `C:\git\Utterlane-Desktop\docs\live-transcription-performance.md`.

The Common optimizations section is identical in both documents. A change to a common optimization is applied and verified on the other platform first, then written into both documents. If an optimization cannot be applied there, the item records that fact and the reason instead of letting the documents silently diverge. The Mobile-specific optimizations section is independent.

## Common optimizations

These items apply to both Utterlane Desktop and Utterlane Mobile. Each item records what it does, why it helps, the measured evidence where it exists, and the status and conditions on each platform. The order follows the main impact areas: capture and persistence, recognition scheduling, speaker labeling, model lifecycle, and presentation; the last items cover cross-cutting scheduling and model choice.

### 1. Start capture and persist every sample before the model is ready

**What it does.** Audio capture and progressive disk writing start at the recording action, not after the speech model, speaker model, warm-up or worker handshake. Recognition, archival encoding and optional labeling consume the acknowledged PCM on independent paths. A model that fails to load leaves capture and the saved prefix running.

**Why it helps.** Model loading can be the largest avoidable delay at the start of a take, and a take is irreplaceable. Removing load and handshake from the capture path reduces time to listening and prevents a slow or failed model from turning a recording attempt into lost speech.

**Measured evidence.** Mobile reproduced the old behavior: `RecordingFirstAndroidTest` failed with `Capture was gated by model preparation` in a model-free QA installation. After the change, capture survived an absent model, a blocked preparation and delayed speaker finalization; 275 JVM tests and 8 scoped Android tests passed. Desktop's capture store acknowledges PCM parts before recognition reads them, and the accelerated one-hour journal test verified all 57,600,000 frames after killing its writer. These are functional and recovery checks, not a measured time-to-capture distribution on either platform.

**Platform status and conditions.** Desktop: implemented in the native capture store and the live recorder; the speech worker is attached after PCM writing starts. Mobile: implemented with `RecordingPipeline` and a foreground microphone service; the model worker is not on the capture path. Conditions: Android microphone permission and foreground-service rules; Desktop native input and the capture-store journal. Neither platform's physical microphone start latency is established by these tests.

### 2. Bound working memory and stream long sessions through a disk-backed writer

**What it does.** Capture writes through a bounded queue into numbered PCM parts. Recognition follows an acknowledged watermark with its own sequential reader; archival has another reader. Where a bounded writer queue is used, it preserves the block that detects overflow in one emergency slot instead of dropping it, then stops capture and drains. Buffers are reused, and the transcript is streamed to disk.

**Why it helps.** Long files and long recordings otherwise force the whole decoded PCM or transcript into RAM. A bounded writer decouples capture speed from inference speed and turns a memory failure into a recoverable prefix.

**Measured evidence.** Mobile's baseline failed on a 24-minute, 48 kHz stereo, 276,480,044-byte WAV with `OutOfMemoryError: Failed to allocate a 32784 byte allocation` and 26,296 free bytes. The bounded pipeline completed the same source with 144 ownership intervals, 23,040,000 samples at 16 kHz, a 192,000-sample maximum inference input, text at 22% of source progress, and a 30,398-byte transcript. A two-hour 16 kHz WAV test covered 115,200,000 samples in 720 windows and peaked at 6,821,432 bytes of Java heap. A deliberately slow consumer left 1,086,400 samples backlogged while capture continued; Stop drained all 1,120,000 source samples with every sample checked. Desktop's capture store writes journal parts, and the accelerated one-hour writer-kill test kept all 57,600,000 frames. Desktop's original trace had 288 of 299.92 s committed but none reusable, with a 57.33 s replay; following the acknowledged parts removed the separate audio backlog and was part of the port that reduced that replay to 1.79 s. These are emulator or synthetic-host runs, not phone or physical-device memory guarantees.

**Platform status and conditions.** Desktop: implemented in `capture-store` with independent recognition and archive readers. Mobile: implemented in `RecordingPipeline`, `BoundedAudioQueue` and the sequential WAV reader; history-off recordings still receive a private spool. Conditions: Android storage and foreground-service limits; Desktop filesystem and journal retention. Disk exhaustion remains a physical limit on both platforms.

### 3. Decode overlapping contextual windows and join complete words once

**What it does.** Recognition owns a bounded interval, decodes it with left and right context, and publishes only words whose timestamps fall inside the owned interval. Neighboring windows share one join; an isolated timestamp match is insufficient. A decoder without trustworthy timing uses the quiet-cut fallback or a full-source decode. The untimed short-pause fallback uses three-second drafts, a small bounded queue, and 150 ms below the existing silence threshold after at least three seconds of audio; the quiet boundary is verified against the saved PCM before a prefix is reused, and the route takes over if the worker cannot supply usable timing before the first checkpoint. Desktop uses 3-10-second owned intervals, up to one second of context on each side, and a 600 ms quiet-cut rule. Mobile uses a 3-second minimum, a 10-second maximum, one-second context, a 600 ms silence threshold, and a fixed 192,000-sample IPC ceiling.

**Why it helps.** Overlap preserves words at the cut without re-decoding the whole take. One shared join prevents the duplicate words that independent per-window thresholds create. The bounded interval caps IPC and memory and lets text appear while capture continues.

**Measured evidence.** Desktop's five-minute English feed moved from 57.33 s after feed end with replay to 1.79 s without replay; all 1,326 words were in order and saved PCM was sample-identical. The 50.90-second bilingual feed moved from 9.19 s to 1.55 s, with 7 word errors out of 140 versus 8 for the reference. An early independent-threshold implementation duplicated five words in a 50-second fixture; native complete words and one shared join returned all 221 words in order. Mobile's bounded pipeline covered the 24-minute source in 144 ownership intervals and the two-hour source in 720 windows, never above 192,000 samples per call. These are individual Windows CPU or emulator runs, not latency distributions.

**Platform status and conditions.** Desktop: implemented on the timed CrispASR route; the native timed adapter is verified on Windows and remains pending on Linux and macOS, which use the untimed route. Mobile: implemented in `AudioSegmenter` and `WindowText` for timestamped backends; custom models without usable timings use disjoint spans. Conditions: native word timing, the fixed 192,000-sample ceiling, and the selected model. The repeated public fixture does not establish behavior on arbitrary continuous speech.

### 4. Reuse only a complete, verified prefix at Stop; otherwise decode the original

**What it does.** At Stop, Desktop may reuse a contiguous prefix only when checkpointed frames bind to the sealed journal and the selected engine and model, and when the timing and seam proof validate. Tentative captions never count. If the proof fails, recognition restarts from the saved original. A retry verifies source identity and the actual audio prefix before skipping, never rewrites the imported original, and leaves pending unpublished text subject to consent, retention and idle expiry. Mobile records committed text and recognition progress against saved offsets, resumes from the verified position, and keeps unprocessed PCM for recovery. Neither platform treats a visible draft as completed work.

**Why it helps.** Most of the Stop delay can be work that was already done but cannot be trusted. A verified prefix removes that replay; a strict proof keeps a fast result from silently dropping or changing words.

**Measured evidence.** Desktop's standard 299.92-second archived English input replayed for 74.01 s before the port. The default timed route finished in 2.85 s, and a fresh run after timing hardening finished in 1.75 s; both had 280 s already reusable at feed end, all 800 expected words in order, and sample-identical recovered PCM. A 5.5-second feed kept all eight words with one decode. A 30-second confirmation reached first text at 8.44 s and final text 1.52 s after feed end. A longer alternate cut took the full-source fallback and recovered all expected words. Desktop's 33-second import witness skipped a verified 30-second prefix and recognized the remaining three seconds in 0.98 s, and a WAV-only retry used one 18-second prefix decode plus a suffix pass. Mobile's recovery and checkpoint paths preserve committed text and unprocessed PCM across interruption; the source documents do not record a matched Mobile Stop-reuse percentage.

**Platform status and conditions.** Desktop: implemented for timed live takes and eligible imports; older proofs safely fall back to a full decode, and reuse is rejected across the resident and CLI recognition routes even when the model is the same. Mobile: implemented through saved offsets, checkpoints and interrupted-session recovery. Conditions: a sealed journal, matching engine and model identity, the same recognition route, and usable timing. Desktop's 500 ms capture tail protects the final word and is excluded from the feed-end timings. A changed or damaged timing asset must not make the plain transcript unreadable.

### 5. Bound the first owned interval to publish early authoritative text

**What it does.** Desktop limits the first live owned interval to at most five seconds during capture and uses the usual ten seconds afterward, keeping the quiet-cut rule and up to one second of right context. Mobile's segmenter uses a three-second minimum and a ten-second maximum with the same one-second context and 600 ms silence threshold. The first caption comes from an authoritative window, not from a separate draft decode.

**Why it helps.** A long first window makes the first useful text wait for the whole window. A shorter first interval publishes earlier without adding speculative inference, provided the cut is verified against the saved PCM.

**Measured evidence.** On two paced 30-second runs of the archived English phrase on Windows, Desktop's first tentative caption appeared at 7.48-7.56 s versus 13.72-17.16 s for the released baseline. Feed end to final took 1.42-2.74 s versus 2.17-5.44 s. All four runs preserved the 80 expected words, sample-exact PCM, and no replay. The combined candidate reached first text at 7.00 s and final text 1.89 s after feed end; a 30-second confirmation reached 8.44 s and 1.52 s. Mobile's three-second minimum is a code and configuration fact; the source documents do not record a first-window latency comparison for Mobile.

**Platform status and conditions.** Desktop: implemented and measured on the timed Windows path. Mobile: implemented as the default minimum; not separately measured. Conditions: right context must be available before a cut is committed; if capture ends early, the buffered take may need one full decode.

### 6. Keep speculative previews replaceable and off the durable decoder path

**What it does.** A preview is a replaceable caption in its own slot. It is bounded, can be dropped when recognition falls behind, and never becomes completed text. Durable segments come only from ordered, committed recognition. When no preview can be afforded, the app publishes the first authoritative window instead.

**Why it helps.** A preview that competes with durable work can make Stop slower while looking faster. Separating the two keeps the displayed draft honest and protects the final transcript.

**Measured evidence.** Desktop's one-second drafts finished a 50-second case in 9.81 s after replay; three-second drafts finished in 2.36 s without replay; drafts off finished in 1.58 s. On the five-minute case, the one-second candidate skipped 7.69 s of windows, lost the reusable prefix, and finished in 77.42 s. The revised three-second draft with three queued durable windows finished the 299.92-second case in 1.47 s. In the current timed route the first tentative text appeared at 13.44 s and the first committed text at 23.04 s. Mobile keeps previews separate from the append-only committed transcript; the source documents do not record a Mobile draft-versus-durable latency comparison.

**Platform status and conditions.** Desktop: implemented with a bounded preview slot and measured on Windows. Mobile: implemented as separate preview and committed states; the draft policy is not separately measured. Conditions: a preview must be discardable without touching the committed store; the selected decoder must not be duplicated for previews.

### 7. Give the active recording the next decoder call and preserve queue order

**What it does.** A single resident decoder or worker queue admits the active recording before queued imports and older takes. An in-flight call finishes; the active take receives the next ready call. At Stop the take is demoted while its remaining work keeps its place. A background import yields between recognition windows while live work remains.

**Why it helps.** The person speaking is waiting for text now; an import can wait. Priority prevents a queued file from adding latency to the interactive path without cancelling accepted work.

**Measured evidence.** In Desktop's native admission witness, an in-flight call completed in 1.97 s while two requests waited. The active recording then returned text in 1.43 s and the older queued import in 3.54 s. This measures the decoder queue with a trusted audio fixture, not hotkey or microphone latency. Mobile's `RecognitionCallQueue` prefers ready calls from actively recording sessions and demotes them at Stop while preserving queue order; the source documents do not record a matched Mobile latency table.

**Platform status and conditions.** Desktop: implemented at the resident decoder boundary and verified on Windows. Mobile: implemented in the recognition call queue. Conditions: a single resident decoder; an in-flight native call is not preempted.

### 8. Use progress-based deadlines and distinguish slow work from a stall

**What it does.** A response deadline is extended only when a completed-work counter advances. A short native call that exposes no intermediate progress keeps an opaque timeout; it is not labelled a computational stall from silence. Mobile's watchdog separates preparation, active progress and measurements that are unavailable, and its awake-time budget is not an absolute wall-clock cap.

**Why it helps.** A fixed timeout either kills healthy long decodes or waits forever on a real stall. Progress evidence lets the app wait for work that is moving and fail work that is not.

**Measured evidence.** Mobile's worker completed a request lasting 133,586 ms of awake time with a 45-second stall budget and no absolute cap, with genuine native progress and the final transcript tail intact; 14 focused device tests passed in 32.57 s. Desktop's finalization tracker extends the response deadline only if its completed-work counter advances, and the local-ASR suite covers stalled work versus progress-unavailable timeouts and cancellation across progress events. Neither source records a percentile distribution for the timeout behavior.

**Platform status and conditions.** Desktop: implemented in the resident/local-ASR response path. Mobile: implemented with `ProgressWatchdog`, `AwakeDeadline` and the worker progress reporter. Conditions: native progress instrumentation; Android awake-time and screen-sleep rules.

### 9. Label speakers live from fresh audio and bypass labeling for one speaker

**What it does.** A separate speaker session consumes only fresh PCM, never the ASR overlap. It keeps a bounded probability timeline and pending-word queue, attributes labels to committed word intervals on the same audio clock, and publishes labels independently of plain text. An explicit one-speaker selection does not load or run the speaker model. Desktop's V2 path can show speaker activity independently of text, marks draft excerpts provisional, and settles or retires each excerpt using acknowledged word evidence; an automatic excerpt is gated on journal acknowledgment, and short words whose activity is mostly overlapping are withheld. Mobile publishes labels at the existing audio segment boundaries. A fixed one-speaker choice is frozen with the capture route so retries and restarts can derive the annotation from retained text and duration without keeping the audio; the result uses the declared speaker and the verified recording duration without diarization.

**Why it helps.** Labels are useful while the conversation is still happening. Feeding only fresh audio avoids duplicate speaker work, and an independent stage means a slow or failed speaker model degrades labels rather than transcription.

**Measured evidence.** Desktop's 70.8-second paced Meeting witness showed its first plain caption at 7.28 s and its first directly supported, journal-committed speaker label at 13.80 s. It published plain text 2.80 s after the feed ended and twelve speaker spans 3.11 s after feed end, without speech replay or changed samples; the two speaker IDs stayed distinct on every return and matched expected turn interiors for 18.6 s and 16.2 s. A 10.2-second paced witness published plain text in 1.22 s and both expected spans in 1.40 s. A 35.7-second quiet-join witness published plain text in 5.64 s and six spans 2.62 s later, with all 571,200 saved PCM frames unchanged; the plain-only control took 6.78 s. Mobile's 93.669-second repeated two-speaker fixture produced twelve turns with zero unknowns and 100% matched-word speaker accuracy, and a 20-second multi-voice sample returned tracks 0-3 with 1,999 frames. These are controlled fixtures, not representative meeting accuracy.

**Platform status and conditions.** Desktop: implemented with the companion Sortformer worker and explicit one-speaker bypass. Mobile: implemented with a separate Nemotron stream and a fixed-one bypass. Conditions: a compatible speaker model, the same audio clock as the transcript, and a bounded queue. Ambiguous or overlapping attribution must remain unlabeled or unknown.

### 10. Batch only speaker steps that are already ready and bound the context frames

**What it does.** The low-latency speaker profile uses four CPU threads, 192 speaker-cache frames, 192 FIFO frames and a 160-frame cache-update interval. One forward may merge up to 16 complete buffered steps when inference falls behind; with little backlog, one ready step runs immediately. The catch-up path never waits to fill a batch.

**Why it helps.** The transformer dominates speaker cost, and its cost grows with the retained context. Amortizing already-buffered steps reduces forwards; reducing retained context cuts the work per forward. Neither change discards audio or changes the word clock.

**Measured evidence.** Mobile's 93.669-second fixture moved from 146.951 s to 119.029 s of native speaker time, about 20% less, with 15 forwards instead of 23; the bracketing baseline was 148.960 s. Desktop's controlled 52-second mix moved from 34.82 s to 6.16 s including model startup, with 72 to eight forwards; a separate backlogged run moved from 15.19 s to 2.36 s with 44 to four forwards and 3,149 probability rows. Identity matched 43/43 frames of a short isolated utterance, 143/161 isolated return frames, and 46/46 overlap frames; other isolated speech differed by one frame out of 1,536. These are emulator or Windows x64 runs, not phone throughput.

| Configuration | Native speaker time | Forwards | Chunk p50 | Chunk p95 | Warm chunk RTF |
| --- | ---: | ---: | ---: | ---: | ---: |
| Batch 16, 4 threads, 264/264/222 | 146.951 / 148.960 s | 15 | 10.762 / 10.843 s | 20.857 / 20.353 s | 2.121 / 2.138 |
| Batch 16, 4 threads, 192/192/160 | 119.029 s | 15 | 8.686 s | 15.127 s | 1.660 |
| Batch 8, 4 threads, 264/264/222 | 260.673 / 218.929 s | 23 | not recorded | not recorded | not recorded |
| Batch 16, 2 threads, 264/264/222 | 317.622 s | 15 | not recorded | not recorded | not recorded |
| Batch 16, manual attention, 264/264/222 | 215.469 s | 15 | not recorded | not recorded | not recorded |
| Cache only, 192/264/222 | 181.413 s | 15 | not recorded | not recorded | not recorded |
| FIFO/update only, 264/192/160 | 189.642 s | 15 | not recorded | not recorded | not recorded |
| Combined, 192/192/160, repeated | 136.344 / 128.506 / 119.029 s | 15 | not recorded | not recorded | not recorded |

On the 25.45-second fixture, batch 1 used 53 forwards and 199.134 s of speaker inference versus 8 forwards and 37.251 s for batch 8, about 5.35x faster; ASR stayed at 56.644 versus 55.528 s and total processing excluding model loading fell from 256.830 to 93.539 s. Further short-fixture screening gave 28 forwards and 176.827 s for batch 2 with four threads and very-low latency, 8 forwards and 128.919 s for batch 8 with two threads, 7 forwards and 92.177 s for batch 8 with four threads and low latency, and 15 forwards and 134.434 s for ultra-low latency. The selected profile was also exercised on the 93.669-second run: 509.420 s total, warm speaker RTF 3.783 and end-to-end RTF 6.314. A fresh low-latency replay completed in 497.03 s with 12 turns, zero unknowns and 100% matched-word accuracy, warm speaker RTF 3.736 and overall RTF 6.452. With neural ASR enabled again, the 93.669-second replay took 347.173 s total, including 225.367 s ASR and 119.783 s speaker processing; the 25.449-second single-speaker replay took 78.829 s, including 54.477 s ASR and 23.735 s speaker processing, with 70/70 words, one turn, zero unknowns and zero WER. Every long run produced the same twelve turns, no unknowns and 100% speaker accuracy on 251 matched reference words; the frozen ASR had 257 candidate words against 256 reference words, with three substitutions, two deletions and three insertions (WER 3.125%) and 98.05% reference coverage. The unchanged baseline drifted from 218.655 s to 146.951/148.960 s over the session, and the two bracketing controls differed by about 1.4%; the final bracket is the valid comparison. These close, single-run results do not establish a superior preset and are not real-time on the translating emulator.

**Platform status and conditions.** Desktop: implemented with the same four-thread, 192/192/160, batch-16 profile. Mobile: implemented as the default measured profile. Conditions: four CPU threads, complete buffered steps, and the pinned model. Close single-run timings are not a universal optimum; physical ARM profiling remains open.

### 11. Bind labels to the decode that produced the text and never run a second speech decode

**What it does.** The speaker stage receives word timings from the recognition pass that published the plain text, including a finalized WAV replay. It verifies the journal, PCM and word clock before attaching labels. If no trustworthy timing exists, it preserves the plain result and either labels a fresh result or withholds labels; it does not decode the speech again merely to obtain labels.

**Why it helps.** Two speech decodes can disagree on wording or word times even when the text looks equal. A second decode adds cost and can reject otherwise usable labels. One authoritative clock keeps labels aligned with the words the user sees.

**Measured evidence.** Desktop's legacy speaker job rejected labels at 10.50-12.33 s because its second speech decode disagreed with the retained text, after plain text had been published in 4.62-5.77 s on the 31.5-second sample. The pre-port `main` attributed four spans to two speakers in one run at 9.81 s and failed the exact-text check in another at 12.23 s. The same-decode path published plain text in 1.22 s and both spans in 1.40 s on the 10.2-second witness; earlier runs on that witness measured 1.25-2.01 s to text and 1.51-2.22 s to labels, and the prior timed transcription with the legacy label stage delivered plain text in 3.14 s and rejected mismatched labels at 6.76 s. The 31.5-second uncut source exercised the full-source replay path: plain text in 8.05 s and four spans for two speakers in 9.97 s after feed end, with distinct speakers in the two known intervals and exact PCM. A 35.7-second quiet-join witness published six spans 2.62 s after plain text. Desktop's import witnesses labeled a WAV-only result in 1.15 s and a compressed 313.2-second fixture after the five-minute boundary in 28.23 s, mostly measuring streaming silence. Mobile's labelled path uses one ASR pass and a separate speaker stream; the source documents do not record a second-decode rejection rate for Mobile.

**Platform status and conditions.** Desktop: implemented; the legacy CLI label path is test-only. Mobile: implemented in `DiarizedWindowProcessor` with one ASR call per window. Conditions: a verified word clock and a separate timing asset that can fail without damaging the plain transcript. A compatibility retry must not relabel changed wording or unmatched audio.

### 12. Overlap speaker work with ASR under a bounded wait and shed labels before text

**What it does.** Mobile submits a window's fresh PCM to a dedicated single-thread speaker executor before running ASR. The executor holds one running push and one buffered window. After ASR, completed pushes are applied in order; the current window waits at most 250 ms, then emits unresolved words as `Unknown`. A failed push sets a bypass flag, preserves every word and stops further pushes. `finish` is bounded and `close` does not join a hung native push. Desktop already runs live labels in a separate worker, so text does not wait for a per-window label result; final labels run as a separate background job. Desktop records the label intent before an attempt, so a restarted controller can resume fresh recognition or label an already completed result; a new Meeting can preempt a reproducible final label request and retry it after capture, a request that depended on the old live stream is retired without another speech decode, and Quit bounds the controller's wait while the native process has independent cancellation supervision.

**Why it helps.** When the speaker model is slower than ASR, serial execution makes text wait for labels. Bounded overlap hides part of that cost, and shedding label work protects the transcript when the speaker stage falls behind.

**Measured evidence.** The Mobile design projected a 347.173-second labels-on run to about 227 s and RTF from 3.706 to about 2.43 under ideal overlap; it also projected first text from about 51.5 s to about 37.5 s. These are derived projections, not measured benchmark results. The implementation's tests cover submit-before-ASR, a push completing during ASR, a timed-out window followed by a recovered stream, speaker failure, bounded backlog shedding, bounded `finish`, prompt `close` with deferred native close, exact-once PCM order, and post-close progress callbacks. The focused suite passed 88 tests and the full unit suite passed 1,265 tests; the LDPlayer benchmark was deliberately not run and no RTF, first-text, first-label, wall, CPU or RSS number for the candidate is reported. Desktop's live speaker worker is already independent of text; the source documents do not record a per-window bounded-wait value for Desktop.

**Platform status and conditions.** Desktop: implemented by an independent live speaker worker; final labels are a separate background job. Mobile: implemented as Option A with a 250 ms bounded wait and a one-running/one-buffered executor. Conditions: a speaker model slower than ASR or a contended CPU reduces the gain; a phone whose sustained CPU is saturated may save wall time without reducing total work.

### 13. Keep full speaker coverage; do not skip audio to buy wall time

**What it does.** Do not lower speaker coverage below full rate to make labels appear faster. If the speaker stage cannot keep up, reduce cost through a cheaper or smaller model, not by discarding audio or holding stale probabilities. A final pass may refine boundaries, but it cannot recover a speaker identity that was never observed.

**Why it helps.** Speaker identity depends on context across the recording. Skipping audio saves time in proportion to the skipped fraction but loses the evidence that distinguishes voices; a final boundary pass does not repair an identity error.

**Measured evidence.** Desktop's labels-on baseline on the pinned 70.8-second fixture was 0.7562 audio/wall with a 22.8 s Stop-to-final-label tail and about 2 CPU-seconds per audio-second. At 75% stride coverage (6 s processed, 2 s skipped), the run saved about 11% wall and 26% CPU but attributed 1 of 92 reference-labeled words to the wrong speaker in one segment and left 17 words in six segments unlabeled. At 75% duty (1.5 s on, 0.5 s off), it saved about 10% wall and 24% CPU but misattributed 5 of 92 words in one segment and left 18 words in ten segments unlabeled. The sweep stopped at 75%; 50% was not run. Mobile measured 3.586 wall/audio, with speaker labeling adding about 93 s to 93.7 s of audio; overlap alone saved only 3.2%. The Desktop dynamic cadence is scrapped and no settings control for it will ship.

| Point | Pattern | Audio/wall | Wall | CPU | Identity agreement | Different-speaker words / segments | Unlabeled words / segments | Boundary median / p95 ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Full rate reference | every window | 0.6585 | 107.509 s | 183.563 s | 100% (92/92) | 0 / 0 | 0 / 0 | 0 / 0 |
| 75% duty | 1.5 s on / 0.5 s off | 0.7295 | 97.051 s | 140.234 s | 75.0% (69/92) | 5 / 1 | 18 / 10 | 480 / 2560 |
| 75% stride-style control | 6 s on / 2 s off | 0.7371 | 96.048 s | 135.312 s | 80.435% (74/92) | 1 / 1 | 17 / 6 | 0 / 2000 |

**Platform status and conditions.** Desktop: full-rate coverage retained; the adaptive cadence is not a product path. Mobile: full-rate coverage retained; no skipped-audio mode. Conditions: the identity result is fixture-specific, but the direction is consistent across both platforms. A cheaper model is the remaining lever.

### 14. Ship a quantized speaker-model ladder and choose a variant the device can sustain

**What it does.** Publish several quantizations of the same speaker checkpoint, measure each against the full-precision reference on word-level identity, exclude any variant that changes a speaker, and keep a documented default and fallback. Desktop exposes the passing variants for manual selection; Mobile exposes the same ladder and selects a variant from total device RAM, with an explicit user override.

**Why it helps.** Speaker embeddings can degrade differently from ASR output under quantization because the model must keep voices separable. A smaller file is a candidate to be measured, not an assumed saving. A measured ladder gives constrained devices a cheaper option without silently changing who spoke.

**Measured evidence.** The current Q8_0 speaker model is 102.1 MiB and consumes about 2.0 CPU-seconds per audio-second on the pinned Desktop fixture. Desktop's Q5_K artifact is 73,715,776 bytes, 31.11% smaller than the 107,012,128-byte Q8_0, with SHA-256 `28ab2ef94b80c694099952a7eed70a21682f5362c4399d97886b2d8d5e4235aa`. The native worker returned 7,079 rows in 9 forwards, the same row count as Q8_0. Across three alternating repeats, Q5_K used 0.1627 versus 0.2538 CPU-seconds per audio-second (35.9% lower), took 3.793 versus 5.504 s median wall (31.1% lower), and held 95.4 versus 125.5 MiB peak RSS (24.0% lower). Two paired word-level witnesses gave 92/92 reference-labeled words the same speaker, zero different-speaker segments, zero unlabeled segments and 0 ms boundary offset; the full process used 1.691 versus 2.329 CPU-seconds per audio-second (27.4% lower), 89.48 versus 99.27 s wall (9.9% lower) and 1,044.2 versus 1,074.8 MiB peak RSS (2.8% lower). The same Q8_0 bytes measured 0.1604 and 0.2734 CPU-seconds per audio-second in the ladder pass, so CPU figures carry up to roughly 70% run-to-run noise and are indicative only. Whole-process peak RSS is ASR-dominated at about 1.9 GiB; the speaker worker alone peaks at 62-128 MiB. Mobile's catalog pins 11 passing entries, excludes q2_k, verifies q6_k at 86,680,384 bytes on the emulator, and selects q3_k on a 4,137,041,920-byte device. These are a Windows x64 CPU host and an ARM-translating emulator, not phone measurements; Android, ARM64, CUDA and Vulkan were not exercised for the ladder.

| Quant | Bytes | Identity on the 70.8 s fixture | Gate |
| --- | ---: | --- | --- |
| q2_k | 38,635,072 | 72.727% of 132 words; 36 wrong-speaker words in 4 segments | fail |
| q3_k | 48,549,184 | 100%; no wrong or unlabeled word | pass |
| iq4_xs | 58,463,296 | 100% | pass |
| iq4_nl | 61,513,792 | 100% | pass |
| q4_0 | 61,513,792 | 100% | pass |
| q4_k | 61,513,792 | 100% | pass |
| q4_1 | 67,614,784 | 100% | pass |
| q5_k | 73,715,776 | 100% | pass |
| q5_0 | 73,715,776 | 100% | pass |
| q5_1 | 79,816,768 | 100% | pass |
| q6_k | 86,680,384 | 100% | pass |
| q8_0, re-quantized | 110,321,728 | 100% | pass |
| q8_0, upstream | 107,012,128 | reference | reference |

The cliff is between two and three bits, not between four and five: q3_k at 48,549,184 bytes, 55% below the upstream file, still returned every reference word with its original speaker, while q2_k moved 36 words to the wrong speaker in four segments. Eleven of twelve quantizations pass. The identity column is the stable result; the timing columns are not. Every row is a single run on one English, two-voice, clean and repeated fixture. It is not a multilingual evaluation, and every number is from a Windows x64 host and the CrispASR CPU backend. The IQ4 files are unweighted because `nemotron3_diar.cpp` does not install an importance-matrix collector. The Q5_K artifact was converted locally from the pinned Q8_0 with `crispasr-quantize` and four F32 carve-outs: the pre-encode projection, all eight head tensors, both subpixel-upsample tensors and the mel filterbank; the other 125 weight tensors are Q5_K.

```text
crispasr-quantize Nemotron-3-Diarization.q8_0.gguf Nemotron-3-Diarization.q5_k.gguf q5_k \
  --tensor-type '^encoder\.pre_encode\.proj\.weight$=f32' \
  --tensor-type '^head\.=f32' \
  --tensor-type '^subpixel_upsample\.=f32' \
  --tensor-type '^preprocessor\.=f32'
```

The ladder is published at https://huggingface.co/lrq3000/Nemotron-3-Diarization-GGUF with per-file SHA-256 values, conversion commands, F32 carve-outs and OpenMDW-1.1 attribution to NVIDIA's base model. In the app, the incremental speaker path resolves the selected file against its catalog by size and then verifies SHA-256, so only cataloged files run there; the ladder rows above were measured through the runtime's offline Sortformer CLI, which accepts any GGUF.

**Other evaluated candidates, not adopted.** LiteRT FP32 streaming Nemotron was set aside because it removes the CPU cost only by adding a new runtime, a 199 MB model and device-dependent GPU support; its FP16 variant changed speaker-cache frames and segment boundaries, so FP32 was the only parity-safe setting. pyannote plus CAM++ is about 31 MB and fast offline, but its meeting DER is roughly double Nemotron's (AMI 18.8 versus 9.25, DIHARD 21.4 versus 12.73) and it has no streaming path. The sherpa-onnx build already shipped by Mobile compiles diarization out, so it is not a drop-in reuse.

**Platform status and conditions.** Desktop: implemented as an optional catalog; Q8_0 remains the default, Q6_K the documented fallback, Q5_K optional and local-only because no published download exists. Mobile: implemented with RAM tiers below 8 GB q3_k, 8 to below 12 GB q4_k, 12 to below 16 GB q5_k, and 16 GB or more Q8_0, with a 10% kernel reserve and an explicit override. Conditions: a license-compatible model, catalog-verified bytes, and a measured identity gate. A smaller file is not accepted on size alone.

### 15. Normalize audio once before overlapping windows only when the measurement supports it

**What it does.** A one-time conversion to 16 kHz mono with a fixed source-frame mapping can replace per-window downmixing and resampling. The original recording stays at its original rate and channels. Desktop keeps source-rate PCM as the default and offers optional pre-normalization; Mobile captures at 16 kHz where the device supports it and uses a phase-preserving streaming resampler for other rates and channels.

**Why it helps.** Repeated conversion of overlapping windows moves and converts the same samples more than once. One conversion can reduce bytes and repeated work, but it also adds a conversion pass and can change decoder behavior; the end-to-end result must be measured, not inferred from a smaller request.

**Measured evidence.** Desktop's 24-second paired handoff experiment reduced request bytes from 5,376,060 to 896,060 and returned identical timed words, but median decode time rose from 4.285 s to 4.510 s before counting conversion. The experiment did not establish an end-to-end benefit, so source-rate windows remain the default. A separate 30-second Windows CPU regression with Parakeet Ultra Q8_0 and the repeated 48 kHz JFK phrase returned identical text with all 80 reference words, no replay and unchanged recorded PCM under both settings; it was a correctness check, not a latency comparison. Native Linux and macOS qualification is pending. Mobile captures at 16 kHz where supported and uses `StreamingResampler` for other rates and channels; the source documents do not record a phone latency comparison.

**Platform status and conditions.** Desktop: implemented as an optional setting, not the default. Mobile: implemented and used for non-16 kHz inputs. Conditions: the original audio and channels must be preserved; the conversion must be evaluated against the source-rate baseline for the selected model.

### 16. Encode retained audio progressively and reclaim source PCM only after a durable checkpoint

**What it does.** A low-priority encoder drains a growing on-disk spool while capture continues. It publishes durable encoded checkpoints, and a single reclaimer removes source PCM only after encoded coverage, completed source parts, committed recognition progress minus the complete recognition window, and consumer completion. A failed encoder preserves the original PCM and a mixed prefix/tail recovery path. Desktop encodes optional M4A live History in a background thread from the acknowledged journal; WAV remains the default. Mobile uses 30-second PCM parts when encoding and a bounded 32-part reclamation pass.

**Why it helps.** Long recordings can consume gigabytes before Stop. Progressive encoding bounds the retained footprint without putting the encoder on the capture or ASR path, and deferred reclamation keeps recovery authoritative.

**Measured evidence.** Mobile's 25.449125-second fixture produced 50.715 s of ASR-window wall time with compression off and 50.458 s with compression on, a -0.51% difference in that pair; across the initial and three diagnostic pairs the difference ranged -0.51% to +1.07%, and the final boundary-observed pair was +0.69%. Source, accepted and processed counts were 407,186 in both arms, and full accepted PCM SHA-256 was identical. The ON arm had 370,688 encoded source frames before capture Stop and recognized 70 words with zero reference edits; OFF recognized 72 with two insertions. A generated 16 kHz mono AAC fixture of 64,317 samples was packetized into the production journal and remuxed; FFprobe reported AAC-LC, 16000 Hz, one channel, 64 packets and duration 4.019813 s. A deliberately slower consumer left 1,086,400 samples backlogged while capture continued, and Stop drained all 1,120,000 source samples with every sample checked. Desktop's background AAC encoder produces a verified `track-N.m4a` from the journal, but the capture journal remains the recovery source during capture; the source documents do not record a Desktop reclamation-during-capture measurement.

**Platform status and conditions.** Desktop: partial. Background M4A encoding of retained live History exists; WAV is the default, and source-part reclamation during capture is not implemented. Mobile: implemented with a rolling PCM journal, encoded checkpoints and bounded reclamation. Conditions: a platform codec that passes qualification; Android MediaCodec and foreground-service rules; Desktop FFmpeg worker availability. No speed improvement is claimed from encoding.

### 17. Unload the idle resident model without disturbing capture or queued work

**What it does.** After the last recognition finishes or is cancelled, a configurable idle timer starts. Active recording and queued work keep the model loaded; an expired deadline may unload it. Downloaded model files remain, and the next transcription reloads the model. Desktop exposes Immediate, 5 min, 20 min, 1 h, 3 h, 24 h and Never, with 20 min as the default; Mobile exposes the same choices. Desktop shows N/A instead of the stored value when only an external command-line engine is available, because that engine releases its model after each call.

**Why it helps.** A resident model can be the largest idle memory cost. Unloading it after a bounded idle period returns RAM without deleting the model or forcing a re-download, while active work is protected.

**Measured evidence.** Mobile's 11 `ModelIdleAndroidTest` cases passed, including actual delayed expiry, concurrent sessions, pending load protection, cancellation and error cleanup, stale-timer reset, preference persistence, live policy changes, real worker process exit and on-demand replacement, and floating-microphone preservation. The unit suite includes seven deterministic idle-policy tests with durations up to 24 hours. Desktop uses the same seven choices and keeps a compatible bundled speech model in a single resident session until the deadline; queued or active work survives a deadline or selection change. No real 20-minute or 24-hour wall wait was run on either platform.

**Platform status and conditions.** Desktop: implemented for the bundled resident worker; the stored choice applies when a compatible bundled worker runs. Mobile: implemented for the recognition worker process. Conditions: a resident engine that can actually honor the timer; Android can still reclaim the process; Desktop's external CLI path cannot honor it.

### 18. Project remaining work from measured stage throughput and keep the display monotone

**What it does.** Each enabled stage keeps an audio-seconds-per-wall-second estimate. A conservative seed is used until a window is measured, and a measured window updates the estimate with an exponential moving average clamped to one quarter and four times the current value. Live ASR and live speaker work overlap, so their remaining wall time is the larger of the two; final ASR and final speaker work add serially. The displayed fraction is clamped and monotone within a take; a newly measured slow stage raises the remaining time immediately rather than moving the bar backwards.

**Why it helps.** A bar that sits near 90% and then jumps, or two surfaces that disagree about the remaining time, makes a wait feel unexplained. Stage-weighted projection shows the slower estimate before the final pass starts and keeps the display honest when conditions change.

**Measured evidence.** Desktop's controlled `finishing_estimate` run advanced four seconds of live audio at four-times speech and a speaker stage that slowed from 0.8 to 0.64 audio/wall after two seconds, then ran a one-second final ASR tail and a two-second final speaker replay at 0.64. Predicted versus actual remaining was 6.12 versus 6.81 s at 25% (10.0% error), 3.91 versus 4.54 s at 50% (13.8%), 2.27 versus 2.27 s at 75% (0%), and 0.00 versus 0.00 s at 100% (0%). The two early errors are the expected cost of learning a newly slower stage. The run is a controlled stage-clock measurement, not a model benchmark. Mobile's `FileTranscriptionProgress` publishes a qualified remaining time from the measured processing rate and `CaptureMetrics` publishes exact cumulative counters at the configured visual cadence; the source documents do not record a matched projection-error table for Mobile.

**Platform status and conditions.** Desktop: implemented in `finalization.rs` and shared by the HUD and workspace card. Mobile: implemented in `FileTranscriptionProgress` and `CaptureMetrics`. Conditions: stage instrumentation; a stage without progress data may time out but cannot be identified as a measured stall. The estimate does not predict how long the user will keep speaking.

### 19. Bound and coalesce presentation work instead of rebuilding the interface per audio callback

**What it does.** Audio callbacks update latest-value state; the presentation layer publishes at a configured maximum cadence and reuses unchanged snapshots. The waveform stores a fixed-size ring of levels and appends each new sample's energy once. Desktop schedules HUD-only frames from a fixed 16.7 ms grid, keeps a six-sample reserve ahead of the painted position, advances from a wall-clock anchor at the meter's 25 ms rate, and interpolates the envelope between measured levels. No app-wide animation timer rebuilds every surface.

**Why it helps.** Inference and UI contention is visible as stutter when every audio callback rebuilds the window. Coalescing and a bounded ring keep CPU work proportional to what the display can show, not to the audio callback rate.

**Measured evidence.** Mobile's deterministic test feeds 1,000 PCM callbacks over ten simulated seconds and observes 10 routine publications at 1 Hz, 100 at 10 Hz and 200 at 20 Hz, with all sample counts surviving. The waveform ring has 64 points, computes each callback's RMS once, appends in O(1), and rebuilds immutable snapshots only after new PCM. A two-hour 16 kHz WAV decode covered 115,200,000 samples in 720 windows and peaked at 6,821,432 bytes of Java heap. Desktop's HUD tests keep every frame step within 0.01 of the 0.667-sample step and prove the six-sample reserve keeps the scroll alive when a batch is late. The Windows A/B showed the same preview stuttering with OS animation effects off and scrolling smoothly with them on because the old OS check bypassed interpolation. These measure presentation work, not neural inference speed.

**Platform status and conditions.** Desktop: implemented in the Iced HUD and workspace; the specific frame grid and Tiny-Skia behavior are platform-specific. Mobile: implemented with `VisualRefreshRate`, `CaptureMetrics` and the Compose waveform ring. Conditions: a display refresh rate and a bounded audio meter; the platform renderer determines the achievable cadence.

### 20. Run independent background imports in parallel only when live work keeps priority

**What it does.** Desktop can admit one to eight independent import jobs, defaulting to one. Live speech stops admitting background jobs, and running imports yield between recognition windows while live work remains. Mobile processes one queued transcription at a time. The queue preserves order and drains the active work before starting the next.

**Why it helps.** Spare cores can finish a queue of files sooner, but parallel inference competes with capture and the active take. An explicit bound and live preemption capture the benefit without turning background work into interactive latency.

**Measured evidence.** The source documents do not record a measured throughput gain from parallel imports. Desktop's native admission witness shows the priority boundary: an in-flight call completed in 1.97 s, the active recording returned in 1.43 s, and the older queued import in 3.54 s. Desktop defaults to one background job; the user may choose up to eight. Mobile deliberately keeps one queued transcription at a time to protect phone CPU, memory and thermal headroom.

**Platform status and conditions.** Desktop: implemented as an explicit setting with live preemption. Mobile: not implemented; the one-at-a-time queue is a deliberate platform choice. Conditions: enough cores and memory for the chosen count; imports must never delay the active take or capture.

### 21. Offer smaller speech and speaker models and choose defaults from device memory

**What it does.** Expose a ladder of model sizes and, where the platform can detect it, choose a default from total device memory. Mobile's onboarding preselects Redux Q2_0 up to 1 GiB, Ultra Q4 above 1 GiB through 2 GiB, and Ultra Q8 above 2 GiB, with Ultra Q8 as the fallback; the speaker model follows the RAM tiers in the quantization item. Desktop exposes a catalog with F16, Q4_K and Q8_0 speech variants, among others, and the speaker ladder, but the user selects them explicitly.

**Why it helps.** A model that does not fit causes swapping, OOM or a failed load. A smaller variant can be the difference between a usable offline app and no transcription on a constrained device, at a measured speed and memory cost.

**Measured evidence.** Mobile's Q2_0 Redux artifact is 217,248,256 bytes; the compact TQ1_Q8_0 artifact is 159,121,504 bytes. Historical native-ARM results on a Huawei P40 Pro Plus, Android 10, four ASR threads and an 11-second JFK clip gave Q2_0 medians of 5,044 and 5,282 ms versus TQ1 medians of 5,756 and 5,769 ms. Q2_0 used about 130-170 MB more process PSS in those runs and adds about 58 MB to the download. In the same benchmark process, Q2_0 after TQ1 had a median of 8,213 ms versus 5,730 ms for TQ1 first; that exposes a switch-order effect and does not isolate a codec-speed difference or prove an allocator cause. App-level switch latency on native ARM remains unverified. Desktop's Ultra Q8_0 catalog artifact is 674,342,400 bytes; the Q4_K variant is 402 MB. The source documents do not record a matched Desktop RAM-tier trial.

**Platform status and conditions.** Desktop: catalog implemented; selection is manual. Mobile: implemented with RAM-based onboarding defaults and an explicit override. Conditions: accurate total-memory reporting (Android reports 7.4-7.8 GB on an 8 GB phone), a 10% kernel reserve on Mobile, and enough storage for the chosen file. Published model benchmarks do not establish performance on a particular phone.

### 22. Keep optimized CPU kernels and four threads until a measured alternative beats them

**What it does.** Use the runtime's optimized CPU kernels and the measured four-thread configuration for the pinned models. Do not switch to manual attention, fewer threads, or a new execution graph on the strength of a plausible microbenchmark. A graph-reuse or cache change is evaluated only after its cost is separated from neural compute.

**Why it helps.** Thread count and kernel choice interact with the model, the machine and thermal limits. A change that looks faster in isolation can lose on the complete workflow or change results.

**Measured evidence.** Mobile's manual-attention screen took 215.469 s versus 146.951 and 148.960 s for the bracketed baseline; two threads took 317.622 s versus the four-thread baseline. CPU flash attention was already enabled by the native default and the ggml kernels were compiled optimized; the single manual-attention run did not establish a gain. Desktop's measured CrispASR configuration uses four CPU threads; the source documents do not record a Desktop thread sweep. The speaker cache-maintenance routine was 0.062 s of a 212.330 s diarization run, while the transformer stage was 211.192 s (99.46%), so optimizing cache maintenance first would barely affect total time. Graph preparation and a deeper KV cache were not isolated by the available callbacks; bounded graph reuse remains a candidate to measure, not an adopted change.

**Platform status and conditions.** Desktop: four CPU threads in the measured configuration; no independent thread sweep. Mobile: four ASR threads and four speaker threads in the measured profiles. Conditions: ARM translation versus native x64, pinned model and kernel revision, and thermal state. Physical ARM profiling is needed before attributing emulator timings to a particular kernel or selecting a phone-wide thread policy.

## Mobile-specific optimizations

These items are implemented or measured on Mobile and do not translate to Desktop. Each item states why the Desktop implementation cannot use the same mechanism, even when the underlying principle is recorded in the Common section.

### M1. Use Android's bounded capture writer, emergency overflow block and private spool

**What it does.** [`RecordingPipeline`](../app/src/main/java/io/github/lrq3000/utterlane/asr/RecordingPipeline.kt) starts capture alongside model preparation and persists PCM through a bounded writer queue. One emergency block slot retains the block that detects writer-queue overflow, then capture stops and the writer drains. History-off recordings still receive a private spool; success deletes temporary audio after readers close, while failure, cancellation or interruption preserves it for recovery. One sequential reader handle per WAV part uses bounded reusable byte buffers. The [recording-first verification](qa/recording-first-backpressure.md) records the original failure and the final checks.

**Why it helps.** Android capture callbacks arrive on a real-time thread and cannot wait for inference or storage. A bounded queue and a private spool keep the microphone path independent of model readiness and give crash recovery a source.

**Measured evidence.** The 24-minute, 48 kHz stereo baseline ran out of memory at a 32,784-byte allocation with 26,296 free bytes. The bounded pipeline completed the same source with 144 ownership intervals, 23,040,000 samples at 16 kHz, a 192,000-sample maximum inference input, text at 22% of source progress, and a 30,398-byte transcript. A deliberately slow consumer left 1,086,400 samples backlogged while capture continued; Stop drained all 1,120,000 source samples with every sample checked. The change passed 275 JVM tests and 8 scoped Android tests on API 28, including absent-model capture survival and Stop during blocked preparation plus delayed speaker finalization.

**Why it does not translate to Desktop.** Desktop uses a Rust capture store with numbered journal parts and its own retention and recovery contract. Android's `AudioRecord`, foreground microphone service, private spool and history-off lifetime are platform-specific. The general bounded-writer principle is in Common item 2; this implementation cannot be shared.

### M2. Cap Compose visual refresh and keep the waveform ring bounded

**What it does.** Appearance exposes 1/2/5/10/20/30/60/90/200 Hz maximum visual refresh, default 60. [`CaptureMetrics`](../app/src/main/java/io/github/lrq3000/utterlane/asr/CaptureMetrics.kt) publishes exact cumulative counters at the configured cadence with immediate control and error states and Hz-scaled monotonic deadlines that skip obsolete slots rather than queuing catch-up work. The waveform calculates each callback's RMS once, appends to a 64-point ring in O(1), and rebuilds immutable snapshots only after new PCM; unchanged snapshots are reused.

**Why it helps.** A Compose recomposition per audio callback competes with inference and can starve the UI. A capped cadence and a fixed ring keep work proportional to what is visible and bound memory for long sessions.

**Measured evidence.** The deterministic test fed 1,000 PCM callbacks over ten simulated seconds and observed 10 routine publications at 1 Hz, 100 at 10 Hz and 200 at 20 Hz, with all sample counts surviving. The two-hour 16 kHz WAV decode covered 115,200,000 samples in 720 windows and peaked at 6,821,432 bytes of Java heap. These measure presentation work, not neural inference speed or phone latency.

**Why it does not translate to Desktop.** Desktop uses Iced and a HUD-local 16.7 ms frame grid with a six-sample reserve; the Compose state model, `VisualRefreshRate` setting and Android visual cadence controls do not exist there. The general coalescing principle is in Common item 19.

### M3. Encode rolling capture with a durable journal and bounded PCM reclamation

**What it does.** When compression is enabled, capture writes 30-second PCM parts and a low-priority `:archive` worker drains the growing spool through MediaCodec before capture closes. Durable encoded checkpoints gate a single-reclaimer boundary; the parent reclaims only after a nontruncated journal, completed source parts, committed ASR progress minus the complete recognition and context window, and durable encoded coverage. Reclamation is limited to 32 parts per pass. A failed encoder switches the active spool to PCM preservation; a mixed prefix and tail is repaired by a codec-free remux on first access. `DiskIndexedAudioMp4` avoids MediaMuxer's growing in-memory sample index with bounded journal passes, one `mdat` chunk, a streamed `stsz` table and run-length `stts` durations. The [progressive compression report](qa/progressive-compression-2026-10.md) and the [final archival report](qa/progressive-archival-final-2026-10-11.md) record the contract.

**Why it helps.** Encoding during capture bounds the disk footprint of a long recording without making the encoder a prerequisite for capture or ASR. Durable checkpoints and a single reclaimer prevent a crash from deleting the only copy of unprocessed audio.

**Measured evidence.** The 25.449125-second within-build pair produced 50.715 s compression-off and 50.458 s compression-on of ASR-window wall time, with 407,186 source, accepted and processed samples in both arms and identical accepted PCM SHA-256. The compression-on arm had 370,688 encoded source frames before Stop and recognized 70 words with zero reference edits; compression off recognized 72 with two insertions. The 64,317-sample AAC fixture produced a valid 64-packet AAC-LC container at 16000 Hz mono with duration 4.019813 s. The implementation passed 1,090 JVM tests and 24 distinct Android functional cases at the final integrated milestone. No speed improvement is claimed from encoding; the small single-pair differences are emulator noise.

**Why it does not translate to Desktop.** Desktop's live History compression is optional M4A encoding from the acknowledged journal in a background thread, with WAV as the default and imports read in place. Desktop does not reclaim source parts during capture; its capture journal remains the recovery source. The Android MediaCodec and MediaMuxer contract and the foreground archive worker are not portable. The general progressive-encoding principle is in Common item 16.

### M4. Isolate recognition and archival in Android worker processes with foreground-service and sleep-aware budgets

**What it does.** Recognition runs in a private worker process; archival runs in a separate `:archive` worker. The parent owns foreground-service types (`mediaProcessing` on API 35+, justified `specialUse` on API 34, and `dataSync` below that for local processing), notification progress, durable cancellation and late-callback fencing. `AwakeDeadline` counts awake time rather than wall time; expired deadlines are rechecked when the device wakes without waking it solely to unload. A bounded `JobScheduler` cleanup handles finite audio and text expiry.

**Why it helps.** Android can kill or freeze the app process, and a native model can hang. A separate worker keeps a failure or hang from taking down capture and the UI, and awake-time accounting avoids counting device sleep as processing time.

**Measured evidence.** Mobile's 11 idle tests include real worker process exit and on-demand replacement. The diarization worker completed a 133,586 ms awake request with a 45-second stall budget and no absolute cap, and the final transcript tail survived. The archive-worker tests cover real isolated-worker IPC, durable output before source close, verified worker stop, continued PCM writes, and decoding all mixed recovery parts without missing or duplicated samples. These are emulator and API 28 checks, not Android 14+ or physical-phone guarantees.

**Why it does not translate to Desktop.** Desktop uses a supervised child process, a tray and HUD, and native OS scheduling. Android foreground-service types, `JobScheduler`, doze and wake-lock semantics do not exist there. The general failure-isolation and progress-deadline principles are in Common items 7 and 8.

### M5. Select the speech and speaker model from Android total memory

**What it does.** Fresh onboarding preselects Redux Q2_0 up to 1 GiB, Ultra Q4 above 1 GiB through 2 GiB, and Ultra Q8 above 2 GiB, with Ultra Q8 as the fallback. The speaker model follows total RAM: below 8 GB q3_k, 8 to below 12 GB q4_k, 12 to below 16 GB q5_k, and 16 GB or more Q8_0, with a 10% kernel reserve because an 8 GB phone reports 7.4-7.8 GB. An explicit choice is stored and overrides the automatic one until the user restores automatic. A stored id that is no longer offered degrades to the automatic variant.

**Why it helps.** Android devices span a wide RAM range, and a model that does not fit fails or swaps. A RAM-based default makes the first run usable without asking the user to understand quantization, while preserving an override.

**Measured evidence.** The Q2_0 and TQ1 native-ARM comparison and the speaker ladder in [the development guide](development.md#recognition-backends-and-models) are the measured basis. Q2_0 is 217,248,256 bytes and TQ1_Q8_0 is 159,121,504 bytes; the 11-second JFK medians were 5,044/5,282 ms for Q2_0 and 5,756/5,769 ms for TQ1, while Q2_0 used about 130-170 MB more process PSS. On the 4,137,041,920-byte emulator, the app selected q3_k automatically; q6_k downloaded, verified and labeled a two-speaker fixture. These are emulator or historical native-ARM observations, not phone guarantees.

**Why it does not translate to Desktop.** Desktop exposes a model catalog but leaves selection manual; it does not use Android total-memory tiers. Desktop machines have different memory reporting and a user who manages model files directly. The general smaller-model principle is in Common items 14 and 21.

### M6. Capture at 16 kHz where supported and convert other inputs once

**What it does.** Mobile captures at 16 kHz where the device supports it. Other rates and channels pass through a phase-preserving streaming resampler before recognition; native-default samples bypass conversion. The original recording keeps its actual format, and ASR staging is a separate normalized copy only for non-native input.

**Why it helps.** Avoiding a conversion pass on the common path saves work. A phase-preserving streaming converter for other inputs avoids discontinuities at buffer boundaries and repeated conversion of overlapping windows.

**Measured evidence.** The source documents record the implementation and the shared pipeline tests, not a phone latency comparison. Desktop's 24-second paired trial found that one-time 16 kHz conversion reduced request bytes from 5,376,060 to 896,060 but raised median decode time from 4.285 s to 4.510 s before conversion, so it did not establish an end-to-end benefit. Desktop keeps source-rate PCM as the default and offers optional pre-normalization. Mobile's capture format and `StreamingResampler` are exercised by the recording pipeline and format tests.

**Why it does not translate to Desktop.** Desktop defaults to moving original-format PCM to CrispASR and offers pre-normalization only as an option; its measured trial did not show a decode speedup. The Android capture rates, `AudioRecord` behavior and streaming resampler are platform-specific. The general normalize-once principle is in Common item 15.

### M7. Keep long history and playback work bounded with keyset paging and part addressing

**What it does.** `HistoryIndex` keeps visible metadata in creation-time and ID order with bidirectional keyset pages in O(log n + page size); pins do not change the creation key. `HistoryViewModel` uses 30-row pages, six-row prefetch and a 90-row cache target. Transcript previews project at most 160 characters and read on IO under a lease. `AudioPlaybackController` uses Main-thread owner tokens, read leases, audio focus, coalesced native seeks and O(1) hourly-part timeline addressing; playback updates only its own UI state and stops polling while paused. The [development guide](development.md#streaming-and-long-sessions) records the design.

**Why it helps.** A long history or a multi-hour recording otherwise turns scrolling, previewing and seeking into full scans or large allocations. Bounded pages and constant-time part addressing keep the UI responsive and memory bounded.

**Measured evidence.** The source documents record the paging and playback design and the long-session tests, not a frame-time distribution. The two-hour 16 kHz WAV decode covered 115,200,000 samples in 720 windows; the 24-minute source produced a 30,398-byte transcript. The history tests cover keyset paging, lease-protected readers and playback and seek controls.

**Why it does not translate to Desktop.** Desktop's library, retention and playback paths are Rust and Iced and use a different data model; AndroidX Paging, Compose state and the Android audio-focus and MediaPlayer contract do not exist there. The general bounded-working-memory principle is in Common item 2.

# Utterlane developer guide

[Back to README](../README.md) · [User guide](user-guide.md) ·
[Contributing](../CONTRIBUTING.md)

## Build from source

### Requirements

- OpenJDK 21, Android SDK platform 37 (`platforms;android-37.0`), build tools `36.0.0`, Android NDK
  `28.2.13676358`, CMake `3.22.1` (including Ninja).
- Python 3.11.8+ and Git for pinned native-source preparation.
- AGP `9.2.1`, Kotlin/Compose compiler `2.4.21`, and Gradle `9.4.1` via the
  SHA-256-pinned wrapper. AGP supplies built-in Kotlin integration; the explicit
  KGP classpath selects the newer matching compiler without a Kotlin Android plugin.

All Android modules (including the standalone sherpa AAR helper) compile against
API 37. The app still targets API 36 and supports API 26+. SimpleStorage `3.1.0`
requires compile SDK 37; its AndroidX/coroutines dependencies are aligned in the
app build. This does not change the pinned native engines or model revisions.

Set `JAVA_HOME` and `ANDROID_HOME` to **absolute paths** for your installation.
The first build needs network access to retrieve dependencies and source code.
Run the following commands from the repository root:

```bash
# Build the sherpa-onnx Kotlin/JNI AAR from pinned source.
# ONNX Runtime is a SHA-256-verified official Maven Central dependency.
python tools/build_sherpa.py

# Prepare pinned CrispASR and transcribe.cpp sources (each with its own ggml).
python tools/prepare_native.py
./gradlew assembleDebug

# Optional: install on your selected Android target.
adb -s YOUR_DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows, use `gradlew.bat`; the same Python native builder works on Windows
and Linux. Build release artifacts with `./gradlew assembleRelease bundleRelease`.
They are unsigned unless the four documented signing environment variables are
provided. See the [signing guide](distribution/README.md#signing-and-github-releases).

## Tests

```bash
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest

# After installing the app and instrumentation APK, run a focused device test.
adb -s YOUR_DEVICE_SERIAL shell am instrument -w \
  -e class io.github.lrq3000.utterlane.CapturePanelAndroidTest \
  io.github.lrq3000.utterlane.test/androidx.test.runner.AndroidJUnitRunner
```

Integration tests involving recognition require the appropriate local models
and speech fixtures; see the [QA notes](qa/README.md). Use normal incremental
builds rather than clearing build caches for every test run.

## Architecture

```text
Microphone / shared file / watched folder
                  ↓
        PCM capture or audio decoding
                  ↓
    Bounded transcription windows → private recognition worker
                  ↓                    (sherpa-onnx / CrispASR / transcribe.cpp)
        Custom word corrections
                  ↓
   Keyboard / focused field / transcript preview and export
```

First-party code lives in `app/src/main/java/io/github/lrq3000/utterlane/`:
`asr/` handles models and recognition, `service/` and `ime/` provide text-input
surfaces, `home/` owns the launcher/workspace, `transcribe/` handles files, `history/` manages optional recordings,
and `settings/` and `ui/` provide the interface. Native glue is in
`app/src/main/cpp/`; [native dependency notices](../app/src/main/assets/native-licenses.txt)
are also included in the APK.

### Home ownership and shared presentation

`HomeActivity` is the launcher and post-onboarding destination. Settings is a
subactivity; replayed onboarding returns there. `HistoryActivity` is a thin Home
host selecting an initial history tab, retaining legacy internal-navigation and
cleanup-launch markers. Separate cached pagers/saveable tab states retain positions;
the primary navigation is outside each scrolling page.

The application-owned `HomeController` and foreground `HomeSessionService` outlive
activity recreation. `HomeCaptureOwner` serializes start/early-Stop/finalization.
An attempt replaces useful prior work only after writer-published PCM or committed
text exists. File candidates use the existing dialog model to copy once, validate
authoritative ownership under history/source guards, atomically promote, then retire
the prior owner. Missing/empty/revoked input never replaces the prior workspace.
Only one candidate is retained, and no repository guard waits for Main.

`HomeJournal` persists stable IDs and constant-size independent result metadata;
contents stay on disk. Unknown/epoch timestamps differ, and live checkpoints retain
actual committed-label state before the microphone finalizer. Hydration cannot erase
that evidence. Explicit dismissal and confirmed scoped deletion remain authoritative.
Fresh Keep publication, provenance migration and delete revalidation share existing
publication guards; canonical-path cache leases cover Android data-directory aliases.

Home and existing recording surfaces use `ui/WaveformButton`. Home and dialog D use
the same bounded `TranscriptPager`/continuous reader and full-store leased transfer
actions. File progress reuses main's completed-PCM footer/qualified ETA; Bluetooth
caption/warnings reuse `AudioInputText`. These are shared presentation/ownership
adaptations, not another recognition engine. See [Home QA](qa/blue-notebook-home.md)
and the [main-first integration checklist](qa/home-latest-main-integration.md).

### Onboarding module

`onboarding/` contains the native first-launch guide. `OnboardingContent` owns
ordered, stable page descriptors; `OnboardingFlow` owns conditional navigation.
The ViewModel combines a separate onboarding DataStore with `OnboardingServices`.
Only `AppOnboardingServices` depends on the app's existing model managers,
preferences, capture factory and optional services. Android activity-result
handoffs live in `OnboardingActivity`; pages consume snapshots and typed actions.

Add/reorder informational pages in the registry and provide the matching renderer;
keep model identities and capability integration in the adapter. The four named
model cards use stable catalog IDs, so changing the app's default cannot silently
relabel a different engine as Parakeet Ultra. Current custom models remain usable
when replaying the guide.

Local vector resources and `assets/onboarding/` are independent of the website.
`python tools/fetch_onboarding_sample.py --check` verifies the bundled audio
offline. Regeneration additionally uses FFmpeg and downloads the hash-pinned
Commons source; neither tool is a runtime or Android-build dependency. See
[onboarding verification](qa/onboarding.md) for test and emulator details.

### Streaming and long sessions

Utterlane processes microphone audio while capture continues and delivers
completed text segments. The Parakeet v3 backend uses **simulated streaming over
an offline model**, with context around bounded windows of at most 12 seconds per
inference call. This is segment-by-segment output, not a promise of instantaneous
word-by-word results. Latency depends on pauses, model, and device speed;
recognition near segment boundaries can differ from a single whole-recording pass.

The consolidated optimization record, including cross-platform status and measurements, is [performance.md](performance.md).

`RecordingPipeline` starts capture alongside model preparation and persists PCM
through a bounded writer queue, independent of inference speed. Its disk-backed
backlog is also used with history disabled. The processor follows a conflated
saved-sample watermark using a lease-protected sequential WAV reader. Inference
failure is an outcome, not cancellation of capture/writing. Stop drains ordered
recognition and all enabled speaker-label work. Cancellation drains accepted writer
blocks; explicit user discard then deletes temporary work, while unexpected owner
interruption preserves it. A single emergency block slot retains the
block that detects writer-queue overflow, then capture stops and the writer drains.

Audio is approximately **115 MB per hour**, split into hourly PCM16 WAV parts.
Recovery metadata is written before the first sample and survives process death.
Live history-off successes are deleted unless their caller explicitly retains the
current working result; Home opts into that lifetime. Temporary dialogs retain their sources
through retries; ordinary Back hands eligible work to history and asks before
policy-driven loss. Explicit Home Reset/replacement retains its retirement semantics.
Saved recovery audio expires normally.
Encoded shared inputs are copied once without owning/deleting the sender's original.
Persisted discard markers prevent resurrection after a crash during deletion.

`RecordingHistory` and `TranscriptHistory` have independent data and policies.
`RetentionIndex` orders only eligible unpinned metadata; candidate checks are O(1)
after index updates and do not scan file contents. Manual saves pin stable item/
attempt IDs. Unpin starts a new reference time, and Immediate unpins carry a
persisted launch-token hold. `HistoryCleanupCoordinator` releases those holds only
at user entry, coalesces IO requests and never simulates app close. `JobScheduler`
uses separate audio/text jobs for finite durations, preserving unchanged schedules.
Temporary, pinned and actively viewed items are absent from the expiration index.
View leases protect the current result while the user chooses Discard/Pin/Go back,
but never prevent explicit deletion. Persistent `recovered` properties on audio,
transcripts and working sidecars are independent of pending recovery/notification
state; old failure/interruption metadata migrates without mislabeling normal
temporary results. `DialogExitRetention` rechecks identities/policy after joining
the producer and saves text before releasing input. Audio reader
leases can derive a reader after expiry becomes due without authorizing new readers.

Home and `HistoryActivity` host the Audio history and Transcripts destinations
using D-style rows, passive pin indicators and a shared branded header. `HistoryIndex` keeps
visible metadata in creation-time/ID order, with bidirectional keyset pages in
O(log n + page size); pins do not change the creation key, and leased deletions leave
the visible index immediately. `HistoryViewModel` uses AndroidX Paging 3.3.6 with
30-row pages, six-row prefetch and a 90-row cache target. Source invalidation
refreshes around the visible anchor, while activity recreation retains the same
cached window. Only visible date labels use the current UI locale; transcript
previews select the first nonblank line from at most 4096 characters, project at
most 160 characters, and read on IO under a lease. Internal
history/detail navigation preserves the cleanup launch token. Legacy Settings
recovery intents route once to the new audio destination.

`TranscriptionDialogModel` retains source ownership and per-attempt results across
activity recreation. Transcript-origin viewers never own their linked audio.
Completed attempts can be copied into independent no-backup text history; cached
working text and granted export snapshots keep their separate cleanup lifetimes.
`DialogAudioActions` owns private imports and bounded URI/file exports. The shared
`AudioPlaybackController` uses Main-thread owner tokens, read leases, audio focus,
coalesced native seeks and O(1) hourly-part timeline addressing. Playback updates
only its own UI state and stops polling while paused.

`WaveformHistory` calculates each nonempty microphone callback's RMS once and
appends its normalized level to a 64-point ring, matching the original waveform.
The ring advances on input even between visual publications: the refresh cap must
not impose an audio-time aggregation bucket or stretch the waveform's time scale.
Memory is bounded; processing is O(samples), insertion O(1), and immutable 64-point
snapshots are rebuilt only at publication after new PCM. Unchanged snapshots are
reused. `CaptureMetrics` publishes exact cumulative counters at the
configured visual cadence (1/2/5/10/20/30/60/90/200 Hz; default 60), with immediate
control/error states. Hz-scaled monotonic deadlines avoid fractional-period drift
and skip obsolete slots rather than queuing catch-up work. `VisualRefreshRate`
centralizes defaults, validation and timer intervals across presentation surfaces.
File percentage and preview updates use latest-value state and one presentation
owner, rather than allocating a UI coroutine for every decoder callback.

Long-session handling uses bounded audio queues, chunked decoding, cancellation,
and recoverable completed transcripts. Temporary text files support long
transcripts and recovery. See the [privacy policy](../PRIVACY_POLICY.md) for data
retention details.

### Model lifecycle

The idle countdown starts after the last transcription finishes or is cancelled,
or after loading a model without transcribing. Active recording and processing
keep the model loaded. Changing the timeout applies to time already spent idle.

Unloading keeps downloaded model files and microphone services available; the
next transcription reloads the model automatically. **Immediate** also skips
startup auto-loading. **Never** disables automatic unloading, although Android
can still reclaim the app process. Sleep counts toward inactivity; expired
deadlines are rechecked when the device wakes without waking it solely to unload
the model. See [user-facing memory settings](user-guide.md#model-memory).

## Recognition backends and models

| Model | Runtime | Approximate model download |
| --- | --- | --- |
| NVIDIA Parakeet TDT v3 | sherpa-onnx / ONNX INT8 | 670 MB |
| Moondream Parakeet Ultra | CrispASR / GGUF Q8_0 or Q4_K | 674 MB or 402 MB |
| Moondream Parakeet Redux | CrispASR / GGUF Q8_0 or Q4_K | 674 MB or 402 MB |
| Moondream Parakeet Redux — onboarding default up to 1 GiB RAM | CrispASR / GGUF Q2_0 | **217.2 MB** |
| Moondream Parakeet Redux — compact native ternary | transcribe.cpp / TQ1_Q8_0 | **159.1 MB** |

The CrispASR Redux GGUF conversions are not the original 178 MB Photon packing,
and published Photon benchmarks do not establish their performance on your phone.
The Q8 alternatives have on-emulator inference coverage; Q4 variants share the
backend but have not received a separate on-device inference run.

### Native ternary Redux

The **Redux TQ1_Q8_0** option retains its ternary encoder in RAM using
transcribe.cpp's native ternary kernels. Q8_0 applies only to the remaining dense
parameters. This prioritizes compact memory over the engine's faster expanded
CPU layout. Its download is pinned and verified; it has separate storage and
does not replace the existing Redux options. Total process RAM is greater than
the download size because decoding, activations and application state also use
memory. See [native ternary QA](qa/redux-native-ternary.md) for measurements.

### Standard Q2_0 Redux

The Q2_0 model on CrispASR reuses standard ggml blocks. [CrispASR PR 624](https://github.com/CrispStrobe/CrispASR/pull/624) repacks the existing ternary encoder codes and FP16 scales; Android pins `38c32262b68f17d1cc5da18b86c0f1f89685f62d`, containing both PR commits and the default-download update. `tools/prepare_native.py` checks the ggml gitlink `7c0a9284329b168cf29642b5c6b4b47abf6094b2` and c2pa-audio `e40329b83f16f67bb5ddc7bb13ae18de0a9376fc`; the latter supplies a compile-time SHA-256 header with the signer still off. Android builds CrispASR from these sources; the existing sherpa AAR and its cache are separate.

The published [GGUF](https://huggingface.co/cstr/parakeet-redux-GGUF/resolve/da543757/parakeet-redux-q2_0.gguf) is 217,248,256 bytes with SHA-256 `227c2a59d5bb7f543edfe40fda44b380c8e7100f2409468029be99fc9b0caaf9` and 264 Q2_0 tensors (169,869,312 bytes). Utterlane checks the size and digest before publishing the local model. The short commit `da543757` resolved during download; the full Hugging Face revision was not independently verified. Source: [Moondream Parakeet Redux at `2bf128600aac4b16946f7ed8372e56117fe5e23b`](https://huggingface.co/moondream/parakeet-redux/tree/2bf128600aac4b16946f7ed8372e56117fe5e23b), derived from NVIDIA Parakeet v3, [CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/); converted with the PR 624 converter.

Historical native-ARM results from the Redux comparison (Huawei P40 Pro Plus, Android 10, four ASR threads, 11-second JFK clip): fresh-process Q2_0 run medians were 5,044 and 5,282 ms; TQ1 medians were 5,756 and 5,769 ms. Q2_0 used about 130–170 MB more process PSS in those runs and adds about 58 MB to the download. In the same benchmark process, Q2_0 after TQ1 had a median of 8,213 ms versus 5,730 ms for TQ1 first. That difference exposes a switch-order effect; it does not isolate a codec-speed difference or prove an allocator cause. App-level switch latency on native ARM remains unverified. LDPlayer ARM translation is valid for functional checks only.

On LDPlayer (Android 9, API 28), the 11-second JFK clip transcribed fully on Q2_0, TQ1 and Redux Q4_K with the normal worker pipeline. Ultra Q8_0 and Q2_0 also transcribed the full clip when the test kept it in one window; normal windowing omitted the final “country” on the observed Ultra run. The one-window test isolates the effect of chunking; it does not establish whether the normal-window result differs from the previous engine. The emulator's certificate trust failed before the in-app download received any data, so inference ran with independently SHA-256-verified weights.

**Maintenance:** TQ1 and its transcribe.cpp backend remain supported. Q2_0 on CrispASR needs neither the custom `TQ1_G128` ggml patch nor a second engine; the app retains both while it offers TQ1. Consider removing TQ1/transcribe.cpp only if maintaining the patch or second engine becomes disproportionately costly. The replacement path is Q2_0 on CrispASR, with explicit disclosure and a data-safe migration. This release retains saved selections, both download directories, and existing recordings and transcripts. An older install that implicitly used an already-installed Ultra Q8_0 can continue offline without a new download.

### Custom models

GGUF and legacy Whisper GGML models use CrispASR's generic session dispatcher.
Models requiring an explicit audio tokenizer/codec (such as MiMo-ASR) need the
companion assigned during import; other models use automatic sibling discovery.
Original filenames are preserved in private storage; **Load** checks native
compatibility and runs a warm-up.

A model supported upstream still needs the correct converted weights, companions,
and enough device memory. Missing companions are not downloaded implicitly.
TTS/music models are not speech-input models. Custom models currently use disjoint
audio chunks so models without word timestamps cannot duplicate overlapping text.
See the [custom-model import steps](user-guide.md#custom-models).

### Speaker diarization

Speaker labels use the separate NVIDIA Nemotron-3-Diarization model. Diarization
works alongside the original ONNX Parakeet v3; no migration or replacement
download of that speech model is needed.

A specified speaker count constrains persistent output identities using all
native-channel evidence; it does not force nonexistent speakers or perform an
offline global re-clustering pass. Fixed-one mode bypasses native diarization.
Speaker IDs belong to one recording, and uncertain speech can be labeled
**Unknown speaker**. Settings changes take effect on the next recording.

#### Speaker quantization ladder

The speaker model ships as one card listing every passing quantization of the
same checkpoint. The ladder was measured end to end on a 70.8 s two-speaker
fixture; q2_k confused speakers on 36 of 132 words and is not offered.

| Quant | Bytes | Status |
| --- | --- | --- |
| q3_k | 48,549,184 | passing |
| iq4_xs | 58,463,296 | passing |
| iq4_nl | 61,513,792 | passing |
| q4_0 | 61,513,792 | passing |
| q4_k | 61,513,792 | passing |
| q4_1 | 67,614,784 | passing |
| q5_0 | 73,715,776 | passing |
| q5_k | 73,715,776 | passing |
| q5_1 | 79,816,768 | passing |
| q6_k | 86,680,384 | passing |
| q8_0 (upstream NVIDIA) | 107,012,128 | reference |

The ladder artifacts live in
[lrq3000/Nemotron-3-Diarization-GGUF](https://huggingface.co/lrq3000/Nemotron-3-Diarization-GGUF);
their sizes and SHA-256 digests are pinned in `asr/DiarizationModel.kt`. The
Q8_0 slot keeps NVIDIA's official upstream artifact and the original
`nemotron-diarization` id, so an existing installation keeps working at
`models/nemotron-diarization` without a re-download. Each other quant installs
into its own `models/nemotron-diarization-<quant>` directory, so switching
variants never overwrites the file in use.

The automatic variant follows device RAM: below 8 GB q3_k, 8 GB up to below
12 GB q4_k, 12 GB up to below 16 GB q5_k, 16 GB or more Q8_0. The comparison
allows a 10 % kernel reserve, because `ActivityManager.MemoryInfo.totalMem`
reports 7.4–7.8 GB on an 8 GB phone. Total memory is read once per process
(`util/DeviceMemory.kt`). An explicit choice is stored in DataStore under
`speaker_model` and always overrides the automatic one until the user restores
the automatic choice. A stored id that is no longer offered degrades to the
automatic variant instead of failing.

Downloads are two-phase: the file is transferred into its own directory and
digest-verified while the current variant stays active, and only then does it
become the selection. A failed or cancelled transfer leaves speaker labeling on
the variant that already worked.

Streaming labels are emitted at the existing audio segment boundaries, with
lookahead and additional inference work. Device throughput determines whether
processing keeps up with recording. Custom models without exposed word timings
retain their ordinary disjoint ASR windows when diarization is enabled. The
generic JNI bridge preserves available word timings; models without usable
timings receive explicitly coarse/unknown attribution rather than another ASR
pass on tiny speaker slices.
See [speaker-label settings](user-guide.md#speaker-labels).

Runtime tuning is centralized in `settings/RuntimeOptions.kt`, validated on
persistence and IPC boundaries, and snapshotted per operation. Native diarization
uses a bounded persistent stream; catch-up merges already-buffered steps. The
checked source adaptation in `tools/native_stream_options.py` adds context
controls, genuine completed-work callbacks, and an explicit failure status.
Opaque native operations retain configurable fallback budgets. See
[recovery QA](qa/diarization-recovery.md) for acoustic evidence and limitations.

### User-added models from Hugging Face

Settings → Speech → **Add model from Hugging Face** resolves a repository card
and stores its GGUF files as one model with one quant per file. The feature is
Settings-only by design: the onboarding wizard keeps its short list.

The Hub access lives in `hub/` and depends on the already pinned OkHttp:

- `HubUrl` accepts only `https://huggingface.co/owner/repository` links
  (optionally a `/tree`, `/blob` or `/resolve` page link) and rejects other
  hosts, schemes, credentials, ports and site routes.
- `HubResponseParser` reads `?blobs=true` defensively. A file without a
  published LFS SHA-256 is kept with a null digest and refused by the import
  policy rather than downloaded unverified.
- `HuggingFaceHub` follows redirects explicitly so every hop stays on a
  Hugging Face host, retries 429/5xx at most twice, and sends no token. This
  build has no field for one, so gated repositories are reported as gated.
- `HubImportPolicy` caps a repository at 16 variants, 3 GB per file and 8 GB in
  total.

The repository id, license, revision and the full parsed catalog (quant name,
file name, size, digest, revision-pinned URL) are persisted under
`models/groups/<id>.properties`, so the card, its readiness states and the
download URLs keep working with no network afterwards. A damaged or hand-edited
record fails closed and is ignored.

A downloaded repository file must be a readable GGUF whose
`general.architecture` this app can run before it may be published:
`asr/GgufHeader.kt` reads only that key with bounded counts, lengths and
file-length checks. The allowlist is the Parakeet/Nemotron speech families the
app actually ships a backend for; anything else is refused by name and the
downloaded bytes are reclaimed. Legacy single-file folder imports are unchanged:
the user picked that exact file and the loader reports its own error.

User-added models appear in the same Speech list as native ones, marked
**User-added**, and removing one only deletes directories derived from that
group's id. Native catalog directories have stable ids that never start with a
`custom-` group id.

The emulator validation for this feature used LDPlayer (Android 9, API 28,
x86_64 with ARM translation) with independently SHA-256-verified weights pushed
to the guest; **LDPlayer ARM translation is valid for functional checks only**,
and its timings are emulator timings, not phone performance.


## Distribution and project identity

Utterlane uses the application ID `io.github.lrq3000.utterlane`. It installs
separately from its predecessor: settings, model files, recording history, and
permissions do not migrate automatically.

Store publishing under this new identity is separate from upstream distribution;
the presence of Fastlane metadata does not mean a Google Play or F-Droid listing
is live. Follow the [release and store submission guide](distribution/README.md).

## Development roadmap

- Quick Settings tile, home-screen widget, and word-correction import/export.
- Hotword boosting when the selected recognition backend/model supports it.
- Broader physical-device performance measurements and Q4 inference coverage.

For current user-facing limitations, see [compatibility](user-guide.md#compatibility).
Original brand artwork, generated exports, and regeneration instructions are in
the [design document](design/utterlane-branding.md).

## Dependency acknowledgments

Speech recognition builds on [NVIDIA Parakeet](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3),
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx),
[CrispASR](https://github.com/CrispStrobe/CrispASR), transcribe.cpp, and ggml.
Models and third-party libraries retain their own licenses. The NVIDIA Parakeet
v3 model is CC-BY-4.0; the ONNX conversion is provided by
[csukuangfj](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8).
See the [bundled native notices](../app/src/main/assets/native-licenses.txt).

Utterlane is licensed under [Apache-2.0](../LICENSE). Copyright notices for
upstream contributors are retained; Utterlane contributions are copyright 2026
**Stephen Karl Larroque &lt;LRQ3000@GMAIL.COM&gt; and Utterlane contributors**.
Historical release links and original copyright notices remain intact to
preserve the project's [lineage](../README.md#lineage-and-maintenance).

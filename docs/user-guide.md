# Utterlane user guide

[Back to README](../README.md) · [First dictation](../README.md#your-first-dictation) ·
[Developer guide](development.md)

## Installation and updates

Use an **Android 8.0+ device with ARM64 support** and leave room for a speech model
(approximately 159–674 MB for the catalog models; custom models vary).

### GitHub Releases

Open [GitHub Releases](https://github.com/Utterlane/Utterlane/releases/latest),
download `Utterlane-<version>-arm64-v8a.apk` from **Assets**, and open it to install.
If Android asks, allow installation from your browser/file manager. Use the APK;
the `.aab` is a Google Play upload artifact and cannot be installed directly.
The release APK becomes available after the maintainer publishes the first signed
release; until then, you can [build from source](development.md#build-from-source).

### Obtainium

For automatic update tracking with [Obtainium](https://github.com/ImranR98/Obtainium),
use the button in the README, or open **Add app** and enter
`https://github.com/Utterlane/Utterlane`. Select the ARM64 release APK if prompted,
then add/install the app. Obtainium tracks new releases from this repository.

### Komi Store

In [Komi Store](https://github.com/komi-store/komi-store), search for
`Utterlane/Utterlane`, open the matching GitHub project, and select its Android APK
release. The maintainer is **lrq3000** and the application ID is
`io.github.lrq3000.utterlane`. A published release with an APK asset is needed
before installation is possible.

### Stores and switching channels

Publication on **F-Droid** and **Google Play (free)** is planned. Once published,
search for **Utterlane** in the official F-Droid repository or Google Play and
verify the application ID `io.github.lrq3000.utterlane`.

GitHub/Obtainium/Komi Store use the same developer-signed APK. An F-Droid build
normally has an F-Droid signature, and Google Play may use a separate Play App
Signing key. Switching between differently signed builds requires uninstalling
the old app first, which removes its private data. Export anything you need first.

Utterlane installs separately from its predecessor, TranSlander. Settings, model
files, recording history, and permissions do not migrate automatically.

## First-launch setup guide

New installations open a step-by-step guide explaining dictation, shared audio,
and meeting transcripts. Use the top-right **Appearance** selector on any page
to choose **System**, **Light**, or **Dark**. Incomplete setup resumes after a
restart. Previously configured installations and completed setup open **Record**.
Use its gear to open Settings, then **Run onboarding wizard again** to revisit the introduction or
try-it pages. Completing a replay returns to Settings.

On a fresh install, setup preselects a model using Android-reported total RAM. If Android does not report usable RAM information, setup defaults to Parakeet Ultra Q8. Reopening an unfinished setup preserves your saved choice, and replaying the guide starts with your current model.

| Total RAM | Preselected model |
| --- | --- |
| Up to and including 1 GiB | Parakeet Redux Q2_0 |
| Above 1 GiB, up to and including 2 GiB | Parakeet Ultra Q4 |
| Above 2 GiB | Parakeet Ultra Q8 |

You can choose any featured model, including
the original Parakeet v3. A recommendation does not guarantee memory availability.
**Next/Download** installs the selected speech model; progress, retry and cancellation are shown on a separate page. When the page says **Download complete**, tap **Continue** to proceed. **Import from folder** supports offline setup.

While a speech or speaker model is downloading on screen, Utterlane prevents automatic screen timeout. You can still lock the device yourself. If a download is interrupted, use **Try again**, **Resume speaker model download**, or **Download** to reuse verified files and resume a partial file when the server supports it. Explicitly canceling an active download removes its partial files.

Microphone access is optional for people who only transcribe files. Keyboard,
floating-mic and accessibility shortcuts can be configured later. Folder
monitoring requests audio access only when selected; choose a supported local
folder or **Use Downloads**. You can remove unavailable folders from the list.
Speaker labels are also optional. On the speaker-labeling page, you can download or import the additional model (about 107 MB) and leave labels off by default. Installing it now lets you turn on labels with one tap during a recording, without waiting for a download. A saved one-speaker setting labels everything as Speaker 1 without that model. Replaying the guide retains the count and any other settings you do not explicitly change.

The optional **Try your voice** page records directly into an editable text field
without a keyboard setup. Practice recordings stop after two minutes and follow
the app's current history-retention setting. Enunciate clearly and keep the
microphone close for better results in noise.

The sharing trial includes a nine-second public-domain LibriVox reading from
*Alice's Adventures in Wonderland*, sourced through Wikimedia Commons. Its
recording and attribution are bundled with the app. Share it to Utterlane through
Android's share sheet to see a real transcription. Both trials have a **Skip**
action. The final page summarizes all choices in a vertically scrolling list.

## Record on the home screen

The Blue Notebook home screen opens on **Record**. Tap its flat waveform to start
listening, then tap again to stop. Capture starts while the model prepares; the
screen distinguishes listening, model loading, stopping and remaining processing.
Home recording has no onboarding practice timer. Device storage and memory limits
still apply.

- Use the icon beside **New transcript** to load a local audio file. The **Transcribe audio** dialog lets you turn on **Speaker labels** for this file before starting. The same dialog appears when you share an audio file to Utterlane or open one with it. Labels start off for each new file and do not change the live recording default. No microphone, keyboard or floating-button setup is required for files. Cancelling setup or selecting a missing/empty file preserves the previous useful workspace.
- Before recording, **Speaker labels** changes the default for future live recordings. While recording, the speaker icon beside the waveform changes labels for the next transcription segment without stopping the microphone or rewriting earlier text. Turning labels off preserves the preceding labeled text. Turning them back on starts a fresh set of speaker identities. A multiword dictionary correction does not span the point where labeling switches.
- Read the complete disk-backed transcript in its scrollable area. **Copy** uses
  the clipboard transfer limit; when a result is too large, **Share** exports its
  full text file instead. Neither action substitutes the short history preview.
- **More** provides **Pin transcript**, **Pin audio**, **Show more details** and **Reset**.
  Keeping audio/text is independent and pins the chosen item. Closing Home's
  borrowed details returns to the workspace; it does not dismiss that workspace.
- **Record / Audio history / Transcripts** remain available below the scrolling
  content. Switching tabs or opening Settings preserves capture and each history's
  browsing position. File loading is available on Record, not inside history.

Home keeps the current working recording available even with automatic audio
history disabled. Explicit Reset or accepting useful replacement input releases
temporary work; keep/export anything you want to retain. Unexpected interruption
leaves recoverable input and committed text. A failed microphone start or failed
file copy does not discard the prior result. Recognition errors offer retry/model
selection after capture rather than requiring the recording to be repeated.

When a new transcription is interrupted before it has processed the whole source, reopened text is marked **Partial transcript**. This label is not part of the copied or exported text. An older result created before completion tracking may have no indicator; that does not establish that it finished.

## Microphone input and Bluetooth

Open **Settings → Voice input → Microphone → Audio input → Change** to choose the phone microphone or an available external microphone. Compatible Bluetooth, wired and USB inputs appear when Android makes them available; a paired speaker without a recording input is not a microphone option. Pair/connect headsets through Android settings. Utterlane uses audio-routing APIs without scanning for or pairing Bluetooth devices.

**Always prefer a Bluetooth microphone** is off by default. When enabled, a connected
Bluetooth microphone is selected automatically for the next recording, including
when it connects after Utterlane starts. With several headsets, the current usable
Bluetooth selection is retained. You can select another one. Explicitly selecting
Phone or a wired/USB input also turns off automatic Bluetooth preference.

When a selected microphone disappears, the selector resets to Phone (or another
available Bluetooth microphone when automatic preference is on). With automatic
preference off, a disconnected selection is not restored just because it reconnects.
Devices whose identity is missing or ambiguous may also reset after an app process
restart; enable automatic preference if any Bluetooth microphone is suitable.

Settings changes and newly connected microphones apply to the **next recording**.
The small **Input** caption in the waveform panel reports the actual recording input.
At startup, the phone can capture while an already-selected Bluetooth headset
activates; the caption identifies this connecting state rather than claiming the
headset is already recording.

If the active external microphone disconnects or becomes unusable, Utterlane attempts
to continue the **same recording using the phone microphone**. A persistent **red
message** explains the fallback. The current session stays on Phone even if the
headset reconnects; automatic Bluetooth selection still applies to the next session.
The warning is visible with stream statistics disabled and remains through processing.

This is particularly useful for unattended meeting or lecture recordings. Already
captured audio and transcription progress are preserved during handover. Android or
the hardware may introduce a short gap, and calls or microphone restrictions can
prevent even the phone from capturing. If fallback also fails, the app reports the
capture failure and uses its existing recording-recovery flow; it does not silently
claim that recording continues. Stop and Cancel always take precedence over recovery.

### Microphone processing presets

**Settings → Voice input → Microphone → Microphone processing** offers three choices:

- **HFP preset (default):** `VOICE_RECOGNITION` audio source,
  `HFP_VOICE_RECOGNITION` Bluetooth route, requested `NORMAL` audio mode,
  `AGC_ONLY` Android preprocessing, and `AUTO_LEVEL` transcription gain.
- **Disabled:** Android's default source and processing, Standard SCO routing
  in communication mode, and no transcription software gain. Microphone recording
  remains available.
- **Custom:** adjust source, Bluetooth route/mode, preprocessing and gain separately.
  Entering Custom retains the current values; its controls can be collapsed.
  **Reset to HFP preset** restores all five defaults together.

Existing installations receive the HFP processing default when no processing choice
has been stored. The selected microphone and **Always prefer a Bluetooth microphone**
remain separate choices; the HFP preset does not select a headset by itself.

On Android 12+, HFP requires **Nearby devices** access. An explicit Bluetooth action
can request it; simply opening Settings with the default preset does not. If denied,
Phone and file transcription remain usable. Use **Grant Nearby devices for HFP** or
**Open app permission settings** to grant access later. HFP also needs a compatible
connected headset. HFP link setup has an eight-second deadline, with Phone capturing
while it proceeds. Confirming the new input then accounts for the actual client-buffer
duration. Failure uses the persistent Phone-fallback warning described above.

Custom offers three explicit Bluetooth routes:

- **STANDARD_SCO:** request classic SCO, including on Android 12 and later.
- **HFP_VOICE_RECOGNITION:** request the headset's voice-recognition transport.
- **COMMUNICATION_DEVICE:** explicitly use Android 12+ communication-device routing,
  including compatible LE Audio inputs. It is unavailable on older Android.

Each route honors the requested `NORMAL` or `IN_COMMUNICATION` mode. Utterlane does
not silently select a different Bluetooth API or force another mode. If Android
does not apply the requested combination, the persistent warning explains Phone
fallback. The saved processing choices remain available for a subsequent attempt.

Processing choices apply to the **next recording**. The active session retains its
starting configuration, including after native microphone recovery. Android effect
support varies by device. Explicit audio sources must match Android's declaration;
`UNPROCESSED` also requires advertised platform support. An incompatible source or
PCM configuration stops capture with an explanation instead of silently substituting
another configuration. `DEFAULT` deliberately lets Android choose its default source.

Actual input and mode are checked around PCM reads. Captured audio is retained through
transitions; a new input or Phone fallback is confirmed only after stable reads have
passed through the client buffer. Continuous matching audio during this verification
is not treated as a recording stall, including with larger capture-buffer settings.

Software gain affects the transcription/diarization stream, while history retains
the original PCM delivered by Android. Playback and export use that preserved audio.
Each microphone history entry retains its gain choice for retries; older entries and
imported files use no gain. Auto level uses bounded gain rather than discarding quiet
samples. Android/headset processing may already be present in the captured source.

Expand **Microphone diagnostics** for the current or last recording's requested and
observed source, route, mode and effects. These process-local details contain no speech,
redact device addresses, and are copied only when you tap **Copy diagnostics**. They
describe the recorded session, not the settings that will apply to the next one.

### Moving, resizing, and hiding the floating microphone

Use **two fingers directly on the floating mic**: spread them to enlarge it, or pinch
them together to shrink it. One finger drags it to another position; a deliberate tap
starts/stops recording. Resizing and dragging do not turn into a recording tap when
you lift your fingers.

The chosen diameter is saved and restored, with limits to keep the control usable
and inside the display. Resizing works during capture without restarting the recording.
There is no Button Size menu in Settings. Previously saved Small/Medium/Large sizes
are retained until you resize. The floating mic can record without an installed speech
model; after stopping, the retained audio is available through model recovery.

To hide the button temporarily, drag it onto the red **×** and release. This does not turn off the floating microphone setting or close Utterlane. If the button is recording, new capture stops and the recorded speech continues in the background queue. Other jobs keep running. Reopen Utterlane to bring the floating button back.

The floating microphone keeps the same shape and icon while recording, with a red gradient instead of purple–blue. If you tap it to finish a recording, a short rainbow fade confirms successful finalization before the usual gradient returns.

To stop the app’s work instead of hiding the mic, expand a recording, transcription, or archival notification and select **Stop all jobs and quit**. The same action is available in the queue screen. It stops the microphone, parks unfinished work where it can be recovered, and closes Utterlane without deleting results. Use **Continue** on a paused file transcription or **Retry archival**; if a live take was interrupted, its audio remains available for retranscription. Utterlane stays open if it cannot safely save a checkpoint or if closing would take away access to a pending shared file. With no live recording, active queue, or enabled background feature, there is no ongoing notification just to keep Utterlane open.

## Models and languages

Select a recognition model in Utterlane, then download it or use **Import from
folder** if you already have the required files. Once installed, recognition
works without a network connection.

| Model | Approximate download |
| --- | --- |
| NVIDIA Parakeet v3 | 670 MB |
| Moondream Parakeet Ultra | 674 MB or 402 MB |
| Moondream Parakeet Redux | 674 MB or 402 MB |
| Moondream Parakeet Redux Q2_0 — default compact Redux | 217.2 MB |
| Moondream Parakeet Redux — compact native ternary | 159.1 MB |

The app needs working memory in addition to storage for the download. Speed and
accuracy depend on your device and model. For formats, backends, and measurements,
see the [technical model guide](development.md#recognition-backends-and-models).

TQ1 remains selectable and typically uses less memory than Q2_0. It is likely to be as fast as or slower than Q2_0 on native ARM, depending on the device and workload. If you already chose TQ1, the update keeps your selection; switching between installed models does not remove either model or change your saved recordings and transcripts.

### Recognition languages

Speak naturally in any of the 25 supported languages—Utterlane detects the
language automatically. You can switch languages within a single recording:
start in English, continue in French, then switch to Spanish. Each part is
transcribed in its spoken language without selecting a language or restarting.

Supported languages: Bulgarian, Croatian, Czech, Danish, Dutch, English, Estonian,
Finnish, French, German, Greek, Hungarian, Italian, Latvian, Lithuanian, Maltese,
Polish, Portuguese, Romanian, Russian, Slovak, Slovenian, Spanish, Swedish, and
Ukrainian.

### App language

Under **Appearance**, select **System (device language)**, **English**, or any of
the 23 packaged translations. The choice persists across restarts and is
independent of speech recognition language. Android 13+ also exposes supported
languages in its system per-app language settings.

Existing interface translations were machine-generated; corrections and
completion of newer strings are welcome. New settings use English fallback
until the project's translation batch.

### Custom models

1. Choose **Recognition model → Custom model…**.
2. Select the CrispASR-compatible speech model and its companion files together,
   then choose the main file.
3. For models requiring an explicit audio tokenizer/codec (such as MiMo-ASR),
   assign that companion in the next step; otherwise retain automatic sibling
   discovery.
4. Use **Load** to check compatibility and warm up the model.

You need compatible converted weights, all required companion files, and enough
device memory. Missing companions are not downloaded automatically. TTS/music
models cannot be used for speech input. See the
[developer guide](development.md#custom-models) for supported formats and behavior.

### Add a model from Hugging Face

**Settings → Speech recognition → Add model from Hugging Face** imports a whole
GGUF repository as one model with one quantization per file.

1. Paste a repository link such as `https://huggingface.co/owner/repository` and
   choose **Preview**.
2. Check the model name, the license the repository states, the variants, their
   sizes, and any file that was refused with its reason.
3. Choose **Add model**. Nothing is downloaded yet.
4. On the new card, choose a quantization and use **Download and use**. The file
   is checked against the published SHA-256 and its GGUF architecture before it
   can become active.

Only `https://huggingface.co` links are accepted. A repository that requires
access approval, or a file without a published SHA-256, is refused instead of
being downloaded unverified: this build has no token field. The app caps a
repository at 16 files, 3 GB per file and 8 GB in total, and accepts only the
Parakeet/Nemotron speech architectures it can actually run. Removing the model
deletes only that repository's files; built-in models are untouched. After the
import, the preview is stored locally, so the card and its readiness states keep
working offline.


## Settings from the dictation dialog

Tap the gear to the right of **Listening — speak now**. The same Utterlane dialog is used by the keyboard mic, floating mic, accessibility shortcut, and onboarding practice mic. While the microphone is listening, **Keep recording** closes the warning, and **Stop and discard** stops the microphone, discards the current recording, and opens Settings. Text already inserted stays in its original editor or practice field.

After recording stops, **Back to transcription** keeps the panel open. **Continue in background** opens Settings and lets Utterlane finish the same transcription. Open the result from **Transcripts** or the completion notification, if notifications are enabled.

## Word corrections

Under **Settings → Speech recognition → Word Corrections**, use your own whole-word replacement rules to fix recurring names and recognition mistakes. Corrections are applied after speech recognition.

If you have not saved any custom rules, Utterlane starts with a removable correction for the spelling `Utterlane`. Existing dictionaries, including an explicitly cleared dictionary, are not changed.

## About Utterlane

**Settings → About** shows your installed version, the project's licensing and credits, and its GitHub link. Opening the page works offline; following a link or downloading a model requires connectivity.

## Speaker labels

Turn on **Speaker labels** in the file setup dialog for a shared or picked recording. While dictating, use the round speaker button in the top corner of the waveform (right in left-to-right layouts). To start new recordings with labels on, open **Settings → Speaker labels (diarization)** and enable **Add speaker labels**. For multiple speakers, download or import the separate NVIDIA Nemotron-3-Diarization model (107 MB) on that page. When the model is missing, the warning can take you directly there without starting a download.

In Settings, choose **Auto (up to 8)** or **1–8** speakers; this count is used whenever a new transcription requests labels. Labels are included in copied/shared transcripts and text inserted into other apps. If the speaker cannot be identified reliably, the transcript can show **Unknown speaker**. The same speaker number may mean a different person after you turn labels off and on within a live recording.

Speaker labeling adds processing work, so performance depends on your device.
One-speaker mode labels the recognized text directly without loading the separate
speaker model. Auto is still available for detecting an unknown number of voices.
The recognizer runs once per audio window; speaker decisions annotate its words
instead of cutting speech into tiny pieces for additional recognition passes.

## Advanced recognition options

Open **Settings → Speech recognition** and expand **Advanced recognition → Runtime options** to edit grouped settings. The section starts collapsed. Each group has contextual help, saved/default values, a validated draft, and reset controls. Related values are applied together; active operations retain their starting snapshot.

- **Recovery:** worker connection timeout (30 s), model preparation and inference
  without-progress limits (300 s each), and an optional absolute operation limit
  (disabled). Enter **0** to disable a limit. These are awake/interactive-time
  budgets, paused during sleep/screen-off; they are not recording-length limits.
  Actual completed native work renews the stall budget. A backend with no internal
  progress remains subject to the configured opaque-call fallback, so unusually
  slow models can require a larger limit or disabling it.
- **CPU:** separate ASR and speaker-model thread counts. Defaults remain four;
  Auto uses up to four available processors. More threads are not always faster.
- **Diarization:** streaming preset (default **Low latency**), buffered-step batching (default 16, strict
  schedule 1), probability/margin thresholds, ordinary and strong confirmation,
  same-speaker gap bridging (default 1 s), label lookahead, timestamp tolerance,
  and fallback word intervals when native ends are unavailable. These trade
  certainty/context against latency; changing them does not resize ASR windows.
- **Audio/capture:** ASR window and context, silence cuts, queued-audio budget,
  microphone buffer/read sizing, and wake-recovery delays. Window plus context
  must fit the fixed 12-second transport limit.
- **Downloads:** connection and read timeouts, including disabling a timeout;
  cancellation still interrupts blocked network I/O.
- **Experimental:** bounded speaker cache, FIFO and update cadence (defaults:
  **192 / 192 / 160 frames**), plus local diagnostics. Cache reductions can hurt
  returning-speaker accuracy. Saved choices are preserved; reset this group to
  adopt the current defaults.

Under **Appearance**, **Show transcription stream statistics** is off by default.
Enable it to show the latest processing stage, awake elapsed time, time since
completed progress, and audio backlog in recording/file views. The waveform,
normal progress and controls remain available when statistics are hidden. This
display preference is independent of diagnostic logging. A long-running
operation is not terminated merely because 90 seconds passed. **Force unload /
reset recognition** remains available to recover from genuinely stuck native work.
Model **idle unloading** is a separate setting and does not interrupt active
sessions.

**Appearance → Maximum visual refresh rate** offers 1, 2, 5, 10, 20, 30,
**60 (default)**, 90, or 200 updates per second. Lower values reduce waveform and
routine progress-display work on older devices. The waveform keeps the latest 64
microphone blocks and advances whenever new audio arrives, independently of this
setting. Lower refresh rates show larger steps between frames rather than slowing
the waveform's progression. Recording, recognition, speaker labeling, and final text are unaffected;
important control, signal-warning, and completion changes appear immediately.
Each block contributes its own amplitude point; it is not averaged with adjacent
blocks into a slower history. The displayed time span depends on microphone block
sizes. These are maximum update rates; actual drawing also depends on incoming
audio and the device display. Previously saved frequency choices are preserved.

Optional diagnostics are local and off by default. Enable them for a new run,
then use **Share diagnostics** to export a content-free snapshot, or clear the
stored logs. See the [privacy policy](../PRIVACY_POLICY.md#optional-local-diagnostics).

## Recording and history

Text arrives in completed speech segments, rather than instantly word by word.
Pauses, the selected model, and device speed affect how soon results appear.
The recording panel provides a waveform, low/no-signal feedback, processing
progress, and an estimated remaining time after stopping.

Under **Audio and transcript histories**, configure the two histories independently:

- **Automatically save microphone audio:** on by default, with one-hour retention.
  Existing automatic-history opt-outs are preserved.
- **Automatically save completed transcripts:** on by default, with **24-hour**
  retention selected. Every completed re-transcription creates a new text entry,
  even when the audio and model are unchanged. Earlier results are not overwritten.
  An explicitly saved opt-out remains off after an update.
- **Delete unpinned entries after:** a separate duration for each history, ranging
  from Immediate to Forever. Turning automatic saving off does not prevent manual saves.

With compression off, audio uses approximately **115 MB per hour** for microphone PCM; saved text is
independent and remains usable after its source audio expires. Deleting a text
entry does not delete audio, and deleting audio does not delete saved text.

**Audio history** and **Transcripts** are the primary Home destinations, also
reachable from Settings. Scroll to browse: older entries load automatically as you
approach the bottom, and earlier pages load again when you scroll back up. There
are no page buttons. Opening a record and returning, or recreating the screen,
retains the browsing position. The list keeps a small window of previews in memory
instead of reading every transcript while you explore a large history.

### Background transcription and review

**Transcription queue.** Import one or more files from Home, or share audio to Utterlane. Turn on **Run in background** below **Speaker labels** if you want to return without opening the transcript. On a small screen, scroll the setup dialog to reach any hidden content. Answer any import questions first. Utterlane secures a private processing copy of each accepted file. The original stays with the app or folder you imported it from.

While files are queued or processing, tap the **Transcription queue** on Home to inspect the jobs. Tap a row or its notification to open that exact transcript. **Transcripts** on Home also lists manually paused jobs and results awaiting review, even when no work is running or notifications are disabled.

**Control processing.** The Pause, Continue, Stop and Restart icons are in the transcription progress panel, separate from audio playback. Pause parks the attempt in the queue and lets other files run. Stop removes it from the active queue but keeps its partial transcript under **Transcripts**. After either action, Continue resumes the same attempt from its saved position; Restart starts a new attempt from the beginning without replacing the old partial. When a saved position cannot be verified, only Restart is available. Back leaves a paused or stopped attempt unchanged. To discard one, use the trash action and confirm the scope. A temporary input from a transcript-only import is not presented as a saved audio recording to delete.

When several speakers are being identified, Pause and Stop may take longer because the app preserves words still held by the speaker-labeling model. Continuing starts a new speaker-label section. For example, “Section 2 · Speaker 1” is the first identified speaker in that section, not necessarily the same person as “Speaker 1” in the previous section.

**Read the transcript.** Use the text-size control in the title to adjust the transcript without changing the rest of the interface; the setting carries over to the next transcript. Tap the background icon at the bottom to hide the reader while processing continues.

You can dictate while a file is processing. The microphone captures immediately once available; ready live speech gets the next turn on the shared recognizer after the current operation finishes. After Stop, remaining recognition can continue in the background while you start another recording. With history off or Immediate retention, each queued result is held for review. Closing the result applies the separate audio and text policies; backgrounding the app or swiping away a notification does not discard either.

If Android interrupts processing, review the partial result and retry from its retained audio. Retrying creates a separate result. If access to an imported file expires before its private copy is complete, reopen the pending import on Home and select that file again. Files already accepted from that batch do not need to be submitted again.

### Saved audio quality and background archival

Open the initially collapsed **Saved audio quality** section in Settings.
**Compress saved audio** is off by default. The default is PCM16 WAV at 16 kHz mono:

> Native recognition format — 16 kHz mono PCM. Microphone samples can feed transcription and WAV storage directly, without resampling, channel conversion, or audio encoding. Consumes more storage if audio history is enabled.

Compression defaults to **M4A / AAC-LC, 16 kHz, mono, 96 kbps**. Available choices
include 8, 16, 22.05, 32, 44.1 and 48 kHz; mono/stereo; and 48, 96, 128, 192, 256
and 288 kbps. Invalid/device-unsupported combinations cannot be applied. For
example, 192 kbps is not valid for AAC-LC at 16 kHz mono. **3GP / AMR** uses mono
8 or 16 kHz and its codec-defined bitrate. **WAV (uncompressed)** selects PCM
storage. Apply changes for the next operation; an ongoing operation keeps its
starting settings and destination.

Compression uses CPU and can contend with transcription and speaker labeling.
At 192 kbps it is nominally only 25% smaller than native 256 kbps PCM; lower rates
save more space. **May worsen re-transcriptions accuracy.** Requested non-native
microphone formats configure AudioRecord itself; recognition independently receives
normalized 16 kHz mono samples. Unsupported capture/encoder formats fall back to
PCM with a warning. Before AAC encoding, the archival worker measures the selected
codec's priming offset with a small synthetic encode/decode probe. Recording and
transcription continue independently. If calibration cannot establish a stable
offset, PCM is preserved rather than saving shifted audio.

When retained microphone audio is being compressed, the background archival
worker encodes **while recording is still active**. Original PCM feeds the current
transcription. Short PCM parts are reclaimed only after committed recognition
progress (including context) and a durable encoded checkpoint both cover them.
A slow/unavailable model or encoder can therefore still cause disk usage to grow;
input is not dropped to enforce a fixed disk budget. With automatic audio saving
off, temporary successful capture is not needlessly encoded. An explicit later
Keep can submit saved PCM for compression.

If original transcription fails or is interrupted, its unprocessed PCM remains
available for a retry even if encoding has finished. Normal retention and explicit
deletion still apply to that recovery material.

Stopping capture and finishing recognition do not wait for archival finalization.
The archival notification and in-app controls show pending work. **Force stop all
archival jobs** stops only archival work; recording/transcription continue. Encoding
failure or cancellation preserves the encoded prefix and remaining PCM. Playback,
re-transcription and export use this mixed representation. A recovery prefix is
remuxed locally on first access, without re-encoding; this can take time for long
recordings. Mixed recovery exports contain an ordered compressed prefix and WAV
tail parts. Cancelled encoding attempts are not automatically restarted.

Compressed imported tracks are copied **byte-for-byte**, regardless of their file
extension or this setting. Only tracks identified as uncompressed are transcoded,
independently of transcription of their original private copy. The sender's original
file is never modified or deleted.

The **Audio folder** setting selects a managed document-provider folder; leaving it
unset keeps audio private. Private recovery material remains until publication and
original readers complete, then redundant private PCM/journal copies are removed.
Folder failure preserves private input. **Automatic Markdown** has its own folder
and switch, and **Save Markdown** saves the complete transcript. Managed external
files follow their linked history entries' pin, retention and deletion choices.

### Pins and manual saves

Manual saving to history **pins the item forever**, without duplicating an already
saved source/attempt. Pinned rows have a small passive pin indicator; normal rows
have no pin icon. Tap a row to open its details, where pin/unpin and confirmed
deletion remain available. Rows have no separate pin toggle or Delete button.
Audio rows use **Audio recording**, while transcript rows show the first nonblank
line, truncated to fit. Metadata appears in date, recording time, duration,
optional actual speaker labels and optional pin order. Text keeps its recording
metadata even after the source audio expires; old unknown fields remain unknown.
Unpinning starts a fresh retention countdown **from the time of unpinning**, not
the original date. Under Immediate retention, the item waits until the next genuine
user-facing app launch and is skipped by background cleanup; repinning cancels that
pending expiration. Pinned entries can still be explicitly deleted.

Pruning uses metadata at startup and scheduled background intervals matching each
finite retention setting. Opening/closing ordinary dialogs or refreshing lists
does not scan and prune the entire history. The transcription dialog checks its
own result before closing. Forever has no periodic expiration job. Android
can delay jobs while asleep or force-stopped, so a deadline is eligibility for the
next cleanup opportunity rather than an exact deletion time.

Capture starts while the selected model loads in the background. The panel shows
recording and model loading separately. Microphone audio is buffered in private
files even with history disabled, keeping RAM bounded. Speech recognition and
enabled speaker labeling continue incrementally; a slower device can catch up
after you tap Stop. Speaker labeling is never automatically disabled for speed.

A model-loading or recognition failure leaves capture running. After stopping,
other input surfaces open the same recovery dialog used for shared audio; Home
keeps recovery inline. Settings and
recording-specific notifications also provide access. **Choose transcription model**
opens the actual picker, with the same audio available when you return.

Unexpected interruption preserves useful work for recovery. Ordinary dialog Back
retains recovered audio and text according to their independent history settings,
without restarting an existing retention countdown. If leaving would lose audio
or text, both Android Back and the dialog arrow explain which content is at risk:
**Discard** permits that loss, **Pin** preserves both available audio and the displayed
transcript indefinitely before closing, and **Go back** stays in the dialog. A failed
save keeps the dialog open. Explicit deletion remains available separately.

The bottom legend in **Audio history** and **Transcripts** explains normal entries,
the recovered-entry icon, pins, and that history's current retention policy.
Recovered entries keep their icon after successful retry, pinning, and app restart;
the marker does not exempt them from retention. Text already inserted, exported
or saved in transcript history remains independent of its source audio's lifetime.

### One transcription dialog

While text arrives, a compact progress dock below the reader shows the current
stage, percentage of audio transcribed, and approximate time remaining. You can
keep reading and scrolling without moving the progress into the text. Completion
reduces the dock to a confirmation row, giving space back below the reader rather
than shifting its top or resetting your reading position.

Imported duration estimates are marked **≈**. If duration is unknown or contradicted
by decoded audio, the app shows an indeterminate bar until the actual total is
known. **Estimating time…** means no reliable timing measurement is available yet.
With speaker labeling, **About … + finishing** estimates the remaining audio
processing while making additional finishing time explicit; the final drain is
shown as **Finishing speaker labels…**, not premature 100% completion. Progress
and ETA remain visible with stream statistics disabled.

Shared audio, history and recovery use the same actions:

- **Re-transcribe:** use the same model, or choose another model and retry.
- **Save audio:** save to history (pinned forever), share with another app, or save
  to a device/document-provider destination. Multipart recordings use a chosen folder.
- **Copy / Share transcript / Pin transcript:** operate on text separately
  from audio, with manual text saving available even when automatic text history is off.
- **Close**, and **Delete recording/transcript** or **Discard** according to ownership.

Temporary private copies of shared audio support retries and playback; discarding
them never deletes the original file supplied by the sending app. A cancelled
destination picker or failed save does not falsely report that a copy was saved.
Short toasts confirm successful pin/unpin, copy, history saving and audio export;
existing failure paths report errors. Sharing confirms that the Android share menu
opened, rather than claiming another app delivered the content.

Press **Play** to reveal Pause/Resume, Stop playback, a seek bar, and elapsed/total
time. Seeking while paused keeps playback paused; Stop or reaching the end resets
and collapses the player. Audio parts, including mixed recovery parts, appear as one timeline. Playback is
local and independent of recognition, pauses on focus/headphone/background changes,
and uses the visual-refresh preference for position updates. A transcript whose
source expired remains readable; audio-dependent actions explain its absence.

The playback speed menu offers **0.5×, 0.75×, 1×, 1.25×, 1.5×, 1.75× and 2×**.
Selecting a speed while paused keeps the position and does not start playback; the
selection is applied on explicit Resume. It also survives hourly audio-part changes.
Starting an accepted microphone recording pauses Utterlane's own playback, including
pending playback preparation, so it does not start later over your recording.

If the microphone or storage itself fails, recording stops with an error and the
successfully saved portion remains available. Storage-writer overload drains its
bounded buffer, including the block that detected overload, before finalization.
Storage-full errors explain that you can free space or choose another save destination;
other write failures retain their actual cause rather than being mislabeled as full.

Saved history is private by default and excluded from Android cloud backup and
device transfer. A selected managed folder uses that document provider's storage
and synchronization behavior. Exports and clipboard transfers give data to their receiving
apps, which have their own privacy behavior. See the
[privacy policy](../PRIVACY_POLICY.md) for retention details.

## Model memory

In **Speech Model → Idle time before unload**, choose **Immediate**, **5 min**,
**20 min** (default), **1 h**, **3 h**, **24 h**, or **Never**.

Unloading frees model memory without deleting downloaded files. The next
transcription reloads the model automatically. Recording and processing keep
the model loaded; the idle countdown begins when work finishes or is cancelled.
Loading a model without transcribing also starts the countdown. Changing the
timeout applies to time already spent idle, including device sleep.

**Immediate** also skips startup auto-loading. **Never** disables automatic
unloading, although Android can still close the app process. If a model fails or
becomes stuck, you can unload/reset recognition without force-closing the app.

## Audio files and folder monitoring

Share an audio file with Utterlane or choose **Open with → Utterlane** in your file
manager. Supported formats include OPUS, AAC, OGG, M4A, MP3, and WAV, subject to
your device's codec support. Results appear before the whole file finishes.

To monitor saved Signal messages, open **Voice Message Transcription**, add the
folder where Signal saves audio (for example, `Music/Signal`), and enable folder
monitoring. Save a voice message from Signal to that folder; Utterlane detects it
and offers transcription.

## Privacy settings

Speech recognition stays on your device. Network access is used for requested
model downloads from Hugging Face; local model import is also available. Devices
with per-app network controls can disable Utterlane's network access after model
setup.

## Compatibility

- AOSP Keyboard does not offer this voice-input integration; try a compatible
  keyboard such as [HeliBoard](https://github.com/Helium314/HeliBoard).
- Upstream reported voice-result integration problems with Vanadium;
  compatibility depends on the receiving app.
- Recognition accuracy depends on speech, background noise, language, and model.
  The app is provided under the warranty terms of its [license](../LICENSE).

For help, [open an issue](https://github.com/Utterlane/Utterlane/issues) with your
app version, Android/device details, selected model, and reproducible steps.
Remove private speech or transcript content from shared logs.

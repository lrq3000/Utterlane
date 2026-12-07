package io.github.lrq3000.utterlane.asr

import android.app.Service
import android.content.Intent
import android.os.*
import android.util.Log
import io.github.lrq3000.utterlane.settings.RuntimeOptions
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

internal object RecognitionProtocol {
    const val HELLO = 1
    const val LOAD = 2
    const val DECODE = 3
    const val SPEAKERS = 4
    const val END_SESSION = 5
    const val RESULT = 6
    const val PROGRESS = 7
    const val FINISH_SPEAKERS = 8
    const val PROCESS_SUFFIX = ":recognition"
    const val MAX_SAMPLES = 192000
}

/** Native ownership boundary: terminating this private process cannot corrupt the UI heap. */
class RecognitionWorkerService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private var backend: RecognitionBackend? = null
    private var textOnly = false
    // ASR callbacks stay on the native executor. The speaker stream may push on
    // the processor's label executor, so it captures a thread-safe reporter; the
    // reporter itself synchronizes and ignores every callback after close.
    @Volatile private var activeProgress: RecognitionProgressReporter? = null
    internal class SpeakerSession(val processor: DiarizedWindowProcessor, val count: Int, val options: RuntimeOptions)
    private val speakerSessions = mutableMapOf<Long, SpeakerSession>()
    private val messenger by lazy { Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == RecognitionProtocol.END_SESSION) {
            val session = message.data.getLong("session")
            executor.execute { speakerSessions.remove(session)?.processor?.close() }
            return@Handler true
        }
        val reply = message.replyTo ?: return@Handler true
        val id = message.arg1
        val operation = message.what
        val data = message.data
        if (operation == RecognitionProtocol.HELLO) {
            respond(reply, id, Bundle().apply { putInt("pid", Process.myPid()) })
        } else {
            val progress = RecognitionProgressReporter(id) { packet ->
                respond(reply, id, Bundle().apply {
                    putLong("sequence", packet.sequence); putString("stage", packet.stage)
                    putLong("units", packet.completedUnits); putBoolean("completed", packet.completed)
                    putBoolean("opaque", packet.opaque)
                }, RecognitionProtocol.PROGRESS)
            }
            progress.stage("queued")
            executor.execute {
                activeProgress = progress
                progress.stage("executing")
                val result = try {
                    when (operation) {
                        RecognitionProtocol.LOAD -> load(data.getString("model"), OptionsCodec.fromBundle(requireNotNull(data.getBundle("options"))))
                        RecognitionProtocol.DECODE -> decode(data)
                        RecognitionProtocol.SPEAKERS -> speakers(data)
                        RecognitionProtocol.FINISH_SPEAKERS -> finishSpeakers(data)
                        else -> error("Unknown recognition operation")
                    }
                } catch (failure: Throwable) {
                    // Linkage errors and native allocation failures must travel back
                    // to Settings too, not silently strand a loading coroutine.
                    Log.e("RecognitionWorker", "Recognition operation failed", failure)
                    Bundle().apply { putString("error", "${failure.javaClass.simpleName}: ${failure.message.orEmpty()}") }
                } finally {
                    progress.close()
                    activeProgress = null
                }
                respond(reply, id, result)
            }
        }
        true
    }) }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun load(id: String?, options: RuntimeOptions): Bundle {
        val model = CustomModelManifest.load(filesDir, id) ?: ModelCatalog.find(id)
        require(model.id == id) { "Unknown recognition model" }
        val directory = File(filesDir, model.relativeDirectory)
        check(backend == null) { "Worker already owns a model" }
        val started = SystemClock.elapsedRealtime()
        activeProgress?.stage("model_load")
        val threads = RuntimeOptions.resolveThreads(options.asrThreads)
        val candidate = when (model.backend) {
            ModelBackend.CRISP -> if (model.isCustom) {
                CrispGenericBackend(File(directory, model.primaryFile).absolutePath, model.codecFile?.let { File(directory, it).absolutePath }, threads)
            } else CrispParakeetBackend(File(directory, "model.gguf").absolutePath, threads)
            ModelBackend.TRANSCRIBE_CPP -> TranscribeCppBackend(File(directory, "model.gguf").absolutePath, threads)
            ModelBackend.SHERPA -> ParakeetRecognizer(this, directory.absolutePath, threads).also { check(it.isReady()) { "ONNX initialization failed" } }
        }
        try {
            candidate.configure(options)
            activeProgress?.completeStage("model_load_complete")
            // mmap makes GGUF open very fast. Actually run both encoder and
            // decoder before announcing readiness; zero transcript is valid here.
            val result = transcribe(candidate, ShortArray(16000), "warmup")
            check(result.tokens.size == result.timestamps.size) { "Invalid native warm-up result" }
            // DWP retains this wrapper for the session, but it reads the current
            // request on every call, so its first request's reporter cannot leak.
            backend = object : RecognitionBackend by candidate {
                override fun transcribeWindow(samples: ShortArray) = transcribe(candidate, samples, "asr")
            }
            textOnly = model.isCustom
        } catch (failure: Throwable) { candidate.close(); throw failure }
        val elapsed = SystemClock.elapsedRealtime() - started
        Log.i("RecognitionWorker", "Validated ${model.id} in ${elapsed}ms, pid=${Process.myPid()}")
        return Bundle().apply { putLong("loadMs", elapsed) }
    }

    private fun transcribe(candidate: RecognitionBackend, samples: ShortArray, stage: String): WindowResult {
        val progress = checkNotNull(activeProgress)
        progress.stage(stage)
        candidate.setProgressListener(progress.callback(stage))
        return try {
            candidate.transcribeWindow(samples).also { progress.completeStage("${stage}_complete") }
        } finally { progress.endCallback(stage); candidate.setProgressListener { _, _ -> } }
    }

    private fun decode(data: Bundle): Bundle {
        val result = checkNotNull(backend) { "Model is not loaded" }.transcribeWindow(readPcm(data))
        check(result.tokens.size == result.timestamps.size && result.tokens.size <= 8192) { "Invalid native result size" }
        return Bundle().apply { putStringArray("tokens", result.tokens); putFloatArray("timestamps", result.timestamps); putFloatArray("ends", result.ends); putString("text", result.text) }
    }
    private fun readPcm(data: Bundle): ShortArray {
        val bytes = requireNotNull(data.getByteArray("pcm"))
        require(bytes.isNotEmpty() && bytes.size % 2 == 0 && bytes.size <= RecognitionProtocol.MAX_SAMPLES * 2)
        val pcm = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        return pcm
    }
    private fun speakers(data: Bundle): Bundle {
        val id = data.getLong("session")
        val count = data.getInt("count")
        require(id > 0 && count in 0..8)
        val options = OptionsCodec.fromBundle(requireNotNull(data.getBundle("options")))
        val window = AudioWindow(readPcm(data), data.getLong("start"), data.getLong("ownedStart"), data.getLong("ownedEnd"), data.getBoolean("final"))
        // The main process resolves the selected speaker variant and passes it with
        // the request; a worker from an older build still falls back to Q8_0.
        val speakerDirectory = data.getString("speakerModel") ?: DiarizationModel.definition.relativeDirectory
        val speakerBytes = if (data.containsKey("speakerBytes")) data.getLong("speakerBytes")
            else DiarizationModel.definition.downloadBytes
        return ResultSpanCodec.toBundle(withSpeakerCapacity(id, speakerSessions.keys,
            { checkNotNull(backend).decodePlainWindow(window, textOnly) }) { speakerWindow(id, count, options, window, speakerDirectory, speakerBytes) })
    }

    private fun speakerWindow(id: Long, count: Int, options: RuntimeOptions, window: AudioWindow,
        speakerDirectory: String, speakerBytes: Long): List<SpeechSpan> {
        val session = speakerSessions[id] ?: run {
            val recognizer = checkNotNull(backend)
            val stream = speakerStream(count) {
                val path = File(filesDir, "$speakerDirectory/model.gguf")
                check(path.isFile && path.length() == speakerBytes) { "Download the speaker diarization model in Settings first" }
                ObservedSpeakerStream(path.absolutePath, options)
            }
            SpeakerSession(DiarizedWindowProcessor(recognizer, stream, count, textOnly, options) { failure ->
                Log.w("RecognitionWorker", "Speaker labeling failed; retaining the speech recognition output", failure)
            }, count, options).also { speakerSessions[id] = it }
        }
        try {
            require(session.count == count && session.options == options) { "Speaker session options changed during recognition" }
            return session.processor.process(window)
        } catch (failure: Throwable) {
            speakerSessions.remove(id)?.processor?.close(); throw failure
        } finally {
            if (window.isFinal) speakerSessions.remove(id)?.processor?.close()
        }
    }

    private fun finishSpeakers(data: Bundle): Bundle = ResultSpanCodec.toBundle(
        finishSpeakerSession(speakerSessions, data.getLong("session")) {
            OptionsCodec.fromBundle(requireNotNull(data.getBundle("options")))
        })

    /** One native cache per recording; progress is scoped to the current invocation. */
    private fun getSpeakerStream(path: String, options: RuntimeOptions, progress: (Long, String) -> Unit): SpeakerProbabilityStream =
        CrispSpeakerStream(path, options, progress)

    private inner class ObservedSpeakerStream(path: String, options: RuntimeOptions) : SpeakerProbabilityStream {
        // Captured once: this stream may push on the label executor after the
        // request that created it returned. Late reporter calls are no-ops.
        private val progress = activeProgress
        @Volatile private var callback: (Long, String) -> Unit = progress?.callback("speaker_load") ?: { _, _ -> }
        private val stream: SpeakerProbabilityStream
        init {
            progress?.stage("speaker_load")
            stream = getSpeakerStream(path, options) { count, stage -> callback(count, stage) }
            progress?.completeStage("speaker_load_complete")
            progress?.endCallback("speaker_load")
            callback = { _, _ -> }
        }
        override fun push(samples: ShortArray, final: Boolean): FloatArray {
            progress?.stage("speaker_inference")
            if (progress != null) callback = progress.callback("speaker")
            return try { stream.push(samples, final).also {
                // An empty result may only have buffered PCM. Do not advertise
                // completed inference merely because a buffering call returned.
                if (it.isNotEmpty()) progress?.completeStage("speaker_push_complete")
            } }
            finally { progress?.endCallback("speaker"); callback = { _, _ -> } }
        }
        override fun close() { callback = { _, _ -> }; stream.close() }
    }

    companion object {
        /** Preserve the four existing streams and decode a fifth input exactly once. UNLABELED also signals degraded operation on silent windows. */
        internal inline fun withSpeakerCapacity(id: Long, occupied: Set<Long>, plain: () -> String, speakers: () -> List<SpeechSpan>): List<SpeechSpan> =
            if (id !in occupied && occupied.size >= 4) listOf(SpeechSpan(plain(), SpeechSpan.UNLABELED)) else speakers()

        /** Executor-confined EOF: remove ownership even if option parsing or JNI fails. */
        internal fun finishSpeakerSession(sessions: MutableMap<Long, SpeakerSession>, id: Long,
            options: () -> RuntimeOptions): List<SpeechSpan> {
            require(id > 0)
            // No entry means no audio, a final-flagged window, or an earlier
            // finish/close. In particular this path never constructs a model.
            val session = sessions.remove(id) ?: return emptyList()
            return try {
                require(session.options == options()) { "Speaker session options changed during recognition" }
                session.processor.finish()
            } finally { session.processor.close() }
        }

        /** Fixed-one labeling needs ASR only: never even construct native diarization. */
        internal fun speakerStream(count: Int, create: () -> SpeakerProbabilityStream): SpeakerProbabilityStream =
            if (count == 1) object : SpeakerProbabilityStream {
                override fun push(samples: ShortArray, final: Boolean) = floatArrayOf()
                override fun close() {}
            } else object : SpeakerProbabilityStream {
                private var delegate: SpeakerProbabilityStream? = null
                // Construct within the optional push boundary so a load failure cannot erase ASR's already-owned words.
                override fun push(samples: ShortArray, final: Boolean): FloatArray =
                    (delegate ?: create().also { delegate = it }).push(samples, final)
                override fun close() { delegate?.close(); delegate = null }
            }
    }

    private fun respond(recipient: Messenger, id: Int, data: Bundle, kind: Int = RecognitionProtocol.RESULT) {
        try { recipient.send(Message.obtain().apply { what = kind; arg1 = id; this.data = data }) }
        catch (_: RemoteException) { /* Client has unloaded/cancelled the model. */ }
    }
    override fun onDestroy() {
        // No unsafe free concurrent with JNI. Normally the client kills this
        // worker on unload; if Android unbinds it, serialize cleanup after work.
        executor.execute { speakerSessions.values.forEach { it.processor.close() }; speakerSessions.clear(); backend?.close(); backend = null }
        executor.shutdown()
        super.onDestroy()
    }
}

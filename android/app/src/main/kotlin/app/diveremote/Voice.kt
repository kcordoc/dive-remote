package app.diveremote

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Hands-free: listens for a task, sends it after a pause, and reads the result back.
 * Approvals stay on the screen on purpose, so a misheard word can't say yes.
 */
class Voice(private val context: Context, private val model: AppModel, private val storage: Storage, private val scope: CoroutineScope) {
    var on by mutableStateOf(false)
        private set
    var heard by mutableStateOf("")
        private set
    var phase by mutableStateOf("Listening…")
        private set

    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build())
        .build()
    private var recognizer: SpeechRecognizer? = null
    private var speaker: Speaker? = null
    private var pause: Job? = null
    private var speaking: Job? = null
    private val toSay = ArrayDeque<String>()
    private val told = mutableSetOf<FinishedTask>()

    /** Tells a late callback from an utterance already dealt with. */
    private var turn = 0

    /** Needs the microphone permission first. */
    fun begin() {
        if (on) return
        // Only the recognizer on the phone itself, so nothing said leaves it.
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            model.notice = "This phone can't recognize speech on the device right now."
            return
        }
        on = true
        told.clear()
        told += model.finished
        audio.requestAudioFocus(focus)
        speaker = Speaker(context)
        listen()
    }

    fun end() {
        if (!on) return
        on = false
        speaking?.cancel()
        speaking = null
        toSay.clear()
        speaker?.close()
        speaker = null
        deafen()
        heard = ""
        audio.abandonAudioFocusRequest(focus)
    }

    fun announce(finished: List<FinishedTask>) {
        if (!on) return
        for (task in finished.reversed()) {
            if (told.add(task)) say(if (task.success) task.summary else "That didn't work. ${task.summary}")
        }
    }

    /** Stops listening while talking, so the phone doesn't hear itself. */
    fun say(text: String) {
        if (!on) return
        toSay += text
        if (speaking != null) return
        speaking = scope.launch {
            deafen()
            phase = "Speaking…"
            while (toSay.isNotEmpty()) speaker?.say(toSay.removeFirst())
            speaking = null
            resume()
        }
    }

    private fun listen() {
        deafen()
        if (!on || Build.VERSION.SDK_INT < 31) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (Build.VERSION.SDK_INT >= 33) intent.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        phase = "Listening…"
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).apply {
            setRecognitionListener(Ears(turn, intent))
            startListening(intent)
        }
    }

    private fun deafen() {
        turn += 1
        pause?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    private fun resume() {
        heard = ""
        listen()
    }

    private fun hear(text: String?, ended: Boolean) {
        if (!text.isNullOrEmpty() && text != heard) {
            heard = text
            pause?.cancel()
            pause = scope.launch {
                delay(1600.milliseconds)
                finish()
            }
        }
        if (!ended) return
        if (heard.isEmpty()) {
            // The recognizer gives up after a long silence. Start over, gently.
            deafen()
            scope.launch {
                delay(1.seconds)
                resumeIfIdle()
            }
        } else {
            finish()
        }
    }

    private fun resumeIfIdle() {
        if (on && speaking == null && recognizer == null) resume()
    }

    private fun finish() {
        val text = heard.trim()
        deafen()
        val command = text.lowercase().trim { !it.isLetterOrDigit() }
        scope.launch {
            if (command in setOf("stop", "stop the task", "cancel the task") && model.running) {
                model.stop()
                say("Stopped.")
            } else if (command in setOf("stop listening", "goodbye")) {
                end()
            } else if (text.isNotEmpty()) {
                val wasBusy = model.running
                if (model.start(text, storage.brain) && wasBusy) say("Queued.")
            }
            resumeIfIdle()
        }
    }

    private fun fail(notice: String) {
        end()
        model.notice = notice
    }

    private inner class Ears(private val mine: Int, private val intent: Intent) : RecognitionListener {
        private fun pass(results: Bundle?, ended: Boolean) {
            if (on && mine == turn) hear(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(), ended)
        }

        override fun onPartialResults(results: Bundle?) = pass(results, false)
        override fun onResults(results: Bundle?) = pass(results, true)

        override fun onError(error: Int) {
            if (!on || mine != turn) return
            Log.i("Voice", "Recognizer stopped: $error")
            when (error) {
                SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail("The microphone stopped.")
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> fail("This phone can't recognize speech in your language on the device.")
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (Build.VERSION.SDK_INT >= 33) {
                        // Only the intent goes along, so a fresh recognizer can outlive this one.
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context).triggerModelDownload(intent)
                    }
                    fail("Android still needs to download speech recognition for your language. Try again once it has.")
                }
                else -> pass(null, true)
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(level: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(type: Int, params: Bundle?) {}
    }
}

/** Reads one line at a time. */
private class Speaker(context: Context) : AutoCloseable {
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }

    suspend fun say(text: String) {
        if (!ready.await()) return
        val done = CompletableDeferred<Unit>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.complete(Unit) }
            override fun onStop(id: String?, interrupted: Boolean) { done.complete(Unit) }

            @Deprecated("Still abstract")
            override fun onError(id: String?) { done.complete(Unit) }
        })
        val short = text.take(TextToSpeech.getMaxSpeechInputLength())
        if (engine.speak(short, TextToSpeech.QUEUE_FLUSH, null, "line") == TextToSpeech.SUCCESS) done.await()
    }

    override fun close() = engine.shutdown()
}

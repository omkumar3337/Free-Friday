package run.freefall.android.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class VoiceInputManager(private val context: Context) {
    private var speechRecognizer: SpeechRecognizer? = null
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var recording = false
    private val mainHandler = Handler(Looper.getMainLooper())

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun listenWithAndroidSpeech(
        languageCode: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!hasMicPermission()) {
            onError("Microphone permission required")
            return
        }
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("Android SpeechRecognizer unavailable; select Gemini or OpenAI STT in Settings")
                return@post
            }
            speechRecognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onError(error: Int) {
                    onError("Speech recognition error ($error)")
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
                    if (text.isEmpty()) onError("Did not catch any speech")
                    else onResult(text)
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (languageCode.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageCode)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }
    }

    /** Records up to maxSeconds of 16 kHz mono PCM16, auto-stopping after ~1.1s of trailing silence. */
    suspend fun recordWavClip(maxSeconds: Int = 8): ByteArray = withContext(Dispatchers.IO) {
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3200)

        @Suppress("MissingPermission")
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        audioRecord = rec
        recording = true

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        val byteBuf = ByteArray(buf.size * 2)
        var heardVoice = false
        var silentChunks = 0
        val startMs = System.currentTimeMillis()

        try {
            rec.startRecording()
            while (recording && System.currentTimeMillis() - startMs < maxSeconds * 1000L) {
                val read = rec.read(buf, 0, buf.size)
                if (read <= 0) continue

                var peak = 0
                for (i in 0 until read) {
                    val sample = buf[i]
                    val a = abs(sample.toInt())
                    if (a > peak) peak = a
                    byteBuf[i * 2] = (sample.toInt() and 0xFF).toByte()
                    byteBuf[i * 2 + 1] = ((sample.toInt() ushr 8) and 0xFF).toByte()
                }
                pcmOut.write(byteBuf, 0, read * 2)

                if (peak > 1200) {
                    heardVoice = true
                    silentChunks = 0
                } else if (heardVoice) {
                    silentChunks++
                    if (silentChunks > 14 && System.currentTimeMillis() - startMs > 1200L) {
                        break
                    }
                }
            }
        } finally {
            recording = false
            runCatching { rec.stop() }
            runCatching { rec.release() }
            audioRecord = null
        }
        wrapWav(pcmOut.toByteArray(), sampleRate)
    }

    fun stop() {
        recording = false
        mainHandler.post {
            runCatching { speechRecognizer?.cancel() }
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        return header + pcm
    }
}

package com.doview.androidmods.dictation

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.konovalov.vad.webrtc.Vad
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import dev.patrickgold.florisboard.dictate.audio.AudioWav
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

data class Recording(val file: File, val quiet: Boolean)

class PcmCapture private constructor(
    private val input: AudioRecord,
    private val file: File,
    private val level: (Float) -> Unit,
    scope: CoroutineScope,
) {
    @Volatile private var recording = true
    private val worker = scope.async(Dispatchers.IO) { capture() }

    fun stop() {
        recording = false
    }

    suspend fun finish(): Recording {
        stop()
        return worker.await()
    }

    private fun capture(): Recording {
        try {
            val detector = runCatching {
                Vad.builder().setSampleRate(SampleRate.SAMPLE_RATE_16K)
                    .setFrameSize(FrameSize.FRAME_SIZE_320).setMode(Mode.NORMAL)
                    .setSpeechDurationMs(100).build()
            }.getOrNull()
            detector.use { vad ->
                var speech = false
                var peak = 0
                var total = 0L
                val buffer = ShortArray(FRAME)
                val bytes = ByteArray(FRAME * 2)
                RandomAccessFile(file, "rw").use { out ->
                    out.write(AudioWav.header(RATE, 1, 16, 0))
                    while (recording) {
                        val count = input.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                        if (count <= 0) break
                        var framePeak = 0
                        for (index in 0 until count) {
                            val sample = buffer[index].toInt()
                            framePeak = maxOf(framePeak, abs(sample))
                            bytes[index * 2] = sample.toByte()
                            bytes[index * 2 + 1] = (sample shr 8).toByte()
                        }
                        peak = maxOf(peak, framePeak)
                        if (!speech && count == FRAME && vad != null) speech = vad.isSpeech(buffer)
                        out.write(bytes, 0, count * 2)
                        total += count * 2L
                        level((framePeak / 8192f).coerceIn(0f, 1f))
                    }
                    out.seek(0)
                    out.write(AudioWav.header(RATE, 1, 16, total))
                }
                require(total > 0) { "Microphone did not capture audio" }
                return Recording(file, vad != null && !speech && peak < 280)
            }
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        } finally {
            runCatching { input.stop() }
            input.release()
        }
    }

    companion object {
        private const val RATE = 16000
        private const val FRAME = 320

        @SuppressLint("MissingPermission")
        suspend fun start(context: Context, scope: CoroutineScope, level: (Float) -> Unit): PcmCapture =
            withContext(Dispatchers.IO) {
                val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                require(minimum > 0)
                val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, FRAME * 4))
                var file: File? = null
                try {
                    check(recorder.state == AudioRecord.STATE_INITIALIZED)
                    file = File.createTempFile("mods-dictation-", ".wav", context.cacheDir)
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    PcmCapture(recorder, file, level, scope)
                } catch (failure: Throwable) {
                    recorder.release()
                    file?.delete()
                    throw failure
                }
            }
    }
}

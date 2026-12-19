package com.itszain.skydroid.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight 16 kHz mono PCM16 microphone reader yielding 30 ms chunks on a dedicated thread
 * (matching Freefall's `audio/sources.py`).
 *
 * Caller must already hold `RECORD_AUDIO` permission.
 */
class PcmMicRecorder(
    private val sampleRate: Int = SpeechAudio.DEFAULT_RATE,
    private val chunkMs: Int = SpeechAudio.CHUNK_MS,
    private val onChunk: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    @Volatile
    private var audioRecord: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBuf <= 0) {
            running.set(false)
            onError("تعذّر تهيئة الميكروفون على هذا الجهاز.")
            return false
        }
        val chunkBytes = maxOf(640, (sampleRate * chunkMs / 1000) * 2)
        val bufferSize = maxOf(minBuf * 2, chunkBytes * 4)

        val record = createRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, channelConfig, encoding, bufferSize)
            ?: createRecord(MediaRecorder.AudioSource.MIC, channelConfig, encoding, bufferSize)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            try { record?.release() } catch (_: Throwable) {}
            running.set(false)
            onError("تعذّر تشغيل الميكروفون. تحقق من عدم استخدامه في تطبيق آخر.")
            return false
        }

        audioRecord = record
        try {
            record.startRecording()
        } catch (_: Throwable) {
            try { record.release() } catch (_: Throwable) {}
            audioRecord = null
            running.set(false)
            onError("تعذّر بدء التسجيل من الميكروفون.")
            return false
        }

        val worker = Thread({
            val buf = ByteArray(chunkBytes)
            try {
                while (running.get()) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        onChunk(if (read == buf.size) buf.copyOf() else buf.copyOf(read))
                    } else if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE || read == AudioRecord.ERROR_DEAD_OBJECT) {
                        if (running.get()) onError("توقف الميكروفون فجأة.")
                        break
                    }
                }
            } catch (_: Throwable) {
                if (running.get()) onError("خطأ أثناء قراءة الميكروفون.")
            } finally {
                try {
                    if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                } catch (_: Throwable) {
                    // ignore
                }
                try {
                    record.release()
                } catch (_: Throwable) {
                    // ignore
                }
                if (audioRecord === record) audioRecord = null
                running.set(false)
            }
        }, "skydroid-mic").apply { isDaemon = true }
        thread = worker
        worker.start()
        return true
    }

    fun stop() {
        running.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            thread?.join(350L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun createRecord(source: Int, channelConfig: Int, encoding: Int, bufferSize: Int): AudioRecord? =
        try {
            val rec = AudioRecord(source, sampleRate, channelConfig, encoding, bufferSize)
            if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                rec.release()
                null
            }
        } catch (_: Throwable) {
            null
        }
}

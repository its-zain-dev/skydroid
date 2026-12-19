package com.itszain.skydroid.audio

import java.io.ByteArrayOutputStream
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin speech audio primitives ported from Freefall (`audio/vad.py`,
 * `audio/early.py`, `audio/utterance.py`, and `audio/stt.py`).
 *
 * All audio is 16-bit signed little-endian mono PCM (16 kHz by default).
 * Pure Kotlin on purpose so it is unit-tested on the JVM without Android.
 */
object SpeechAudio {
    const val DEFAULT_RATE = 16_000
    const val CHUNK_MS = 30
    const val SILENCE_DBFS = -55.0

    private val NOISE_TAGS = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\*[^*]*\\*|[♪♫]+")
    private val SPACES = Regex("\\s+")

    /** RMS loudness in dBFS for 16-bit little-endian mono PCM (-120.0 for silence). */
    fun rmsDbfs(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size - offset): Double {
        val usable = (length.coerceAtLeast(0) / 2) * 2
        if (usable <= 0 || offset < 0 || offset + usable > pcm.size) return -120.0
        var sumSq = 0.0
        val samples = usable / 2
        var i = offset
        val end = offset + usable
        while (i < end) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
            i += 2
        }
        val meanSq = sumSq / samples
        if (meanSq <= 0.0) return -120.0
        return 20.0 * log10(sqrt(meanSq) / 32768.0)
    }

    /** Normalized 0..1 level for animating the floating bottom circle from dBFS. */
    fun micLevelFromDbfs(dbfs: Double): Float =
        ((dbfs + 55.0) / 40.0).toFloat().coerceIn(0f, 1f)

    /** True when at least one 30 ms window rises above [SILENCE_DBFS]. */
    fun heardSpeech(pcm: ByteArray, rate: Int = DEFAULT_RATE): Boolean {
        if (rate <= 0 || pcm.size < 2) return false
        val step = maxOf(2, (rate * CHUNK_MS / 1000) * 2)
        var i = 0
        while (i < pcm.size) {
            val len = minOf(step, pcm.size - i)
            if (rmsDbfs(pcm, i, len) > SILENCE_DBFS) return true
            i += step
        }
        return false
    }

    /** Drops non-speech tags such as `[BLANK_AUDIO]`, `(coughing)`, `*laughs*`, `♪`. */
    fun cleanTranscript(text: String): String {
        val stripped = NOISE_TAGS.replace(text, " ")
        if (stripped.none { it.isLetterOrDigit() }) return ""
        return SPACES.replace(stripped, " ").trim()
    }

    /** Wraps 16-bit mono PCM bytes in a canonical 44-byte RIFF/WAVE header. */
    fun pcmToWav(pcm: ByteArray, rate: Int = DEFAULT_RATE): ByteArray {
        val safeLen = (pcm.size / 2) * 2
        val channels = 1
        val bitsPerSample = 16
        val byteRate = rate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = safeLen
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeAscii(s: String) {
            for (ch in s) out.write(ch.code)
        }

        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }

        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeIntLE(36 + dataSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(channels)
        writeIntLE(rate)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(bitsPerSample)
        writeAscii("data")
        writeIntLE(dataSize)
        out.write(pcm, 0, dataSize)
        return out.toByteArray()
    }
}

sealed class VadEvent {
    abstract val tSeconds: Double

    data class Start(override val tSeconds: Double) : VadEvent()
    data class Speech(val pcm: ByteArray, override val tSeconds: Double) : VadEvent()
    data class End(val pcm: ByteArray, override val tSeconds: Double) : VadEvent()
}

/**
 * Energy VAD with adaptive noise floor, hangover and steady-noise escape.
 * Ported directly from Freefall's `src/freefall/audio/vad.py`.
 */
class EnergyVad(
    val rate: Int = SpeechAudio.DEFAULT_RATE,
    val marginDb: Double = 12.0,
    val minDb: Double = -45.0,
    val startMs: Int = 90,
    val hangoverMs: Int = 500,
    val noiseEscapeMs: Int = 750,
    val noiseEscapeDb: Double = 10.0,
    val noiseSteadyDb: Double = 6.0,
    val maxUtteranceS: Double = 20.0,
    initialNoiseDb: Double = -60.0
) {
    var noiseDb: Double = initialNoiseDb
        private set

    var isActive: Boolean = false
        private set

    var lastDbfs: Double = -120.0
        private set

    private var voicedSamples = 0L
    private var silentSamples = 0L
    private var steadySamples = 0L
    private var steadyLo = 0.0
    private var steadyHi = 0.0
    private var peakDb = -120.0
    private var totalSamples = 0L

    private val buf = ByteArrayOutputStream()
    private val preRoll = ArrayDeque<ByteArray>()

    private val currentT: Double
        get() = if (rate > 0) totalSamples.toDouble() / rate else 0.0

    fun feed(pcm: ByteArray, emitSpeech: Boolean = true): List<VadEvent> {
        if (pcm.size < 2) return emptyList()
        val evenLen = (pcm.size / 2) * 2
        val chunk = if (evenLen == pcm.size) pcm else pcm.copyOf(evenLen)
        val samples = (evenLen / 2).toLong()
        totalSamples += samples

        val db = SpeechAudio.rmsDbfs(chunk)
        lastDbfs = db
        val voiced = db > maxOf(minDb, noiseDb + marginDb)
        if (!voiced && !isActive) {
            noiseDb = 0.95 * noiseDb + 0.05 * db
        }

        val out = ArrayList<VadEvent>(2)
        if (!isActive) {
            preRoll.addLast(chunk)
            while (preRoll.size > 10) preRoll.removeFirst()
            if (voiced) {
                voicedSamples += samples
                peakDb = maxOf(peakDb, db)
            } else {
                voicedSamples = 0L
                peakDb = -120.0
            }
            if (voicedSamples * 1000L >= startMs.toLong() * rate.toLong()) {
                isActive = true
                silentSamples = 0L
                steadySamples = 0L
                buf.reset()
                for (pre in preRoll) buf.write(pre)
                out.add(VadEvent.Start(currentT))
            }
            return out
        }

        buf.write(chunk)
        if (voiced) peakDb = maxOf(peakDb, db)
        silentSamples = if (voiced) 0L else silentSamples + samples
        updateSteady(db, voiced, samples)

        if (emitSpeech) {
            out.add(VadEvent.Speech(buf.toByteArray(), currentT))
        }

        val escaped = noiseEscapeMs > 0 && steadySamples * 1000L >= noiseEscapeMs.toLong() * rate.toLong()
        if (escaped) {
            noiseDb = maxOf(noiseDb, steadyHi)
        }
        val durationS = if (rate > 0) buf.size().toDouble() / 2.0 / rate else 0.0
        if (silentSamples * 1000L >= hangoverMs.toLong() * rate.toLong() || escaped || durationS >= maxUtteranceS) {
            out.add(VadEvent.End(buf.toByteArray(), currentT))
            resetUtterance()
        }
        return out
    }

    /** Snapshot of the currently open utterance (pre-roll included), or empty if idle. */
    fun utteranceBytes(): ByteArray = if (isActive) buf.toByteArray() else ByteArray(0)

    fun flush(): List<VadEvent> {
        if (!isActive || buf.size() == 0) return emptyList()
        val pcm = buf.toByteArray()
        resetUtterance()
        return listOf(VadEvent.End(pcm, currentT))
    }

    fun reset() {
        resetUtterance()
        preRoll.clear()
    }

    private fun resetUtterance() {
        isActive = false
        voicedSamples = 0L
        silentSamples = 0L
        steadySamples = 0L
        peakDb = -120.0
        buf.reset()
        preRoll.clear()
    }

    private fun updateSteady(db: Double, voiced: Boolean, samples: Long) {
        if (!voiced) return
        if (db > peakDb - noiseEscapeDb) {
            steadySamples = 0L
            return
        }
        val lo = minOf(steadyLo, db)
        val hi = maxOf(steadyHi, db)
        if (steadySamples > 0L && (hi - lo) <= noiseSteadyDb) {
            steadyLo = lo
            steadyHi = hi
            steadySamples += samples
        } else {
            steadyLo = db
            steadyHi = db
            steadySamples = samples
        }
    }
}

/**
 * Pure-Kotlin early-pause detector ported from Freefall's `src/freefall/audio/early.py`.
 *
 * Once speech has been heard and the speaker stays quiet for [pauseMs], [feed] returns a
 * snapshot signal ([Action.START_EARLY]) so transcription starts *during* the trailing pause
 * before the VAD hangover closes the utterance. If sound returns above the room floor (even a
 * quiet last word), [feed] returns [Action.DISCARD] so the caller falls back to full audio.
 */
class EarlySpeechDetector(
    val rate: Int = SpeechAudio.DEFAULT_RATE,
    val pauseMs: Int = 250,
    val marginDb: Double = 12.0,
    val minDb: Double = -45.0,
    val afterMarginDb: Double = 6.0,
    val afterMinDb: Double = SpeechAudio.SILENCE_DBFS + 3.0,
    initialNoiseDb: Double = -60.0
) {
    enum class Action { NONE, START_EARLY, DISCARD }

    var noiseDb: Double = initialNoiseDb
        private set

    var hasValidSnapshot: Boolean = false
        private set

    private var heard = false
    private var silentSamples = 0L
    private var snapped = false
    private var rest = ByteArray(0)

    private val windowBytes: Int
        get() = maxOf(2, (rate * SpeechAudio.CHUNK_MS / 1000) * 2)

    fun feed(chunk: ByteArray): Action {
        val data = if (rest.isEmpty()) chunk else rest + chunk
        val step = windowBytes
        val whole = data.size - (data.size % step)
        rest = if (whole < data.size) data.copyOfRange(whole, data.size) else ByteArray(0)

        var action = Action.NONE
        var i = 0
        while (i < whole) {
            val level = levelOf(data, i, step)
            if (level == Level.QUIET || (level == Level.SOUND && !heard)) {
                silentSamples += (step / 2).toLong()
            } else {
                if (level == Level.VOICE) heard = true
                silentSamples = 0L
                if (snapped && hasValidSnapshot) {
                    hasValidSnapshot = false
                    action = Action.DISCARD
                }
            }
            i += step
        }

        if (heard && silentSamples * 1000L >= pauseMs.toLong() * rate.toLong() && !hasValidSnapshot) {
            snapped = true
            hasValidSnapshot = true
            return Action.START_EARLY
        }
        return action
    }

    fun reset(newNoiseDb: Double = noiseDb) {
        noiseDb = newNoiseDb
        heard = false
        silentSamples = 0L
        snapped = false
        hasValidSnapshot = false
        rest = ByteArray(0)
    }

    private enum class Level { VOICE, SOUND, QUIET }

    private fun levelOf(data: ByteArray, offset: Int, length: Int): Level {
        val db = SpeechAudio.rmsDbfs(data, offset, length)
        if (db > maxOf(minDb, noiseDb + marginDb)) return Level.VOICE
        val sound = db > maxOf(afterMinDb, noiseDb + afterMarginDb)
        if (!heard || !sound) {
            noiseDb = 0.95 * noiseDb + 0.05 * db
        }
        return if (sound) Level.SOUND else Level.QUIET
    }
}

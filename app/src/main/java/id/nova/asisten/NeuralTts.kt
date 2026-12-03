package id.nova.asisten

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Suara neural offline NOVA: Piper "id_ID-news_tts-medium" lewat sherpa-onnx.
 * Kalimat dibuat satu per satu dan langsung diputar (streaming) agar cepat terdengar.
 */
class NeuralTts(private val ctx: Context) {

    interface Listener {
        fun onEvent(event: String, data: String)
    }

    companion object {
        const val VOICE = "id_ID-news_tts-medium"
    }

    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var tts: OfflineTts? = null
    @Volatile private var seq = 0
    @Volatile private var track: AudioTrack? = null
    @Volatile var volume: Float = 1f
    /** 1.0 = asli; < 1 = nada lebih rendah/berat (diputar lebih lambat, dibuat lebih cepat agar tempo tetap). */
    @Volatile var pitch: Float = 1f

    fun dir(): File = File(ctx.filesDir, "voices/$VOICE")

    fun installed(): Boolean {
        val d = dir()
        return File(d, "$VOICE.onnx").exists() && File(d, "tokens.txt").exists() &&
            File(d, "espeak-ng-data/phontab").exists()
    }

    fun sizeBytes(): Long = dir().walkTopDown().filter { it.isFile }.map { it.length() }.sum()

    /** Ekstrak paket .tar.bz2 resmi sherpa-onnx ke penyimpanan internal. */
    fun install(archive: File, l: Listener) {
        exec.execute {
            val target = dir()
            val tmp = File(target.parentFile, "$VOICE.tmp")
            try {
                tmp.deleteRecursively()
                tmp.mkdirs()
                TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive), 1 shl 16))).use { tar ->
                    var e = tar.nextEntry
                    val root = tmp.canonicalPath + File.separator
                    while (e != null) {
                        val rel = e.name.substringAfter('/', "")          // buang folder teratas
                        if (rel.isNotEmpty()) {
                            val out = File(tmp, rel)
                            if (!out.canonicalPath.startsWith(root)) throw SecurityException("jalur arsip tidak aman")
                            if (e.isDirectory) out.mkdirs() else {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { tar.copyTo(it, 1 shl 16) }
                            }
                        }
                        e = tar.nextEntry
                    }
                }
                release()
                target.deleteRecursively()
                if (!tmp.renameTo(target)) throw IllegalStateException("gagal memasang suara")
                archive.delete()
                if (!installed()) throw IllegalStateException("isi paket suara tidak lengkap")
                l.onEvent("neuralInstalled", "")
            } catch (t: Throwable) {
                tmp.deleteRecursively()
                l.onEvent("neuralError", t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun engine(): OfflineTts {
        tts?.let { return it }
        val d = dir()
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(d, "$VOICE.onnx").absolutePath,
                    tokens = File(d, "tokens.txt").absolutePath,
                    dataDir = File(d, "espeak-ng-data").absolutePath,
                    noiseScale = 0.6f,
                    noiseScaleW = 0.75f,
                    lengthScale = 1.0f,
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            maxNumSentences = 1,
            silenceScale = 0.2f,
        )
        val t = OfflineTts(assetManager = null, config = cfg)
        tts = t
        return t
    }

    /** segmentsJson: [{t: teks, r: kecepatan, s: jeda ms}] dari voice.js */
    fun speak(segmentsJson: String, l: Listener) {
        val my = ++seq
        stopTrack()
        exec.execute {
            try {
                val segs = JSONArray(segmentsJson)
                val engine = engine()
                val pf = pitch.coerceIn(0.7f, 1.0f)
                val rate = (engine.sampleRate() * pf).toInt()
                val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                val at = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(minBuf, rate * 4 / 2))
                    .build()
                track = at
                var written = 0L
                var started = false
                for (k in 0 until segs.length()) {
                    if (my != seq) return@execute
                    val s = segs.getJSONObject(k)
                    val text = s.optString("t").trim()
                    if (text.isEmpty()) continue
                    val speed = (s.optDouble("r", 1.0).toFloat() / pf).coerceIn(0.75f, 1.8f)
                    val audio = engine.generate(text, 0, speed)
                    if (my != seq) return@execute
                    val v = volume
                    val pcm = audio.samples
                    if (v < 0.999f) for (i in pcm.indices) pcm[i] *= v
                    if (!started) {
                        at.play()
                        started = true
                        l.onEvent("speakStart", "neural")
                    }
                    at.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    written += pcm.size
                    val pauseMs = s.optInt("s", 0)
                    if (pauseMs > 0 && k < segs.length() - 1) {
                        val silence = FloatArray(rate * pauseMs / 1000)
                        at.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
                        written += silence.size
                    }
                }
                // Tunggu sampai audio benar-benar selesai diputar
                while (my == seq && started && at.playbackHeadPosition < written) Thread.sleep(40)
                if (my == seq) {
                    stopTrack()
                    l.onEvent("speakEnd", "")
                }
            } catch (t: Throwable) {
                stopTrack()
                if (my == seq) l.onEvent("neuralFail", t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun stopTrack() {
        val t = track
        track = null
        if (t != null) {
            try { t.pause(); t.flush() } catch (_: Throwable) {}
            try { t.release() } catch (_: Throwable) {}
        }
    }

    fun stop() {
        seq++
        stopTrack()
    }

    fun release() {
        stop()
        val t = tts
        tts = null
        try { t?.release() } catch (_: Throwable) {}
    }

    fun delete(): Boolean {
        release()
        return dir().deleteRecursively()
    }

    fun shutdown() {
        release()
        exec.shutdownNow()
    }
}

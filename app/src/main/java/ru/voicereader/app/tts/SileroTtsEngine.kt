package ru.voicereader.app.tts

import android.content.Context
import android.util.Log
import com.facebook.soloader.SoLoader
import org.pytorch.IValue
import org.pytorch.LiteModuleLoader
import org.pytorch.LitePyTorchAndroid
import org.pytorch.Module
import org.pytorch.Tensor
import org.pytorch.executorch.EValue
import ru.kost.ruvoice.SileroData
import ru.kost.ruvoice.audio.Pcm
import ru.kost.ruvoice.audio.Tempo
import ru.kost.ruvoice.bin.StressBin
import ru.kost.ruvoice.text.AssetTable
import ru.kost.ruvoice.text.Emoji
import ru.kost.ruvoice.text.HardE
import ru.kost.ruvoice.text.Layers
import ru.kost.ruvoice.text.Marks
import ru.kost.ruvoice.text.Morph
import ru.kost.ruvoice.text.Normalizer
import ru.kost.ruvoice.text.Rules
import ru.kost.ruvoice.text.SentenceType
import ru.kost.ruvoice.text.Stress
import ru.kost.ruvoice.text.StressModels
import ru.kost.ruvoice.text.SymbolNames
import ru.kost.ruvoice.text.YoDict
import ru.voicereader.app.model.VoiceOption
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp

/**
 * Встроенный оффлайн-движок Silero v5.5 RU (48 кГц, 5 голосов).
 * Использует модули нормализации и расстановки ударений из RuVoice (CC BY-NC-SA 4.0).
 */
class SileroTtsEngine(context: Context) : StressModels {

    private val appContext = context.applicationContext
    private val lock = Any()

    private var data: SileroData? = null
    private var stress: Stress? = null
    private var mel: Module? = null
    private var head: Module? = null
    private var backbone: org.pytorch.executorch.Module? = null
    private var acc: Module? = null
    private var homo: Module? = null

    fun ensureLoaded() {
        synchronized(lock) {
            if (mel != null && head != null && backbone != null && acc != null && data != null) return

            initSoLoader()
            val d = loadSharedData(appContext)
            data = d
            if (stress == null) {
                stress = Stress(d, this)
            }

            val threads = fastCores.coerceIn(2, 4)
            runCatching { LitePyTorchAndroid.setNumThreads(threads) }

            if (mel == null) {
                mel = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/tts_mel.ptl")
            }
            if (head == null) {
                head = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/head.ptl")
            }
            if (backbone == null) {
                backbone = loadBackbone(threads)
            }
            if (acc == null) {
                acc = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/accentor.ptl")
            }
            if (homo == null) {
                homo = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/homo.ptl")
            }
        }
    }

    fun synthesizePcm16(
        rawText: String,
        voice: VoiceOption,
        speed: Float,
        cancelled: () -> Boolean
    ): ShortArray? {
        ensureLoaded()
        if (cancelled()) return null

        val d = data ?: return null
        val st = stress ?: return null
        val sym = d.sym
        val layer = Layers.of("ru")
        val rules = Rules()
        val questions = layer.questions(d)

        var text = rawText.trim()
        if (text.isBlank()) return null

        if (rules.on("exclaim")) text = Marks.exclaim(text)
        if (rules.on("question") && SentenceType.classify(text, questions, rules) == "general_q") {
            text = Marks.question(text, verb = questions::verb)
        }
        val marks = Marks.parse(text, rules.focusLevel)
        val prepared = layer.prepare(marks.text, sym.allowed, rules)
        if (prepared.none { it != '+' && it in sym.alphabet }) return null

        return synchronized(lock) {
            if (cancelled()) return@synchronized null

            val (accented, endDot) = st.modelEnd(st.apply(prepared, marks.text))
            val spoken = st.stretchShort(accented).let {
                when (voice.sileroKey) {
                    "aidar" -> st.yaOnset(it)
                    "kseniya", "eugene" -> st.clusterOnset(it)
                    else -> it
                }
            }
            val forModel = st.forModel(spoken)
            val seq = sym.sequence(forModel)
            if (seq.size <= 2) return@synchronized null

            val sentenceType = SentenceType.classify(marks.text, questions, rules)
            val typeIds = SentenceType.typeIds(prepared, sentenceType, seq.size, d)
            val speakerId = d.speakers[voice.sileroKey] ?: d.speakers["xenia"] ?: 0

            val al = Marks.align(marks.words, spoken, seq.size, sym)
            val symbDurs = if (endDot) mapOf((seq.size - 2).toLong() to 1L) + al.symbDurs else al.symbDurs

            val n = seq.size.toLong()
            val args = arrayOf(
                IValue.from(Tensor.fromBlob(seq, longArrayOf(1, n))),
                IValue.from(Tensor.fromBlob(longArrayOf(speakerId.toLong()), longArrayOf(1))),
                IValue.from(SAMPLE_RATE.toLong()),
                if (symbDurs.isEmpty()) IValue.optionalNull() else IValue.dictLongKeyFrom(symbDurs.mapValues { IValue.from(it.value) }),
                IValue.from(Tensor.fromBlob(al.rates, longArrayOf(1, n))),
                IValue.from(Tensor.fromBlob(al.pitches, longArrayOf(1, n))),
                IValue.optionalNull(),
                IValue.optionalNull(),
                IValue.from("cpu"),
                IValue.from(-1L),
                IValue.from(false),
                IValue.from(Tensor.fromBlob(typeIds, longArrayOf(1, n))),
                if (al.focus.all { it == 0L }) IValue.optionalNull() else IValue.from(Tensor.fromBlob(al.focus, longArrayOf(1, n)))
            )

            val out = mel!!.forward(*args).toTuple()
            val melT = out[0].toTensor()
            if (cancelled()) return@synchronized null

            val hid = backbone!!.forward(
                EValue.from(org.pytorch.executorch.Tensor.fromBlob(melT.dataAsFloatArray, melT.shape()))
            )[0].toTensor()
            if (cancelled()) return@synchronized null

            val audio = head!!.forward(
                IValue.from(Tensor.fromBlob(hid.dataAsFloatArray, hid.shape())),
                IValue.from(SAMPLE_RATE.toLong()),
                IValue.from(0.0),
                IValue.from(true)
            ).toTensor().dataAsFloatArray

            if (audio.isEmpty()) return@synchronized null

            val pcm = Pcm.toPcm16(audio)
            val clampedSpeed = speed.coerceIn(0.6f, 1.8f)
            if (clampedSpeed != 1.0f) {
                Tempo.stretch(pcm, SAMPLE_RATE, clampedSpeed)
            } else {
                pcm
            }
        }
    }

    override fun accentor(words: List<String>): Pair<Array<FloatArray>, Array<FloatArray>> {
        synchronized(lock) {
            if (acc == null) {
                acc = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/accentor.ptl")
            }
            val out = acc!!.forward(IValue.listFrom(*words.map { IValue.from(it) }.toTypedArray()))
            val parts = if (out.isTuple) out.toTuple() else arrayOf(out)
            val stressRows = softmaxRows(parts[0].toTensor())
            val yoRows = parts.getOrNull(1)?.takeIf { it.isTensor }?.let { softmaxRows(it.toTensor()) }
                ?: Array(stressRows.size) { FloatArray(0) }
            return stressRows to yoRows
        }
    }

    override fun homo(ids: List<LongArray>, starts: LongArray, ends: LongArray): FloatArray {
        synchronized(lock) {
            if (ids.isEmpty()) return FloatArray(0)
            val d = data ?: loadSharedData(appContext)
            if (homo == null) {
                homo = LiteModuleLoader.loadModuleFromAsset(appContext.assets, "silero/homo.ptl")
            }
            val b = ids.size
            val len = ids.maxOf { it.size }
            val flat = LongArray(b * len) { d.bertPad.toLong() }
            for ((i, row) in ids.withIndex()) row.copyInto(flat, i * len)
            val logits = homo!!.forward(
                IValue.from(Tensor.fromBlob(flat, longArrayOf(b.toLong(), len.toLong()))),
                IValue.from(Tensor.fromBlob(starts, longArrayOf(b.toLong()))),
                IValue.from(Tensor.fromBlob(ends, longArrayOf(b.toLong())))
            ).toTensor().dataAsFloatArray
            return FloatArray(b) { (1.0 / (1.0 + exp(-logits[it].toDouble()))).toFloat() }
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { mel?.destroy() }
            runCatching { head?.destroy() }
            runCatching { backbone?.destroy() }
            runCatching { acc?.destroy() }
            runCatching { homo?.destroy() }
            mel = null
            head = null
            backbone = null
            acc = null
            homo = null
        }
    }

    private fun loadBackbone(threads: Int): org.pytorch.executorch.Module {
        val f = File(appContext.filesDir, "silero_backbone_v55.pte")
        val assetLen = appContext.assets.openFd("silero/backbone.pte").use { it.length }
        if (!f.exists() || f.length() != assetLen) {
            val tmp = File(appContext.filesDir, "silero_backbone_v55.tmp")
            appContext.assets.open("silero/backbone.pte").use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            }
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        }
        return org.pytorch.executorch.Module.load(
            f.absolutePath,
            org.pytorch.executorch.Module.LOAD_MODE_MMAP,
            threads
        )
    }

    private fun initSoLoader() {
        if (!soLoaderReady) {
            synchronized(SileroTtsEngine::class.java) {
                if (!soLoaderReady) {
                    SoLoader.init(appContext, false)
                    soLoaderReady = true
                }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 48000
        private const val TAG = "SileroTtsEngine"

        @Volatile
        private var soLoaderReady = false

        @Volatile
        private var sharedData: SileroData? = null

        private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?…])\\s+")

        fun splitIntoChunks(paragraph: String, maxChunkChars: Int = 220): List<String> {
            val trimmed = paragraph.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.length <= maxChunkChars) return listOf(trimmed)

            val sentences = trimmed.split(SENTENCE_SPLIT_REGEX)
            val chunks = mutableListOf<String>()
            for (sentence in sentences) {
                val s = sentence.trim()
                if (s.isEmpty()) continue
                if (s.length <= maxChunkChars) {
                    chunks.add(s)
                } else {
                    var remaining = s
                    while (remaining.length > maxChunkChars) {
                        var cut = remaining.lastIndexOf(',', maxChunkChars)
                        if (cut < maxChunkChars / 2) {
                            cut = remaining.lastIndexOf(' ', maxChunkChars)
                        }
                        if (cut <= 0) cut = maxChunkChars
                        chunks.add(remaining.substring(0, cut + 1).trim())
                        remaining = remaining.substring(cut + 1).trim()
                    }
                    if (remaining.isNotEmpty()) chunks.add(remaining)
                }
            }
            return chunks
        }

        private val fastCores: Int by lazy {
            val freqs = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }
                ?.mapNotNull { runCatching { File(it, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull() }
                ?: emptyList()
            val fast = freqs.minOrNull()?.let { m -> freqs.count { it > m } } ?: 0
            if (fast > 0) fast else Runtime.getRuntime().availableProcessors()
        }

        private fun loadSharedData(ctx: Context): SileroData = sharedData ?: synchronized(this) {
            sharedData ?: run {
                val app = ctx.applicationContext
                val d = SileroData(StressBin.File(openAssetBuffer(app, "silero/stress.bin")))
                Normalizer.morph = runCatching { Morph.open(app) }
                    .onFailure { Log.e(TAG, "morph.bin open error", it) }.getOrNull()
                YoDict.shared = YoDict(d.yo)
                HardE.shared = runCatching { HardE.open(app) }
                    .onFailure { Log.e(TAG, "hard_e.txt open error", it) }.getOrNull()
                Emoji.shared = runCatching { Emoji.open(app) }
                    .onFailure { Log.e(TAG, "emoji_ru.tsv open error", it) }.getOrNull()
                SymbolNames.cldr = runCatching { SymbolNames.open(app) }
                    .onFailure { Log.e(TAG, "symbols_ru.tsv open error", it) }.getOrNull()
                AssetTable.context = app
                d.also { sharedData = it }
            }
        }

        private fun openAssetBuffer(ctx: Context, name: String): ByteBuffer = try {
            ctx.assets.openFd(name).use { fd ->
                fd.createInputStream().channel.use {
                    it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
        } catch (_: IOException) {
            ByteBuffer.wrap(ctx.assets.open(name).use { it.readBytes() })
        }

        private fun softmaxRows(t: Tensor): Array<FloatArray> {
            val rows = t.shape()[0].toInt()
            val cols = t.shape()[1].toInt()
            val d = t.dataAsFloatArray
            return Array(rows) { r ->
                val base = r * cols
                var mx = Float.NEGATIVE_INFINITY
                for (c in 0 until cols) if (d[base + c] > mx) mx = d[base + c]
                var s = 0.0
                val out = FloatArray(cols)
                for (c in 0 until cols) {
                    val v = exp((d[base + c] - mx).toDouble())
                    out[c] = v.toFloat()
                    s += v
                }
                for (c in 0 until cols) out[c] = (out[c] / s).toFloat()
                out
            }
        }
    }
}

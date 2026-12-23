package org.chronobible.app

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/**
 * Offline neural voices (Piper models run by sherpa-onnx), bundled in assets/voices/bible and
 * assets/voices/extra. Models load on first use and stay in memory until release().
 */
class NeuralVoice(private val ctx: Context) {
    private var bible: OfflineTts? = null
    private var extra: OfflineTts? = null
    private var dataDir: String? = null

    fun available(): Boolean = hasVoice("bible") && hasVoice("extra")

    private fun hasVoice(dir: String): Boolean = try {
        ctx.assets.list("voices/$dir")?.contains("model.onnx") == true
    } catch (e: Exception) {
        false
    }

    /** Display name of a bundled voice, e.g. "en_US-ryan-high". */
    fun voiceName(dir: String): String = try {
        ctx.assets.open("voices/$dir/name.txt").bufferedReader().use { it.readText().trim() }
    } catch (e: Exception) {
        dir
    }

    /** Which bundled folder to use for the Bible or extra books, honoring the swap setting. */
    private fun folder(extraBook: Boolean): String {
        val swap = Prefs(ctx).swapVoices()
        return if (extraBook != swap) "extra" else "bible"
    }

    private fun engine(extraBook: Boolean): OfflineTts {
        val dir = folder(extraBook)
        if (dir == "bible") {
            if (bible == null) bible = make(dir)
            return bible!!
        }
        if (extra == null) extra = make(dir)
        return extra!!
    }

    private fun make(dir: String): OfflineTts {
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = "voices/$dir/model.onnx",
                    tokens = "voices/$dir/tokens.txt",
                    dataDir = espeakDir(),
                ),
                numThreads = threads(),
                debug = false,
                provider = "cpu",
            ),
        )
        return OfflineTts(assetManager = ctx.assets, config = cfg)
    }

    private fun threads(): Int {
        val n = Runtime.getRuntime().availableProcessors()
        return if (n >= 8) 4 else if (n >= 4) 2 else 1
    }

    fun sampleRate(extraBook: Boolean): Int = engine(extraBook).sampleRate()

    /** Speaks one piece of text and returns samples in [-1, 1]. */
    fun generate(text: String, extraBook: Boolean): FloatArray =
        engine(extraBook).generate(text = text, sid = 0, speed = 1.0f).samples

    fun release() {
        bible?.release(); bible = null
        extra?.release(); extra = null
    }

    /** The phoneme data must be a real folder, so it is copied out of the app once. */
    @Synchronized
    private fun espeakDir(): String {
        dataDir?.let { return it }
        val target = File(ctx.filesDir, "espeak-ng-data")
        val marker = File(target, ".copied-v1")
        if (!marker.exists()) {
            target.deleteRecursively()
            copyAssetDir("espeak-ng-data", target)
            marker.writeText("ok")
        }
        dataDir = target.absolutePath
        return target.absolutePath
    }

    private fun copyAssetDir(path: String, dest: File) {
        val children = ctx.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            ctx.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        for (c in children) copyAssetDir("$path/$c", File(dest, c))
    }
}

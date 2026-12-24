package org.chronobible.app

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/**
 * Offline neural voices (Piper models run by sherpa-onnx). They are downloaded once, only when the
 * phone has to make audio itself, into private storage (see VoicePacks). Models load on first use
 * and stay in memory until release().
 */
class NeuralVoice(private val ctx: Context) {
    private var bible: OfflineTts? = null
    private var extra: OfflineTts? = null

    fun available(): Boolean = VoicePacks.allReady(ctx)

    /** Downloads the voices if needed (one time). Returns true when both are ready. */
    fun ensure(): Boolean = VoicePacks.ensureAll(ctx)

    /** Display name of a voice, e.g. "en_US-ryan-high". */
    fun voiceName(dir: String): String = VoicePacks.name(ctx, dir)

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
        val d = VoicePacks.dir(ctx, dir)
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(d, "model.onnx").absolutePath,
                    tokens = File(d, "tokens.txt").absolutePath,
                    dataDir = File(d, "espeak-ng-data").absolutePath,
                ),
                numThreads = threads(),
                debug = false,
                provider = "cpu",
            ),
        )
        return OfflineTts(assetManager = null, config = cfg)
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
}

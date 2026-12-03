package id.nova.asisten

import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import dev.ffmpegkit.llama.LlamaResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Otak AI offline NOVA: menjalankan model GGUF (llama.cpp) langsung di HP.
 * Dipanggil dari Java lewat Callback sederhana.
 */
class LocalLlm {

    interface Callback {
        fun onResult(ok: Boolean, text: String, tokensPerSecond: Float)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var model: LlamaModel? = null

    @Volatile
    var loadedPath: String? = null
        private set

    fun complete(path: String, prompt: String, system: String, maxTokens: Int, threads: Int, cb: Callback) {
        scope.launch {
            try {
                val result: LlamaResult = lock.withLock {
                    val current: LlamaModel? = model
                    val ready: LlamaModel
                    if (current != null && loadedPath == path) {
                        ready = current
                    } else {
                        if (current != null) Llama.releaseModel(current)
                        model = null
                        loadedPath = null
                        ready = Llama.loadModel(
                            path,
                            LlamaConfig(contextSize = 4096, threads = threads, temperature = 0.6f, topP = 0.9f),
                        )
                        model = ready
                        loadedPath = path
                    }
                    Llama.complete(ready, prompt, system, maxTokens)
                }
                cb.onResult(true, result.text, result.tokensPerSecond)
            } catch (e: Throwable) {
                cb.onResult(false, e.message ?: e.javaClass.simpleName, 0f)
            }
        }
    }

    fun release() {
        scope.launch {
            lock.withLock {
                val m = model
                if (m != null) Llama.releaseModel(m)
                model = null
                loadedPath = null
            }
        }
    }

    fun shutdown() {
        val m = model
        if (m != null) {
            try { Llama.releaseModel(m) } catch (_: Throwable) {}
        }
        model = null
        loadedPath = null
        scope.cancel()
    }
}

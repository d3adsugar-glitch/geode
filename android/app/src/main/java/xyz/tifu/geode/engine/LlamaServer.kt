package xyz.tifu.geode.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class LlamaServer(private val app: Context) {
    private val mutex = Mutex()
    private var proc: Process? = null

    @Volatile var port: Int = 0
        private set

    // External so MT Manager can read it:
    // /storage/emulated/0/Android/data/xyz.tifu.geode.mine/files/llama-server.log
    val logFile: File
        get() = File(app.getExternalFilesDir(null) ?: app.filesDir, "llama-server.log")

    suspend fun start(
        model: File,
        ctx: Int = 16384,
        gpuLayers: Int = 0,
    ): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            require(model.isFile) { "Model not found: ${model.absolutePath}" }
            stopLocked()

            val bin = File(app.applicationInfo.nativeLibraryDir, "libllama_server.so")
            require(bin.isFile) {
                "llama-server not packaged. nativeLibraryDir=${app.applicationInfo.nativeLibraryDir}"
            }
            bin.setExecutable(true, false)

            port = ServerSocket(0).use { it.localPort }

            val extra = File(model.parentFile, "args.txt").takeIf { it.isFile }
                ?.readText()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()

            val cmd = mutableListOf(
                bin.absolutePath,
                "-m", model.absolutePath,
                "--host", "127.0.0.1",
                "--port", port.toString(),
                "--api-key", LocalGguf.LOCAL_API_KEY,
                "-np", "1",
                "--jinja",
                "--no-webui",
            )
            if ("-c" !in extra && "--ctx-size" !in extra) {
                cmd += listOf("-c", ctx.toString())
            }
            if ("-ngl" !in extra) {
                cmd += listOf("-ngl", gpuLayers.toString())
            }
            cmd += extra

            logFile.parentFile?.mkdirs()
            logFile.writeText("CMD: ${cmd.joinToString(" ")}\n")
            Log.i(TAG, "Starting: ${cmd.joinToString(" ")}")

            proc = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                .start()

            val deadline = System.currentTimeMillis() + 300_000L
            while (System.currentTimeMillis() < deadline) {
                val p = proc
                if (p == null || !p.isAlive) {
                    val tail = runCatching { logFile.readText().takeLast(4000) }.getOrDefault("")
                    Log.e(TAG, "llama-server exited early:\n$tail")
                    error("llama-server exited early. Log tail:\n$tail")
                }
                val ok = runCatching {
                    val c = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
                    c.connectTimeout = 2000
                    c.readTimeout = 2000
                    c.setRequestProperty("Authorization", "Bearer ${LocalGguf.LOCAL_API_KEY}")
                    c.responseCode == 200
                }.getOrDefault(false)
                if (ok) {
                    Log.i(TAG, "llama-server ready on 127.0.0.1:$port")
                    return@withContext port
                }
                delay(1000)
            }
            error("llama-server not ready in 300s. Log: ${logFile.absolutePath}")
        }
    }

    fun stop() = stopLocked()

    private fun stopLocked() {
        runCatching { proc?.destroy() }
        proc = null
    }

    companion object {
        private const val TAG = "LlamaServer"
    }
}

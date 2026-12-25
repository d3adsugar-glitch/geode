package xyz.tifu.geode.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import xyz.tifu.geode.data.SettingsRepository
import xyz.tifu.geode.models.Protocol
import xyz.tifu.geode.models.Provider
import xyz.tifu.geode.models.Providers
import java.io.File

object LocalGguf {
    private const val TAG = "LocalGguf"
    const val PROVIDER_ID = "local-gguf"
    const val LOCAL_API_KEY = "local-key"
    private const val FOLDER = "llm"

    @Volatile private var server: LlamaServer? = null

    fun folder(app: Context): File =
        (app.getExternalFilesDir(FOLDER) ?: File(app.filesDir, FOLDER)).also { it.mkdirs() }

    fun findModel(app: Context): File? =
        folder(app).listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }
            ?.maxByOrNull { it.length() }

    suspend fun ensure(
        app: Context,
        providers: Providers,
        settings: SettingsRepository,
        ctx: Int = 16384,
        gpuLayers: Int = 99,
    ) = withContext(Dispatchers.IO) {
        val errFile = File(app.getExternalFilesDir(null) ?: app.filesDir, "local-gguf-error.txt")
        val model = findModel(app)
        if (model == null) {
            errFile.writeText("No .gguf in ${folder(app).absolutePath}")
            Log.i(TAG, "No .gguf model in ${folder(app).absolutePath}")
            return@withContext
        }
        Log.i(TAG, "Found GGUF: ${model.absolutePath} (${model.length()} bytes)")

        val argsText = File(model.parentFile, "args.txt").takeIf { it.isFile }?.readText().orEmpty()
        val overriddenCtx = Regex("(?:^|\\s)(?:-c|--ctx-size)\\s+(\\d+)")
            .find(argsText)?.groupValues?.get(1)?.toIntOrNull()
        val effectiveCtx = overriddenCtx ?: ctx

        val srv = server ?: LlamaServer(app).also { server = it }
        try {
            val port = srv.start(model, ctx = effectiveCtx, gpuLayers = gpuLayers)
            val p = Provider(
                id = PROVIDER_ID,
                name = "Local GGUF",
                baseUrl = "http://127.0.0.1:$port/v1",
                protocol = Protocol.OPENAI,
                model = model.nameWithoutExtension,
                vision = false,
                context = effectiveCtx,
                maxTokens = maxOf(1024, effectiveCtx / 4),
            )
            val currentRemote = settings.flow.first().selectedRemote
            providers.save(p, LOCAL_API_KEY)
            if (currentRemote.isEmpty() || currentRemote == PROVIDER_ID) {
                settings.setSelectedRemote(PROVIDER_ID)
            }
            errFile.writeText(
                "OK: $port ctx=$effectiveCtx gpuLayers=$gpuLayers\n\n" +
                    runCatching { srv.logFile.readText().takeLast(4000) }.getOrDefault("")
            )
            Log.i(TAG, "Activated $PROVIDER_ID -> ${p.baseUrl} (ctx=$effectiveCtx)")
        } catch (e: Exception) {
            errFile.writeText(
                Log.getStackTraceString(e) + "\n\n--- log ---\n" +
                    runCatching { srv.logFile.readText().takeLast(6000) }.getOrDefault("")
            )
            Log.e(TAG, "Local GGUF setup failed", e)
            throw e
        }
    }
}

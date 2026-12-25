package xyz.tifu.geode.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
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

    /** /sdcard/Android/data/<package>/files/llm */
    fun folder(app: Context): File =
        (app.getExternalFilesDir(FOLDER) ?: File(app.filesDir, FOLDER)).also { it.mkdirs() }

    fun findModel(app: Context): File? =
        folder(app).listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }
            ?.maxByOrNull { it.length() }

    suspend fun ensure(
        app: Context,
        providers: Providers,
        settings: SettingsRepository,
        ctx: Int = 8192,
        gpuLayers: Int = 99,
    ) = withContext(Dispatchers.IO) {
        val model = findModel(app)
        if (model == null) {
            Log.i(TAG, "No .gguf model in ${folder(app).absolutePath}")
            return@withContext
        }
        Log.i(TAG, "Found GGUF: ${model.absolutePath} (${model.length()} bytes)")
        val srv = server ?: LlamaServer(app).also { server = it }
        val port = srv.start(model, ctx = ctx, gpuLayers = gpuLayers)
        val p = Provider(
            id = PROVIDER_ID,
            name = "Local GGUF",
            baseUrl = "http://127.0.0.1:$port/v1",
            protocol = Protocol.OPENAI,
            model = model.nameWithoutExtension,
            vision = false,
            context = ctx,
            maxTokens = 1024,
        )
        providers.save(p, LOCAL_API_KEY)
        settings.setSelectedRemote(PROVIDER_ID)
        Log.i(TAG, "Activated $PROVIDER_ID -> ${p.baseUrl} (ctx=$ctx, ngl=$gpuLayers)")
    }
}

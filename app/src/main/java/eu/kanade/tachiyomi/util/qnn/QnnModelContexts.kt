package eu.kanade.tachiyomi.util.qnn

import android.content.Context
import android.os.Build
import android.util.Log
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.npu.NpuModelStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Compiles bundled FP16 or W8A8 DLCs once per model/runtime/device, outside the image cache. */
object QnnModelContexts {
    const val CACHE_VERSION = "22"
    const val PRECISION_W8A8 = 2
    private const val RUNTIME_VERSION = "2.49.0"
    private const val TAG = "QnnModelContexts"

    private val mutableStates = MutableStateFlow<Map<String, NpuModelStatus>>(emptyMap())
    val states = mutableStates.asStateFlow()

    private val mutableFp16Supported = MutableStateFlow<Boolean?>(null)
    val fp16Supported = mutableFp16Supported.asStateFlow()

    init {
        runCatching { System.loadLibrary("waifu2x-jni") }
    }

    /** Call on an IO worker. Unknown runtime errors are not cached as unsupported. */
    @Synchronized
    fun detectFp16Support(context: Context): Boolean? {
        mutableFp16Supported.value?.let { return it }
        val result = runCatching { nativeFp16Support(context.applicationInfo.nativeLibraryDir) }.getOrDefault(-1)
        val supported = when (result) {
            1 -> true
            0 -> false
            else -> null
        }
        if (supported != null) mutableFp16Supported.value = supported
        return supported
    }

    fun supportsW8a8(modelName: String?): Boolean =
        !BuildConfig.QNN_PRECOMPILED && modelName == "realesrgan-animevideov3-x2"

    fun supportedPrecisions(modelName: String?): List<Int> =
        if (supportsW8a8(modelName)) listOf(0, PRECISION_W8A8) else listOf(0)

    fun stateKey(modelName: String, precision: Int): String =
        if (precision == PRECISION_W8A8) "$modelName:w8a8" else modelName

    internal fun assetName(modelName: String, precision: Int): String {
        require(precision in supportedPrecisions(modelName)) { "INT8 W8A8 is unavailable for $modelName" }
        return if (precision == PRECISION_W8A8) "$modelName-w8a8" else modelName
    }

    internal fun contextFile(context: Context, modelName: String, precision: Int = 0): File =
        resolveModel(context, modelName, precision).binary

    private data class Model(val asset: String, val hash: String, val binary: File)

    private fun resolveModel(context: Context, modelName: String, precision: Int): Model {
        val manifest =
            JSONObject(context.assets.open("qnn-models/manifest.json").bufferedReader().use { it.readText() })
        val architecture = QualcommHtp.architecture(context) ?: error("No supported HTP runtime")
        val name = assetName(modelName, precision)
        val asset = if (BuildConfig.QNN_PRECOMPILED) "$name.v$architecture" else name
        require(manifest.has(asset) && modelName.matches(Regex("[a-z0-9-]+"))) { "Unknown QNN model: $asset" }
        val modelHash = manifest.getString(asset)
        // A driver/OS update can invalidate compiled binaries even on the same HTP architecture.
        val identity = listOf(
            CACHE_VERSION,
            RUNTIME_VERSION,
            modelHash,
            architecture.toString(),
            Build.FINGERPRINT,
            Build.SUPPORTED_ABIS.first(),
            if (precision == PRECISION_W8A8) "w8a8" else "fp16",
        ).joinToString("|")
        val key = sha256(identity.toByteArray()).take(32)
        val variant = if (precision == PRECISION_W8A8) "w8a8/" else ""
        return Model(asset, modelHash, File(context.noBackupFilesDir, "qnn-contexts/$modelName/$variant$key/context.bin"))
    }

    /** Blocking: call on an IO worker. Serialization also prevents duplicate preparations from the UI and decoder. */
    @Synchronized
    fun prepare(context: Context, modelName: String, retry: Boolean = false, precision: Int = 0): File? {
        val stateKey = stateKey(modelName, precision)
        val previous = mutableStates.value[stateKey]
        if (previous is NpuModelStatus.Failed && !retry) return null
        return runCatching {
            val (asset, modelHash, binary) = resolveModel(context, modelName, precision)
            check(precision == PRECISION_W8A8 || detectFp16Support(context) != false) {
                "FP16 is unavailable on this device; choose an INT8-capable model or Vulkan"
            }
            val directory = requireNotNull(binary.parentFile)
            check(directory.isDirectory || directory.mkdirs()) { "Unable to create NPU model directory" }
            val checksum = File(directory, "context.sha256")
            if (binary.length() > 0 && checksum.isFile && checksum.readText() == sha256(binary)) {
                setState(stateKey, NpuModelStatus.Ready(binary))
                Log.d(TAG, "Reusing persisted context: $asset")
                return@runCatching binary
            }
            setState(stateKey, NpuModelStatus.Preparing)
            // An uncommitted/modified binary must never be mistaken for a prepared context.
            check(!binary.exists() || binary.delete()) { "Unable to replace invalid NPU context" }
            checksum.delete()
            val dlc = File(directory, "model.dlc")
            val temporary = File(directory, "model.partial")
            val extension = if (BuildConfig.QNN_PRECOMPILED) "bin" else "dlc"
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                context.assets.open("qnn-models/$asset.$extension").use { input ->
                    temporary.outputStream().use(input::copyTo)
                }
                check(sha256(temporary) == modelHash) { "Invalid QNN asset checksum: $asset" }
                if (BuildConfig.QNN_PRECOMPILED) {
                    check(temporary.renameTo(binary)) { "Unable to install QNN context" }
                } else {
                    check(temporary.renameTo(dlc)) { "Unable to extract NPU model" }
                    val error = nativeCompile(dlc.absolutePath, binary.absolutePath, context.applicationInfo.nativeLibraryDir)
                    check(error.isEmpty()) { error }
                }
                check(binary.length() > 0) { "Empty NPU context" }
                val pendingChecksum = File(directory, "context.sha256.partial")
                pendingChecksum.writeText(if (BuildConfig.QNN_PRECOMPILED) modelHash else sha256(binary))
                check(pendingChecksum.renameTo(checksum)) { "Unable to commit NPU context checksum" }
                Log.i(TAG, "Prepared $asset in ${android.os.SystemClock.elapsedRealtime() - started} ms")
            } finally {
                temporary.delete()
                dlc.delete()
            }
            setState(stateKey, NpuModelStatus.Ready(binary))
            // Reclaim obsolete versions only after a replacement has been successfully prepared.
            directory.parentFile?.listFiles()?.filter {
                it.isDirectory && it != directory && it.name.matches(Regex("[a-f0-9]{32}"))
            }?.forEach { it.deleteRecursively() }
            binary
        }.onFailure { error ->
            Log.e(TAG, "Unable to prepare $stateKey; enhancement skipped", error)
            setState(stateKey, NpuModelStatus.Failed(error.message.orEmpty()))
        }.getOrNull()
    }

    private fun setState(modelName: String, status: NpuModelStatus) {
        mutableStates.update { it + (modelName to status) }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private external fun nativeFp16Support(nativeLibraryDir: String): Int

    private external fun nativeCompile(dlcPath: String, contextPath: String, nativeLibraryDir: String): String
}

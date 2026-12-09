package br.dev.cleilton.upscaler.engine

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * L3 — Ponte JNI para o motor nativo (NCNN).
 *
 * Fase 1: o motor é Vulkan por padrão (seletor na tela), com fallback
 * CPU se a inferência Vulkan falhar — a saída em FP16/empacotada já é
 * normalizada no nativo antes de ser lida (ver native_engine.cpp), que
 * era a causa do crash da run #8. Em CPU o tile é 128 px (provado no
 * aparelho); em Vulkan, 256 px.
 *
 * O modelo é carregado a partir de assets (realesrgan-x4plus.param/.bin).
 * Se os arquivos ainda não estiverem em assets, [loadModel] retorna false
 * e a UI informa que o modelo está pendente — o app não trava.
 */
object NcnnEngine {

    init {
        System.loadLibrary("upscaler_engine")
    }

    /** Nome do arquivo de marcador de estágio no cache do app. */
    const val CRASH_MARKER_FILE = "upscaler_crash_marker.txt"

    /** Caminho do arquivo de marcador de estágio no cache do app. */
    fun crashMarkerPath(context: Context): String =
        java.io.File(context.cacheDir, CRASH_MARKER_FILE).absolutePath

    /** Registra no nativo onde gravar o marcador de estágio. */
    fun setMarkerPath(path: String) {
        try {
            nativeSetMarkerPath(path)
        } catch (e: Exception) {
            lastError = "não foi possível registrar o marcador: ${e.message}"
        }
    }

    /**
     * Lê o marcador deixado por uma sessão anterior. Retorna null se não
     * houver marcador, se ele disser "concluido" ou se estiver vazio —
     * ou seja, só retorna algo quando a última tentativa parou no meio
     * (crash ou fechamento) e vale mostrar na tela onde parou.
     */
    fun readCrashMarker(context: Context): String? {
        val file = java.io.File(context.cacheDir, CRASH_MARKER_FILE)
        if (!file.exists()) return null
        val text = try {
            file.readText().trim()
        } catch (e: Exception) {
            return null
        }
        if (text.isBlank() || text == "concluido") return null
        return text
    }

    /** Tamanho do tile usado no último upscale (px, lado de entrada). */
    var lastTileSize: Int = 0
        private set

    /** true quando o último upscale usou Vulkan; false = CPU. */
    var lastUsedVulkan: Boolean = false
        private set

    /** true quando o último upscale só concluiu via fallback CPU. */
    var lastCpuFallback: Boolean = false
        private set

    /** Último erro detalhado do motor nativo (mostrado na tela). */
    var lastError: String = ""
        private set

    /** Motor escolhido na tela (true = Vulkan, padrão; false = CPU). */
    var useVulkan: Boolean = true
        private set

    /** Escolhe o motor para o próximo upscale e registra no nativo. */
    fun setEngine(useVulkan: Boolean) {
        this.useVulkan = useVulkan
        try {
            nativeSetEngine(useVulkan)
        } catch (e: Exception) {
            lastError = "não foi possível escolher o motor: ${e.message}"
        }
    }

    /** Carrega o modelo a partir de assets. Retorna false se faltar arquivo. */
    fun loadModel(context: Context): Boolean {
        // Garante que o nativo carregue com o motor escolhido (o flag
        // nativo pode ter sido recriado com o processo).
        try {
            nativeSetEngine(useVulkan)
        } catch (e: Exception) {
            lastError = "não foi possível escolher o motor: ${e.message}"
        }
        // Registra o AAssetManager para o nativo tentar o carregamento por
        // AAsset antes dos buffers em memória.
        try {
            nativeSetAssetManager(context.assets)
        } catch (e: Exception) {
            lastError = "não foi possível registrar o AssetManager: ${e.message}"
        }
        val param = try {
            context.assets.open("realesrgan-x4plus.param").readBytes()
        } catch (e: Exception) {
            lastError = "realesrgan-x4plus.param não encontrado em assets"
            return false
        }
        val bin = try {
            context.assets.open("realesrgan-x4plus.bin").readBytes()
        } catch (e: Exception) {
            lastError = "realesrgan-x4plus.bin não encontrado em assets"
            return false
        }
        val ok = nativeLoadModel(param, bin)
        lastError = if (ok) "" else nativeGetLastError()
        return ok
    }

    /** Amplia [input] por 4x. Retorna null se o motor não estiver carregado. */
    fun upscale(input: Bitmap, totalRamBytes: Long, scale: Int = 4): UpscaleResult? {
        require(scale == 2 || scale == 4) { "Ampliação suportada: 2x ou 4x" }
        val w = input.width
        val h = input.height
        val rgba = ByteArray(w * h * 4)
        input.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
        val hasAlpha = input.hasAlpha()

        val out = nativeUpscaleImage(rgba, w, h, hasAlpha, totalRamBytes) ?: run {
            lastError = nativeGetLastError()
            return null
        }
        val outW = w * 4
        val outH = h * 4
        val outBitmap4x = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        outBitmap4x.copyPixelsFromBuffer(ByteBuffer.wrap(out))

        // O modelo Real-ESRGAN x4plus só faz 4x de verdade: 2x é a saída
        // 4x reduzida pela metade com filtro (bilinear).
        val outBitmap = if (scale == 2) {
            Bitmap.createScaledBitmap(outBitmap4x, w * 2, h * 2, true)
                .also { outBitmap4x.recycle() }
        } else {
            outBitmap4x
        }

        lastTileSize = nativeGetLastTileSize()
        lastUsedVulkan = nativeGetLastUsedVulkan()
        lastCpuFallback = nativeGetLastCpuFallback()
        lastError = ""
        return UpscaleResult(
            bitmap = outBitmap,
            timeMs = nativeGetLastTimeMs(),
            peakMemoryMb = nativeGetPeakMemoryMb(),
            tileSize = lastTileSize,
            usedVulkan = lastUsedVulkan,
            scale = scale,
        )
    }

    /** Amplia um único tile RGBA (debug/teste). Retorna null em caso de erro. */
    fun upscaleTile(rgba: ByteArray, width: Int, height: Int): ByteArray? =
        nativeUpscaleTile(rgba, width, height)

    /** Amplia um PNG em bytes e devolve o PNG ampliado (caminho L4, Fase 1). */
    fun upscalePng(pngBytes: ByteArray, totalRamBytes: Long): ByteArray? =
        nativeUpscalePng(pngBytes, totalRamBytes)

    fun isVulkanAvailable(): Boolean = nativeIsVulkanAvailable()

    fun totalRamBytes(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem
    }

    data class UpscaleResult(
        val bitmap: Bitmap,
        val timeMs: Long,
        val peakMemoryMb: Long,
        val tileSize: Int,
        val usedVulkan: Boolean,
        /** Ampliação escolhida na tela (2 ou 4). O motor sempre roda 4x. */
        val scale: Int = 4,
    )

    private external fun nativeLoadModel(param: ByteArray, bin: ByteArray): Boolean
    private external fun nativeSetAssetManager(assetManager: Any)
    private external fun nativeSetEngine(useVulkan: Boolean)
    private external fun nativeUpscaleImage(
        rgba: ByteArray,
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        totalRamBytes: Long,
    ): ByteArray?

    private external fun nativeUpscaleTile(rgba: ByteArray, width: Int, height: Int): ByteArray?
    private external fun nativeUpscalePng(png: ByteArray, totalRamBytes: Long): ByteArray?
    private external fun nativeGetLastTimeMs(): Long
    private external fun nativeGetPeakMemoryMb(): Long
    private external fun nativeGetLastTileSize(): Int
    private external fun nativeGetLastUsedVulkan(): Boolean
    private external fun nativeIsVulkanAvailable(): Boolean
    private external fun nativeGetLastError(): String
    private external fun nativeGetLastCpuFallback(): Boolean
    private external fun nativeSetMarkerPath(path: String)
}

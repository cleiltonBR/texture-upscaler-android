package br.dev.cleilton.upscaler.engine

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * L3 — Ponte JNI para o motor nativo (NCNN).
 *
 * Fase 1: o motor é Vulkan por padrão (seletor na tela), com fallback
 * CPU se a inferência Vulkan falhar — a saída em FP16/empacotada já é
 * normalizada no nativo antes de ser lida (ver native_engine.cpp), que
 * era a causa do crash da run #8. Em CPU o tile é 128 px (provado no
 * aparelho); em Vulkan, 256 px (320 px com 12 GiB ou mais, Fase 2).
 *
 * Fase 2: o modelo é escolhido na tela (ver [UpscaleModel]) e o
 * carregamento é parametrizado pelos arquivos .param/.bin dele — o
 * nativo recebe os nomes dos assets (nativeSetModelAssetNames) antes
 * do load, para o caminho AAsset usar os arquivos certos. O modelo
 * escolhido é persistido: um lote retomado pelo serviço (processo
 * recriado) usa o mesmo modelo de antes. O 2x usa sempre o modelo
 * rápido ([modelForScale]): o 2x de antes rodava a inferência 4x
 * completa e depois reduzia — custava o mesmo que o 4x.
 *
 * Se os arquivos do modelo ainda não estiverem em assets, [loadModel]
 * retorna false e a UI informa que o modelo está pendente — o app
 * não trava.
 */
object NcnnEngine {

    init {
        System.loadLibrary("upscaler_engine")
    }

    /** Nome do arquivo de marcador de estágio no cache do app. */
    const val CRASH_MARKER_FILE = "upscaler_crash_marker.txt"

    /** Preferências (mesmo arquivo do lote) e chave do modelo escolhido. */
    private const val PREFS = "upscaler_prefs"
    private const val KEY_MODEL = "selected_model_id"
    private const val KEY_COMBINED = "combined_mode"
    private const val KEY_COMBINED_PAIR = "combined_pair_ids"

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

    /**
     * Modelo escolhido na tela (padrão: x4plus). Persistido em
     * SharedPreferences para que um lote retomado após a morte do
     * processo use o mesmo modelo — a escolha não vive só na Activity.
     */
    var selectedModel: UpscaleModel = DEFAULT_MODEL
        private set

    /** Modelo efetivamente carregado no nativo (null = nenhum). */
    var loadedModel: UpscaleModel? = null
        private set

    /** Escolhe o modelo para o próximo upscale e persiste a escolha. */
    fun selectModel(context: Context, model: UpscaleModel) {
        selectedModel = model
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_MODEL, model.id).apply()
        } catch (e: Exception) {
            // Sem persistir, a escolha vale só nesta sessão.
        }
    }

    /** Restaura o modelo escolhido (chamar no onCreate e no lote). */
    fun restoreSelectedModel(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Inclui os personalizados importados: um lote retomado
            // com modelo personalizado continua com ele.
            CustomModels.byId(context, prefs.getString(KEY_MODEL, null))
                ?.let { selectedModel = it }
            combinedMode = prefs.getBoolean(KEY_COMBINED, false)
            val pairIds = prefs.getString(KEY_COMBINED_PAIR, null)
                ?.split(",")?.mapNotNull { CustomModels.byId(context, it.trim()) }
            if (pairIds != null && pairIds.size == 2) combinedPair = pairIds
        } catch (e: Exception) {
            // Sem restaurar, fica o padrão (x4plus, sem combinado).
        }
    }

    /**
     * Modo Recomendado (combinado Remacri + UltraSharp, ver
     * [RECOMMENDED_PAIR]). Persistido como o modelo: um lote retomado
     * após a morte do processo usa o mesmo modo.
     */
    var combinedMode: Boolean = false
        private set

    /** Liga/desliga o modo combinado e persiste a escolha. */
    fun setCombinedMode(context: Context, enabled: Boolean) {
        combinedMode = enabled
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_COMBINED, enabled).apply()
        } catch (e: Exception) {
            // Sem persistir, a escolha vale só nesta sessão.
        }
    }

    /**
     * Os dois modelos do modo combinado, escolhidos pelo usuário na
     * tela (o Recomendado é o par pronto Remacri + UltraSharp).
     * Persistido como o modelo: lote retomado usa o mesmo par.
     */
    var combinedPair: List<UpscaleModel> = RECOMMENDED_PAIR
        private set

    /** Define o par combinado (exatamente dois modelos) e persiste. */
    fun setCombinedPair(context: Context, pair: List<UpscaleModel>) {
        require(pair.size == 2) { "O modo combinado usa dois modelos" }
        combinedPair = pair
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_COMBINED_PAIR, pair.joinToString(",") { it.id })
                .apply()
        } catch (e: Exception) {
            // Sem persistir, a escolha vale só nesta sessão.
        }
    }

    /** Rótulo do par combinado para tela e relatórios. */
    fun combinedLabel(pair: List<UpscaleModel> = combinedPair): String =
        if (pair.map { it.id } == RECOMMENDED_PAIR.map { it.id }) {
            "$RECOMMENDED_LABEL (Remacri + UltraSharp)"
        } else {
            "Combinado (${pair[0].label} + ${pair[1].label})"
        }

    /** Escolhe o motor para o próximo upscale e registra no nativo. */
    fun setEngine(useVulkan: Boolean) {
        this.useVulkan = useVulkan
        try {
            nativeSetEngine(useVulkan)
        } catch (e: Exception) {
            lastError = "não foi possível escolher o motor: ${e.message}"
        }
    }

    /**
     * Carrega o modelo [model]: embutido vem de assets; personalizado
     * importado vem do armazenamento interno. Retorna false se faltar
     * arquivo.
     */
    fun loadModel(context: Context, model: UpscaleModel = selectedModel): Boolean {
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
        // Registra os nomes dos arquivos do modelo no nativo: o caminho
        // AAsset usa estes nomes (antes eram fixos em realesrgan-x4plus).
        // Modelo personalizado NÃO está em assets: registram-se nomes
        // inexistentes de propósito, para o nativo falhar no AAsset e
        // usar os buffers em memória lidos do armazenamento interno —
        // sem isso ele carregaria o modelo embutido anterior em
        // silêncio. O fallback CPU segue o mesmo caminho.
        try {
            if (model.isCustom) {
                nativeSetModelAssetNames(
                    "models-custom/${model.id}.param",
                    "models-custom/${model.id}.bin",
                )
            } else {
                nativeSetModelAssetNames(model.paramAsset, model.binAsset)
            }
        } catch (e: Exception) {
            lastError = "não foi possível registrar os arquivos do modelo: ${e.message}"
        }
        val param = try {
            if (model.isCustom) {
                java.io.File(model.customParamPath!!).readBytes()
            } else {
                context.assets.open(model.paramAsset).readBytes()
            }
        } catch (e: Exception) {
            lastError = if (model.isCustom) {
                "arquivo do modelo personalizado ${model.label} não encontrado"
            } else {
                "${model.paramAsset} não encontrado em assets"
            }
            loadedModel = null
            return false
        }
        val bin = try {
            if (model.isCustom) {
                java.io.File(model.customBinPath!!).readBytes()
            } else {
                context.assets.open(model.binAsset).readBytes()
            }
        } catch (e: Exception) {
            lastError = if (model.isCustom) {
                "pesos do modelo personalizado ${model.label} não encontrados"
            } else {
                "${model.binAsset} não encontrado em assets"
            }
            loadedModel = null
            return false
        }
        val ok = nativeLoadModel(param, bin)
        lastError = if (ok) "" else nativeGetLastError()
        loadedModel = if (ok) model else null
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
            modelLabel = loadedModel?.label ?: selectedModel.label,
        )
    }

    /** Amplia um único tile RGBA (debug/teste). Retorna null em caso de erro. */
    fun upscaleTile(rgba: ByteArray, width: Int, height: Int): ByteArray? =
        nativeUpscaleTile(rgba, width, height)

    /** Amplia um PNG em bytes e devolve o PNG ampliado (caminho L4, Fase 1). */
    fun upscalePng(pngBytes: ByteArray, totalRamBytes: Long): ByteArray? =
        nativeUpscalePng(pngBytes, totalRamBytes)

    /**
     * Modo combinado: amplia [input] com os dois modelos do par
     * escolhido e mistura as saídas meio a meio. Só 4x (o 2x
     * continua no modelo rápido). Retorna null se algum modelo
     * falhar ao carregar ou inferir.
     */
    fun upscaleCombined(
        context: Context,
        input: Bitmap,
        totalRamBytes: Long,
        pair: List<UpscaleModel> = combinedPair,
    ): UpscaleResult? {
        var totalMs = 0L
        var peakMb = 0L
        val outputs = ArrayList<Bitmap>(pair.size)
        for (model in pair) {
            if (!loadModel(context, model)) return null
            val r = upscale(input, totalRamBytes, 4) ?: return null
            totalMs += r.timeMs
            if (r.peakMemoryMb > peakMb) peakMb = r.peakMemoryMb
            outputs.add(r.bitmap)
        }
        val blended = blendBitmaps(outputs[0], outputs[1])
        outputs.forEach { it.recycle() }
        lastError = ""
        return UpscaleResult(
            bitmap = blended,
            timeMs = totalMs,
            peakMemoryMb = peakMb,
            tileSize = lastTileSize,
            usedVulkan = lastUsedVulkan,
            scale = 4,
            modelLabel = combinedLabel(pair),
        )
    }

    /**
     * Modo combinado para o lote: amplia o PNG com os dois modelos
     * do par escolhido e mistura as saídas meio a meio, devolvendo
     * o PNG final. Os modelos são recarregados a cada chamada (o
     * motor nativo guarda um modelo por vez): o custo extra é o
     * carregamento, pequeno perto da inferência.
     */
    fun upscalePngCombined(
        context: Context,
        pngBytes: ByteArray,
        totalRamBytes: Long,
        pair: List<UpscaleModel> = combinedPair,
    ): ByteArray? {
        val outputs = ArrayList<Bitmap>(pair.size)
        for (model in pair) {
            if (!loadModel(context, model)) return null
            val outPng = upscalePng(pngBytes, totalRamBytes) ?: run {
                lastError = nativeGetLastError()
                return null
            }
            val bmp = BitmapFactory.decodeByteArray(outPng, 0, outPng.size)
                ?: run {
                    lastError = "não foi possível decodificar a saída de ${model.label}"
                    return null
                }
            outputs.add(bmp)
        }
        val blended = blendBitmaps(outputs[0], outputs[1])
        outputs.forEach { it.recycle() }
        val stream = ByteArrayOutputStream()
        val ok = blended.compress(Bitmap.CompressFormat.PNG, 100, stream)
        blended.recycle()
        if (!ok) {
            lastError = "não foi possível codificar o PNG combinado"
            return null
        }
        lastError = ""
        return stream.toByteArray()
    }

    /** Mistura duas imagens do mesmo tamanho meio a meio, pixel a pixel. */
    private fun blendBitmaps(a: Bitmap, b: Bitmap): Bitmap {
        require(a.width == b.width && a.height == b.height) {
            "Saídas dos modelos com tamanhos diferentes"
        }
        val w = a.width
        val h = a.height
        val pa = IntArray(w * h)
        val pb = IntArray(w * h)
        a.getPixels(pa, 0, w, 0, 0, w, h)
        b.getPixels(pb, 0, w, 0, 0, w, h)
        for (i in pa.indices) {
            val ca = pa[i]
            val cb = pb[i]
            val alpha = (((ca ushr 24) and 0xFF) + ((cb ushr 24) and 0xFF)) / 2
            val red = (((ca ushr 16) and 0xFF) + ((cb ushr 16) and 0xFF)) / 2
            val green = (((ca ushr 8) and 0xFF) + ((cb ushr 8) and 0xFF)) / 2
            val blue = ((ca and 0xFF) + (cb and 0xFF)) / 2
            pa[i] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pa, 0, w, 0, 0, w, h)
        return out
    }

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
        /** Rótulo do modelo que realmente rodou (2x sempre usa o rápido). */
        val modelLabel: String = DEFAULT_MODEL.label,
    )

    private external fun nativeLoadModel(param: ByteArray, bin: ByteArray): Boolean
    private external fun nativeSetAssetManager(assetManager: Any)
    private external fun nativeSetModelAssetNames(paramAsset: String, binAsset: String)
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

package br.dev.cleilton.upscaler.batch

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import br.dev.cleilton.upscaler.domain.BatchItem
import br.dev.cleilton.upscaler.domain.BatchStatus
import br.dev.cleilton.upscaler.engine.DdsDecoder
import br.dev.cleilton.upscaler.engine.DdsEncoder
import br.dev.cleilton.upscaler.engine.NcnnEngine
import br.dev.cleilton.upscaler.engine.OutputFormat
import br.dev.cleilton.upscaler.engine.modelForScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/** Estado observável do lote por pasta (fonte única de verdade da tela). */
data class BatchState(
    val inputUri: Uri? = null,
    val outputUri: Uri? = null,
    val inputLabel: String = "nenhuma pasta escolhida",
    val outputLabel: String = "nenhuma pasta escolhida",
    val items: List<BatchItem> = emptyList(),
    val scanning: Boolean = false,
    val running: Boolean = false,
    val paused: Boolean = false,
    val currentIndex: Int = -1,
    val startedAtMs: Long = 0L,
    val elapsedMs: Long = 0L,
    /** Relatório final do lote (concluídas, puladas, falhas com motivo). */
    val report: String? = null,
    val statusMessage: String = "Escolha a pasta de entrada e a pasta de saída.",
    /** Miniaturas antes/depois do último item concluído. */
    val lastBefore: Bitmap? = null,
    val lastAfter: Bitmap? = null,
    val lastItemName: String? = null,
    /** Formato do arquivo de saída (PNG ou DDS), escolhido na tela. */
    val outputFormat: OutputFormat = OutputFormat.PNG,
    /**
     * Tratamento máximo opcional nas texturas prioritárias: quando
     * ligado, as marcadas com estrela são ampliadas com o par
     * combinado escolhido; as demais, com a seleção normal do lote.
     * Desligado (padrão), o lote inteiro usa a seleção normal.
     */
    val priorityTreatment: Boolean = false,
)

/**
 * L2 — Orquestração do lote por pasta (Fase 1, seção 04 do projeto).
 *
 * Fluxo: SAF (pastas) → varredura recursiva de PNGs → fila sequencial
 * (um arquivo por vez, mesma instância do modelo) → saída com o mesmo
 * nome e as mesmas subpastas. Política fixa nesta fase: pular o que já
 * existe na saída — assim um lote interrompido retoma de onde parou ao
 * tocar em "Ampliar todas" de novo.
 *
 * O loop roda dentro do [BatchService] (serviço em primeiro plano), não
 * na Activity: o lote continua com a tela apagada e o app segue usável.
 */
object BatchManager {

    private const val PREFS = "upscaler_prefs"
    private const val KEY_INPUT = "input_tree_uri"
    private const val KEY_OUTPUT = "output_tree_uri"
    private const val KEY_FORMAT = "output_format_id"
    private const val KEY_PRIORITY = "priority_treatment"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(BatchState())
    val state: StateFlow<BatchState> = _state.asStateFlow()

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var pauseRequested = false

    /** true quando entrada e saída são a mesma pasta (início bloqueado). */
    val sameFolder: Boolean
        get() {
            val s = _state.value
            return s.inputUri != null && s.inputUri == s.outputUri
        }

    // ------------------------------------------------------------------
    // Pastas (SAF, permissão persistível, lembradas nas configurações)
    // ------------------------------------------------------------------

    /**
     * Restaura só as preferências (formato de saída e tratamento das
     * prioritárias). As pastas do lote NÃO voltam sozinhas ao abrir o
     * aplicativo (pedido do Cleilton, 2026-12-23): nada é listado sem
     * ele escolher a pasta de novo, para nenhuma opção ficar bloqueada
     * esperando a listagem do pacote inteiro. A listagem acontece
     * quando ele escolhe a pasta de entrada ou toca em listar.
     *
     * Exceção: [restoreFolders] só é usado pelo serviço ao retomar um
     * lote já iniciado depois que o processo morreu — aí as pastas
     * lembradas voltam (sem varredura; quem reconstrói a fila é o
     * rescanSync do serviço), porque o lote já estava em andamento.
     */
    fun restore(context: Context, restoreFolders: Boolean = false) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val input = if (restoreFolders) {
            prefs.getString(KEY_INPUT, null)?.let { Uri.parse(it) }
        } else {
            null
        }
        val output = if (restoreFolders) {
            prefs.getString(KEY_OUTPUT, null)?.let { Uri.parse(it) }
        } else {
            null
        }
        val persisted = context.contentResolver.persistedUriPermissions
        val inputOk = input != null &&
            persisted.any { it.uri == input && it.isReadPermission }
        val outputOk = output != null &&
            persisted.any { it.uri == output && it.isReadPermission }
        _state.update {
            it.copy(
                inputUri = if (inputOk) input else it.inputUri,
                outputUri = if (outputOk) output else it.outputUri,
                inputLabel = if (inputOk) treeLabel(input) else it.inputLabel,
                outputLabel = if (outputOk) {
                    treeLabel(output)
                } else {
                    it.outputLabel
                },
                outputFormat = OutputFormat.byId(
                    prefs.getString(KEY_FORMAT, null),
                ),
                priorityTreatment = prefs.getBoolean(KEY_PRIORITY, false),
            )
        }
    }

    /** Escolhe o formato de saída (PNG/DDS) e persiste a escolha. */
    fun setOutputFormat(context: Context, format: OutputFormat) {
        _state.update { it.copy(outputFormat = format) }
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_FORMAT, format.id).apply()
        } catch (e: Exception) {
            // Sem persistir, a escolha vale só nesta sessão.
        }
        // A lista muda de estado: o que já existe na saída depende da
        // extensão do formato escolhido.
        if (_state.value.inputUri != null && !_state.value.running) {
            scan(context)
        }
    }

    /** Marca/desmarca uma textura como prioritária (estrela na lista). */
    fun togglePriority(relativePath: String) {
        _state.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.relativePath == relativePath) {
                        item.copy(priority = !item.priority)
                    } else {
                        item
                    }
                },
            )
        }
    }

    /** Liga/desliga o tratamento máximo nas prioritárias e persiste. */
    fun setPriorityTreatment(context: Context, enabled: Boolean) {
        _state.update { it.copy(priorityTreatment = enabled) }
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_PRIORITY, enabled).apply()
        } catch (e: Exception) {
            // Sem persistir, a escolha vale só nesta sessão.
        }
    }

    /**
     * Avisa na tela que um lote foi interrompido (o sistema parou o app e
     * o serviço não voltou sozinho). A retomada é manual: tocar em
     * "Ampliar todas" refaz só o que falta — o que já existe é pulado.
     */
    fun noteInterruptedBatch() {
        _state.update {
            it.copy(
                statusMessage = "O lote foi interrompido (o sistema parou o app). " +
                    "Toque em Ampliar todas para retomar — o que já foi " +
                    "ampliado será pulado.",
            )
        }
    }

    fun setInputUri(context: Context, uri: Uri) {
        takePermission(context, uri)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_INPUT, uri.toString()).apply()
        _state.update {
            it.copy(inputUri = uri, inputLabel = treeLabel(uri), report = null)
        }
        scan(context)
    }

    fun setOutputUri(context: Context, uri: Uri) {
        takePermission(context, uri)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_OUTPUT, uri.toString()).apply()
        _state.update {
            it.copy(outputUri = uri, outputLabel = treeLabel(uri), report = null)
        }
        // A saída mudou: o que era "pulada" pode voltar a ser pendente.
        if (_state.value.items.isNotEmpty()) scan(context)
    }

    private fun takePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: Exception) {
            // Sem permissão persistível o app segue na sessão atual; na
            // próxima abertura o usuário escolhe a pasta de novo.
        }
    }

    private fun treeLabel(uri: Uri): String {
        val seg = uri.lastPathSegment ?: return "pasta escolhida"
        return seg.substringAfter(':', seg)
    }

    // ------------------------------------------------------------------
    // Varredura
    // ------------------------------------------------------------------

    /** Lista as texturas (PNG e DDS) da pasta de entrada (recursiva, ordem alfabética). */
    fun scan(context: Context) {
        val inputUri = _state.value.inputUri ?: return
        scope.launch {
            _state.update { it.copy(scanning = true, statusMessage = "Listando texturas…") }
            val items = scanTree(context, inputUri)
            updateScanResult(items)
        }
    }

    /**
     * Varredura síncrona (retomada automática do serviço após a morte do
     * processo): reconstrói a fila a partir do disco antes do loop, na
     * mesma coroutine que vai rodar o lote — sem ela o loop veria a lista
     * vazia e sairia com "nada para ampliar".
     */
    suspend fun rescanSync(context: Context) {
        val inputUri = _state.value.inputUri ?: return
        _state.update { it.copy(scanning = true, statusMessage = "Listando texturas…") }
        val items = scanTree(context, inputUri)
        updateScanResult(items)
    }

    private fun updateScanResult(items: List<BatchItem>) {
        val pending = items.count { it.status == BatchStatus.PENDENTE }
        val skipped = items.count { it.status == BatchStatus.PULADA }
        val dds = items.count { it.isDds }
        _state.update {
            it.copy(
                items = items,
                scanning = false,
                statusMessage = if (items.isEmpty()) {
                    "Nenhuma textura (PNG ou DDS) encontrada na pasta de entrada."
                } else {
                    "${items.size} texturas (${items.size - dds} PNG, $dds DDS) — " +
                        "$pending para ampliar, $skipped já existem na saída."
                },
            )
        }
    }

    private fun scanTree(context: Context, inputUri: Uri): List<BatchItem> {
        val root = DocumentFile.fromTreeUri(context, inputUri) ?: return emptyList()
        val found = mutableListOf<Pair<DocumentFile, String>>()
        collectTextures(root, "", found)
        found.sortBy { it.second }
        val outRoot = _state.value.outputUri
            ?.let { DocumentFile.fromTreeUri(context, it) }
        return found.map { (file, rel) ->
            val name = file.name ?: rel.substringAfterLast('/')
            val isDds = name.endsWith(".dds", ignoreCase = true)
            val probe = if (isDds) ddsProbe(context, file.uri) else null
            val (w, h) = when {
                probe != null -> probe.first to probe.second
                isDds -> 0 to 0
                else -> pngBounds(context, file.uri)
            }
            val item = BatchItem(
                inputUri = file.uri,
                relativePath = rel,
                name = name,
                width = w,
                height = h,
                isDds = isDds,
                formatLabel = probe?.third,
            )
            val skipped = outRoot != null &&
                outputExists(
                    outRoot,
                    item.outputRelativePathFor(_state.value.outputFormat),
                )
            item.copy(
                status = if (skipped) BatchStatus.PULADA else BatchStatus.PENDENTE,
                error = if (skipped) "já existe na saída" else null,
            )
        }
    }

    /** Lê só o cabeçalho do DDS (dimensões e formato) para a lista. */
    private fun ddsProbe(context: Context, uri: Uri): Triple<Int, Int, String>? {
        return try {
            val head = context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(256)
                var read = 0
                while (read < buf.size) {
                    val n = input.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                buf.copyOf(read)
            } ?: return null
            DdsDecoder.probe(head)
        } catch (e: Exception) {
            null
        }
    }

    private fun collectTextures(
        dir: DocumentFile,
        rel: String,
        out: MutableList<Pair<DocumentFile, String>>,
    ) {
        val children = try {
            dir.listFiles()
        } catch (e: Exception) {
            return
        }
        for (f in children) {
            try {
                if (f.isDirectory) {
                    collectTextures(f, rel + (f.name ?: "") + "/", out)
                } else if (f.isFile &&
                    (f.name?.endsWith(".png", ignoreCase = true) == true ||
                        f.name?.endsWith(".dds", ignoreCase = true) == true)
                ) {
                    out += f to (rel + (f.name ?: ""))
                }
            } catch (e: Exception) {
                // Um arquivo problemático não derruba a varredura.
            }
        }
    }

    private fun pngBounds(context: Context, uri: Uri): Pair<Int, Int> {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            opts.outWidth to opts.outHeight
        } catch (e: Exception) {
            0 to 0
        }
    }

    // ------------------------------------------------------------------
    // Controles do lote
    // ------------------------------------------------------------------

    fun requestPause() {
        if (_state.value.running) pauseRequested = true
    }

    fun requestResume() {
        pauseRequested = false
    }

    fun requestCancel() {
        cancelRequested = true
        pauseRequested = false
    }

    // ------------------------------------------------------------------
    // Loop do lote (roda no BatchService, em Dispatchers.Default)
    // ------------------------------------------------------------------

    /**
     * Processa a fila sequencialmente. Chamado pelo [BatchService].
     * Uma falha num item não para o lote: o item é registrado e a fila segue.
     */
    suspend fun runBatchLoop(context: Context, scale: Int) {
        if (_state.value.running) return
        val inputUri = _state.value.inputUri
        val outputUri = _state.value.outputUri
        if (inputUri == null || outputUri == null) {
            _state.update {
                it.copy(statusMessage = "Escolha a pasta de entrada e a pasta de saída.")
            }
            return
        }
        if (inputUri == outputUri) {
            _state.update {
                it.copy(statusMessage = "A pasta de saída não pode ser a mesma da entrada.")
            }
            return
        }
        if (_state.value.items.none { it.status == BatchStatus.PENDENTE }) {
            _state.update {
                it.copy(statusMessage = "Nada para ampliar: tudo já foi concluído ou pulado.")
            }
            return
        }
        cancelRequested = false
        pauseRequested = false
        // Modelo efetivo: 2x usa sempre o rápido (general-x4v3); 4x usa
        // o modelo escolhido na tela (restaurado das configurações, para
        // a retomada automática após a morte do processo usar o mesmo).
        NcnnEngine.restoreSelectedModel(context)
        val effectiveModel = modelForScale(scale, NcnnEngine.selectedModel)
        // Modo combinado (4x): dois modelos escolhidos, mistura meio
        // a meio. No 2x continua o modelo rápido.
        val combined = NcnnEngine.combinedMode && scale == 4
        val combinedPair = NcnnEngine.combinedPair
        val outputFormat = _state.value.outputFormat
        val modelLabel =
            if (combined) NcnnEngine.combinedLabel(combinedPair)
            else effectiveModel.label
        val startMs = System.currentTimeMillis()
        _state.update {
            it.copy(
                running = true,
                paused = false,
                report = null,
                startedAtMs = startMs,
                elapsedMs = 0,
                currentIndex = -1,
                statusMessage = "Carregando modelo $modelLabel…",
            )
        }
        // Relógio do lote: atualiza o tempo decorrido a cada segundo.
        val ticker = scope.launch {
            while (_state.value.running) {
                delay(1000)
                _state.update { s ->
                    if (s.running) s.copy(elapsedMs = System.currentTimeMillis() - s.startedAtMs)
                    else s
                }
            }
        }
        // No modo combinado os modelos são recarregados por item (o
        // motor guarda um por vez); aqui só confere que o primeiro
        // do par carrega, para falhar cedo se faltar arquivo.
        val firstModel = if (combined) combinedPair[0] else effectiveModel
        if (!NcnnEngine.loadModel(context, firstModel)) {
            ticker.cancel()
            _state.update {
                it.copy(
                    running = false,
                    statusMessage = "Falha ao carregar modelo $modelLabel: " +
                        NcnnEngine.lastError.ifBlank { "sem detalhe" },
                )
            }
            return
        }
        val totalRam = NcnnEngine.totalRamBytes(context)
        val outRoot = DocumentFile.fromTreeUri(context, outputUri)
        if (outRoot == null) {
            ticker.cancel()
            _state.update {
                it.copy(
                    running = false,
                    statusMessage = "Não foi possível abrir a pasta de saída.",
                )
            }
            return
        }
        // Temporários órfãos de um lote interrompido (crash, app fechado,
        // bateria): o item interrompido volta a ser PENDENTE na varredura
        // e o .tmp não atrapalha a retomada — mas não deixar lixo na saída.
        // Seguro aqui: nenhum outro loop está rodando (guard no início).
        cleanupStaleTempFiles(outRoot)
        try {
            val items = _state.value.items
            for ((i, item) in items.withIndex()) {
                if (cancelRequested) break
                // Pausa: termina o arquivo atual e para antes do próximo.
                while (pauseRequested && !cancelRequested) {
                    _state.update { it.copy(paused = true) }
                    delay(250)
                }
                _state.update { it.copy(paused = false) }
                if (cancelRequested) break
                if (item.status != BatchStatus.PENDENTE) continue
                _state.update {
                    it.copy(
                        currentIndex = i,
                        statusMessage = "Ampliando ${item.relativePath}…",
                    )
                }
                updateItem(i) { it.copy(status = BatchStatus.PROCESSANDO) }
                val t0 = System.currentTimeMillis()
                try {
                    // Re-checa a saída: pode ter surgido durante o lote.
                    val outputRel = item.outputRelativePathFor(outputFormat)
                    if (outputExists(outRoot, outputRel)) {
                        updateItem(i) {
                            it.copy(status = BatchStatus.PULADA, error = "já existe na saída")
                        }
                        continue
                    }
                    val fileBytes = context.contentResolver.openInputStream(item.inputUri)
                        ?.use { it.readBytes() }
                        ?: throw IllegalStateException("não foi possível ler o arquivo")
                    // DDS é decodificado aqui e vira PNG em memória: o
                    // motor de upscale trabalha sempre com PNG.
                    val bytes = if (item.isDds) {
                        val decoded = DdsDecoder.decode(fileBytes)
                            ?: throw IllegalStateException(
                                "DDS ilegível: ${DdsDecoder.lastError}",
                            )
                        val stream = ByteArrayOutputStream()
                        val ok = decoded.bitmap.compress(
                            Bitmap.CompressFormat.PNG, 100, stream,
                        )
                        decoded.bitmap.recycle()
                        if (!ok) {
                            throw IllegalStateException("falha ao converter o DDS para PNG")
                        }
                        stream.toByteArray()
                    } else {
                        fileBytes
                    }
                    // Prioritária (estrela) com tratamento máximo
                    // ligado: par combinado, mesmo se o lote estiver
                    // em modelo único. É opcional, textura a textura.
                    val itemCombined = combined ||
                        (_state.value.priorityTreatment && item.priority &&
                            scale == 4)
                    val out4x = if (itemCombined) {
                        NcnnEngine.upscalePngCombined(
                            context, bytes, totalRam, combinedPair,
                        )
                    } else {
                        // O motor guarda um modelo por vez e o item
                        // anterior pode ter sido combinado: recarrega
                        // o modelo do lote antes de inferir.
                        if (!NcnnEngine.loadModel(context, effectiveModel)) {
                            throw IllegalStateException(
                                NcnnEngine.lastError.ifBlank {
                                    "falha ao carregar o modelo do lote"
                                },
                            )
                        }
                        NcnnEngine.upscalePng(bytes, totalRam)
                    } ?: throw IllegalStateException(
                        NcnnEngine.lastError.ifBlank { "falha no upscale" },
                    )
                    // 2x é a saída 4x do modelo rápido reduzida pela
                    // metade com filtro (bilinear) — o modelo efetivo
                    // já é o general-x4v3 quando scale == 2.
                    val pngBytes = if (scale == 2) {
                        downscalePng(out4x, item.width * 2, item.height * 2)
                    } else {
                        out4x
                    }
                    // Formato de saída: PNG direto, ou DDS codificado
                    // (DXT5/DXT1/sem compressão, com mipmaps) para a
                    // textura continuar em DDS no emulador.
                    val outBytes = if (outputFormat.isDds) {
                        val bmp = BitmapFactory.decodeByteArray(
                            pngBytes, 0, pngBytes.size,
                        ) ?: throw IllegalStateException(
                            "não foi possível decodificar a saída para DDS",
                        )
                        val dds = DdsEncoder.encode(bmp, outputFormat)
                        bmp.recycle()
                        dds
                    } else {
                        pngBytes
                    }
                    writeOutput(
                        context, outRoot, outputRel, outBytes,
                        outputFormat.mimeType,
                    )
                    val dt = System.currentTimeMillis() - t0
                    updateItem(i) {
                        it.copy(
                            status = BatchStatus.CONCLUIDA,
                            timeMs = dt,
                            outputWidth = item.width * scale,
                            outputHeight = item.height * scale,
                        )
                    }
                    _state.update {
                        it.copy(
                            lastBefore = decodeThumbnail(bytes, 512),
                            lastAfter = decodeThumbnail(pngBytes, 512),
                            lastItemName = item.relativePath,
                        )
                    }
                } catch (e: Exception) {
                    updateItem(i) {
                        it.copy(
                            status = BatchStatus.FALHOU,
                            error = e.message ?: "erro desconhecido",
                        )
                    }
                }
            }
        } finally {
            ticker.cancel()
            val s = _state.value
            val done = s.items.count { it.status == BatchStatus.CONCLUIDA }
            val skipped = s.items.count { it.status == BatchStatus.PULADA }
            val failed = s.items.count { it.status == BatchStatus.FALHOU }
            val totalMs = System.currentTimeMillis() - startMs
            val cancelled = cancelRequested
            val report = buildString {
                append(if (cancelled) "Lote cancelado. " else "Lote concluído. ")
                append("$done concluídas, $skipped puladas, $failed falhas")
                append(" em ${formatDuration(totalMs)}.")
                append(" Modelo: $modelLabel. Saída: ${outputFormat.label}.")
                if (failed > 0) {
                    append("\nFalhas:")
                    s.items.filter { it.status == BatchStatus.FALHOU }.forEach {
                        append("\n• ${it.relativePath}: ${it.error}")
                    }
                }
            }
            _state.update {
                it.copy(
                    running = false,
                    paused = false,
                    currentIndex = -1,
                    elapsedMs = totalMs,
                    report = report,
                    statusMessage = if (cancelled) "Lote cancelado." else "Lote concluído.",
                )
            }
        }
    }

    private fun updateItem(index: Int, f: (BatchItem) -> BatchItem) {
        _state.update { s ->
            s.copy(items = s.items.mapIndexed { idx, it -> if (idx == index) f(it) else it })
        }
    }

    // ------------------------------------------------------------------
    // Saída (mesmo nome, subpastas preservadas, via temporário + renomear)
    // ------------------------------------------------------------------

    private fun outputExists(outRoot: DocumentFile, relativePath: String): Boolean {
        val dir = navigate(outRoot, relativePath.substringBeforeLast('/', ""), false)
            ?: return false
        val name = relativePath.substringAfterLast('/')
        return dir.findFile(name)?.exists() == true
    }

    /**
     * URI do arquivo já ampliado deste item na pasta de saída, se
     * existir. É o que alimenta a comparação antes/depois deslizante
     * do visualizador.
     */
    fun outputFileUri(context: Context, item: BatchItem): Uri? {
        val outputUri = _state.value.outputUri ?: return null
        val outRoot = DocumentFile.fromTreeUri(context, outputUri) ?: return null
        val rel = item.outputRelativePathFor(_state.value.outputFormat)
        val dir = navigate(outRoot, rel.substringBeforeLast('/', ""), false)
            ?: return null
        val file = dir.findFile(rel.substringAfterLast('/')) ?: return null
        return if (file.exists()) file.uri else null
    }

    /**
     * Navega (e, se [create] for true, cria) as subpastas do caminho
     * relativo dentro da pasta de saída. Retorna null se não conseguir.
     */
    private fun navigate(
        outRoot: DocumentFile,
        dirPart: String,
        create: Boolean,
    ): DocumentFile? {
        var dir = outRoot
        for (part in dirPart.split('/').filter { it.isNotEmpty() }) {
            val existing = dir.findFile(part)
            dir = when {
                existing != null && existing.isDirectory -> existing
                existing != null -> return null
                create -> dir.createDirectory(part) ?: return null
                else -> return null
            }
        }
        return dir
    }

    private fun writeOutput(
        context: Context,
        outRoot: DocumentFile,
        relativePath: String,
        bytes: ByteArray,
        mimeType: String = "image/png",
    ) {
        val name = relativePath.substringAfterLast('/')
        val dir = navigate(outRoot, relativePath.substringBeforeLast('/', ""), true)
            ?: throw IllegalStateException("não foi possível abrir a pasta de saída")
        // Grava em arquivo temporário e renomeia — uma interrupção no
        // meio nunca deixa um arquivo pela metade no lugar do bom.
        val tmpName = ".tmp-$name"
        dir.findFile(tmpName)?.delete()
        val tmp = dir.createFile(mimeType, tmpName)
            ?: throw IllegalStateException("não foi possível criar '$name' na saída")
        context.contentResolver.openOutputStream(tmp.uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException("não foi possível escrever '$name'")
        dir.findFile(name)?.delete()
        if (!tmp.renameTo(name)) {
            throw IllegalStateException("não foi possível finalizar '$name'")
        }
    }

    /**
     * Remove arquivos ".tmp-*" órfãos da pasta de saída (lote interrompido
     * no meio da escrita). O arquivo final nunca fica pela metade: a
     * escrita vai para o .tmp e só o renomear o promove a saída — então
     * um .tmp órfão é sempre lixo, nunca um resultado válido.
     */
    private fun cleanupStaleTempFiles(dir: DocumentFile) {
        val children = try {
            dir.listFiles()
        } catch (e: Exception) {
            return
        }
        for (f in children) {
            try {
                if (f.isDirectory) {
                    cleanupStaleTempFiles(f)
                } else if (f.isFile && (f.name?.startsWith(".tmp-") == true)) {
                    f.delete()
                }
            } catch (e: Exception) {
                // Um arquivo problemático não derruba o lote.
            }
        }
    }

    /** 2x é a saída 4x do modelo rápido reduzida pela metade. */
    private fun downscalePng(png4x: ByteArray, outW: Int, outH: Int): ByteArray {
        val bmp = BitmapFactory.decodeByteArray(png4x, 0, png4x.size)
            ?: throw IllegalStateException("não foi possível decodificar a saída 4x")
        val scaled = Bitmap.createScaledBitmap(bmp, outW, outH, true)
        if (scaled !== bmp) bmp.recycle()
        val out = ByteArrayOutputStream()
        try {
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IllegalStateException("falha ao codificar PNG 2x")
            }
            return out.toByteArray()
        } finally {
            scaled.recycle()
        }
    }

    private fun decodeThumbnail(png: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSide ||
            bounds.outHeight / sample > maxSide
        ) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(png, 0, png.size, opts)
    }

    fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return if (s < 60) "$s s" else "${s / 60}m ${s % 60}s"
    }
}

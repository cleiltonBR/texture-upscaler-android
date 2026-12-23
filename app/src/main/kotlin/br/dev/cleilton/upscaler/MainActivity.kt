package br.dev.cleilton.upscaler

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import br.dev.cleilton.upscaler.batch.BatchManager
import br.dev.cleilton.upscaler.batch.BatchService
import br.dev.cleilton.upscaler.domain.BatchItem
import br.dev.cleilton.upscaler.domain.UpscaleOutcome
import br.dev.cleilton.upscaler.engine.DdsDecoder
import br.dev.cleilton.upscaler.engine.DdsEncoder
import br.dev.cleilton.upscaler.engine.OutputFormat
import br.dev.cleilton.upscaler.engine.RECOMMENDED_PAIR
import br.dev.cleilton.upscaler.engine.DEFAULT_MODEL
import br.dev.cleilton.upscaler.engine.CustomModels
import br.dev.cleilton.upscaler.engine.NcnnEngine
import br.dev.cleilton.upscaler.engine.PthConverter
import br.dev.cleilton.upscaler.engine.UPSCALE_MODELS
import br.dev.cleilton.upscaler.engine.UpscaleModel
import br.dev.cleilton.upscaler.engine.modelForScale
import br.dev.cleilton.upscaler.ui.MainScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fase 1 — tela principal é o lote por pasta (SAF, lista de PNGs,
 * ampliar todas com serviço em primeiro plano). A textura fixa da Fase 0
 * continua como teste rápido no fim da tela.
 */
class MainActivity : ComponentActivity() {

    private var original by mutableStateOf<Bitmap?>(null)
    private var outcome by mutableStateOf<UpscaleOutcome?>(null)
    private var status by mutableStateOf("Carregando…")
    private var busy by mutableStateOf(false)
    /** Ampliação escolhida na tela (2 ou 4; padrão 4x). */
    private var scale by mutableStateOf(4)
    /** Motor escolhido na tela (true = Vulkan, padrão; false = CPU). */
    private var useVulkan by mutableStateOf(true)
    /** Modelo escolhido na tela (padrão: x4plus; 2x usa sempre o rápido). */
    private var selectedModel by mutableStateOf<UpscaleModel>(DEFAULT_MODEL)
    /** Modo combinado (dois modelos no 4x; Recomendado é o par pronto). */
    private var combinedMode by mutableStateOf(false)
    /** Par combinado ativo (exatamente dois modelos). */
    private var combinedPair by mutableStateOf<List<UpscaleModel>>(RECOMMENDED_PAIR)
    /** Seleção em andamento do par personalizado (1 ou 2 modelos). */
    private var pairSelection by mutableStateOf<List<UpscaleModel>>(RECOMMENDED_PAIR)
    /** Modelos do seletor: embutidos + personalizados importados. */
    private var models by mutableStateOf<List<UpscaleModel>>(UPSCALE_MODELS)
    /** Só os personalizados, para a lista com excluir. */
    private var customModels by mutableStateOf<List<UpscaleModel>>(emptyList())
    /** Resultado da última importação de modelo (sucesso ou erro). */
    private var importStatus by mutableStateOf<String?>(null)
    /** true quando o app está isento da otimização de bateria. */
    private var batteryExempt by mutableStateOf(false)

    // Ampliar uma textura só: testar o resultado numa textura antes
    // de comprometer o lote inteiro.
    private var singleName by mutableStateOf<String?>(null)
    private var singleOriginal by mutableStateOf<Bitmap?>(null)
    private var singleOutcome by mutableStateOf<UpscaleOutcome?>(null)
    private var singleStatus by mutableStateOf(
        "Escolha uma textura (PNG ou DDS) para ampliar só ela e ver " +
            "se o resultado compensa antes do lote inteiro.",
    )

    private val pickInputFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) BatchManager.setInputUri(this, uri)
        }
    private val pickOutputFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) BatchManager.setOutputUri(this, uri)
        }
    private val requestNotification =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // A notificação do serviço em primeiro plano funciona mesmo
            // sem a permissão; o lote começa de qualquer forma.
            startBatchService()
        }
    private val pickSingleTexture =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) loadSingleTexture(uri, null)
        }
    private val saveSinglePng =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("image/png"),
        ) { uri -> saveSingleTo(uri) }
    private val saveSingleDds =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { uri -> saveSingleTo(uri) }

    /** Salva o resultado da textura única no formato de saída escolhido. */
    private fun saveSingleTo(uri: Uri?) {
        val bitmap = singleOutcome?.upscaled ?: return
        if (uri == null) return
        val format = BatchManager.state.value.outputFormat
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    if (format.isDds) {
                        out.write(DdsEncoder.encode(bitmap, format))
                        true
                    } else {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                } ?: false
            } catch (e: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                singleStatus = if (ok) {
                    "Resultado salvo em ${format.label}."
                } else {
                    "Não consegui salvar o resultado."
                }
            }
        }
    }
    private val pickModelFiles =
        registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNotEmpty()) importModelFiles(uris)
        }
    private val batteryExemptionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // O usuário respondeu no diálogo do sistema (ou o ignorou):
            // o estado real é lido de novo no onResume.
            refreshBatteryExemption()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Marcador de crash: registra o caminho no nativo e lê se uma
        // sessão anterior parou no meio de um upscale (crash sem logcat).
        try {
            NcnnEngine.setMarkerPath(NcnnEngine.crashMarkerPath(this))
        } catch (e: Exception) {
            // Sem marcador: o app continua normal, só sem o diagnóstico.
        }
        val lastStop = try {
            NcnnEngine.readCrashMarker(this)
        } catch (e: Exception) {
            null
        }

        original = try {
            assets.open("referencia_512.png").use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            status = "Erro: referencia_512.png não encontrada em assets."
            null
        }
        status = if (lastStop != null) {
            "Última tentativa parou em: $lastStop."
        } else {
            "Modelo: verificando assets…"
        }

        // Restaura o modelo escolhido (persistido) e as pastas lembradas.
        NcnnEngine.restoreSelectedModel(this)
        refreshModels()
        selectedModel = NcnnEngine.selectedModel
        combinedMode = NcnnEngine.combinedMode
        combinedPair = NcnnEngine.combinedPair
        pairSelection = NcnnEngine.combinedPair
        BatchManager.restore(this)

        // Lote interrompido pelo sistema (processo morto, serviço não
        // voltou sozinho): avisa e deixa a retomada manual a um toque
        // (o que já existe na saída é pulado). A marca é limpa aqui —
        // se o serviço voltar sozinho, o lote já está rodando e o aviso
        // nem aparece.
        if (BatchService.interruptedBatchScale(this) != null &&
            !BatchManager.state.value.running
        ) {
            BatchManager.noteInterruptedBatch()
            BatchService.clearInterruptedBatchFlag(this)
        }
        refreshBatteryExemption()

        setContent {
            val batchState by BatchManager.state.collectAsState()
            MainScreen(
                batchState = batchState,
                onPickInput = { pickInputFolder.launch(null) },
                onPickOutput = { pickOutputFolder.launch(null) },
                onScan = { BatchManager.scan(this) },
                onStartBatch = { startBatch() },
                onPauseBatch = { BatchManager.requestPause() },
                onResumeBatch = { BatchManager.requestResume() },
                onCancelBatch = { BatchManager.requestCancel() },
                batteryExempt = batteryExempt,
                onRequestBatteryExemption = { requestBatteryExemption() },
                original = original,
                outcome = outcome,
                status = status,
                busy = busy,
                scale = scale,
                onScaleChange = { newScale ->
                    scale = newScale
                    outcome = null
                },
                useVulkan = useVulkan,
                onEngineChange = { newUseVulkan ->
                    useVulkan = newUseVulkan
                    NcnnEngine.setEngine(newUseVulkan)
                    outcome = null
                },
                model = selectedModel,
                onModelChange = { newModel ->
                    selectedModel = newModel
                    NcnnEngine.selectModel(this, newModel)
                    // Escolher um modelo sai do modo Recomendado.
                    combinedMode = false
                    NcnnEngine.setCombinedMode(this, false)
                    outcome = null
                },
                models = models,
                customModels = customModels,
                importStatus = importStatus,
                onImportModel = {
                    pickModelFiles.launch(arrayOf("*/*"))
                },
                onDeleteCustomModel = { custom -> deleteCustomModel(custom) },
                combinedMode = combinedMode,
                combinedPair = combinedPair,
                pairSelection = pairSelection,
                onRecommended = {
                    combinedPair = RECOMMENDED_PAIR
                    pairSelection = RECOMMENDED_PAIR
                    NcnnEngine.setCombinedPair(this, RECOMMENDED_PAIR)
                    combinedMode = true
                    NcnnEngine.setCombinedMode(this, true)
                    outcome = null
                },
                onCustomCombinedToggle = {
                    combinedMode = !combinedMode
                    NcnnEngine.setCombinedMode(this, combinedMode)
                    outcome = null
                },
                onPairModelToggle = { model ->
                    pairSelection = when {
                        model in pairSelection ->
                            if (pairSelection.size > 1) {
                                pairSelection - model
                            } else {
                                pairSelection
                            }
                        pairSelection.size < 2 -> pairSelection + model
                        else -> listOf(pairSelection[1], model)
                    }
                    if (pairSelection.size == 2) {
                        combinedPair = pairSelection
                        NcnnEngine.setCombinedPair(this, pairSelection)
                        combinedMode = true
                        NcnnEngine.setCombinedMode(this, true)
                    }
                    outcome = null
                },
                outputFormat = batchState.outputFormat,
                onOutputFormatChange = { format ->
                    BatchManager.setOutputFormat(this, format)
                },
                onTogglePriority = { path ->
                    BatchManager.togglePriority(path)
                },
                onPriorityTreatmentChange = { enabled ->
                    BatchManager.setPriorityTreatment(this, enabled)
                },
                onUpscaleClick = { runUpscale() },
                singleName = singleName,
                singleOriginal = singleOriginal,
                singleOutcome = singleOutcome,
                singleStatus = singleStatus,
                onPickSingle = {
                    pickSingleTexture.launch(
                        arrayOf("image/*", "application/octet-stream"),
                    )
                },
                onRunSingle = { runSingleUpscale() },
                onSaveSingle = {
                    val base = (singleName ?: "textura")
                        .substringBeforeLast('.')
                    val format = batchState.outputFormat
                    val name = base + "_ampliada." + format.extension
                    if (format.isDds) {
                        saveSingleDds.launch(name)
                    } else {
                        saveSinglePng.launch(name)
                    }
                },
                onUpscaleSingleItem = { item ->
                    loadSingleTexture(item.inputUri, item.name)
                },
            )
        }
    }

    /** Relê a lista de modelos (embutidos + personalizados). */
    private fun refreshModels() {
        customModels = CustomModels.all(this)
        models = CustomModels.allModels(this)
    }

    /**
     * Importa modelo personalizado dos arquivos escolhidos: um .pth
     * (convertido no aplicativo) ou o par NCNN .param + .bin.
     */
    private fun importModelFiles(uris: List<Uri>) {
        busy = true
        importStatus = "Importando modelo…"
        lifecycleScope.launch(Dispatchers.IO) {
            val result = try {
                val named = uris.map { uri ->
                    uri to (queryDisplayName(uri) ?: "modelo")
                }
                val pth = named.firstOrNull {
                    it.second.lowercase().endsWith(".pth")
                }
                val param = named.firstOrNull {
                    it.second.lowercase().endsWith(".param")
                }
                val bin = named.firstOrNull {
                    it.second.lowercase().endsWith(".bin")
                }
                when {
                    pth != null -> {
                        val tmp = java.io.File(
                            cacheDir, "modelo-importado.pth",
                        )
                        contentResolver.openInputStream(pth.first)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        } ?: throw PthConverter.ConversionException(
                            "Não consegui ler o arquivo ${pth.second}.",
                        )
                        val (model, info) = CustomModels.importPth(
                            this@MainActivity, pth.second, tmp,
                        )
                        tmp.delete()
                        "Modelo ${model.label} importado e convertido " +
                            "no aplicativo (RRDB ${info.numBlocks} blocos, " +
                            "${info.numFeat} canais). Ele já está no seletor."
                    }
                    param != null && bin != null -> {
                        val paramBytes = contentResolver
                            .openInputStream(param.first)
                            ?.use { it.readBytes() }
                            ?: throw PthConverter.ConversionException(
                                "Não consegui ler o arquivo ${param.second}.",
                            )
                        val binBytes = contentResolver
                            .openInputStream(bin.first)
                            ?.use { it.readBytes() }
                            ?: throw PthConverter.ConversionException(
                                "Não consegui ler o arquivo ${bin.second}.",
                            )
                        val model = CustomModels.importNcnn(
                            this@MainActivity, param.second,
                            paramBytes, binBytes,
                        )
                        "Modelo ${model.label} importado. " +
                            "Ele já está no seletor."
                    }
                    else -> throw PthConverter.ConversionException(
                        "Selecione um arquivo .pth (modelo ESRGAN 4x) " +
                            "ou os dois arquivos do par NCNN " +
                            "(.param + .bin) de uma vez.",
                    )
                }
            } catch (e: PthConverter.ConversionException) {
                e.message ?: "Não consegui importar o modelo."
            } catch (e: Exception) {
                "Não consegui importar o modelo: ${e.message}"
            }
            withContext(Dispatchers.Main) {
                refreshModels()
                importStatus = result
                busy = false
            }
        }
    }

    /**
     * Exclui um modelo personalizado. Se ele estava selecionado ou
     * no par combinado, a seleção volta ao padrão.
     */
    private fun deleteCustomModel(custom: UpscaleModel) {
        CustomModels.delete(this, custom.id)
        refreshModels()
        if (selectedModel.id == custom.id) {
            selectedModel = DEFAULT_MODEL
            NcnnEngine.selectModel(this, DEFAULT_MODEL)
        }
        if (combinedPair.any { it.id == custom.id }) {
            combinedPair = RECOMMENDED_PAIR
            pairSelection = RECOMMENDED_PAIR
            NcnnEngine.setCombinedPair(this, RECOMMENDED_PAIR)
        } else if (pairSelection.any { it.id == custom.id }) {
            pairSelection = combinedPair
        }
        importStatus = "Modelo ${custom.label} excluído."
        outcome = null
    }

    override fun onResume() {
        super.onResume()
        // Volta do diálogo do sistema (ou das configurações): o estado
        // real da isenção é lido de novo aqui.
        refreshBatteryExemption()
    }

    private fun refreshBatteryExemption() {
        batteryExempt = try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Pede ao sistema para ignorar a otimização de bateria do app. Sem
     * essa isenção, o sistema pode parar o lote com o celular bloqueado,
     * mesmo com serviço em primeiro plano + wake lock — aparelhos com
     * gerenciamento agressivo de bateria matam o app de qualquer forma.
     */
    private fun requestBatteryExemption() {
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName"),
            )
            batteryExemptionLauncher.launch(intent)
        } catch (e: Exception) {
            // Alguns aparelhos bloqueiam o pedido direto: abre a tela de
            // otimização de bateria para liberar manualmente.
            try {
                batteryExemptionLauncher.launch(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                )
            } catch (e2: Exception) {
                // Sem a tela do sistema, o lote segue — só pode parar
                // com a tela bloqueada.
            }
        }
    }

    /** Pede a permissão de notificação (Android 13+) e inicia o lote. */
    private fun startBatch() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startBatchService()
        }
    }

    private fun startBatchService() {
        BatchService.start(this, scale)
    }

    private fun runUpscale() {
        val input = original ?: run {
            status = "Erro: referencia_512.png não encontrada em assets."
            return
        }
        runUpscaleOn(
            input,
            setStatus = { status = it },
            setOutcome = { outcome = it },
        )
    }

    /** Carrega uma textura avulsa (PNG ou DDS) para ampliar só ela. */
    private fun loadSingleTexture(uri: Uri, knownName: String?) {
        singleStatus = "Carregando textura…"
        lifecycleScope.launch(Dispatchers.IO) {
            val name = knownName ?: queryDisplayName(uri) ?: "textura"
            val bitmap = try {
                val bytes = contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() }
                when {
                    bytes == null -> null
                    DdsDecoder.isDds(bytes) ->
                        DdsDecoder.decode(bytes)?.bitmap
                    else -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (e: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (bitmap == null) {
                    singleStatus = "Não consegui abrir $name. " +
                        "Formatos aceitos: PNG, JPG e DDS (BC7 ainda não)."
                } else {
                    singleName = name
                    singleOriginal = bitmap
                    singleOutcome = null
                    singleStatus = "$name — ${bitmap.width}×${bitmap.height}. " +
                        "Toque em Ampliar esta textura."
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(
                android.provider.OpenableColumns.DISPLAY_NAME,
            )
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun runSingleUpscale() {
        val input = singleOriginal ?: run {
            singleStatus = "Escolha uma textura primeiro."
            return
        }
        runUpscaleOn(
            input,
            setStatus = { singleStatus = it },
            setOutcome = { singleOutcome = it },
        )
    }

    private fun runUpscaleOn(
        input: Bitmap,
        setStatus: (String) -> Unit,
        setOutcome: (UpscaleOutcome?) -> Unit,
    ) {
        busy = true
        setStatus("Carregando modelo…")
        // Modo combinado: dois modelos escolhidos, mistura meio a
        // meio, no dobro do tempo. Vale no 4x e no 2x (no 2x a saída
        // combinada 4x é reduzida pela metade).
        if (combinedMode) {
            lifecycleScope.launch(Dispatchers.Default) {
                withContext(Dispatchers.Main) {
                    setStatus("Ampliando ${input.width}×${input.height} → " +
                        "${input.width * scale}×${input.height * scale} (${scale}x, " +
                        "${if (useVulkan) "Vulkan" else "CPU"}, " +
                        "${NcnnEngine.combinedLabel(combinedPair)})…")
                }
                val result = NcnnEngine.upscaleCombined(
                    this@MainActivity, input,
                    NcnnEngine.totalRamBytes(this@MainActivity),
                    combinedPair,
                )
                withContext(Dispatchers.Main) {
                    if (result == null) {
                        setStatus("Falha no upscale (${scale}x, combinado): " +
                            NcnnEngine.lastError.ifBlank {
                                "sem detalhe (ver logcat: tag UpscalerEngine)"
                            })
                    } else {
                        val finalBitmap = if (scale == 2) {
                            android.graphics.Bitmap.createScaledBitmap(
                                result.bitmap,
                                input.width * 2, input.height * 2, true,
                            )
                        } else {
                            result.bitmap
                        }
                        setOutcome(UpscaleOutcome(
                            original = input,
                            upscaled = finalBitmap,
                            timeMs = result.timeMs,
                            peakMemoryMb = result.peakMemoryMb,
                            tileSize = result.tileSize,
                            usedVulkan = result.usedVulkan,
                            scale = scale,
                            modelLabel = result.modelLabel,
                        ))
                        setStatus("Concluído ${scale}x (${if (result.usedVulkan) "Vulkan" else "CPU"}, " +
                            "${result.modelLabel}).")
                    }
                    busy = false
                }
            }
            return
        }
        // O modelo escolhido vale no 2x e no 4x — ver modelForScale.
        val effectiveModel = modelForScale(scale, selectedModel)
        lifecycleScope.launch(Dispatchers.Default) {
            val loaded = NcnnEngine.loadModel(this@MainActivity, effectiveModel)
            if (!loaded) {
                withContext(Dispatchers.Main) {
                    setStatus("Falha ao carregar modelo ${effectiveModel.label}: " +
                        NcnnEngine.lastError.ifBlank {
                            "sem detalhe (ver logcat: tag UpscalerEngine)"
                        })
                    busy = false
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                setStatus("Ampliando ${input.width}×${input.height} → " +
                    "${input.width * scale}×${input.height * scale} (${scale}x, " +
                    "${if (useVulkan) "Vulkan" else "CPU"}, ${effectiveModel.label})…")
            }
            val result = NcnnEngine.upscale(
                input, NcnnEngine.totalRamBytes(this@MainActivity), scale,
            )
            withContext(Dispatchers.Main) {
                if (result == null) {
                    setStatus("Falha no upscale (${scale}x, ${effectiveModel.label}): " +
                        NcnnEngine.lastError.ifBlank {
                            "sem detalhe (ver logcat: tag UpscalerEngine)"
                        })
                } else {
                    setOutcome(UpscaleOutcome(
                        original = input,
                        upscaled = result.bitmap,
                        timeMs = result.timeMs,
                        peakMemoryMb = result.peakMemoryMb,
                        tileSize = result.tileSize,
                        usedVulkan = result.usedVulkan,
                        scale = result.scale,
                        modelLabel = result.modelLabel,
                    ))
                    setStatus(when {
                        result.usedVulkan -> "Concluído ${scale}x (Vulkan, ${result.modelLabel})."
                        NcnnEngine.lastCpuFallback ->
                            "Concluído ${scale}x via CPU — fallback após falha Vulkan (${result.modelLabel})."
                        else -> "Concluído ${scale}x (CPU, ${result.modelLabel})."
                    })
                }
                busy = false
            }
        }
    }
}

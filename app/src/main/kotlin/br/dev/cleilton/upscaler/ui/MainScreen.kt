package br.dev.cleilton.upscaler.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import br.dev.cleilton.upscaler.batch.BatchManager
import br.dev.cleilton.upscaler.batch.BatchState
import br.dev.cleilton.upscaler.domain.BatchItem
import br.dev.cleilton.upscaler.domain.BatchStatus
import br.dev.cleilton.upscaler.domain.UpscaleOutcome
import br.dev.cleilton.upscaler.engine.DdsDecoder
import br.dev.cleilton.upscaler.engine.OutputFormat
import br.dev.cleilton.upscaler.engine.RECOMMENDED_PAIR
import br.dev.cleilton.upscaler.engine.RECOMMENDED_DESCRIPTION
import br.dev.cleilton.upscaler.engine.RECOMMENDED_LABEL
import br.dev.cleilton.upscaler.engine.UpscaleModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Fase 2: seletor de modelo ao lado de ampliação e motor. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    batchState: BatchState,
    onPickInput: () -> Unit,
    onPickOutput: () -> Unit,
    onScan: () -> Unit,
    onStartBatch: () -> Unit,
    onPauseBatch: () -> Unit,
    onResumeBatch: () -> Unit,
    onCancelBatch: () -> Unit,
    batteryExempt: Boolean,
    onRequestBatteryExemption: () -> Unit,
    original: Bitmap?,
    outcome: UpscaleOutcome?,
    status: String,
    busy: Boolean,
    scale: Int,
    onScaleChange: (Int) -> Unit,
    useVulkan: Boolean,
    onEngineChange: (Boolean) -> Unit,
    model: UpscaleModel,
    onModelChange: (UpscaleModel) -> Unit,
    models: List<UpscaleModel>,
    customModels: List<UpscaleModel>,
    importStatus: String?,
    onImportModel: () -> Unit,
    onDeleteCustomModel: (UpscaleModel) -> Unit,
    combinedMode: Boolean,
    combinedPair: List<UpscaleModel>,
    pairSelection: List<UpscaleModel>,
    onRecommended: () -> Unit,
    onCustomCombinedToggle: () -> Unit,
    onPairModelToggle: (UpscaleModel) -> Unit,
    outputFormat: OutputFormat,
    onOutputFormatChange: (OutputFormat) -> Unit,
    onTogglePriority: (String) -> Unit,
    onPriorityTreatmentChange: (Boolean) -> Unit,
    onUpscaleClick: () -> Unit,
    singleName: String?,
    singleOriginal: Bitmap?,
    singleOutcome: UpscaleOutcome?,
    singleStatus: String,
    onPickSingle: () -> Unit,
    onRunSingle: () -> Unit,
    onSaveSingle: () -> Unit,
    onUpscaleSingleItem: (BatchItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pending = batchState.items.count { it.status == BatchStatus.PENDENTE }
    val done = batchState.items.count { it.status == BatchStatus.CONCLUIDA }
    val skipped = batchState.items.count { it.status == BatchStatus.PULADA }
    val failed = batchState.items.count { it.status == BatchStatus.FALHOU }
    val sameFolder = batchState.inputUri != null &&
        batchState.inputUri == batchState.outputUri
    // Textura aberta em tela cheia (toque num item da lista). É assim
    // que dá para ver qual textura é, inclusive DDS, que o Android
    // não abre sozinho.
    var previewItem by remember { mutableStateOf<BatchItem?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("UpscaleX")
        }
        // Ampliação e motor valem para o lote e para o teste rápido.
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Ampliação:")
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (scale == 2) {
                        Button(
                            onClick = { onScaleChange(2) },
                            enabled = !busy && !batchState.running,
                        ) { Text("2x") }
                    } else {
                        OutlinedButton(
                            onClick = { onScaleChange(2) },
                            enabled = !busy && !batchState.running,
                        ) { Text("2x") }
                    }
                    if (scale == 4) {
                        Button(
                            onClick = { onScaleChange(4) },
                            enabled = !busy && !batchState.running,
                        ) { Text("4x") }
                    } else {
                        OutlinedButton(
                            onClick = { onScaleChange(4) },
                            enabled = !busy && !batchState.running,
                        ) { Text("4x") }
                    }
                }
            }
        }
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Motor:")
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (useVulkan) {
                        Button(
                            onClick = { onEngineChange(true) },
                            enabled = !busy && !batchState.running,
                        ) { Text("Vulkan") }
                    } else {
                        OutlinedButton(
                            onClick = { onEngineChange(true) },
                            enabled = !busy && !batchState.running,
                        ) { Text("Vulkan") }
                    }
                    if (!useVulkan) {
                        Button(
                            onClick = { onEngineChange(false) },
                            enabled = !busy && !batchState.running,
                        ) { Text("CPU") }
                    } else {
                        OutlinedButton(
                            onClick = { onEngineChange(false) },
                            enabled = !busy && !batchState.running,
                        ) { Text("CPU") }
                    }
                }
            }
        }
        // Modelo: vale para o 4x (lote e teste rápido). O 2x usa
        // sempre o modelo rápido (general-x4v3) — é o que deixa o 2x
        // mais rápido que o 4x no mesmo aparelho.
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Modelo:")
                    Spacer(Modifier.width(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Recomendado: par pronto (Remacri + UltraSharp,
                        // mistura meio a meio), como o Cupscale faz.
                        val isRecommended = combinedMode &&
                            combinedPair.map { it.id } ==
                            RECOMMENDED_PAIR.map { it.id }
                        if (isRecommended) {
                            Button(
                                onClick = onRecommended,
                                enabled = !busy && !batchState.running,
                            ) { Text(RECOMMENDED_LABEL) }
                        } else {
                            OutlinedButton(
                                onClick = onRecommended,
                                enabled = !busy && !batchState.running,
                            ) { Text(RECOMMENDED_LABEL) }
                        }
                        // Combinar dois modelos à escolha do usuário.
                        if (combinedMode && !isRecommended) {
                            Button(
                                onClick = onCustomCombinedToggle,
                                enabled = !busy && !batchState.running,
                            ) { Text("Combinar dois modelos") }
                        } else {
                            OutlinedButton(
                                onClick = onCustomCombinedToggle,
                                enabled = !busy && !batchState.running,
                            ) { Text("Combinar dois modelos") }
                        }
                        for (m in models) {
                            val selected = if (combinedMode) {
                                m in pairSelection
                            } else {
                                model.id == m.id
                            }
                            if (selected) {
                                Button(
                                    onClick = {
                                        if (combinedMode) {
                                            onPairModelToggle(m)
                                        } else {
                                            onModelChange(m)
                                        }
                                    },
                                    enabled = !busy && !batchState.running,
                                ) { Text(m.label) }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        if (combinedMode) {
                                            onPairModelToggle(m)
                                        } else {
                                            onModelChange(m)
                                        }
                                    },
                                    enabled = !busy && !batchState.running,
                                ) { Text(m.label) }
                            }
                        }
                    }
                }
                Text(
                    when {
                        combinedMode && pairSelection.size < 2 ->
                            "Combinar dois modelos: marque mais um modelo " +
                                "para fechar o par (mistura meio a meio, " +
                                "dobro do tempo)."
                        combinedMode &&
                            combinedPair.map { it.id } ==
                            RECOMMENDED_PAIR.map { it.id } ->
                            RECOMMENDED_DESCRIPTION
                        combinedMode ->
                            "Combinado: ${combinedPair[0].label} + " +
                                "${combinedPair[1].label} (mistura meio a " +
                                "meio, dobro do tempo)."
                        else -> model.description
                    },
                )
                Text(
                    "Guia rápido: LSDIRplusC = mais realista de perto. " +
                        "Superscale SP = detalhe de jogo. " +
                        "Recomendado = nitidez sem distorcer " +
                        "(dois modelos combinados, dobro do tempo). " +
                        "Siax = textura de jogo. RealESRNet = mais fiel. " +
                        "Nomos8kSC = detalhe fotográfico. " +
                        "UltraSharp = mais nítido, pode criar halo. " +
                        "Remacri = mais natural. x4plus = equilíbrio. " +
                        "HFA2k e AnimeVideo = desenho. x4v3 = rápido.",
                )
                Text("2x usa sempre o modelo rápido (general-x4v3).")
                // Importar modelo personalizado: par NCNN pronto ou
                // .pth ESRGAN 4x convertido no próprio aplicativo.
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onImportModel,
                    enabled = !busy && !batchState.running,
                ) { Text("Importar modelo personalizado") }
                Text(
                    "Aceita o par NCNN (.param + .bin, selecione os " +
                        "dois arquivos) ou um modelo ESRGAN/Real-ESRGAN " +
                        "4x em .pth, convertido aqui no aplicativo. O " +
                        "modelo importado entra no seletor acima e " +
                        "funciona no lote, no combinado e na textura única.",
                )
                if (importStatus != null) {
                    Text(importStatus)
                }
                for (custom in customModels) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "${custom.label} (personalizado)",
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { onDeleteCustomModel(custom) },
                            enabled = !busy && !batchState.running,
                        ) { Text("Excluir") }
                    }
                }
                Text(
                    "Créditos: Real-ESRGAN (BSD-3-Clause); NMKD Siax e " +
                        "Superscale SP (WTFPL); Nomos8kSC, HFA2k e " +
                        "família LSDIR de Phhofm (CC-BY-4.0); HDcube de " +
                        "Venomalia e UltraMix (CC-BY-NC-SA-4.0); " +
                        "BSRGAN e RealSR (Apache-2.0); " +
                        "RealisticRescaler (WTFPL); PBRify de " +
                        "Kim2091 (CC0); " +
                        "UltraSharp e Remacri (CC-BY-NC-SA-4.0, uso não comercial).",
                )
            }
        }
        // Formato do arquivo de saída (lote e textura única): PNG ou
        // DDS, para a textura ampliada continuar em DDS no emulador.
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Formato de saída:")
                    Spacer(Modifier.width(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in OutputFormat.entries) {
                            if (outputFormat == f) {
                                Button(
                                    onClick = { onOutputFormatChange(f) },
                                    enabled = !busy && !batchState.running,
                                ) { Text(f.label) }
                            } else {
                                OutlinedButton(
                                    onClick = { onOutputFormatChange(f) },
                                    enabled = !busy && !batchState.running,
                                ) { Text(f.label) }
                            }
                        }
                    }
                }
                Text(outputFormat.description)
            }
        }
        // Ampliar uma textura só: escolher um arquivo (PNG ou DDS),
        // ampliar com o modelo/ampliação escolhidos acima, comparar
        // antes/depois e salvar — para decidir se compensa o lote.
        item {
            Text("Ampliar uma textura")
            Button(
                onClick = onPickSingle,
                enabled = !busy && !batchState.running,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Escolher uma textura (PNG ou DDS)") }
            Text(singleStatus)
            val singleBmp = singleOriginal
            val singleUp = singleOutcome?.upscaled
            if (singleBmp != null) {
                Text(
                    "${singleName ?: "textura"} — " +
                        "${singleBmp.width}×${singleBmp.height}",
                )
                Button(
                    onClick = onRunSingle,
                    enabled = !busy && !batchState.running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (busy) "Ampliando…"
                        else "Ampliar esta textura (${scale}x)",
                    )
                }
                singleOutcome?.let {
                    Text(
                        "Modelo: ${it.modelLabel} — ${it.timeMs} ms — " +
                            "saída ${it.upscaled.width}×${it.upscaled.height}",
                    )
                }
                if (singleUp != null) {
                    Text("Arraste a linha para comparar antes e depois.")
                    BeforeAfterSlider(before = singleBmp, after = singleUp)
                    OutlinedButton(
                        onClick = onSaveSingle,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Salvar resultado em ${outputFormat.label}") }
                } else {
                    Image(
                        bitmap = singleBmp.asImageBitmap(),
                        contentDescription = singleName ?: "Textura escolhida",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        // Pastas (SAF).
        item {
            Text("Pasta de entrada: ${batchState.inputLabel}")
            Button(
                onClick = onPickInput,
                enabled = !batchState.running && !batchState.scanning,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Escolher pasta de texturas") }
        }
        item {
            Text("Pasta de saída: ${batchState.outputLabel}")
            Button(
                onClick = onPickOutput,
                enabled = !batchState.running && !batchState.scanning,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Escolher pasta de saída") }
            if (sameFolder) {
                Text(
                    "A pasta de saída não pode ser a mesma da entrada — " +
                        "a textura original nunca é tocada.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        item {
            OutlinedButton(
                onClick = onScan,
                enabled = batchState.inputUri != null &&
                    !batchState.scanning && !batchState.running,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (batchState.scanning) "Listando…" else "Listar texturas") }
            Text(batchState.statusMessage)
            if (batchState.items.isNotEmpty()) {
                Text(
                    "${batchState.items.size} texturas — $pending para ampliar, " +
                        "$done concluídas, $skipped puladas, $failed falhas. " +
                        "Toque numa textura para ver a imagem.",
                )
            }
        }
        // Tratamento máximo opcional nas prioritárias (estrela).
        item {
            val priorityCount = batchState.items.count { it.priority }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Tratamento máximo nas prioritárias ★ " +
                        "($priorityCount marcadas)",
                    modifier = Modifier.weight(1f),
                )
                if (batchState.priorityTreatment) {
                    Button(
                        onClick = { onPriorityTreatmentChange(false) },
                        enabled = !batchState.running,
                    ) { Text("Ligado") }
                } else {
                    OutlinedButton(
                        onClick = { onPriorityTreatmentChange(true) },
                        enabled = !batchState.running,
                    ) { Text("Desligado") }
                }
            }
            Text(
                "Opcional: marque ★ nas texturas mais visíveis (chão, " +
                    "arma, personagem) e só elas usam o par combinado " +
                    "escolhido, com mais qualidade e o dobro do tempo. " +
                    "As demais vão no modelo normal do lote.",
            )
        }
        // Controles do lote.
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = onStartBatch,
                    enabled = pending > 0 && batchState.outputUri != null &&
                        !batchState.running && !sameFolder,
                    modifier = Modifier.weight(1f),
                ) { Text("Ampliar todas") }
                if (batchState.running && !batchState.paused) {
                    OutlinedButton(onClick = onPauseBatch) { Text("Pausar") }
                } else if (batchState.running && batchState.paused) {
                    OutlinedButton(onClick = onResumeBatch) { Text("Retomar") }
                }
                if (batchState.running) {
                    OutlinedButton(onClick = onCancelBatch) { Text("Cancelar") }
                }
            }
            if (batchState.running || batchState.paused) {
                val total = batchState.items.size
                val processed = done + skipped + failed
                Text(
                    "Arquivo $processed de $total — " +
                        BatchManager.formatDuration(batchState.elapsedMs) +
                        if (batchState.paused) " — pausado" else "",
                )
                if (batchState.currentIndex in batchState.items.indices) {
                    Text("Ampliando: ${batchState.items[batchState.currentIndex].name}")
                }
            }
            batchState.report?.let { Text(it) }
        }
        // Bateria: sem a isenção, o sistema (principalmente em aparelhos
        // com gerenciamento agressivo) pode parar o lote com a tela
        // bloqueada, mesmo com o serviço em primeiro plano.
        item {
            if (batteryExempt) {
                Text("Bateria: o sistema não vai parar o lote com a tela bloqueada.")
            } else {
                Text(
                    "Para o lote não parar com o celular bloqueado, libere o " +
                        "app da otimização de bateria.",
                )
                OutlinedButton(
                    onClick = onRequestBatteryExemption,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Permitir rodar com a tela bloqueada") }
            }
        }
        // Antes/depois do último item concluído, com comparação
        // deslizante (arrastar a linha para um lado e para o outro).
        if (batchState.lastBefore != null && batchState.lastAfter != null) {
            item {
                Text("Última concluída: ${batchState.lastItemName ?: ""}")
                Text("Arraste a linha para comparar antes e depois.")
                BeforeAfterSlider(
                    before = batchState.lastBefore,
                    after = batchState.lastAfter,
                )
            }
        }
        // Lista de arquivos, com miniatura (PNG e DDS) e toque para
        // ver a textura em tela cheia.
        items(batchState.items, key = { it.relativePath }) { item ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { previewItem = item }
                    .padding(vertical = 4.dp),
            ) {
                TextureThumbnail(item)
                Spacer(Modifier.width(12.dp))
                Text(
                    if (item.priority) "★" else "☆",
                    color = if (item.priority) {
                        Color(0xFFFFC107)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .clickable { onTogglePriority(item.relativePath) }
                        .padding(8.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(item.relativePath)
                    Text(
                        "${item.width}×${item.height}" +
                            (item.formatLabel?.let { " — DDS $it" } ?: " — PNG") +
                            " — ${batchStatusText(item)}",
                    )
                }
            }
        }
        // Teste rápido (textura fixa da Fase 0).
        item {
            Spacer(Modifier.height(12.dp))
            Text("Teste rápido (textura fixa)")
            Button(
                onClick = onUpscaleClick,
                enabled = !busy && !batchState.running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "Ampliando…" else "Ampliar textura de teste")
            }
            Text(status)
            outcome?.let {
                Text("Ampliação: ${it.scale}x")
                Text("Modelo: ${it.modelLabel}")
                Text("Tempo: ${it.timeMs} ms")
                Text("Memória pico: ${it.peakMemoryMb} MB")
                Text("Tile: ${it.tileSize} px — ${if (it.usedVulkan) "Vulkan" else "CPU"}")
                Text("Saída: ${it.upscaled.width}×${it.upscaled.height}")
            }
            val originalBmp = original
            val upscaledBmp = outcome?.upscaled
            if (originalBmp != null && upscaledBmp != null) {
                Text(
                    "Antes (${originalBmp.width}×${originalBmp.height}) × " +
                        "Depois (${upscaledBmp.width}×${upscaledBmp.height}) — " +
                        "arraste a linha para comparar.",
                )
                BeforeAfterSlider(before = originalBmp, after = upscaledBmp)
            } else if (originalBmp != null) {
                Text("Antes (${originalBmp.width}×${originalBmp.height})")
                Image(
                    bitmap = originalBmp.asImageBitmap(),
                    contentDescription = "Textura original",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    // Visualizador de textura (PNG e DDS) em tela cheia.
    previewItem?.let { item ->
        TexturePreviewDialog(
            item = item,
            onClose = { previewItem = null },
            onUpscaleSingle = {
                previewItem = null
                onUpscaleSingleItem(item)
            },
        )
    }
}

/** Miniatura de 64dp da textura, carregada sob demanda (só as visíveis). */
@Composable
private fun TextureThumbnail(item: BatchItem) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, item.inputUri) {
        value = withContext(Dispatchers.IO) {
            loadTextureBitmap(context, item, maxSize = 128)
        }
    }
    val bmp = thumb
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(64.dp),
        )
    } else {
        Spacer(Modifier.size(64.dp))
    }
}

/** Textura em tela cheia: imagem grande, nome, dimensões e formato. */
@Composable
private fun TexturePreviewDialog(
    item: BatchItem,
    onClose: () -> Unit,
    onUpscaleSingle: () -> Unit,
) {
    val context = LocalContext.current
    val image by produceState<Bitmap?>(initialValue = null, item.inputUri) {
        value = withContext(Dispatchers.IO) {
            loadTextureBitmap(context, item, maxSize = 1024)
        }
    }
    // Se a versão ampliada já existe na saída, a comparação é
    // deslizante: original de um lado da linha, ampliada do outro.
    val outputImage by produceState<Bitmap?>(initialValue = null, item.inputUri) {
        value = withContext(Dispatchers.IO) {
            val uri = BatchManager.outputFileUri(context, item) ?: return@withContext null
            try {
                // Saída em DDS: decodifica pelo DdsDecoder.
                val head = context.contentResolver.openInputStream(uri)
                    ?.use { input ->
                        val buf = ByteArray(4)
                        val n = input.read(buf)
                        if (n == 4) buf else null
                    }
                if (head != null && DdsDecoder.isDds(head)) {
                    val bytes = context.contentResolver.openInputStream(uri)
                        ?.use { it.readBytes() } ?: return@withContext null
                    val decoded = DdsDecoder.decode(bytes)?.bitmap
                        ?: return@withContext null
                    return@withContext scaleDown(decoded, 1024)
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 1024 ||
                    bounds.outHeight / (sample * 2) >= 1024
                ) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (e: Exception) {
                null
            }
        }
    }
    Dialog(onDismissRequest = onClose) {
        Surface {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(item.relativePath)
                Text(
                    "${item.width}×${item.height}" +
                        (item.formatLabel?.let { " — DDS $it" } ?: " — PNG") +
                        " — ${batchStatusText(item)}",
                )
                val bmp = image
                val outBmp = outputImage
                when {
                    bmp != null && outBmp != null -> {
                        Text("Arraste a linha: antes × depois da ampliação.")
                        BeforeAfterSlider(before = bmp, after = outBmp)
                    }
                    bmp != null -> Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    else -> Text("Carregando imagem…")
                }
                Button(
                    onClick = onUpscaleSingle,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ampliar só esta textura") }
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Fechar") }
            }
        }
    }
}

/**
 * Comparação antes/depois deslizante: a imagem ampliada ocupa a área
 * toda e a original aparece à esquerda da linha; arrastar o dedo (ou
 * tocar) move a linha para um lado e para o outro.
 */
@Composable
private fun BeforeAfterSlider(before: Bitmap, after: Bitmap) {
    var fraction by remember(before, after) { mutableStateOf(0.5f) }
    val aspect = if (after.height > 0) {
        after.width.toFloat() / after.height.toFloat()
    } else {
        1f
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        fraction = (offset.x / size.width).coerceIn(0f, 1f)
                    }
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    if (size.width > 0) {
                        fraction = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                    change.consume()
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val dst = IntSize(size.width.toInt(), size.height.toInt())
            drawImage(after.asImageBitmap(), dstSize = dst)
            clipRect(right = size.width * fraction) {
                drawImage(before.asImageBitmap(), dstSize = dst)
            }
            val x = size.width * fraction
            drawLine(
                color = Color.White,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 4f,
            )
            drawCircle(
                color = Color.White,
                radius = 28f,
                center = Offset(x, size.height / 2f),
            )
            drawCircle(
                color = Color(0xFF2E7D32),
                radius = 22f,
                center = Offset(x, size.height / 2f),
            )
        }
        Text(
            "Antes",
            color = Color.White,
            modifier = Modifier
                .align(Alignment.TopStart)
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Text(
            "Depois",
            color = Color.White,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * Lê a textura do disco e devolve a imagem limitada a [maxSize] no
 * maior lado. DDS passa pelo [DdsDecoder]; PNG pelo BitmapFactory
 * com amostragem. Retorna null se não conseguir ler.
 */
private fun loadTextureBitmap(
    context: android.content.Context,
    item: BatchItem,
    maxSize: Int,
): Bitmap? {
    return try {
        if (item.isDds) {
            val bytes = context.contentResolver.openInputStream(item.inputUri)
                ?.use { it.readBytes() } ?: return null
            val decoded = DdsDecoder.decode(bytes)?.bitmap ?: return null
            scaleDown(decoded, maxSize)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(item.inputUri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSize ||
                bounds.outHeight / (sample * 2) >= maxSize
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(item.inputUri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }
    } catch (e: Exception) {
        null
    }
}

private fun scaleDown(bitmap: Bitmap, maxSize: Int): Bitmap {
    val largest = maxOf(bitmap.width, bitmap.height)
    if (largest <= maxSize) return bitmap
    val factor = maxSize.toFloat() / largest
    val w = (bitmap.width * factor).toInt().coerceAtLeast(1)
    val h = (bitmap.height * factor).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
    if (scaled !== bitmap) bitmap.recycle()
    return scaled
}

private fun batchStatusText(item: br.dev.cleilton.upscaler.domain.BatchItem): String {
    return when (item.status) {
        BatchStatus.PENDENTE -> "na fila"
        BatchStatus.PROCESSANDO -> "ampliando…"
        BatchStatus.CONCLUIDA -> "concluída em ${item.timeMs ?: 0} ms"
        BatchStatus.PULADA -> "pulada (${item.error ?: "já existe na saída"})"
        BatchStatus.FALHOU -> "falhou: ${item.error ?: "erro desconhecido"}"
    }
}

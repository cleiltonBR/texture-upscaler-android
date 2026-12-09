package br.dev.cleilton.upscaler

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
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
import br.dev.cleilton.upscaler.domain.UpscaleOutcome
import br.dev.cleilton.upscaler.engine.NcnnEngine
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

        // Restaura as pastas lembradas (permissão persistível do SAF).
        BatchManager.restore(this)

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
                onUpscaleClick = { runUpscale() },
            )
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
        busy = true
        status = "Carregando modelo…"
        lifecycleScope.launch(Dispatchers.Default) {
            val loaded = NcnnEngine.loadModel(this@MainActivity)
            if (!loaded) {
                withContext(Dispatchers.Main) {
                    status = "Falha ao carregar modelo: " +
                        NcnnEngine.lastError.ifBlank {
                            "sem detalhe (ver logcat: tag UpscalerEngine)"
                        }
                    busy = false
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                status = "Ampliando ${input.width}×${input.height} → " +
                    "${input.width * scale}×${input.height * scale} (${scale}x, " +
                    "${if (useVulkan) "Vulkan" else "CPU"})…"
            }
            val result = NcnnEngine.upscale(
                input, NcnnEngine.totalRamBytes(this@MainActivity), scale,
            )
            withContext(Dispatchers.Main) {
                if (result == null) {
                    status = "Falha no upscale (${scale}x): " +
                        NcnnEngine.lastError.ifBlank {
                            "sem detalhe (ver logcat: tag UpscalerEngine)"
                        }
                } else {
                    outcome = UpscaleOutcome(
                        original = input,
                        upscaled = result.bitmap,
                        timeMs = result.timeMs,
                        peakMemoryMb = result.peakMemoryMb,
                        tileSize = result.tileSize,
                        usedVulkan = result.usedVulkan,
                        scale = result.scale,
                    )
                    status = when {
                        result.usedVulkan -> "Concluído ${scale}x (Vulkan)."
                        NcnnEngine.lastCpuFallback ->
                            "Concluído ${scale}x via CPU — fallback após falha Vulkan."
                        else -> "Concluído ${scale}x (CPU)."
                    }
                }
                busy = false
            }
        }
    }
}

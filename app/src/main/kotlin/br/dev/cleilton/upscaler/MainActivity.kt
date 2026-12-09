package br.dev.cleilton.upscaler

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import br.dev.cleilton.upscaler.domain.UpscaleOutcome
import br.dev.cleilton.upscaler.engine.NcnnEngine
import br.dev.cleilton.upscaler.ui.MainScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fase 0 — app mínimo: carrega referencia_512.png de assets, amplia 4x
 * com o motor NCNN e mostra tempo/memória. Sem lote, sem modelos extras.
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

        setContent {
            MainScreen(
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

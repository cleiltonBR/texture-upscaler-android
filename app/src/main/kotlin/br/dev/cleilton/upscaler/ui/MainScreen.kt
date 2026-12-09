package br.dev.cleilton.upscaler.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import br.dev.cleilton.upscaler.domain.UpscaleOutcome

/** Fase 0: uma só tela — ampliação, botão, métricas e antes/depois lado a lado. */
@Composable
fun MainScreen(
    original: Bitmap?,
    outcome: UpscaleOutcome?,
    status: String,
    busy: Boolean,
    scale: Int,
    onScaleChange: (Int) -> Unit,
    useVulkan: Boolean,
    onEngineChange: (Boolean) -> Unit,
    onUpscaleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Upscaler — Fase 0 (prova de conceito)")
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Ampliação:")
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (scale == 2) {
                    Button(onClick = { onScaleChange(2) }, enabled = !busy) { Text("2x") }
                } else {
                    OutlinedButton(onClick = { onScaleChange(2) }, enabled = !busy) { Text("2x") }
                }
                if (scale == 4) {
                    Button(onClick = { onScaleChange(4) }, enabled = !busy) { Text("4x") }
                } else {
                    OutlinedButton(onClick = { onScaleChange(4) }, enabled = !busy) { Text("4x") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Motor:")
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (useVulkan) {
                    Button(onClick = { onEngineChange(true) }, enabled = !busy) { Text("Vulkan") }
                } else {
                    OutlinedButton(onClick = { onEngineChange(true) }, enabled = !busy) { Text("Vulkan") }
                }
                if (!useVulkan) {
                    Button(onClick = { onEngineChange(false) }, enabled = !busy) { Text("CPU") }
                } else {
                    OutlinedButton(onClick = { onEngineChange(false) }, enabled = !busy) { Text("CPU") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onUpscaleClick,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "Ampliando…" else "Ampliar textura de teste")
        }
        Spacer(Modifier.height(8.dp))
        Text(status)
        outcome?.let {
            Spacer(Modifier.height(8.dp))
            Text("Ampliação: ${it.scale}x")
            Text("Tempo: ${it.timeMs} ms")
            Text("Memória pico: ${it.peakMemoryMb} MB")
            Text("Tile: ${it.tileSize} px — ${if (it.usedVulkan) "Vulkan" else "CPU"}")
            Text("Saída: ${it.upscaled.width}×${it.upscaled.height}")
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Antes (${original?.width ?: 512}×${original?.height ?: 512})")
                original?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = "Textura original",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                val outW = outcome?.upscaled?.width
                    ?: (original?.width ?: 512) * scale
                val outH = outcome?.upscaled?.height
                    ?: (original?.height ?: 512) * scale
                Text("Depois (${outW}×${outH})")
                outcome?.upscaled?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = "Textura ampliada",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

package br.dev.cleilton.upscaler.domain

import android.graphics.Bitmap

/** Resultado de um upscale na Fase 0, pronto para a UI. */
data class UpscaleOutcome(
    val original: Bitmap,
    val upscaled: Bitmap,
    val timeMs: Long,
    val peakMemoryMb: Long,
    val tileSize: Int,
    val usedVulkan: Boolean,
)

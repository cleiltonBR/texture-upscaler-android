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
    /** Ampliação escolhida na tela (2 ou 4). */
    val scale: Int = 4,
    /** Modelo que realmente rodou (2x sempre usa o rápido). */
    val modelLabel: String = "x4plus (padrão)",
)

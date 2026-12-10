#pragma once

#include <cstdint>
#include <functional>
#include <vector>

namespace upscaler {

// L3 — Pipeline de tiling para o upscale.
//
// Tile por motor (Fase 2): 320 px em Vulkan com 12 GiB ou mais de RAM,
// 256 px em Vulkan abaixo disso, 128 px em CPU. O tile de 256 px em CPU
// crashou o app em "executando rede" na run #9 — mas em CPU, com os
// workspaces do Winograd/SGEMM x 8 threads no RRDB estourando a
// memória. Em Vulkan (FP16, sem Winograd/SGEMM no caminho oficial) o
// tile de 256 px (entrada máxima 320x320 com overlap) era o tamanho
// conservador do oficial — que usa até 400 px; a Fase 2 sobe para 320 px
// no aparelho de 16 GiB (entrada máxima 384x384 com overlap). Em CPU
// fica o 128 px provado no aparelho (16 tiles para 512x512, pico
// 1681 MB em 4x).
// O overlap (16-32 px no espaço de entrada) evita costura visível: cada
// tile é executado com uma borda extra e a costura usa blending linear
// nas margens sobrepostas.
//
// run_tile recebe um tile RGB (3 canais intercalados, w x h) e devolve o
// tile ampliado RGB (w*scale x h*scale). rgb_out recebe a imagem completa
// ampliada (width*scale x height*scale x 3).
bool upscale_rgb_tiled(
    const uint8_t* rgb_in, int width, int height,
    int tile_size, int overlap, int scale,
    const std::function<bool(const uint8_t*, int, int,
                             std::vector<uint8_t>&)>& run_tile,
    std::vector<uint8_t>& rgb_out);

int adaptive_tile_size(int64_t total_ram_bytes, bool use_vulkan);

}  // namespace upscaler

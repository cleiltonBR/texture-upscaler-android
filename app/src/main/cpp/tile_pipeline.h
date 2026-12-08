#pragma once

#include <cstdint>
#include <functional>
#include <vector>

namespace upscaler {

// L3 — Pipeline de tiling para o upscale.
//
// Tile fixo de 256 px (correção pós-teste na Fase 0: o tile de 512 px em
// FP16/Vulkan estourou — suspeita — a memória da GPU do aparelho).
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

int adaptive_tile_size(int64_t total_ram_bytes);

}  // namespace upscaler

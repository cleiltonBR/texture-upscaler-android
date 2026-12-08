#include "tile_pipeline.h"

#include <algorithm>
#include <cmath>

namespace upscaler {

int adaptive_tile_size(int64_t /*total_ram_bytes*/) {
    // Fase 0, correção pós-teste no aparelho: tile fixo de 128 px em CPU.
    // O tile de 256 px (entrada 288x288 com overlap) crashou o app em
    // "executando rede" na run #9: no RRDB de 23 blocos, 64 canais, os
    // workspaces do Winograd/SGEMM (ligados por padrão) x 8 threads
    // estouram a memória e o sistema mata o processo. Com tile 128 a
    // entrada máxima é 192x192 (menos da metade da área) e, junto com
    // Winograd/SGEMM desligados e 4 threads, o pico fica controlado.
    // O blending/overlap é o mesmo código já testado em host com 256 —
    // tile menor só gera mais tiles (16 para 512x512). Tile 64 fica de
    // reserva se 128 ainda pesar.
    return 128;
}

bool upscale_rgb_tiled(
    const uint8_t* rgb_in, int width, int height,
    int tile_size, int overlap, int scale,
    const std::function<bool(const uint8_t*, int, int,
                             std::vector<uint8_t>&)>& run_tile,
    std::vector<uint8_t>& rgb_out) {
    if (!rgb_in || width <= 0 || height <= 0 || tile_size <= 0 ||
        overlap < 0 || scale <= 0 || !run_tile) {
        return false;
    }

    const int out_w = width * scale;
    const int out_h = height * scale;
    const int overlap_out = overlap * scale;

    // Acumuladores em float: soma ponderada + soma dos pesos.
    std::vector<float> acc(static_cast<size_t>(out_w) * out_h * 3, 0.f);
    std::vector<float> weights(static_cast<size_t>(out_w) * out_h, 0.f);

    std::vector<uint8_t> tile_in;
    std::vector<uint8_t> tile_out;

    const int tiles_x = (width + tile_size - 1) / tile_size;
    const int tiles_y = (height + tile_size - 1) / tile_size;

    for (int ty = 0; ty < tiles_y; ++ty) {
        for (int tx = 0; tx < tiles_x; ++tx) {
            // Região central (core) do tile na grade.
            const int core_x0 = tx * tile_size;
            const int core_y0 = ty * tile_size;
            const int core_x1 = std::min(core_x0 + tile_size, width);
            const int core_y1 = std::min(core_y0 + tile_size, height);

            // Região de entrada com overlap, limitada à imagem.
            const int in_x0 = std::max(0, core_x0 - overlap);
            const int in_y0 = std::max(0, core_y0 - overlap);
            const int in_x1 = std::min(width, core_x1 + overlap);
            const int in_y1 = std::min(height, core_y1 + overlap);
            const int in_w = in_x1 - in_x0;
            const int in_h = in_y1 - in_y0;

            tile_in.resize(static_cast<size_t>(in_w) * in_h * 3);
            for (int y = 0; y < in_h; ++y) {
                const uint8_t* src = rgb_in +
                    (static_cast<size_t>(in_y0 + y) * width + in_x0) * 3;
                uint8_t* dst = tile_in.data() + static_cast<size_t>(y) * in_w * 3;
                std::copy(src, src + static_cast<size_t>(in_w) * 3, dst);
            }

            if (!run_tile(tile_in.data(), in_w, in_h, tile_out)) {
                return false;
            }
            const int tile_out_w = in_w * scale;
            const int tile_out_h = in_h * scale;
            if (static_cast<int>(tile_out.size()) <
                tile_out_w * tile_out_h * 3) {
                return false;
            }

            // Região de saída correspondente a este tile.
            const int out_x0 = in_x0 * scale;
            const int out_y0 = in_y0 * scale;
            const int out_x1 = in_x1 * scale;
            const int out_y1 = in_y1 * scale;

            // Bordas do tile que coincidem com a borda da imagem não
            // recebem rampa (peso 1 até a borda); nas demais, o peso vai
            // de 0 na borda do tile a 1 após overlap_out px.
            const bool ramp_left = in_x0 > 0;
            const bool ramp_right = in_x1 < width;
            const bool ramp_top = in_y0 > 0;
            const bool ramp_bottom = in_y1 < height;

            for (int y = out_y0; y < out_y1; ++y) {
                const int ty_local = y - out_y0;
                float wy = 1.f;
                if (ramp_top && overlap_out > 0) {
                    wy = std::min(wy, static_cast<float>(ty_local) / overlap_out);
                }
                if (ramp_bottom && overlap_out > 0) {
                    wy = std::min(wy, static_cast<float>(out_y1 - 1 - y) / overlap_out);
                }
                for (int x = out_x0; x < out_x1; ++x) {
                    const int tx_local = x - out_x0;
                    float wx = 1.f;
                    if (ramp_left && overlap_out > 0) {
                        wx = std::min(wx, static_cast<float>(tx_local) / overlap_out);
                    }
                    if (ramp_right && overlap_out > 0) {
                        wx = std::min(wx, static_cast<float>(out_x1 - 1 - x) / overlap_out);
                    }
                    const float wgt = wx * wy;
                    if (wgt <= 0.f) continue;

                    const size_t dst_idx =
                        (static_cast<size_t>(y) * out_w + x) * 3;
                    const size_t src_idx =
                        (static_cast<size_t>(ty_local) * tile_out_w + tx_local) * 3;
                    for (int c = 0; c < 3; ++c) {
                        acc[dst_idx + c] +=
                            static_cast<float>(tile_out[src_idx + c]) * wgt;
                    }
                    weights[static_cast<size_t>(y) * out_w + x] += wgt;
                }
            }
        }
    }

    rgb_out.resize(static_cast<size_t>(out_w) * out_h * 3);
    for (size_t i = 0; i < static_cast<size_t>(out_w) * out_h; ++i) {
        const float wgt = weights[i];
        if (wgt <= 0.f) {
            rgb_out[i * 3 + 0] = 0;
            rgb_out[i * 3 + 1] = 0;
            rgb_out[i * 3 + 2] = 0;
            continue;
        }
        for (int c = 0; c < 3; ++c) {
            float v = acc[i * 3 + c] / wgt;
            v = std::fmin(255.f, std::fmax(0.f, v));
            rgb_out[i * 3 + c] = static_cast<uint8_t>(std::lround(v));
        }
    }
    return true;
}

}  // namespace upscaler

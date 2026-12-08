#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace upscaler {

// L4 — Codec PNG via stb_image / stb_image_write (domínio público, headers
// em stb/). Usado para entrada/saída de arquivos; a UI da Fase 0 usa o
// caminho Bitmap (RGBA em memória), e o caminho PNG em bytes está exposto
// via JNI (nativeUpscalePng) para a Fase 1 (SAF / lote).

// Decodifica PNG em memória para RGBA 8 bits intercalado.
// has_alpha = true se o PNG original tinha canal alfa (LA ou RGBA).
// Retorna false se os bytes não forem um PNG válido.
bool decode_png_to_rgba(const uint8_t* data, size_t size,
                        int& width, int& height, bool& has_alpha,
                        std::vector<uint8_t>& rgba_out);

// Codifica RGBA 8 bits intercalado em PNG em memória.
// Retorna false em erro.
bool encode_png_from_rgba(const uint8_t* rgba, int width, int height,
                          std::vector<uint8_t>& png_out);

}  // namespace upscaler

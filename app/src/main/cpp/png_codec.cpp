#include "png_codec.h"

#define STB_IMAGE_IMPLEMENTATION
#include "stb_image.h"

#define STB_IMAGE_WRITE_IMPLEMENTATION
#include "stb_image_write.h"

namespace upscaler {

bool decode_png_to_rgba(const uint8_t* data, size_t size,
                        int& width, int& height, bool& has_alpha,
                        std::vector<uint8_t>& rgba_out) {
    if (!data || size == 0) return false;

    int w = 0, h = 0, comp = 0;
    if (!stbi_info_from_memory(data, static_cast<int>(size), &w, &h, &comp)) {
        return false;
    }
    has_alpha = (comp == 2 || comp == 4);

    int w2 = 0, h2 = 0, comp2 = 0;
    unsigned char* pixels = stbi_load_from_memory(
        data, static_cast<int>(size), &w2, &h2, &comp2, 4 /* RGBA */);
    if (!pixels) return false;

    width = w2;
    height = h2;
    rgba_out.assign(pixels, pixels + static_cast<size_t>(w2) * h2 * 4);
    stbi_image_free(pixels);
    return true;
}

bool encode_png_from_rgba(const uint8_t* rgba, int width, int height,
                          std::vector<uint8_t>& png_out) {
    if (!rgba || width <= 0 || height <= 0) return false;

    int len = 0;
    unsigned char* png = stbi_write_png_to_mem(
        rgba, width * 4, width, height, 4, &len);
    if (!png || len <= 0) return false;

    png_out.assign(png, png + len);
    STBIW_FREE(png);
    return true;
}

}  // namespace upscaler

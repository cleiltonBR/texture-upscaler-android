// L3 — Motor nativo: NCNN + Vulkan (fallback CPU) via JNI.
//
// Modelo: realesrgan-x4plus (escala 4x), carregado em FP16. A entrada e a
// saída da rede são floats em [0, 1] (padrão da exportação ncnn do
// Real-ESRGAN); a conversão [0,255] <-> [0,1] é feita aqui. Se a conversão
// do outro agente exportar o modelo com outra faixa, ajustar
// INPUT_NORM / OUTPUT_SCALE abaixo.
//
// Alfa (decisão registrada): passe separado em tons de cinza — o canal alfa
// é replicado em RGB, passa pela rede sozinho e o canal R da saída vira o
// alfa final. Não é usada cor pré-multiplicada.

#include <jni.h>

#include <android/log.h>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <sys/resource.h>
#include <vector>

#include "net.h"
#include "png_codec.h"
#include "tile_pipeline.h"

#define LOG_TAG "UpscalerEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kScale = 4;
constexpr int kOverlap = 32;  // px no espaço de entrada (decisão: 16-32 px)
constexpr float kInputNorm = 1.0f / 255.0f;  // [0,255] -> [0,1]
constexpr float kOutputScale = 255.0f;       // [0,1] -> [0,255]

ncnn::Net g_net;
bool g_model_loaded = false;
bool g_use_vulkan = false;
std::string g_input_blob = "input.1";
std::string g_output_blob = "output";
// load_model(const unsigned char*) apenas REFERENCIA os pesos: o buffer do
// .bin precisa ficar vivo enquanto a rede estiver carregada.
std::vector<uint8_t> g_bin_data;

long g_last_time_ms = 0;
long g_last_peak_mb = 0;
int g_last_tile_size = 0;
bool g_last_used_vulkan = false;

long peak_rss_mb() {
    struct rusage ru;
    if (getrusage(RUSAGE_SELF, &ru) != 0) return 0;
    // ru_maxrss é KiB no Linux: pico de RSS do processo até aqui.
    return static_cast<long>(ru.ru_maxrss / 1024);
}

bool ensure_gpu_instance() {
    static bool tried = false;
    static bool available = false;
    if (tried) return available;
    tried = true;
    ncnn::create_gpu_instance();
    available = ncnn::get_gpu_count() > 0;
    LOGI("Vulkan: %s (GPUs: %d)", available ? "disponivel" : "indisponivel",
         ncnn::get_gpu_count());
    return available;
}

// Uma tentativa de execução com um par de nomes de blob.
bool run_tile_once(const ncnn::Mat& in, const char* input_name,
                   const char* output_name, std::vector<uint8_t>& rgb_out,
                   int w, int h) {
    ncnn::Extractor ex = g_net.create_extractor();
    ex.set_light_mode(true);
    if (ex.input(input_name, in) != 0) {
        return false;
    }
    ncnn::Mat out;
    if (ex.extract(output_name, out) != 0) {
        return false;
    }
    if (out.w != w * kScale || out.h != h * kScale || out.c != 3) {
        LOGE("saida inesperada: %dx%dx%d (esperado %dx%dx3)",
             out.w, out.h, out.c, w * kScale, h * kScale);
        return false;
    }

    // Mat ncnn é planar float [0,1]: converter para RGB intercalado [0,255].
    rgb_out.resize(static_cast<size_t>(out.w) * out.h * 3);
    const float* ch0 = out.channel(0);
    const float* ch1 = out.channel(1);
    const float* ch2 = out.channel(2);
    const size_t n = static_cast<size_t>(out.w) * out.h;
    for (size_t i = 0; i < n; ++i) {
        auto clamp255 = [](float v) -> uint8_t {
            v = std::fmin(1.0f, std::fmax(0.0f, v)) * kOutputScale;
            return static_cast<uint8_t>(std::lround(v));
        };
        rgb_out[i * 3 + 0] = clamp255(ch0[i]);
        rgb_out[i * 3 + 1] = clamp255(ch1[i]);
        rgb_out[i * 3 + 2] = clamp255(ch2[i]);
    }
    return true;
}

// Executa a rede em um tile RGB (3 canais intercalados). Saída RGB 4x.
// Os nomes de blob são detectados por tentativa e memorizados: o export
// oficial do realesrgan-ncnn-vulkan usa "input.1"/"output"; a conversão
// pnnx usa "input.0"/"output.0"; "input"/"output" é o último fallback.
bool run_tile_rgb(const uint8_t* rgb, int w, int h,
                  std::vector<uint8_t>& rgb_out) {
    ncnn::Mat in = ncnn::Mat::from_pixels(rgb, ncnn::Mat::PIXEL_RGB, w, h);
    const float norm_vals[3] = {kInputNorm, kInputNorm, kInputNorm};
    in.substract_mean_normalize(nullptr, norm_vals);

    static const char* kInputNames[] = {"input.1", "input.0", "input"};
    static const char* kOutputNames[] = {"output", "output.0"};

    // Tentar primeiro o par memorizado (padrão: input.1 -> output).
    if (run_tile_once(in, g_input_blob.c_str(), g_output_blob.c_str(),
                      rgb_out, w, h)) {
        return true;
    }
    for (const char* in_name : kInputNames) {
        for (const char* out_name : kOutputNames) {
            if (std::string(in_name) == g_input_blob &&
                std::string(out_name) == g_output_blob) {
                continue;
            }
            if (run_tile_once(in, in_name, out_name, rgb_out, w, h)) {
                g_input_blob = in_name;
                g_output_blob = out_name;
                LOGI("blobs detectados: %s -> %s", g_input_blob.c_str(),
                     g_output_blob.c_str());
                return true;
            }
        }
    }
    LOGE("falha no tile (nenhum par de blobs funcionou)");
    return false;
}

// Pipeline completo RGBA -> RGBA 4x. Retorna false em erro.
bool upscale_rgba(const uint8_t* rgba_in, int width, int height,
                  bool has_alpha, int64_t total_ram_bytes,
                  std::vector<uint8_t>& rgba_out) {
    if (!g_model_loaded) {
        LOGE("modelo nao carregado");
        return false;
    }
    const auto t0 = std::chrono::steady_clock::now();

    const int tile = upscaler::adaptive_tile_size(total_ram_bytes);
    g_last_tile_size = tile;
    g_last_used_vulkan = g_use_vulkan;
    LOGI("upscale %dx%d tile=%d overlap=%d vulkan=%d",
         width, height, tile, kOverlap, g_use_vulkan ? 1 : 0);

    const size_t npix = static_cast<size_t>(width) * height;

    // Separar RGB e alfa.
    std::vector<uint8_t> rgb_in(npix * 3);
    std::vector<uint8_t> alpha_in;
    if (has_alpha) alpha_in.resize(npix);
    for (size_t i = 0; i < npix; ++i) {
        rgb_in[i * 3 + 0] = rgba_in[i * 4 + 0];
        rgb_in[i * 3 + 1] = rgba_in[i * 4 + 1];
        rgb_in[i * 3 + 2] = rgba_in[i * 4 + 2];
        if (has_alpha) alpha_in[i] = rgba_in[i * 4 + 3];
    }

    std::vector<uint8_t> rgb_out;
    if (!upscaler::upscale_rgb_tiled(
            rgb_in.data(), width, height, tile, kOverlap, kScale,
            [](const uint8_t* t, int w, int h, std::vector<uint8_t>& o) {
                return run_tile_rgb(t, w, h, o);
            },
            rgb_out)) {
        LOGE("falha no upscale RGB");
        return false;
    }

    // Alfa em passe separado em tons de cinza (decisão registrada).
    std::vector<uint8_t> alpha_out;
    if (has_alpha) {
        std::vector<uint8_t> gray_in(npix * 3);
        for (size_t i = 0; i < npix; ++i) {
            gray_in[i * 3 + 0] = alpha_in[i];
            gray_in[i * 3 + 1] = alpha_in[i];
            gray_in[i * 3 + 2] = alpha_in[i];
        }
        std::vector<uint8_t> gray_out;
        if (!upscaler::upscale_rgb_tiled(
                gray_in.data(), width, height, tile, kOverlap, kScale,
                [](const uint8_t* t, int w, int h, std::vector<uint8_t>& o) {
                    return run_tile_rgb(t, w, h, o);
                },
                gray_out)) {
            LOGE("falha no upscale do alfa");
            return false;
        }
        const size_t out_npix = npix * kScale * kScale;
        alpha_out.resize(out_npix);
        for (size_t i = 0; i < out_npix; ++i) {
            alpha_out[i] = gray_out[i * 3];  // canal R = alfa ampliado
        }
    }

    // Recombinar.
    const int out_w = width * kScale;
    const int out_h = height * kScale;
    rgba_out.resize(static_cast<size_t>(out_w) * out_h * 4);
    const size_t out_npix = static_cast<size_t>(out_w) * out_h;
    for (size_t i = 0; i < out_npix; ++i) {
        rgba_out[i * 4 + 0] = rgb_out[i * 3 + 0];
        rgba_out[i * 4 + 1] = rgb_out[i * 3 + 1];
        rgba_out[i * 4 + 2] = rgb_out[i * 3 + 2];
        rgba_out[i * 4 + 3] = has_alpha ? alpha_out[i] : 255;
    }

    const auto t1 = std::chrono::steady_clock::now();
    g_last_time_ms =
        std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
    g_last_peak_mb = peak_rss_mb();
    LOGI("upscale concluido em %ld ms, pico RSS %ld MB",
         g_last_time_ms, g_last_peak_mb);
    return true;
}

bool load_model_from_memory(const uint8_t* param, size_t param_size,
                            const uint8_t* bin, size_t bin_size) {
    if (g_model_loaded) {
        g_net.clear();
        g_model_loaded = false;
        g_bin_data.clear();
    }

    // O .param é texto; load_param_mem espera buffer terminado em '\0'.
    std::string param_text(reinterpret_cast<const char*>(param), param_size);
    if (g_net.load_param_mem(param_text.c_str()) != 0) {
        LOGE("falha ao carregar .param");
        return false;
    }
    // load_model apenas referencia os pesos: guardar o buffer em global.
    g_bin_data.assign(bin, bin + bin_size);
    if (g_net.load_model(g_bin_data.data()) == 0) {
        LOGE("falha ao carregar .bin");
        g_net.clear();
        g_bin_data.clear();
        return false;
    }

    // Nomes de blob: o export oficial usa "input.1"/"output"; a conversão
    // pnnx usa "input.0"/"output.0". O par é detectado por tentativa em
    // run_tile_rgb(); o padrão aqui é o do export oficial.
    g_input_blob = "input.1";
    g_output_blob = "output";

    g_use_vulkan = ensure_gpu_instance();
    g_net.opt.use_vulkan_compute = g_use_vulkan;
    if (g_use_vulkan) {
        g_net.opt.use_fp16_packed = true;
        g_net.opt.use_fp16_storage = true;
        g_net.opt.use_fp16_arithmetic = true;
    }
    // CPU fallback: threads padrão do ncnn (núcleos disponíveis).
    g_net.opt.use_winograd_convolution = true;
    g_net.opt.use_sgemm_convolution = true;

    g_model_loaded = true;
    LOGI("modelo carregado (input=%s output=%s vulkan=%d)",
         g_input_blob.c_str(), g_output_blob.c_str(), g_use_vulkan ? 1 : 0);
    return true;
}

std::vector<uint8_t> jbytearray_to_vector(JNIEnv* env, jbyteArray arr) {
    if (!arr) return {};
    const jsize len = env->GetArrayLength(arr);
    std::vector<uint8_t> out(static_cast<size_t>(len));
    if (len > 0) {
        env->GetByteArrayRegion(arr, 0, len,
                                reinterpret_cast<jbyte*>(out.data()));
    }
    return out;
}

jbyteArray vector_to_jbytearray(JNIEnv* env, const std::vector<uint8_t>& v) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(v.size()));
    if (arr && !v.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(v.size()),
                                reinterpret_cast<const jbyte*>(v.data()));
    }
    return arr;
}

// ---------------------------------------------------------------- JNI ----

jboolean nativeLoadModel(JNIEnv* env, jobject /*thiz*/, jbyteArray param,
                         jbyteArray bin) {
    std::vector<uint8_t> param_v = jbytearray_to_vector(env, param);
    std::vector<uint8_t> bin_v = jbytearray_to_vector(env, bin);
    if (param_v.empty() || bin_v.empty()) return JNI_FALSE;
    return load_model_from_memory(param_v.data(), param_v.size(),
                                  bin_v.data(), bin_v.size())
               ? JNI_TRUE
               : JNI_FALSE;
}

jbyteArray nativeUpscaleImage(JNIEnv* env, jobject /*thiz*/, jbyteArray rgba,
                              jint width, jint height, jboolean has_alpha,
                              jlong total_ram_bytes) {
    std::vector<uint8_t> in = jbytearray_to_vector(env, rgba);
    if (in.size() != static_cast<size_t>(width) * height * 4) {
        LOGE("nativeUpscaleImage: tamanho RGBA invalido");
        return nullptr;
    }
    std::vector<uint8_t> out;
    if (!upscale_rgba(in.data(), width, height, has_alpha == JNI_TRUE,
                      static_cast<int64_t>(total_ram_bytes), out)) {
        return nullptr;
    }
    return vector_to_jbytearray(env, out);
}

jbyteArray nativeUpscaleTile(JNIEnv* env, jobject /*thiz*/, jbyteArray rgba,
                             jint width, jint height) {
    std::vector<uint8_t> in = jbytearray_to_vector(env, rgba);
    if (!g_model_loaded ||
        in.size() != static_cast<size_t>(width) * height * 4) {
        return nullptr;
    }
    // Tile único RGBA (sem tiling): RGB direto + alfa em grayscale.
    const size_t npix = static_cast<size_t>(width) * height;
    std::vector<uint8_t> rgb(npix * 3);
    for (size_t i = 0; i < npix; ++i) {
        rgb[i * 3 + 0] = in[i * 4 + 0];
        rgb[i * 3 + 1] = in[i * 4 + 1];
        rgb[i * 3 + 2] = in[i * 4 + 2];
    }
    std::vector<uint8_t> rgb_out;
    if (!run_tile_rgb(rgb.data(), width, height, rgb_out)) return nullptr;
    const int out_w = width * kScale;
    const int out_h = height * kScale;
    std::vector<uint8_t> out(static_cast<size_t>(out_w) * out_h * 4);
    for (size_t i = 0; i < static_cast<size_t>(out_w) * out_h; ++i) {
        out[i * 4 + 0] = rgb_out[i * 3 + 0];
        out[i * 4 + 1] = rgb_out[i * 3 + 1];
        out[i * 4 + 2] = rgb_out[i * 3 + 2];
        out[i * 4 + 3] = 255;
    }
    return vector_to_jbytearray(env, out);
}

// Caminho PNG em bytes (L4): decodifica, amplia, codifica. Pronto para a
// Fase 1 (SAF/lote); a UI da Fase 0 usa o caminho Bitmap.
jbyteArray nativeUpscalePng(JNIEnv* env, jobject /*thiz*/, jbyteArray png,
                            jlong total_ram_bytes) {
    std::vector<uint8_t> in = jbytearray_to_vector(env, png);
    int w = 0, h = 0;
    bool has_alpha = false;
    std::vector<uint8_t> rgba;
    if (!upscaler::decode_png_to_rgba(in.data(), in.size(), w, h, has_alpha,
                                      rgba)) {
        LOGE("nativeUpscalePng: PNG invalido");
        return nullptr;
    }
    std::vector<uint8_t> out_rgba;
    if (!upscale_rgba(rgba.data(), w, h, has_alpha,
                      static_cast<int64_t>(total_ram_bytes), out_rgba)) {
        return nullptr;
    }
    std::vector<uint8_t> out_png;
    if (!upscaler::encode_png_from_rgba(out_rgba.data(), w * kScale,
                                        h * kScale, out_png)) {
        return nullptr;
    }
    return vector_to_jbytearray(env, out_png);
}

jlong nativeGetLastTimeMs(JNIEnv*, jobject) { return g_last_time_ms; }
jlong nativeGetPeakMemoryMb(JNIEnv*, jobject) { return g_last_peak_mb; }
jint nativeGetLastTileSize(JNIEnv*, jobject) { return g_last_tile_size; }
jboolean nativeGetLastUsedVulkan(JNIEnv*, jobject) {
    return g_last_used_vulkan ? JNI_TRUE : JNI_FALSE;
}
jboolean nativeIsVulkanAvailable(JNIEnv*, jobject) {
    return ensure_gpu_instance() ? JNI_TRUE : JNI_FALSE;
}

const JNINativeMethod kMethods[] = {
    {"nativeLoadModel", "([B[B)Z",
     reinterpret_cast<void*>(nativeLoadModel)},
    {"nativeUpscaleImage", "([BIIZJ)[B",
     reinterpret_cast<void*>(nativeUpscaleImage)},
    {"nativeUpscaleTile", "([BII)[B",
     reinterpret_cast<void*>(nativeUpscaleTile)},
    {"nativeUpscalePng", "([BJ)[B",
     reinterpret_cast<void*>(nativeUpscalePng)},
    {"nativeGetLastTimeMs", "()J",
     reinterpret_cast<void*>(nativeGetLastTimeMs)},
    {"nativeGetPeakMemoryMb", "()J",
     reinterpret_cast<void*>(nativeGetPeakMemoryMb)},
    {"nativeGetLastTileSize", "()I",
     reinterpret_cast<void*>(nativeGetLastTileSize)},
    {"nativeGetLastUsedVulkan", "()Z",
     reinterpret_cast<void*>(nativeGetLastUsedVulkan)},
    {"nativeIsVulkanAvailable", "()Z",
     reinterpret_cast<void*>(nativeIsVulkanAvailable)},
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass clazz = env->FindClass("br/dev/cleilton/upscaler/engine/NcnnEngine");
    if (!clazz) return JNI_ERR;
    if (env->RegisterNatives(clazz, kMethods,
                             sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

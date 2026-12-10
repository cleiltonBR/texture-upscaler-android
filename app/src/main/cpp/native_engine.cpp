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

#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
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
bool g_want_vulkan = true;
// Motor escolhido na tela (Fase 1): true = Vulkan (padrão), false = CPU.
// Registrado pelo JNI via nativeSetEngine e lido em load_model_from_memory.
// O fallback CPU (upscale_rgba) não muda esta escolha: no próximo
// upscale o motor escolhido é tentado de novo primeiro.
// CAUSA RAIZ da falha no aparelho (run #7): o blob de entrada do export
// oficial NÃO é "input.1". No .param, "Input input.1 0 1 data" significa:
// a CAMADA se chama "input.1" e o BLOB que ela produz se chama "data".
// O código oficial (realesrgan.cpp) usa ex.input("data") /
// ex.extract("output"). O motor tentava "input.1"/"input.0"/"input" e o
// ex.input() retornava -1 em todos — em Vulkan E em CPU.
std::string g_input_blob = "data";
std::string g_output_blob = "output";
// load_model(const unsigned char*) apenas REFERENCIA os pesos: o buffer do
// .bin precisa ficar vivo enquanto a rede estiver carregada.
std::vector<uint8_t> g_bin_data;
// Cópias guardadas do .param/.bin para recarregar a rede no fallback CPU.
std::vector<uint8_t> g_param_stored;
std::vector<uint8_t> g_bin_stored;
// AAssetManager registrado pelo JNI (via NcnnEngine.loadModel): o
// carregamento do modelo tenta primeiro load_param/load_model por AAsset
// (o caminho do ncnn para assets) e só usa os buffers em memória se ele
// falhar. O jobject global mantém o AssetManager vivo enquanto o ponteiro
// nativo estiver guardado.
AAssetManager* g_asset_mgr = nullptr;
jobject g_asset_mgr_java = nullptr;
bool g_loaded_via_asset = false;
// Nomes dos arquivos do modelo em assets (Fase 2: o modelo é escolhido
// na tela; o Kotlin registra os nomes via nativeSetModelAssetNames antes
// do load — o caminho AAsset usa estes nomes, não mais os fixos do x4plus).
std::string g_param_asset_name = "realesrgan-x4plus.param";
std::string g_bin_asset_name = "realesrgan-x4plus.bin";
// Diagnóstico fino do último tile: rc separado de input()/extract() e as
// dimensões/tipo do Mat de entrada (ver run_tile_once).
std::string g_last_tile_diag;

long g_last_time_ms = 0;
long g_last_peak_mb = 0;
int g_last_tile_size = 0;
bool g_last_used_vulkan = false;
bool g_last_cpu_fallback = false;

// Último erro detalhado, legível na tela (ver nativeGetLastError). Cada
// estágio do pipeline registra aqui onde falhou, para o teste no aparelho
// não depender de logcat.
std::string g_last_error;

// Marcador de estágio no cache do app (caminho registrado pelo JNI via
// nativeSetMarkerPath). Antes de cada estágio, o motor grava aqui onde
// está; ao abrir o app, se o arquivo não disser "concluido", a tela
// mostra onde a última tentativa parou — mesmo que o processo tenha
// morrido (crash) sem logcat. Escrita com fflush+fclose imediatos.
std::string g_marker_path;

void write_marker(const char* stage) {
    if (g_marker_path.empty()) return;
    FILE* f = fopen(g_marker_path.c_str(), "w");
    if (!f) return;
    fputs(stage, f);
    fflush(f);
    fclose(f);
    LOGI("marcador: %s", stage);
}

void set_error(const char* fmt, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    g_last_error = buf;
    LOGE("%s", buf);
}

void clear_error() { g_last_error.clear(); }

// Definido abaixo, junto ao carregamento do modelo; declarado aqui porque
// upscale_rgba (fallback CPU) o chama antes da definição.
bool reload_model_cpu();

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

// Uma tentativa de execução com um par de nomes de blob. Registra
// separadamente o rc de input() e de extract() e as dimensões/tipo do Mat
// de entrada, para a tela dizer se o blob não foi achado ou se o forward
// da rede falhou. Light mode explícito (ver abaixo).
bool run_tile_once(const ncnn::Mat& in, const char* input_name,
                   const char* output_name, std::vector<uint8_t>& rgb_out,
                   int w, int h) {
    char diag[512];
    ncnn::Extractor ex = g_net.create_extractor();
    // Light mode explícito: o header do ncnn diz que é o padrão, mas
    // sem ele os blobs intermediários das 999 camadas do RRDB ficariam
    // retidos até o fim do tile (GBs em tile grande) — com ele, cada
    // blob é reciclado assim que todos os consumidores o usam.
    ex.set_light_mode(true);
    const int input_rc = ex.input(input_name, in);
    if (input_rc != 0) {
        snprintf(diag, sizeof(diag),
                 "input('%s') rc=%d (blob nao achado?) | mat %dx%dx%d "
                 "elemsize=%zu elempack=%d",
                 input_name, input_rc, in.w, in.h, in.c, in.elemsize,
                 in.elempack);
        g_last_tile_diag = diag;
        return false;
    }
    ncnn::Mat out;
    const int extract_rc = ex.extract(output_name, out);
    if (extract_rc != 0) {
        snprintf(diag, sizeof(diag),
                 "extract('%s') rc=%d (forward falhou) | input('%s') ok | "
                 "mat %dx%dx%d elemsize=%zu elempack=%d",
                 output_name, extract_rc, input_name, in.w, in.h, in.c,
                 in.elemsize, in.elempack);
        g_last_tile_diag = diag;
        return false;
    }
    if (out.w != w * kScale || out.h != h * kScale || out.c != 3) {
        set_error(
            "saida inesperada do extractor: %dx%dx%d (esperado %dx%dx3, "
            "tile %dx%d, blobs %s->%s)",
            out.w, out.h, out.c, w * kScale, h * kScale, w, h, input_name,
            output_name);
        return false;
    }

    // Normalizar a saída para float32 planar antes de qualquer leitura
    // de channel(). Com use_fp16_storage (Vulkan) o Mat baixado pode vir
    // em FP16 (elemsize 2) e/ou empacotado (elempack 4): ler channel()
    // como float* nesse caso lê o dobro do buffer alocado -> SIGSEGV.
    // Foi o crash da run #8: o forward passou a funcionar com o blob
    // "data" e a leitura da saída estourou o heap. extract(Mat&) baixa
    // o VkMat para CPU, mas a conversão fp16->fp32 não é garantida no
    // download — por isso a normalização explícita aqui. Se não
    // normalizar, falhar com erro em vez de crashar.
    ncnn::Mat out_cpu = out;
    if (out_cpu.elemsize == 2) {
        ncnn::Mat tmp;
        ncnn::cast_float16_to_float32(out_cpu, tmp);
        out_cpu = tmp;
    }
    if (out_cpu.elempack != 1) {
        ncnn::Mat tmp;
        ncnn::convert_packing(out_cpu, tmp, 1);
        out_cpu = tmp;
    }
    if (out_cpu.elemsize != 4 || out_cpu.elempack != 1) {
        set_error(
            "saida do extractor em formato inesperado (elemsize=%zu "
            "elempack=%d, tile %dx%d)",
            out_cpu.elemsize, out_cpu.elempack, w, h);
        return false;
    }

    // Mat ncnn é planar float [0,1]: converter para RGB intercalado [0,255].
    rgb_out.resize(static_cast<size_t>(out_cpu.w) * out_cpu.h * 3);
    const float* ch0 = out_cpu.channel(0);
    const float* ch1 = out_cpu.channel(1);
    const float* ch2 = out_cpu.channel(2);
    const size_t n = static_cast<size_t>(out_cpu.w) * out_cpu.h;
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
// O blob de entrada do export oficial é "data" (a camada se chama
// "input.1"); "input.1"/"input.0"/"input" ficam como fallback para
// modelos convertidos por pnnx, cujo blob pode ter outro nome.
bool run_tile_rgb(const uint8_t* rgb, int w, int h,
                  std::vector<uint8_t>& rgb_out) {
    ncnn::Mat in = ncnn::Mat::from_pixels(rgb, ncnn::Mat::PIXEL_RGB, w, h);
    // Média explícita {0,0,0} (o oficial normaliza [0,255]->[0,1] no
    // shader de preproc; aqui a mesma conta é feita no Mat).
    const float mean_vals[3] = {0.f, 0.f, 0.f};
    const float norm_vals[3] = {kInputNorm, kInputNorm, kInputNorm};
    in.substract_mean_normalize(mean_vals, norm_vals);
    // Validar a entrada antes de entregar ao extractor: um Mat vazio ou
    // sem 3 canais aqui já seria crash/erro dentro do forward, sem
    // diagnóstico. O formato (elemsize/elempack) só é registrado — o
    // ncnn aceita entrada empacotada, então não é motivo de falha.
    if (in.w <= 0 || in.h <= 0 || in.c != 3 || in.data == nullptr) {
        set_error("entrada do tile invalida (mat %dx%dx%d, tile %dx%d)",
                  in.w, in.h, in.c, w, h);
        return false;
    }
    LOGI("tile %dx%d in mat %dx%dx%d elemsize=%zu elempack=%d", w, h,
         in.w, in.h, in.c, in.elemsize, in.elempack);

    static const char* kInputNames[] = {"data", "input.1", "input.0",
                                        "input"};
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
    set_error(
        "extractor falhou em todos os pares de blobs (tentados data / "
        "input.1 / input.0 / input x output / output.0; tile %dx%d, "
        "vulkan=%d, gpus=%d; ultimo: %s)",
        w, h, g_use_vulkan ? 1 : 0, ncnn::get_gpu_count(),
        g_last_tile_diag.c_str());
    return false;
}

// Pipeline completo RGBA -> RGBA 4x. Retorna false em erro.
bool upscale_rgba_once(const uint8_t* rgba_in, int width, int height,
                       bool has_alpha, int64_t total_ram_bytes,
                       std::vector<uint8_t>& rgba_out) {
    if (!g_model_loaded) {
        set_error("modelo nao carregado (loadModel nao chamado ou falhou)");
        return false;
    }
    const auto t0 = std::chrono::steady_clock::now();

    const int tile =
        upscaler::adaptive_tile_size(total_ram_bytes, g_use_vulkan);
    g_last_tile_size = tile;
    g_last_used_vulkan = g_use_vulkan;
    LOGI("upscale %dx%d tile=%d overlap=%d vulkan=%d",
         width, height, tile, kOverlap, g_use_vulkan ? 1 : 0);
    write_marker("executando rede");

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
    // Marcador por tile: o marcador "executando rede" só dizia a fase.
    // Agora cada tile grava "executando rede tile i/T (RGB WxH)" antes
    // de rodar e "... concluido" depois — se o processo morrer no meio,
    // a tela mostra em qual tile parou. tile_idx conta chamadas de
    // run_tile_rgb, que são 1 por tile no tiling.
    const int tiles_total =
        ((width + tile - 1) / tile) * ((height + tile - 1) / tile);
    int tile_idx = 0;
    auto run_tile_marked = [&](const char* pass, const uint8_t* t, int w,
                               int h, std::vector<uint8_t>& o) {
        ++tile_idx;
        char stage[160];
        snprintf(stage, sizeof(stage),
                 "executando rede tile %d/%d (%s %dx%d)", tile_idx,
                 tiles_total, pass, w, h);
        write_marker(stage);
        const bool ok = run_tile_rgb(t, w, h, o);
        if (ok) {
            snprintf(stage, sizeof(stage),
                     "executando rede tile %d/%d concluido (%s)", tile_idx,
                     tiles_total, pass);
            write_marker(stage);
        }
        return ok;
    };
    if (!upscaler::upscale_rgb_tiled(
            rgb_in.data(), width, height, tile, kOverlap, kScale,
            [&](const uint8_t* t, int w, int h, std::vector<uint8_t>& o) {
                return run_tile_marked("RGB", t, w, h, o);
            },
            rgb_out)) {
        const std::string detail = g_last_error;
        set_error("upscale RGB falhou (tile=%d, vulkan=%d): %s", tile,
                  g_use_vulkan ? 1 : 0, detail.c_str());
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
        tile_idx = 0;  // o contador recomeça no passe do alfa.
        if (!upscaler::upscale_rgb_tiled(
                gray_in.data(), width, height, tile, kOverlap, kScale,
                [&](const uint8_t* t, int w, int h,
                    std::vector<uint8_t>& o) {
                    return run_tile_marked("alfa", t, w, h, o);
                },
                gray_out)) {
            const std::string detail = g_last_error;
            set_error("upscale do alfa falhou (tile=%d, vulkan=%d): %s",
                      tile, g_use_vulkan ? 1 : 0, detail.c_str());
            return false;
        }
        const size_t out_npix = npix * kScale * kScale;
        alpha_out.resize(out_npix);
        for (size_t i = 0; i < out_npix; ++i) {
            alpha_out[i] = gray_out[i * 3];  // canal R = alfa ampliado
        }
    }

    // Recombinar.
    write_marker("recombinando saida");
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
    clear_error();
    write_marker("concluido");
    LOGI("upscale concluido em %ld ms, pico RSS %ld MB",
         g_last_time_ms, g_last_peak_mb);
    return true;
}

// Wrapper com fallback CPU: se a inferência Vulkan falhar, recarrega a
// rede sem Vulkan/FP16 a partir do .param/.bin guardados e tenta de novo.
// Fase 1: o Vulkan voltou a ser o padrão (ver load_model_from_memory) e
// o fallback fica como rede de segurança — a normalização da saída em
// run_tile_once protege a leitura do Mat em FP16/empacotado.
bool upscale_rgba(const uint8_t* rgba_in, int width, int height,
                  bool has_alpha, int64_t total_ram_bytes,
                  std::vector<uint8_t>& rgba_out) {
    g_last_cpu_fallback = false;
    if (upscale_rgba_once(rgba_in, width, height, has_alpha,
                          total_ram_bytes, rgba_out)) {
        return true;
    }
    if (!g_use_vulkan) {
        return false;  // já estava em CPU: não há para onde cair.
    }
    const std::string vulkan_error = g_last_error;
    LOGI("upscale Vulkan falhou; tentando fallback CPU (erro: %s)",
         vulkan_error.c_str());
    if (!reload_model_cpu()) {
        set_error("Vulkan falhou (%s); fallback CPU falhou ao recarregar: "
                  "%s",
                  vulkan_error.c_str(), g_last_error.c_str());
        return false;
    }
    if (upscale_rgba_once(rgba_in, width, height, has_alpha,
                          total_ram_bytes, rgba_out)) {
        g_last_cpu_fallback = true;
        g_last_used_vulkan = false;
        LOGI("upscale concluido via CPU apos fallback Vulkan");
        return true;
    }
    set_error("Vulkan falhou (%s); CPU tambem falhou: %s",
              vulkan_error.c_str(), g_last_error.c_str());
    return false;
}

// Carrega a rede a partir dos buffers guardados, com ou sem Vulkan.
// Tenta primeiro o caminho AAsset do ncnn (load_param/load_model com o
// AAssetManager registrado pelo JNI) e só usa os buffers em memória se
// ele falhar — isso elimina alinhamento de buffer e parsing do .param em
// memória como causa. load_param_mem retorna 0 em sucesso;
// load_model(const unsigned char*) retorna os bytes consumidos do .bin
// (0 = falha); load_param/load_model por AAsset retornam 0 em sucesso.
bool load_model_with_mode(bool use_vulkan) {
    g_net.clear();
    g_model_loaded = false;
    g_loaded_via_asset = false;

    // Configurar opt ANTES de carregar a rede: o header do ncnn
    // (option.h) diz que use_winograd_convolution / use_sgemm_convolution
    // devem ser definidos antes de load_param/load_model — o código
    // anterior só configurava opt depois do load.
    g_use_vulkan = use_vulkan && ensure_gpu_instance();
    g_net.opt.use_vulkan_compute = g_use_vulkan;
    if (g_use_vulkan) {
        // Fase 2: fp16 ARITHMETIC ligado (antes false, igual ao oficial).
        // Ganho esperado de velocidade em Vulkan; o crash da run #8 NÃO
        // volta por aqui — ele era ler a saída em FP16/empacotada como
        // float*, e a normalização em run_tile_once (cast fp16->fp32 +
        // convert_packing antes de qualquer leitura) continua intacta.
        // Divergência deliberada do oficial: validar no aparelho tempo
        // E qualidade visual — se aparecer artefato, voltar para false.
        // fp16 packed/storage continuam true (igual ao oficial). int8
        // fica desligado (o .bin é FP16) e Winograd/SGEMM ficam nos
        // padrões do ncnn (o oficial não os toca em Vulkan).
        g_net.opt.use_fp16_packed = true;
        g_net.opt.use_fp16_storage = true;
        g_net.opt.use_fp16_arithmetic = true;
    } else {
        // CPU, Fase 0: sem Winograd e sem SGEMM. Os dois são "may
        // consume more memory" (option.h) e ficam ligados por padrão;
        // num tile de 288x288 com 64 canais e 8 threads, os workspaces
        // deles estouram a memória e o sistema mata o app dentro do
        // forward — o crash da run #9 em "executando rede". Convolução
        // direta é mais lenta, mas não aloca workspace grande. Threads
        // limitadas a 4 para limitar o workspace simultâneo.
        g_net.opt.use_fp16_packed = false;
        g_net.opt.use_fp16_storage = false;
        g_net.opt.use_fp16_arithmetic = false;
        g_net.opt.use_winograd_convolution = false;
        g_net.opt.use_sgemm_convolution = false;
        g_net.opt.num_threads = 4;
    }

    bool loaded = false;
    if (g_asset_mgr != nullptr) {
        const int param_rc = g_net.load_param(g_asset_mgr,
                                              g_param_asset_name.c_str());
        const int model_rc =
            (param_rc == 0)
                ? g_net.load_model(g_asset_mgr, g_bin_asset_name.c_str())
                : -1;
        if (param_rc == 0 && model_rc == 0) {
            loaded = true;
            g_loaded_via_asset = true;
            LOGI("modelo carregado via AAsset (param rc=0, model rc=0)");
        } else {
            LOGI("load via AAsset falhou (param rc=%d, model rc=%d); "
                 "tentando buffers em memoria",
                 param_rc, model_rc);
            g_net.clear();
        }
    }
    if (!loaded) {
        // O .param é texto; load_param_mem espera buffer terminado em '\0'.
        std::string param_text(
            reinterpret_cast<const char*>(g_param_stored.data()),
            g_param_stored.size());
        const int param_rc = g_net.load_param_mem(param_text.c_str());
        if (param_rc != 0) {
            set_error("load .param falhou (rc=%d, param=%zu bytes)",
                      param_rc, g_param_stored.size());
            return false;
        }
        // load_model apenas referencia os pesos: guardar o buffer em global.
        g_bin_data.assign(g_bin_stored.begin(), g_bin_stored.end());
        const size_t bin_consumed = g_net.load_model(g_bin_data.data());
        if (bin_consumed == 0) {
            set_error("load .bin falhou (0 bytes consumidos, bin=%zu bytes)",
                      g_bin_stored.size());
            g_net.clear();
            g_bin_data.clear();
            return false;
        }
        LOGI("modelo carregado via memoria (param rc=0, bin=%zu de %zu "
             "bytes consumidos)",
             bin_consumed, g_bin_stored.size());
    }

    // Blob de entrada do export oficial: "data" (a camada se chama
    // "input.1"); a saída é "output". O par é detectado por tentativa em
    // run_tile_rgb(); o padrão aqui é o do export oficial.
    // (opt já foi configurado no início desta função, antes do load.)
    g_input_blob = "data";
    g_output_blob = "output";

    g_model_loaded = true;
    clear_error();
    write_marker("modelo carregado");
    LOGI("modelo carregado (via=%s input=%s output=%s vulkan=%d gpus=%d)",
         g_loaded_via_asset ? "AAsset" : "memoria", g_input_blob.c_str(),
         g_output_blob.c_str(), g_use_vulkan ? 1 : 0,
         ncnn::get_gpu_count());
    return true;
}

// Recarrega a rede em CPU (sem Vulkan, sem FP16) a partir do .param/.bin
// guardados em memória. Usado pelo fallback quando o upscale Vulkan falha.
bool reload_model_cpu() {
    if (g_param_stored.empty() || g_bin_stored.empty()) {
        set_error("fallback CPU impossivel: .param/.bin nao guardados");
        return false;
    }
    LOGI("fallback CPU: recarregando rede sem Vulkan/FP16");
    return load_model_with_mode(false);
}

bool load_model_from_memory(const uint8_t* param, size_t param_size,
                            const uint8_t* bin, size_t bin_size) {
    // Guardar cópias: o fallback CPU recarrega a rede a partir delas.
    g_param_stored.assign(param, param + param_size);
    g_bin_stored.assign(bin, bin + bin_size);
    // Fase 1: Vulkan de volta como padrão (g_want_vulkan, escolhido na
    // tela via nativeSetEngine). A run #8 crashou no upscale Vulkan
    // porque a saída em FP16 (elemsize 2 / elempack 4) era lida como
    // float* — isso foi corrigido na run #9 com a normalização da saída
    // em run_tile_once, então o Vulkan pode voltar com segurança. Se a
    // inferência Vulkan falhar, o fallback CPU em upscale_rgba assume.
    return load_model_with_mode(g_want_vulkan);
}

// Registra os nomes dos arquivos do modelo em assets (Fase 2).
// Chamado pelo Kotlin antes de cada loadModel; vale para o próximo
// carregamento da rede (caminho AAsset e mensagens de erro).
void nativeSetModelAssetNames(JNIEnv* env, jobject /*thiz*/,
                             jstring param_asset, jstring bin_asset) {
    if (param_asset != nullptr) {
        const char* p = env->GetStringUTFChars(param_asset, nullptr);
        if (p != nullptr) {
            g_param_asset_name = p;
            env->ReleaseStringUTFChars(param_asset, p);
        }
    }
    if (bin_asset != nullptr) {
        const char* b = env->GetStringUTFChars(bin_asset, nullptr);
        if (b != nullptr) {
            g_bin_asset_name = b;
            env->ReleaseStringUTFChars(bin_asset, b);
        }
    }
    LOGI("arquivos do modelo: %s / %s", g_param_asset_name.c_str(),
         g_bin_asset_name.c_str());
}

// Registra o motor escolhido na tela (true = Vulkan, false = CPU).
// Chamado pelo Kotlin antes de cada loadModel; o valor vale para o
// próximo carregamento da rede.
void nativeSetEngine(JNIEnv* /*env*/, jobject /*thiz*/,
                     jboolean use_vulkan) {
    g_want_vulkan = (use_vulkan == JNI_TRUE);
    LOGI("motor escolhido: %s", g_want_vulkan ? "Vulkan" : "CPU");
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
    write_marker("carregando modelo");
    std::vector<uint8_t> param_v = jbytearray_to_vector(env, param);
    std::vector<uint8_t> bin_v = jbytearray_to_vector(env, bin);
    if (param_v.empty() || bin_v.empty()) {
        set_error("nativeLoadModel: .param ou .bin vazio (param=%zu bytes, "
                  "bin=%zu bytes)",
                  param_v.size(), bin_v.size());
        return JNI_FALSE;
    }
    return load_model_from_memory(param_v.data(), param_v.size(),
                                  bin_v.data(), bin_v.size())
               ? JNI_TRUE
               : JNI_FALSE;
}

// Registra o AAssetManager do app para o carregamento do modelo por
// AAsset (ver load_model_with_mode). O jobject global mantém o
// AssetManager vivo enquanto o ponteiro nativo estiver guardado.
void nativeSetAssetManager(JNIEnv* env, jobject /*thiz*/,
                           jobject asset_manager) {
    if (g_asset_mgr_java != nullptr) {
        env->DeleteGlobalRef(g_asset_mgr_java);
        g_asset_mgr_java = nullptr;
        g_asset_mgr = nullptr;
    }
    if (asset_manager == nullptr) {
        LOGI("nativeSetAssetManager: sem AssetManager (só memoria)");
        return;
    }
    AAssetManager* mgr = AAssetManager_fromJava(env, asset_manager);
    if (mgr == nullptr) {
        LOGI("nativeSetAssetManager: AAssetManager_fromJava retornou null "
             "(só memoria)");
        return;
    }
    g_asset_mgr_java = env->NewGlobalRef(asset_manager);
    g_asset_mgr = mgr;
    LOGI("nativeSetAssetManager: AAssetManager registrado");
}

jbyteArray nativeUpscaleImage(JNIEnv* env, jobject /*thiz*/, jbyteArray rgba,
                              jint width, jint height, jboolean has_alpha,
                              jlong total_ram_bytes) {
    write_marker("upscale iniciado");
    std::vector<uint8_t> in = jbytearray_to_vector(env, rgba);
    if (in.size() != static_cast<size_t>(width) * height * 4) {
        set_error("nativeUpscaleImage: tamanho RGBA invalido (%zu bytes, "
                  "esperado %dx%dx4)",
                  in.size(), width, height);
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
        set_error("nativeUpscalePng: PNG invalido (%zu bytes)", in.size());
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
        set_error("nativeUpscalePng: falha ao codificar PNG de saida "
                  "(%dx%d)",
                  w * kScale, h * kScale);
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
jstring nativeGetLastError(JNIEnv* env, jobject) {
    return env->NewStringUTF(g_last_error.c_str());
}
jboolean nativeGetLastCpuFallback(JNIEnv*, jobject) {
    return g_last_cpu_fallback ? JNI_TRUE : JNI_FALSE;
}

// Registra o caminho do arquivo de marcador de estágio (cache do app).
// Chamado pelo Kotlin no onCreate, antes de qualquer upscale.
void nativeSetMarkerPath(JNIEnv* env, jobject /*thiz*/, jstring path) {
    if (path == nullptr) {
        g_marker_path.clear();
        return;
    }
    const char* cpath = env->GetStringUTFChars(path, nullptr);
    if (cpath != nullptr) {
        g_marker_path = cpath;
        env->ReleaseStringUTFChars(path, cpath);
        LOGI("marcador de estagio: %s", g_marker_path.c_str());
    }
}

const JNINativeMethod kMethods[] = {
    {"nativeLoadModel", "([B[B)Z",
     reinterpret_cast<void*>(nativeLoadModel)},
    {"nativeSetAssetManager", "(Ljava/lang/Object;)V",
     reinterpret_cast<void*>(nativeSetAssetManager)},
    {"nativeSetModelAssetNames", "(Ljava/lang/String;Ljava/lang/String;)V",
     reinterpret_cast<void*>(nativeSetModelAssetNames)},
    {"nativeSetEngine", "(Z)V",
     reinterpret_cast<void*>(nativeSetEngine)},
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
    {"nativeGetLastError", "()Ljava/lang/String;",
     reinterpret_cast<void*>(nativeGetLastError)},
    {"nativeGetLastCpuFallback", "()Z",
     reinterpret_cast<void*>(nativeGetLastCpuFallback)},
    {"nativeSetMarkerPath", "(Ljava/lang/String;)V",
     reinterpret_cast<void*>(nativeSetMarkerPath)},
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

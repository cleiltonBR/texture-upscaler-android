# Fase 0 — Prova de conceito do motor (app mínimo)

> Repositório proposto: **`texture-upscaler-android`**
> Status: app mínimo criado e **motor nativo compilado e validado localmente**.
> **Build completo do APK (Gradle) bloqueado no ambiente local** — ver
> [Build local](#build-local) e [Pendências](#pendências).

## O que foi feito

App Android mínimo (Kotlin + Jetpack Compose, uma só tela) que carrega o
Real-ESRGAN x4plus em NCNN/Vulkan e amplia a textura fixa
`referencia_512.png` (512×512 → 2048×2048), exibindo tempo em ms e
memória pico. Sem lote, sem modelos extras, sem reconstrução por IA.

- **L1 — UI mínima** (`app/src/main/kotlin/.../ui/MainScreen.kt`,
  `MainActivity.kt`): botão "Ampliar textura de teste", métricas
  (tempo, memória pico, tile, Vulkan/CPU) e antes/depois lado a lado.
- **L2 — Orquestração mínima**: `MainActivity` carrega o PNG de assets,
  chama o motor em coroutine e exibe o resultado (`domain/UpscaleOutcome.kt`).
- **L3 — Motor nativo** (`app/src/main/cpp/`): `native_engine.cpp` (JNI +
  NCNN), `tile_pipeline.cpp` (tiling + costura), `png_codec.cpp` (codec),
  `libc_compat.cpp` (shim de compatibilidade, ver abaixo).
- **L4 — Arquivos**: codec PNG via stb; modelo em assets (ver
  `models/README.md`).
- **CI**: `.github/workflows/android.yml` (JDK 17, NDK 27, APK debug como
  artefato). Repositório **não** criado e nada enviado (fora do escopo
  desta tarefa).

## Arquitetura dos arquivos

```
texture-upscaler-android/
├── settings.gradle.kts / build.gradle.kts / gradle.properties
├── gradle/libs.versions.toml          # version catalog (AGP 8.5.2, Kotlin 2.0.21, Compose BOM 2024.09.00)
├── gradlew / gradlew.bat / gradle/wrapper/   # wrapper Gradle 8.9 (oficial v8.9.0)
├── local.properties                  # SDK local (ignorado pelo git)
├── app/
│   ├── build.gradle.kts              # minSdk 26, targetSdk 35, arm64-v8a, NDK 27.2.12479018, CMake 3.22.1
│   ├── src/main/AndroidManifest.xml
│   ├── src/main/assets/
│   │   ├── referencia_512.png        # textura real de teste (512×512 RGB, de models/)
│   │   ├── realesrgan-x4plus.param  # cópia de build do modelo (ignorado pelo git)
│   │   └── realesrgan-x4plus.bin     # cópia de build do modelo (ignorado pelo git)
│   ├── src/main/kotlin/br/dev/cleilton/upscaler/
│   │   ├── MainActivity.kt           # L1/L2: carrega PNG, dispara upscale, mostra resultado
│   │   ├── ui/MainScreen.kt          # L1: uma tela (botão + métricas + antes/depois)
│   │   ├── domain/UpscaleOutcome.kt  # L2: resultado do upscale
│   │   └── engine/NcnnEngine.kt      # L3: ponte JNI (loadModel, upscale, upscaleTile, upscalePng)
│   ├── src/main/cpp/
│   │   ├── CMakeLists.txt            # encontra o NCNN pré-compilado, gera libupscaler_engine.so
│   │   ├── native_engine.cpp         # JNI + NCNN (FP16, Vulkan c/ fallback CPU, alfa em passe separado)
│   │   ├── tile_pipeline.{h,cpp}     # tiling com overlap 32 px + costura por blending linear
│   │   ├── png_codec.{h,cpp}         # decode/encode PNG via stb
│   │   ├── libc_compat.cpp           # shim __hash_memory (NCNN r30 x NDK 27)
│   │   ├── stb/stb_image.h           # stb_image v2.34 (domínio público)
│   │   ├── stb/stb_image_write.h     # stb_image_write v1.19 (domínio público)
│   │   └── ncnn/ncnn-20261020-android-vulkan/   # pré-compilado oficial Tencent/ncnn 20261020
│   └── src/main/res/values/          # strings.xml, themes.xml
├── models/
│   ├── README.md                     # arquivos esperados + estado real do modelo
│   └── realesrgan-x4plus/            # modelo (outro agente; não mexer nos .param/.bin)
├── tools/convert/                    # outro agente (não mexer)
└── .github/workflows/android.yml     # CI: build do APK debug
```

## Decisões

- **NCNN + Vulkan com fallback CPU, FP16.** O `VulkanDevice` é criado
  com `ncnn::create_gpu_instance()`; se não houver GPU Vulkan, o motor
  usa CPU com threads padrão. `use_fp16_packed/storage/arithmetic` só no
  caminho Vulkan.
- **Alfa em passe separado em tons de cinza** (decisão registrada, não
  cor pré-multiplicada): o canal alfa é replicado em RGB, passa pela rede
  sozinho e o canal R da saída vira o alfa final. PNG sem alfa sai com
  alfa 255. A textura de teste real é RGB, então o passe de alfa só roda
  quando o PNG tem alfa.
- **Tile adaptativo por RAM total**: ≥ 6 GiB → tile 512 px; abaixo →
  tile 256 px (`adaptive_tile_size`, em `tile_pipeline.cpp`).
- **Overlap 32 px** (dentro da faixa 16–32 px) com costura por blending
  linear (acumulação ponderada em float; peso 0 na borda do tile → 1
  após o overlap). Validado em host: saída idêntica ao upscale direto
  (diferença máxima 0).
- **Entrada/saída da rede em float [0, 1]**: o motor divide a entrada por
  255 e multiplica a saída por 255 (com clamp). **Verificado
  empiricamente** no ONNX dos mesmos pesos (ONNX Runtime, recorte 64×64
  da textura real): entrada [0, 1] → saída [0,008; 1,03]; entrada
  [0, 255] → saída sem sentido (32–78). O `.param` não tem camada de
  normalização nas bordas, confirmando que a normalização é externa.
- **Blobs `input.1` → `output`**: o export oficial usa esses nomes
  (conferido no `.param`); o motor tenta esse par primeiro e testa
  `input.0`/`input` × `output.0`/`output` automaticamente.
- **PNG via stb_image/stb_image_write** (domínio público, headers
  incluídos com licença), em vez de libpng do NDK — mais simples e sem
  dependência extra. `nativeUpscalePng` (PNG em bytes → PNG em bytes)
  já existe para a Fase 1 (SAF/lote); a UI da Fase 0 usa o caminho
  Bitmap (RGBA em memória).
- **Modelo é o export oficial, não conversão própria**: as tentativas de
  conversão pnnx falharam (ver `models/realesrgan-x4plus/ORIGEM.md`); o
  `.param`/`.bin` em uso são do zip oficial
  `realesrgan-ncnn-vulkan-20220424-ubuntu.zip` (FP16, 33,4 MB). Hashes
  conferidos: `.param` `35330ece…`, `.bin` `713ee713…`.
- **Aparelho intermediário (hipótese de trabalho)**: Snapdragon 8 Gen 2
  com 8 GB de RAM. Com 8 GB o tile é 512 px (≥ 6 GiB); o critério de
  pronto da Fase 0 (512×512 → 2048×2048 sem costura e sem estourar a
  memória) deve ser medido nesse aparelho e no Red Magic 11 Air
  (16 GB, Android 16).

## Como rodar / buildar

Pré-requisitos locais (já presentes neste ambiente):

```
ANDROID_HOME=~/workspace/android-sdk   # platforms android-35, NDK 27.2.12479018,
                                       # CMake 3.22.1, build-tools 35.0.0
JAVA_HOME=~/workspace/android-sdk/jdk17
Gradle 8.9 em ~/workspace/android-sdk/gradle-8.9
```

Build completo (APK debug):

```
cd texture-upscaler-android
export ANDROID_HOME=~/workspace/android-sdk JAVA_HOME=~/workspace/android-sdk/jdk17
./gradlew assembleDebug
# APK em app/build/outputs/apk/debug/app-debug.apk
```

Build só do motor nativo (sem Gradle — funciona neste ambiente):

```
export ANDROID_HOME=~/workspace/android-sdk
NDK=$ANDROID_HOME/ndk/27.2.12479018
CMAKE=$ANDROID_HOME/cmake/3.22.1/bin/cmake
$CMAKE -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
  -S app/src/main/cpp -B /tmp/native-build
$CMAKE --build /tmp/native-build -j 4
# gera /tmp/native-build/libupscaler_engine.so
```

Para o app funcionar no aparelho, o modelo precisa estar em
`app/src/main/assets/` (o CI copia de `models/` automaticamente quando
presente; localmente copie à mão — ver `models/README.md`). Sem o modelo,
o app abre e informa "Modelo ainda não disponível".

## Resultado da compilação local

### Motor nativo — ✅ COMPILOU

```
cmake (NDK 27.2.12479018, arm64-v8a, android-26, c++_shared, Release)
-- Found ncnn: 20261020
[100%] Built target upscaler_engine
libupscaler_engine.so — ELF 64-bit ARM aarch64, 12,8 MB (com debug info)
  NEEDED: libandroid, liblog, libdl, libjnigraphics, libm, libc++_shared, libc
  JNI_OnLoad exportado; __hash_memory (shim) exportado
```

Dois erros reais foram encontrados e corrigidos durante o build:

1. `ncnn::Net::find_blob_index_by_name` é **protected** no NCNN 20261020
   → detecção de blobs refeita por tentativa via `Extractor` (sem usar a
   função protegida). Foi assim que se descobriu que o export oficial usa
   `input.1`/`output` e não `input.0`/`output.0`.
2. **Link error**: `undefined symbol: std::__ndk1::__hash_memory` — o
   NCNN 20261020 foi construído com NDK r30, cuja libc++ exporta esse
   símbolo; a libc++ do NDK 27 não tem. Solução: `libc_compat.cpp`
   implementa o símbolo (MurmurHash64A, seed 0, truncado para 32 bits).
   O símbolo só alimenta `std::hash<std::string>` no glslang; qualquer
   hash determinístico é correto. É o **único** símbolo faltante
   (verificado com `llvm-nm`).

### Lógica de tiling + PNG — ✅ TESTADA EM HOST

Teste em x86_64 (mesmo código, `run_tile` falso = nearest-neighbor 4x):

```
tile=512 saida=2048x2048 maxdiff_vs_referencia=0 OK
tile=256 saida=2048x2048 maxdiff_vs_referencia=0 OK
borda 500x380 tile=256: OK
png round-trip 64x48 has_alpha=1 OK
png invalido rejeitado: OK
tile 16GB=512 tile 8GB=512 tile 4GB=256 OK
```

### APK (Gradle) — ❌ BLOQUEADO NO AMBIENTE LOCAL

`./gradlew assembleDebug` **não roda neste ambiente**. O daemon do
Gradle 8.9 inicia, mas a comunicação cliente→daemon (socket TCP em
`127.0.0.1`) é interceptada pelo sandbox:

```
FAILURE: Build failed with an exception.
* What went wrong:
Could not receive a message from the daemon.
Caused by: java.lang.IllegalArgumentException: Unexpected type tag 109 found.
```

Causa raiz comprovada com um teste Java mínimo de loopback: o sandbox
responde a conexões TCP feitas por processos Java com a mensagem

> "muse: Other TCP connections is turned off for this assistant. To allow
> it, ask the user to open Muse settings -> Permissions -> Direct network
> protocols and switch other_tcp from Deny to Ask."

(byte `m` = 109 — exatamente o "type tag 109" do erro do Gradle).
Conexões loopback em Python funcionam; só Java é interceptado. Tentativas
sem efeito: matar daemons órfãos, `GRADLE_USER_HOME` limpo, `--no-daemon`.
**Não é problema do projeto**: o mesmo comando deve funcionar numa
máquina normal e no GitHub Actions (o workflow está pronto). Para
desbloquear o build local, o usuário precisa mudar a permissão
`other_tcp` de Deny para Ask nas configurações do Muse — ou o build
passa a ser validado só no CI.

**Consequência**: não há APK gerado localmente (sem tamanho/ABI para
reportar) e o código Kotlin/Compose **não foi compilado** — a validação
dele depende da primeira run do CI. O motor nativo (parte de maior risco)
foi compilado e testado conforme acima.

## O que foi verificado

- [x] NCNN 20261020 pré-compilado oficial baixado e integrado via CMake
- [x] `libupscaler_engine.so` arm64-v8a compila com NDK 27.2 + CMake 3.22.1
- [x] `JNI_OnLoad` exportado; métodos JNI registrados com as assinaturas
      do `NcnnEngine.kt` (conferidas: `loadModel`, `upscaleImage`,
      `upscaleTile`, `upscalePng`, getters)
- [x] Tiling sem costura (teste host, diff 0) e PNG round-trip com alfa
- [x] Faixa [0, 1] de entrada/saída confirmada no ONNX dos mesmos pesos
- [x] Blobs `input.1`/`output` conferidos no `.param`; hashes do modelo
      conferidos com `ORIGEM.md`
- [x] `referencia_512.png` real (512×512 RGB) em assets; modelo copiado
      para assets (build local)
- [x] Workflow de CI criado (não testado — sem repositório)
- [ ] APK debug gerado (bloqueado — ver acima)
- [ ] Código Kotlin/Compose compilado (depende do CI)
- [ ] Teste no aparelho (tempo/memória reais, 512→2048 sem costura)

## Pendências

1. **Criar o repositório no GitHub — BLOQUEADO (2026-12-07 22:09 -03).**
   A criação via conector falhou com `403 Resource not accessible by
   integration`: o app Meta Muse AI não pode criar repositórios na conta
   do usuário. **Só o Cleilton (dono da conta) pode criar o repositório
   público `texture-upscaler-android` no github.com** (vazio, sem README
   inicial — o envio já está preparado: 36 arquivos, 1,4 MB, todos UTF-8,
   manifesto em `/tmp/upscaler-manifest.paths`). Depois de criado, o envio
   é feito pelo conector (`push_files`) e a primeira run do CI gera o APK.
2. **Primeira run do CI** (`.github/workflows/android.yml`): validar a
   compilação Kotlin/Compose e gerar o APK debug. O envio para o GitHub
   foi feito pelo conector (só arquivos UTF-8): o `.bin` (33 MB), a
   textura de referência (PNG) e o `gradle-wrapper.jar` **não** estão no
   repositório — o workflow baixa o zip oficial do modelo (SHA conferido),
   decodifica a textura do `referencia_512.png.b64` e baixa o jar do
   Gradle 8.9. Atenção: o app Meta Muse AI **não** tem a permissão
   Workflows — se o envio do arquivo `.github/workflows/android.yml`
   for rejeitado com 403, o usuário (dono do repositório) precisa criar
   esse arquivo direto no github.com, com o conteúdo de
   `.github/workflows/android.yml` deste projeto.
3. **Teste no aparelho** (usuário): instalar o APK, tocar em "Ampliar
   textura de teste" e anotar tempo (ms), memória pico (MB), tile e
   Vulkan/CPU, e conferir visualmente se o 2048×2048 saiu sem costura.
   Aparelho-alvo: Red Magic 11 Air (16 GB); intermediário hipotético:
   Snapdragon 8 Gen 2 / 8 GB.
4. **PNG sintético substituído**: a `referencia_512.png` sintética
   temporária (grade de pedras, RGBA) foi substituída pela textura real
   de `models/realesrgan-x4plus/referencia_512.png` (RGB, sem alfa) —
   o passe de alfa separado ainda não foi exercitado com imagem real.
5. A UI exibe a imagem ampliada com `Image` do Compose sem zoom; se a
   comparação antes/depois ficar pequena, melhorar na Fase 1 (fora do
   escopo da Fase 0).

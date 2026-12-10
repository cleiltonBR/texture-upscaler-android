# models/

Modelos de ampliação em formato NCNN (Fase 2: 4 modelos).

## Estado atual (2026-12-09)

| Modelo | Arquivos | Tamanho (.bin) | Licença | Origem |
|---|---|---|---|---|
| Real-ESRGAN x4plus (padrão) | `realesrgan-x4plus/` | 33,4 MB FP16 | BSD-3-Clause | Zip oficial `realesrgan-ncnn-vulkan-20220424-ubuntu.zip` (release v0.2.5.0) — ver `realesrgan-x4plus/ORIGEM.md` |
| 4x-UltraSharp | `ultrasharp-4x/` | 33,4 MB FP16 | CC-BY-NC-SA-4.0 | `Kim2091/UltraSharp` (NCNN) — ver `ultrasharp-4x/ORIGEM.md` |
| 4x_foolhardy_Remacri | `remacri-4x/` | 33,4 MB FP16 | CC-BY-NC-SA-4.0 | `upscayl/upscayl` (`resources/models`) — ver `remacri-4x/ORIGEM.md` |
| Real-ESRGAN general-x4v3 (rápido) | `realesr-general-x4v3/` | 2,4 MB FP16 | BSD-3-Clause | `upscayl/custom-models` — ver `realesr-general-x4v3/ORIGEM.md` |

Todos são 4x, RGB, blobs `data` → `output`, entrada/saída em float
[0, 1] — drop-in no mesmo motor. O `.param` de cada um está neste
diretório (texto, vai para o repositório); o `.bin` **não vai** (binário
— o CI baixa e verifica o SHA-256 de cada arquivo, ver
`/tmp/android-workflow-fase2.yml`, a aplicar pelo agente principal).

**Licenças:** UltraSharp e Remacri são CC-BY-NC-SA-4.0 (não comercial,
com crédito e share-alike). O app é gratuito — a redistribuição no APK
gratuito é uso não comercial, permitida com crédito (o crédito aparece
na tela). Se o app um dia for comercializado, estes dois modelos
precisam sair.

**Fora desta fase:** RealPLKSR (recomendação do espaço do projeto)
não tem `.param`/`.bin` NCNN — só ONNX e pesos PyTorch; a conversão
via pnnx já falhou duas vezes neste projeto e não há referência de
conversão funcional. Ver FASE2.md.

## O modelo x4plus (Fase 0)

O modelo NCNN usado pelo app é o **export oficial** do
`Real-ESRGAN-ncnn-vulkan` (nihui/Xintao Wang), extraído do zip
`realesrgan-ncnn-vulkan-20220424-ubuntu.zip` (release v0.2.5.0 de
`xinntao/Real-ESRGAN`) — ver `realesrgan-x4plus/ORIGEM.md` para
proveniência completa, licenças (BSD-3-Clause) e hashes. A conversão
própria via pnnx foi tentada e falhou (detalhes em `ORIGEM.md`); o
fallback oficial foi adotado.

| Arquivo | Descrição |
|---|---|
| `realesrgan-x4plus/realesrgan-x4plus.param` | Estrutura da rede (116.029 bytes; SHA-256 `35330ece…`) — **vai para o repositório** (é texto) |
| `realesrgan-x4plus/realesrgan-x4plus.bin` | Pesos FP16 (~31,9 MB; SHA-256 `713ee713…`) — **não vai para o repositório** (binário; o CI baixa o zip oficial `realesrgan-ncnn-vulkan-20220424-ubuntu.zip` e extrai o `.bin` dele) |
| `realesrgan-x4plus/referencia_512.png` | Textura real de teste, 512×512 RGB — **não vai para o repositório** (binário); está como base64 em `referencia_512.png.b64` (SHA-256 do PNG decodificado `24138a11…`) e o CI a decodifica para `assets/` |
| `realesrgan-x4plus/originais/RealESRGAN_x4plus.pth` | Modelo PyTorch original v0.1.0 (67 MB) — **não vai para o repositório** (pesado demais para o push); baixar em https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth (SHA-256 `4fa0d389…`, ver `ORIGEM.md`) |

## Como o app usa

O motor nativo (`app/src/main/cpp/native_engine.cpp`) carrega o modelo a
partir de **assets** do app. Antes de compilar, copie os dois arquivos:

```
models/realesrgan-x4plus/realesrgan-x4plus.param -> app/src/main/assets/realesrgan-x4plus.param
models/realesrgan-x4plus/realesrgan-x4plus.bin    -> app/src/main/assets/realesrgan-x4plus.bin
```

O workflow de CI (`.github/workflows/android.yml`) **não** usa essa cópia:
como o `.bin` não vai para o repositório, o CI baixa o zip oficial
`realesrgan-ncnn-vulkan-20220424-ubuntu.zip`, confere o SHA-256 e extrai
`.param`/`.bin` para `assets/`; a textura de referência vai decodificada
do `referencia_512.png.b64`. As cópias em assets são ignoradas pelo git
(ver `.gitignore`).

Sem os arquivos em assets, o app abre normalmente e informa
"Modelo ainda não disponível" ao tocar em "Ampliar textura de teste" —
não trava.

## Premissas do modelo (verificadas no .param)

- **Blobs: `input.1` → `output`** (export oficial; a conversão pnnx
  usaria `input.0`/`output.0`). O motor tenta `input.1`/`output`
  primeiro e testa os alternativos automaticamente.
- **Entrada e saída em float [0, 1]** (padrão do Real-ESRGAN e do demo
  oficial `realesrgan-ncnn-vulkan`): o motor divide a entrada por 255
  e multiplica a saída por 255. O `.param` não contém camada de
  normalização nas bordas, confirmando que a normalização é externa.
- Escala 4x, 3 canais RGB. O alfa é tratado pelo motor em passe separado
  (tons de cinza), não pelo modelo.

# models/

Arquivos do modelo Real-ESRGAN x4plus em formato NCNN.

## Estado atual (2026-12-07)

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

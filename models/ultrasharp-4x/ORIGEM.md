# Origem do modelo 4x-UltraSharp — Fase 2

Documento de proveniência, licença, hashes e comandos. Gerado em 2026-12-09.

## Modelo NCNN usado no app

| Campo | Valor |
|---|---|
| Arquivos | `ultrasharp-4x.param` (165.579 bytes) e `ultrasharp-4x.bin` (33.424.520 bytes, ~31,9 MB, FP16) |
| SHA-256 (.param) | `0332002123306541c803cd675280eee7f9cdd96f0804a47129f86ebbf9ed4174` |
| SHA-256 (.bin) | `713ce69a8642b1907cc24da7573560dcc933faf0c74e48ab0b3b379245618701` |
| Origem | `Kim2091/UltraSharp`, pasta `NCNN/4x-UltraSharp-fp16.param` e `4x-UltraSharp-fp16.bin` (Hugging Face) |
| URLs exatas | https://huggingface.co/Kim2091/UltraSharp/resolve/main/NCNN/4x-UltraSharp-fp16.param e https://huggingface.co/Kim2091/UltraSharp/resolve/main/NCNN/4x-UltraSharp-fp16.bin |
| Autor | Kim2091 |
| Arquitetura | RRDBNet (ESRGAN), ~16,7 M de parâmetros, escala 4× |
| Verificação | O `.param` também é distribuído pelo Upscayl (`upscayl/upscayl`, `resources/models/ultrasharp-4x.param`/`.bin`) e confere byte a byte nas duas fontes. O `.bin`, porém, **difere** entre as fontes (~25% dos bytes): são exportações diferentes do mesmo modelo. O SHA-256 desta tabela é o do arquivo do **Hugging Face (Kim2091/UltraSharp), que é o usado pelo CI**; o da cópia espelho do Upscayl é `fb3e279d40d4cddb44db4e684d59e68d0aa39852c8cc14dc3f23ccc7e6eee9c1`. |

## Verificação do .param (local, 2026-12-09)

- Formato NCNN válido: magic `7767517`, **999 camadas, 1.782 blobs**;
  entrada `data`, saída `output` (mesmo par do x4plus — drop-in no motor).
- Última camada: `Convolution /Conv_350 ... output 0=3` (3 canais RGB).
- Usa camadas `Interp` (resize ×2) no upsampling — suportadas pelo NCNN/Vulkan.
- `.bin` com 33.424.520 bytes — mesmo tamanho do x4plus FP16 (~16,7 M params × 2 bytes).

## Licença — CC-BY-NC-SA-4.0 (atenção)

- **Não comercial, com crédito e share-alike.** O app é gratuito e sem
  fins comerciais — a redistribuição do modelo dentro do APK (gratuito,
  via GitHub) é uso não comercial, permitido pela licença desde que com
  crédito (o crédito aparece na tela, abaixo do seletor de modelo, e
  neste documento).
- **Se o app um dia for comercializado, este modelo precisa sair**
  (ou ter a licença renegociada com o autor). O mesmo vale para o Remacri.
- Fonte da licença: OpenModelDB (`4x-UltraSharp`) e o README do
  `Kim2091/UltraSharp` — CC-BY-NC-SA-4.0, confirmado em 2026-12-09.

## Quando usar

Bordas e arestas mais nítidas que o x4plus; melhor para metal e pedra
talhada. Tende a over-sharpen / halo em textura orgânica — nesse caso,
prefira o Remacri. Custo idêntico ao x4plus (mesma arquitetura, mesmo
tamanho): a troca é só de pesos, sem mudança no motor.

## Como o CI obtém os arquivos

O `.bin` (33 MB, binário) não vai para o repositório: o workflow
(preparado em `/tmp/android-workflow-fase2.yml`, a aplicar pelo agente
principal — o app não tem permissão Workflows) baixa os dois arquivos
das URLs acima, confere os SHA-256 desta tabela e copia para `assets/`
como `ultrasharp-4x.param` / `ultrasharp-4x.bin`. O `.param` está
neste diretório como referência e para build local.

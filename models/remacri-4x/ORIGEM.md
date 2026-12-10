# Origem do modelo 4x_foolhardy_Remacri — Fase 2

Documento de proveniência, licença, hashes e comandos. Gerado em 2026-12-09.

## Modelo NCNN usado no app

| Campo | Valor |
|---|---|
| Arquivos | `remacri-4x.param` (140.295 bytes) e `remacri-4x.bin` (33.424.520 bytes, ~31,9 MB, FP16) |
| SHA-256 (.param) | `859ecba5b3592ecf3e76c93bed65e9f627b5236dd696aae5a84ecf8c93ab65ce` |
| SHA-256 (.bin) | `a43be595c0d743314c30b50fe7ef188be0c61cc55c46ce81adb79ba4b3c3fb7a` |
| Origem | `upscayl/upscayl`, `resources/models/remacri-4x.param` e `remacri-4x.bin` (a conversão NCNN distribuída pelo Upscayl) |
| URLs exatas | https://raw.githubusercontent.com/upscayl/upscayl/main/resources/models/remacri-4x.param e https://raw.githubusercontent.com/upscayl/upscayl/main/resources/models/remacri-4x.bin |
| Autor | foolhardy (modelo PyTorch original `4x_foolhardy_Remacri.pth`, OpenModelDB) |
| Arquitetura | RRDBNet (ESRGAN), ~16,7 M de parâmetros, escala 4× |

## Verificação do .param (local, 2026-12-09)

- Formato NCNN válido: magic `7767517`, **1.370 camadas, 2.153 blobs**;
  entrada `data`, saída `output` (mesmo par do x4plus — drop-in no motor).
- Última camada: `Convolution Conv_1184 ... output 0=3` (3 canais RGB).
- `.bin` com 33.424.520 bytes — mesmo tamanho do x4plus FP16 (~16,7 M params × 2 bytes).

## Licença — CC-BY-NC-SA-4.0 (atenção)

- **Não comercial, com crédito e share-alike** (confirmado em 2026-12-09
  no OpenModelDB e em fontes secundárias — os pesos do Remacri são
  CC-BY-NC-SA-4.0). O app é gratuito e sem fins comerciais — a
  redistribuição do modelo dentro do APK (gratuito, via GitHub) é uso
  não comercial, permitido pela licença desde que com crédito (o crédito
  aparece na tela, abaixo do seletor de modelo, e neste documento).
- **Se o app um dia for comercializado, este modelo precisa sair**
  (ou ter a licença renegociada com o autor). O mesmo vale para o UltraSharp.

## Quando usar

Mais natural que o x4plus e o UltraSharp, com mínimo de halo — o mais
"realista" do trio RRDB para superfícies orgânicas (madeira, pedra,
vegetação). Custo idêntico ao x4plus (mesma arquitetura, mesmo tamanho):
a troca é só de pesos, sem mudança no motor.

## Como o CI obtém os arquivos

O `.bin` (33 MB, binário) não vai para o repositório: o workflow
(preparado em `/tmp/android-workflow-fase2.yml`, a aplicar pelo agente
principal — o app não tem permissão Workflows) baixa os dois arquivos
das URLs acima, confere os SHA-256 desta tabela e copia para `assets/`
como `remacri-4x.param` / `remacri-4x.bin`. O `.param` está neste
diretório como referência e para build local.

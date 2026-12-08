"""Teste de fumaça: roda o modelo NCNN (fallback oficial) sobre referencia_512.png
e verifica se a saída é 2048x2048.

Uso: tools/convert/venv/bin/python tools/convert/teste_fumaca.py
"""
import os
import sys
import time

import ncnn
import numpy as np
from PIL import Image

BASE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MODEL_DIR = os.path.join(BASE, "models", "realesrgan-x4plus")
PARAM = os.path.join(MODEL_DIR, "realesrgan-x4plus.param")
BIN = os.path.join(MODEL_DIR, "realesrgan-x4plus.bin")
REF = os.path.join(MODEL_DIR, "referencia_512.png")
# Uso: teste_fumaca.py [tamanho_do_recorte]  (padrão: 512 = imagem inteira)
# Em VMs com pouca RAM, use 128 (saída 512x512) para o teste de fumaça.
CROP = int(sys.argv[1]) if len(sys.argv) > 1 else 512
OUT = os.path.join(MODEL_DIR, "teste_saida_%d.png" % (CROP * 4,))


def main():
    img = Image.open(REF).convert("RGB")
    if CROP != img.size[0]:
        w, h = img.size
        x, y = (w - CROP) // 2, (h - CROP) // 2
        img = img.crop((x, y, x + CROP, y + CROP))
    print("entrada:", img.size)
    # ncnn.Mat(numpy) interpreta o array como (c, h, w): transpor HWC -> CHW
    arr = np.ascontiguousarray(
        np.array(img).astype(np.float32).transpose(2, 0, 1) / 255.0)

    net = ncnn.Net()
    net.opt.use_vulkan_compute = False
    net.opt.num_threads = 4
    ret = net.load_param(PARAM)
    print("load_param:", ret)
    ret = net.load_model(BIN)
    print("load_model:", ret)

    mat_in = ncnn.Mat(arr)  # array CHW -> mat (w, h, c)
    print("mat_in dims:", mat_in.w, mat_in.h, mat_in.c)

    ex = net.create_extractor()
    ex.input("data", mat_in)
    t0 = time.time()
    ret, mat_out = ex.extract("output")
    dt = time.time() - t0
    print("extract:", ret, "tempo: %.1f s" % dt)
    if ret != 0:
        raise SystemExit("extract falhou, ret=%d" % ret)
    print("saida dims: w=%d h=%d c=%d" % (mat_out.w, mat_out.h, mat_out.c))
    out = np.array(mat_out)  # shape (c, h, w) ou (h, w, c) conforme binding
    print("array shape:", out.shape, "dtype:", out.dtype,
          "min/max: %.3f / %.3f" % (float(out.min()), float(out.max())))
    # Normaliza o layout para HWC
    if out.ndim == 3 and out.shape[0] == 3:
        out = np.transpose(out, (1, 2, 0))
    out_img = Image.fromarray(np.clip(out * 255.0, 0, 255).astype(np.uint8))
    print("imagem de saida:", out_img.size)
    out_img.save(OUT)
    print("salvo:", OUT)
    assert out_img.size == (CROP * 4, CROP * 4), "tamanho inesperado: %s" % (out_img.size,)
    print("OK: %dx%d -> %dx%d" % (CROP, CROP, CROP * 4, CROP * 4))


if __name__ == "__main__":
    main()

"""Conversão RealESRGAN_x4plus .pth -> ONNX -> NCNN (pnnx), FP16.

Uso (a partir de ~/workspace/upscaler-android):
    tools/convert/venv/bin/python tools/convert/pth_to_onnx.py
    tools/convert/venv/bin/pnnx <onnx> fp16=1

Arquitetura RRDBNet (Real-ESRGAN, xinntao): num_feat=64, num_block=23,
num_grow_ch=32, scale=4. Pesos: chave 'params_ema' do state dict.
"""
import os
import torch
import torch.nn as nn
import torch.nn.functional as F

BASE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MODEL_DIR = os.path.join(BASE, "models", "realesrgan-x4plus")
PTH = os.path.join(MODEL_DIR, "originais", "RealESRGAN_x4plus.pth")
ONNX = os.path.join(MODEL_DIR, "realesrgan-x4plus.onnx")


def make_layer(block, n_feat, kernel_size=3):
    return nn.Conv2d(n_feat, n_feat, kernel_size, 1, kernel_size // 2, bias=True)


class ResidualDenseBlock(nn.Module):
    def __init__(self, num_feat=64, num_grow_ch=32):
        super().__init__()
        self.conv1 = nn.Conv2d(num_feat, num_grow_ch, 3, 1, 1)
        self.conv2 = nn.Conv2d(num_feat + num_grow_ch, num_grow_ch, 3, 1, 1)
        self.conv3 = nn.Conv2d(num_feat + 2 * num_grow_ch, num_grow_ch, 3, 1, 1)
        self.conv4 = nn.Conv2d(num_feat + 3 * num_grow_ch, num_grow_ch, 3, 1, 1)
        self.conv5 = nn.Conv2d(num_feat + 4 * num_grow_ch, num_feat, 3, 1, 1)
        self.lrelu = nn.LeakyReLU(negative_slope=0.2, inplace=True)

    def forward(self, x):
        x1 = self.lrelu(self.conv1(x))
        x2 = self.lrelu(self.conv2(torch.cat((x, x1), 1)))
        x3 = self.lrelu(self.conv3(torch.cat((x, x1, x2), 1)))
        x4 = self.lrelu(self.conv4(torch.cat((x, x1, x2, x3), 1)))
        x5 = self.conv5(torch.cat((x, x1, x2, x3, x4), 1))
        return x5 * 0.2 + x


class RRDB(nn.Module):
    def __init__(self, num_feat=64, num_grow_ch=32):
        super().__init__()
        self.rdb1 = ResidualDenseBlock(num_feat, num_grow_ch)
        self.rdb2 = ResidualDenseBlock(num_feat, num_grow_ch)
        self.rdb3 = ResidualDenseBlock(num_feat, num_grow_ch)

    def forward(self, x):
        out = self.rdb1(x)
        out = self.rdb2(out)
        out = self.rdb3(out)
        return out * 0.2 + x


class RRDBNet(nn.Module):
    def __init__(self, num_in_ch=3, num_out_ch=3, num_feat=64, num_block=23,
                 num_grow_ch=32, scale=4):
        super().__init__()
        self.scale = scale
        self.conv_first = nn.Conv2d(num_in_ch, num_feat, 3, 1, 1)
        self.body = nn.ModuleList([RRDB(num_feat, num_grow_ch) for _ in range(num_block)])
        self.conv_body = nn.Conv2d(num_feat, num_feat, 3, 1, 1)
        self.conv_up1 = nn.Conv2d(num_feat, num_feat, 3, 1, 1)
        self.conv_up2 = nn.Conv2d(num_feat, num_feat, 3, 1, 1)
        self.conv_hr = nn.Conv2d(num_feat, num_feat, 3, 1, 1)
        self.conv_last = nn.Conv2d(num_feat, num_out_ch, 3, 1, 1)
        self.lrelu = nn.LeakyReLU(negative_slope=0.2, inplace=True)

    def forward(self, x):
        feat = self.conv_first(x)
        body_feat = feat
        for block in self.body:
            body_feat = block(body_feat)
        body_feat = self.conv_body(body_feat)
        feat = feat + body_feat
        feat = self.lrelu(self.conv_up1(F.interpolate(feat, scale_factor=2, mode='nearest')))
        feat = self.lrelu(self.conv_up2(F.interpolate(feat, scale_factor=2, mode='nearest')))
        out = self.conv_last(self.lrelu(self.conv_hr(feat)))
        return out


def main():
    print("Carregando", PTH)
    state = torch.load(PTH, map_location="cpu", weights_only=True)
    params = state["params_ema"] if "params_ema" in state else state
    print("tensores:", len(params))
    model = RRDBNet(num_in_ch=3, num_out_ch=3, num_feat=64, num_block=23,
                    num_grow_ch=32, scale=4)
    model.load_state_dict(params, strict=True)
    model.eval()
    dummy = torch.randn(1, 3, 64, 64)
    with torch.no_grad():
        out = model(dummy)
    print("saida de teste:", tuple(out.shape), "(esperado 1,3,256,256)")
    torch.onnx.export(
        model, dummy, ONNX,
        input_names=["input"], output_names=["output"],
        opset_version=13, do_constant_folding=True,
    )
    print("ONNX salvo:", ONNX, os.path.getsize(ONNX), "bytes")


if __name__ == "__main__":
    main()

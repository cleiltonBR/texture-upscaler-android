"""Converte .pth (somente pesos, parser restrito) para NCNN .param/.bin FP16.

Arquiteturas: RRDB 4x (nomes ESRGAN antigo, KAIR e Real-ESRGAN),
SRVGGNetCompact 4x (body.* com PReLU) e SPAN 4x (Conv3XC fundido).
Blobs: entrada "data", saida "output", como os modelos do aplicativo.
"""
import re
import struct
import sys

sys.path.insert(0, "/home/hatch/workspace/upscaler-android/models-converted/tools")
import numpy as np
from pth_weights import open_pth

FP16_FLAG = 0x01306B47


class Graph:
    def __init__(self):
        self.layers = []  # (type, name, [inputs], [outputs], params, weights)
        self._n = 0

    def _blob(self):
        self._n += 1
        return f"b{self._n}"

    def add(self, ltype, inputs, params="", weights=None, out=None):
        out = out or self._blob()
        name = f"{ltype}_{len(self.layers)}"
        self.layers.append((ltype, name, list(inputs), [out], params, weights))
        return out

    def conv(self, x, wname, bname, sd, act=None):
        wshape = sd[wname].shape
        out_ch, in_ch, kh, kw = wshape
        pad = kh // 2
        params = f"0={out_ch} 1={kh} 2=1 3=1 4={pad} 5=1 6={int(np.prod(wshape))}"
        if act == "lrelu02":
            params += " 9=2 -23310=1,2.000000e-01"
        return self.add("Convolution", [x], params, weights=(wname, bname))

    def conv_raw(self, x, weight, bias, act=None):
        """Conv com pesos numpy ja materializados (fusao SPAN)."""
        out_ch, in_ch, kh, kw = weight.shape
        pad = kh // 2
        params = f"0={out_ch} 1={kh} 2=1 3=1 4={pad} 5=1 6={weight.size}"
        if act == "lrelu02":
            params += " 9=2 -23310=1,2.000000e-01"
        return self.add("Convolution", [x], params, weights=("raw", weight, bias))

    def emit(self, param_path, bin_path, weights_obj, sd):
        # conta consumidores e insere Split onde um blob e reusado
        consumers = {}
        for _, _, ins, _, _, _ in self.layers:
            for b in ins:
                consumers[b] = consumers.get(b, 0) + 1
        layers = []
        rename = {}  # blob -> lista de nomes split
        if consumers.get("data", 0) > 1:
            splits = [f"data_s{i}" for i in range(consumers["data"])]
            layers.append(("Split", "split_data", ["data"], splits, "", None))
        for ltype, name, ins, outs, params, weights in self.layers:
            new_ins = []
            for b in ins:
                if consumers.get(b, 0) > 1:
                    lst = rename.setdefault(b, [f"{b}_s{i}" for i in range(consumers[b])])
                    new_ins.append(lst.pop(0))
                else:
                    new_ins.append(b)
            layers.append((ltype, name, new_ins, outs, params, weights))
            for b in outs:
                if consumers.get(b, 0) > 1:
                    splits = [f"{b}_s{i}" for i in range(consumers[b])]
                    layers.append(("Split", f"split_{b}", [b], splits, "", None))
        blobs = set()
        for _, _, ins, outs, _, _ in layers:
            blobs.update(ins)
            blobs.update(outs)
        with open(param_path, "w") as f:
            f.write("7767517\n")
            f.write(f"{len(layers) + 1} {len(blobs)}\n")
            f.write("Input            input.1                  0 1 data\n")
            for ltype, name, ins, outs, params, _ in layers:
                f.write(
                    f"{ltype:<16} {name:<24} {len(ins)} {len(outs)} "
                    f"{' '.join(ins + outs)} {params}\n"
                )
        with open(bin_path, "wb") as f:
            for ltype, name, ins, outs, params, weights in layers:
                if weights is None:
                    continue
                if weights[0] == "raw":
                    _, w, b = weights
                elif ltype == "PReLU":
                    w = None
                    b = weights_obj.tensor_numpy(sd[weights[0]])
                else:
                    wname, bname = weights
                    w = weights_obj.tensor_numpy(sd[wname])
                    b = weights_obj.tensor_numpy(sd[bname])
                if ltype == "Convolution":
                    f.write(struct.pack("<I", FP16_FLAG))
                    f.write(w.astype(np.float16).tobytes())
                    f.write(b.astype(np.float32).tobytes())
                elif ltype == "PReLU":
                    f.write(b.astype(np.float32).tobytes())


def normalize_rrdb(sd):
    """Mapeia nomes variantes para a estrutura canonica RRDB."""
    names = {n.replace("module.", "", 1): n for n in sd}

    def find(*candidates):
        for c in candidates:
            if c in names:
                return names[c]
        return None

    canon = {}
    canon["conv_first"] = find("conv_first.weight", "model.0.weight")
    canon["trunk_conv"] = find("trunk_conv.weight", "conv_body.weight",
                               "model.1.sub.23.weight")
    canon["up1"] = find("upconv1.weight", "conv_up1.weight", "model.3.weight")
    canon["up2"] = find("upconv2.weight", "conv_up2.weight", "model.6.weight")
    canon["hr"] = find("HRconv.weight", "conv_hr.weight", "model.8.weight")
    canon["last"] = find("conv_last.weight", "model.10.weight")
    blocks = {}
    pats = [
        re.compile(r"RRDB_trunk\.(\d+)\.RDB(\d)\.conv(\d)\.weight"),
        re.compile(r"model\.1\.sub\.(\d+)\.RDB(\d)\.conv(\d)\.0\.weight"),
        re.compile(r"body\.(\d+)\.rdb(\d)\.conv(\d)\.weight"),
    ]
    for clean, orig in names.items():
        for pat in pats:
            m = pat.fullmatch(clean)
            if m:
                i, j, k = (int(m.group(1)), int(m.group(2)), int(m.group(3)))
                blocks.setdefault(i, {}).setdefault(j, {})[k] = orig
    if any(v is None for v in canon.values()) or len(blocks) != 23:
        return None
    canon["blocks"] = blocks
    return canon


def bias_of(wname):
    return wname[: -len(".weight")] + ".bias"


def build_rrdb(g, sd, canon):
    x = g.conv("data", canon["conv_first"], bias_of(canon["conv_first"]), sd)
    feat = x
    for i in range(23):
        inp = x
        for j in (1, 2, 3):
            rdb_in = x
            outs = [rdb_in]
            for k in (1, 2, 3, 4):
                wname = canon["blocks"][i][j][k]
                inp_cat = outs[0] if k == 1 else g.add("Concat", outs)
                o = g.conv(inp_cat, wname, bias_of(wname), sd, act="lrelu02")
                outs.append(o)
            wname = canon["blocks"][i][j][5]
            cat = g.add("Concat", outs)
            o = g.conv(cat, wname, bias_of(wname), sd)
            x = g.add("Eltwise", [o, rdb_in],
                      "0=1 -23301=2,2.000000e-01,1.000000e+00")
        x = g.add("Eltwise", [x, inp],
                  "0=1 -23301=2,2.000000e-01,1.000000e+00")
    x = g.conv(x, canon["trunk_conv"], bias_of(canon["trunk_conv"]), sd)
    x = g.add("BinaryOp", [feat, x], "0=0")
    for key in ("up1", "up2"):
        wname = canon[key]
        out_ch = sd[wname].shape[0]
        if out_ch == 64:
            # upsample nearest x2 + conv (KAIR/Real-ESRGAN)
            x = g.add("Interp", [x], "0=1 1=2.000000e+00 2=2.000000e+00")
            x = g.conv(x, wname, bias_of(wname), sd, act="lrelu02")
        elif out_ch == 256:
            x = g.conv(x, wname, bias_of(wname), sd)
            x = g.add("PixelShuffle", [x], "0=2")
            x = g.add("LeakyReLU", [x], "0=2.000000e-01")
        else:
            raise ValueError(f"upconv inesperado: {wname} {sd[wname].shape}")
    x = g.conv(x, canon["hr"], bias_of(canon["hr"]), sd, act="lrelu02")
    g.conv(x, canon["last"], bias_of(canon["last"]), sd, )
    g.layers[-1] = g.layers[-1][:3] + (["output"],) + g.layers[-1][4:]


def build_srvgg(g, sd):
    # body.0 conv, body.1 prelu, ..., body.N conv 48ch + pixelshuffle 4
    idx = sorted({int(m.group(1)) for n in sd
                  for m in [re.fullmatch(r"body\.(\d+)\.(weight|bias)", n)] if m})
    x = "data"
    for i in idx:
        wname = f"body.{i}.weight"
        if len(sd[wname].shape) == 4:
            x = g.conv(x, wname, bias_of(wname), sd)
        else:
            x = g.add("PReLU", [x], f"0={sd[wname].shape[0]}",
                      weights=(wname,))
    x = g.add("PixelShuffle", [x], "0=4")
    up = g.add("Interp", ["data"], "0=1 1=4.000000e+00 2=4.000000e+00")
    g.add("BinaryOp", [x, up], "0=0", out="output")


def fuse_conv3xc(w, sd, prefix):
    def T(name):
        return w.tensor_numpy(sd[name])
    wsk, bsk = T(prefix + ".sk.weight"), T(prefix + ".sk.bias")
    w0, b0 = T(prefix + ".conv.0.weight"), T(prefix + ".conv.0.bias")
    w1, b1 = T(prefix + ".conv.1.weight"), T(prefix + ".conv.1.bias")
    w2, b2 = T(prefix + ".conv.2.weight"), T(prefix + ".conv.2.bias")
    tmp = np.einsum('mnxy,ni->mixy', w1, w0[:, :, 0, 0])
    fused = np.einsum('om,mixy->oixy', w2[:, :, 0, 0], tmp)
    btmp = np.einsum('mnxy,n->m', w1, b0) + b1
    bfused = w2[:, :, 0, 0] @ btmp + b2
    fused[:, :, 1, 1] += wsk[:, :, 0, 0]
    bfused = bfused + bsk
    return fused.astype(np.float32), bfused.astype(np.float32)


def build_span(g, w, sd):
    def conv3xc(x, prefix):
        weight, bias = fuse_conv3xc(w, sd, prefix)
        return g.conv_raw(x, weight, bias)

    def spab(x, prefix):
        out1 = conv3xc(x, prefix + ".c1_r")
        a1 = g.add("Swish", [out1])
        out2 = conv3xc(a1, prefix + ".c2_r")
        a2 = g.add("Swish", [out2])
        out3 = conv3xc(a2, prefix + ".c3_r")
        sig = g.add("Sigmoid", [out3])
        att = g.add("BinaryOp", [sig], "0=1 1=1 2=5.000000e-01")
        summed = g.add("BinaryOp", [out3, x], "0=0")
        out = g.add("BinaryOp", [summed, att], "0=2")
        return out, out1

    feat = conv3xc("data", "conv_1")
    x = feat
    out_b1 = last_mid = None
    for i in range(1, 7):
        x, mid = spab(x, f"block_{i}")
        if i == 1:
            out_b1 = x
        last_mid = mid
    x = conv3xc(x, "conv_2")
    cat = g.add("Concat", [feat, x, out_b1, last_mid])
    x = g.conv(cat, "conv_cat.weight", "conv_cat.bias", sd)
    x = g.conv(x, "upsampler.0.weight", "upsampler.0.bias", sd)
    g.add("PixelShuffle", [x], "0=4", out="output")


def convert(pth_path, param_path, bin_path):
    w = open_pth(pth_path)
    key, sd = w.state_dict()
    g = Graph()
    canon = normalize_rrdb(sd)
    if canon:
        build_rrdb(g, sd, canon)
        arch = "RRDB 64nf/23nb"
    elif any(n.startswith("body.") and len(sd[n].shape) == 1 for n in sd):
        build_srvgg(g, sd)
        arch = "SRVGGNetCompact"
    elif "conv_1.sk.weight" in sd:
        build_span(g, w, sd)
        arch = "SPAN (Conv3XC fundido)"
    else:
        raise ValueError(f"arquitetura nao reconhecida: {list(sd)[:5]}")
    g.emit(param_path, bin_path, w, sd)
    return arch, key


if __name__ == "__main__":
    arch, key = convert(sys.argv[1], sys.argv[2], sys.argv[3])
    print(f"convertido: {arch} (chave {key})")

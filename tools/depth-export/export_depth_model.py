"""Exports Depth Anything 3 Small to LiteRT at a fixed input size for XR Buddy's DepthEngine (#57).

Input [1, 3, H, W] float32 RGB, ImageNet-normalized by the caller; output [1, H, W] relative inverse
depth (larger = nearer). Built from the original code (github.com/ByteDance-Seed/Depth-Anything-3,
commit 3d835ec) and weights (HF depth-anything/da3-small, model.safetensors; the Small model is
Apache-2.0). See README.md for the environment.

DA3 takes several views of a scene; with one view it is single-image depth. Only the backbone and the
depth half of its DualDPT head run (the ray half, for camera poses, is skipped), and the head's
exp() depth becomes inverse depth as exp(-logit). The stock graph does not export, and the LiteRT GPU
rejects a plain export, so the model is rewritten before conversion (same maths, checked against the
stock network at each step):
  - tokens: position embeddings and the class token frozen for the size; the camera token that DA3
    writes over token 0 in place is concatenated instead;
  - RoPE: cos/sin of each token's position computed once as constants (the stock lookup is a
    gather, and its table size is read from the data, which torch.export can't trace); with one view
    the "global" blocks use DA3's no-difference positions, the "local" ones the patch grid;
  - attention with separate q/k/v Linears and 4D tensors only, plain matmul and softmax;
  - LayerNorm (blocks, q/k norms, final) with keepdim means as a Linear to one output, LayerScale
    folded into the Linear before it (the converter's own lowering makes 1D tensors the GPU lays out
    wrongly);
  - the head's UV position encoding as a constant per shape (built with broadcasts otherwise,
    BROADCAST_TO, which the GPU rejects).
Weights stay float32, as for V2: the GPU rejects int8 weights in this kind of graph.

Usage: python export_depth_model.py <da3 repo dir> <height> <width> <out.tflite>
"""
import sys
import types

import torch
import torch.nn.functional as F

ROPE_TABLE = 256  # longer than any position at the sizes used (546 / 14 = 39)


def import_da3(repo):
    # DA3 decorates a helper with torch.jit.script, gone from recent torch: a plain function does the same.
    if not hasattr(torch.jit, "script"):
        torch.jit.script = lambda f: f
    sys.path.insert(0, repo + "/src")
    from depth_anything_3.cfg import create_object, load_config
    from depth_anything_3.model.dinov2.layers import rope
    from depth_anything_3.registry import MODEL_REGISTRY
    return create_object, load_config, MODEL_REGISTRY, rope


def load(repo):
    """The network from its config, the weights from the Hub (without the API's 3D export tools)."""
    from huggingface_hub import hf_hub_download
    from safetensors.torch import load_file
    create_object, load_config, registry, _ = import_da3(repo)
    net = create_object(load_config(registry["da3-small"]))
    # Pinned: the revision of the Hub repo the bundled models were exported from.
    sd = load_file(hf_hub_download("depth-anything/da3-small", "model.safetensors", revision="e08cab65ca0ec38e7826075418411ab90cab4da3"))
    sd = {k[len("model."):] if k.startswith("model.") else k: v for k, v in sd.items()}
    missing, unexpected = net.load_state_dict(sd, strict=False)
    # Only the ray head's last layers may be missing: they are not used here.
    assert not unexpected and all("_aux" in k for k in missing), (missing, unexpected)
    return net.float().eval()


class Mono(torch.nn.Module):
    """One picture to inverse depth: the backbone, then the depth half of the DualDPT head."""

    def __init__(self, net):
        super().__init__()
        self.net = net

    def forward(self, x):
        h, w = x.shape[-2], x.shape[-1]
        feats, _ = self.net.backbone(x[:, None], cam_token=None, export_feat_layers=[], ref_view_strategy="first")
        hd = self.net.head
        b, s, n, c = feats[0][0].shape
        feats = [f[0].reshape(b * s, n, c) for f in feats]
        ph, pw = h // hd.patch_size, w // hd.patch_size
        pyr = []
        for stage, take in enumerate(hd.intermediate_layer_idx):
            t = hd.norm(feats[take]).permute(0, 2, 1).reshape(b * s, c, ph, pw)
            t = hd.projects[stage](t)
            if hd.pos_embed:
                t = hd._add_pos_embed(t, w, h)
            pyr.append(hd.resize_layers[stage](t))
        sc = hd.scratch
        l1, l2, l3, l4 = sc.layer1_rn(pyr[0]), sc.layer2_rn(pyr[1]), sc.layer3_rn(pyr[2]), sc.layer4_rn(pyr[3])
        out = sc.refinenet4(l4, size=l3.shape[2:])
        out = sc.refinenet3(out, l3, size=l2.shape[2:])
        out = sc.refinenet2(out, l2, size=l1.shape[2:])
        out = sc.refinenet1(out, l1)
        out = sc.output_conv1(out)
        out = F.interpolate(out, (int(ph * hd.patch_size / hd.down_ratio), int(pw * hd.patch_size / hd.down_ratio)), mode="bilinear", align_corners=True)
        if hd.pos_embed:
            out = hd._add_pos_embed(out, w, h)
        return torch.exp(-sc.output_conv2(out)[:, 0]).reshape(1, h, w)


class Stock(torch.nn.Module):
    """The stock network's depth as inverse depth, for the checks."""

    def __init__(self, net):
        super().__init__()
        self.net = net

    def forward(self, x):
        out = self.net(x[:, None], None, None, [], False, False, "first")
        return 1.0 / out["depth"].reshape(1, x.shape[-2], x.shape[-1])


class KeepDimLayerNorm(torch.nn.Module):
    """LayerNorm with keepdim means as a Linear to one output, so no 1D tensors reach the GPU."""

    def __init__(self, ln):
        super().__init__()
        self.weight, self.bias, self.eps = ln.weight, ln.bias, ln.eps
        c = ln.weight.shape[0]
        self.register_buffer("avg", torch.full((1, c), 1.0 / c))

    def forward(self, x):
        mu = F.linear(x, self.avg)
        d = x - mu
        var = F.linear(d * d, self.avg)
        return d * torch.rsqrt(var + self.eps) * self.weight + self.bias


def kd(m):
    return KeepDimLayerNorm(m) if isinstance(m, torch.nn.LayerNorm) else m


class Rope:
    """RoPE's cos/sin for one set of token positions, [1, 1, N, d/2] per direction, as constants."""

    def __init__(self, rope, positions, head_dim):
        fd = head_dim // 2
        cos_c, sin_c = rope._compute_frequency_components(fd, ROPE_TABLE, positions.device, torch.float32)
        self.cv = F.embedding(positions[..., 0], cos_c)[:, None]
        self.sv = F.embedding(positions[..., 0], sin_c)[:, None]
        self.ch = F.embedding(positions[..., 1], cos_c)[:, None]
        self.sh = F.embedding(positions[..., 1], sin_c)[:, None]

    @staticmethod
    def _rot(x):
        h = x.shape[-1] // 2
        return torch.cat((-x[..., h:], x[..., :h]), dim=-1)

    def __call__(self, t):
        v, hz = t.chunk(2, dim=-1)
        return torch.cat((v * self.cv + self._rot(v) * self.sv, hz * self.ch + self._rot(hz) * self.sh), dim=-1)


def split_attention(a):
    c = a.qkv.in_features
    for i, name in enumerate("qkv"):
        lin = torch.nn.Linear(c, c, bias=a.qkv.bias is not None)
        with torch.no_grad():
            lin.weight.copy_(a.qkv.weight[i * c:(i + 1) * c])
            if a.qkv.bias is not None:
                lin.bias.copy_(a.qkv.bias[i * c:(i + 1) * c])
        setattr(a, name + "_lin", lin)
    a.q_norm, a.k_norm = kd(a.q_norm), kd(a.k_norm)

    def forward(self, x, pos=None, attn_mask=None):
        b, n, c = x.shape
        h = self.num_heads
        q = self.q_lin(x).reshape(b, n, h, c // h).transpose(1, 2)
        k = self.k_lin(x).reshape(b, n, h, c // h).transpose(1, 2)
        v = self.v_lin(x).reshape(b, n, h, c // h).transpose(1, 2)
        q, k = self.q_norm(q), self.k_norm(k)
        if self.rope is not None and pos is not None:
            q, k = pos(q), pos(k)
        attn = ((q * self.scale) @ k.transpose(-2, -1)).softmax(dim=-1)
        return self.proj((attn @ v).transpose(1, 2).reshape(b, n, c))

    a.forward = types.MethodType(forward, a)


def rewrite_backbone(vit, h, w):
    for blk in vit.blocks:
        for ls, lin in ((blk.ls1, blk.attn.proj), (blk.ls2, blk.mlp.fc2)):
            if isinstance(ls, torch.nn.Identity):
                continue
            with torch.no_grad():
                g = ls.gamma.detach()
                lin.weight.mul_(g[:, None])
                lin.bias.mul_(g)
        blk.ls1, blk.ls2 = torch.nn.Identity(), torch.nn.Identity()
        blk.norm1, blk.norm2 = kd(blk.norm1), kd(blk.norm2)
        split_attention(blk.attn)
    vit.norm = kd(vit.norm)

    # The class token and the position embeddings for the size, from the stock code run once on a zero
    # picture: what it adds on top of the patch layer's output.
    x0 = torch.zeros(1, 1, 3, h, w)
    with torch.no_grad():
        tok = vit.prepare_tokens_with_masks(x0)[:, 0]
        pe = vit.patch_embed(x0[:, 0])
        vit.register_buffer("fixed_add", (tok - torch.cat((torch.zeros_like(tok[:, :1]), pe), dim=1)).clone())
    assert vit.register_tokens is None
    pos, pos_nodiff = vit._prepare_rope(1, 1, h, w, x0.device)
    head_dim = vit.blocks[0].attn.qkv.in_features // vit.blocks[0].attn.num_heads
    vit.rope_local = Rope(vit.rope, pos[:, 0], head_dim)
    vit.rope_global = Rope(vit.rope, pos_nodiff[:, 0], head_dim)

    def layers(self, x, n=1, export_feat_layers=[], **kwargs):
        """DA3's block loop for one view, without in-place writes or data-dependent shapes."""
        b, s, _, hh, ww = x.shape
        t = self.patch_embed(x.reshape(b * s, 3, hh, ww))
        t = torch.cat((torch.zeros_like(t[:, :1]), t), dim=1) + self.fixed_add
        take = range(len(self.blocks) - n, len(self.blocks)) if isinstance(n, int) else n
        output, local = [], t
        for i, blk in enumerate(self.blocks):
            glob = self.alt_start != -1 and i >= self.alt_start and i % 2 == 1
            rope = None if (self.rope is None or i < self.rope_start) else (self.rope_global if glob else self.rope_local)
            if self.alt_start != -1 and i == self.alt_start:
                t = torch.cat((self.camera_token[:, :1], t[:, 1:]), dim=1)
            t = blk(t, pos=rope)
            if not glob:
                local = t
            if i in take:
                o = (torch.cat([local, t], dim=-1) if self.cat_token else t)[:, None]
                output.append((o[:, :, 0], o))
        return output, []

    vit._get_intermediate_layers_not_chunked = types.MethodType(layers, vit)


def const_pos_embed(head):
    """The head's UV position encoding depends only on the shapes: constants per shape. Its first half
    of channels depends only on the column, the second only on the row, so it is kept as two strips,
    [1, C/2, 1, W] and [1, C/2, H, 1], added with plain broadcasting: a full [1, C, H, W] constant would
    put tens of MB into the file (and the stock code's expand() is a BROADCAST_TO, rejected by the GPU)."""
    stock = head._add_pos_embed
    cache = {}

    def add(self, x, W, H, ratio=0.1):
        key = (tuple(x.shape), W, H, ratio)
        if key not in cache:
            with torch.no_grad():
                pe = stock(torch.zeros(x.shape), W, H, ratio)[:1]
                c2 = pe.shape[1] // 2
                ex, ey = pe[:, :c2, :1, :].clone(), pe[:, c2:, :, :1].clone()
                assert torch.allclose(ex.expand(-1, -1, pe.shape[2], -1), pe[:, :c2]) and torch.allclose(ey.expand(-1, -1, -1, pe.shape[3]), pe[:, c2:])
                cache[key] = (c2, ex, ey)
        c2, ex, ey = cache[key]
        return torch.cat((x[:, :c2] + ex, x[:, c2:] + ey), dim=1)

    head._add_pos_embed = types.MethodType(add, head)


def rel(a, b):
    return ((a - b).abs() / b.abs().clamp(min=1e-6)).max().item()


def main():
    repo, h, w, out = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
    assert h % 14 == 0 and w % 14 == 0, "sizes must be multiples of 14"
    net = load(repo)
    x = torch.rand(1, 3, h, w) * 2 - 1
    with torch.no_grad():
        stock = Stock(net)(x)
        print(f"depth-only vs stock: {rel(Mono(net)(x), stock):.1e}")
    rewrite_backbone(net.backbone.pretrained, h, w)
    const_pos_embed(net.head)
    model = Mono(net).eval()
    with torch.no_grad():
        ref = model(x)
    print(f"rewritten vs stock: {rel(ref, stock):.1e}")

    import litert_torch
    with torch.no_grad():
        edge = litert_torch.convert(model, (x,))
    edge.export(out)
    print(f"tflite vs torch: {rel(torch.as_tensor(edge(x)), ref):.1e}")
    print("exported", out)


if __name__ == "__main__":
    main()

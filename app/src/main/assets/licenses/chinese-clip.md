---
license: mit
language:
  - zh
  - en
library_name: onnx
pipeline_tag: zero-shot-image-classification
tags:
  - chinese-clip
  - clip
  - onnx
  - image-search
base_model:
  - OFA-Sys/chinese-clip-vit-huge-patch14
  - OFA-Sys/chinese-clip-vit-large-patch14
  - OFA-Sys/chinese-clip-vit-base-patch16
---

# Chinese-CLIP（ONNX）

[OFA-Sys/Chinese-CLIP](https://github.com/OFA-Sys/Chinese-CLIP) 三个尺寸的图片编码器和文字编码器，导出成 ONNX，
用 onnxruntime 就能跑，不用装 PyTorch、transformers。给 [万象 Wanmory](https://github.com/i-dj/wanmory)
（家庭相册）的语义搜索用：「海边日落」「生日蛋糕」这样用中文搜照片。

| 目录 | 原模型 | 向量维度 | 大小 |
|---|---|---|---|
| `chinese-clip-vit-h-14/` | [OFA-Sys/chinese-clip-vit-huge-patch14](https://huggingface.co/OFA-Sys/chinese-clip-vit-huge-patch14) | 1024 | 3.6 GB |
| `chinese-clip-vit-l-14/` | [OFA-Sys/chinese-clip-vit-large-patch14](https://huggingface.co/OFA-Sys/chinese-clip-vit-large-patch14) | 768 | 1.5 GB |
| `chinese-clip-vit-b-16/` | [OFA-Sys/chinese-clip-vit-base-patch16](https://huggingface.co/OFA-Sys/chinese-clip-vit-base-patch16) | 512 | 718 MB |

每个目录里：

- `visual.onnx`（大的模型权重另存在 `visual.onnx.data`）：输入 `pixel_values` `[N, 3, 224, 224]`，输出 `embedding` `[N, 维度]`；
- `text.onnx`（+ `text.onnx.data`）：输入 `input_ids`、`attention_mask`、`token_type_ids` `[N, 52]`（int64，长度固定 52，不够的补 0），输出 `embedding`；
- `vocab.txt`：BERT 切词表（中文一个字一个词、转小写，前后加 `[CLS]` `[SEP]`）；
- `meta.json`：维度、预处理参数、每个文件的大小和 SHA-256。

输出的向量没有归一化，和 transformers 的 `get_image_features` / `get_text_features` 一样，用的时候除以长度再比余弦相似度。

## 预处理

和 `ChineseCLIPProcessor` 一样：图片转 RGB，**直接缩放**到 224×224（双三次插值，不保持比例、不裁剪），
除以 255，按 `meta.json` 里的 `mean`、`std` 归一化。

## 和原模型的一致性

用 [导出脚本](https://github.com/i-dj/wanmory/blob/main/ml/scripts/export_clip_onnx.py)（PyTorch 2.15、transformers 5.22，
opset 17，全精度）导出，导出后自动和 PyTorch 比较：三个尺寸的图片、文字向量余弦相似度都是 1.000000。
另外随机取 10 张照片，CPU 上的 ONNX 结果和 Apple 芯片 GPU（半精度）上的 PyTorch 结果相似度也是 1.0，
用原模型算好的向量可以直接和这里算的比。

## 许可

和原模型一样是 MIT 许可（Copyright OFA-Sys），这里只是换了文件格式，没有改动权重。

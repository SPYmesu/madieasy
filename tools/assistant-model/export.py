"""Готовит модель помощника: safetensors с Hugging Face -> ONNX (int8), на входе токены, на выходе
нормированный вектор. Запуск описан в README.md."""
import pathlib
import shutil
import sys

import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from transformers import AutoModel

source, out = map(pathlib.Path, sys.argv[1:3])
out.mkdir(parents=True, exist_ok=True)


class Embedder(torch.nn.Module):
    """BERT со средним по токенам: так модель обучена (1_Pooling/config.json)."""

    def __init__(self):
        super().__init__()
        self.bert = AutoModel.from_pretrained(source, attn_implementation="eager").eval()

    def forward(self, input_ids, attention_mask):
        hidden = self.bert(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state
        mask = attention_mask.unsqueeze(-1).to(hidden.dtype)
        return torch.nn.functional.normalize((hidden * mask).sum(1) / mask.sum(1), dim=-1)


ids = torch.ones(2, 16, dtype=torch.long)
full = out / "model.onnx"
torch.onnx.export(
    Embedder(), (ids, torch.ones_like(ids)), str(full), opset_version=17, dynamo=False,
    input_names=["input_ids", "attention_mask"], output_names=["embedding"],
    dynamic_axes={"input_ids": {0: "b", 1: "s"}, "attention_mask": {0: "b", 1: "s"}, "embedding": {0: "b"}},
)
quantize_dynamic(str(full), str(out / "model.int8.onnx"), weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gather"])
full.unlink()
shutil.copy(source / "vocab.txt", out)

"""Image encoders for same-cat matching. Pick one with CAT_EMBEDDING_MODEL (dinov2 | dinov2ft | clip).

DINOv2 is the default: on labelled photos (eval/baseline.py) it separated individual cats far better than CLIP,
whose distances for same and different cats overlapped heavily. CLIP stays available as a fallback.

dinov2ft is DINOv2 with its last blocks and a 256-d projection head fine-tuned on PetFinder cats
(eval/reid/finetune.py). Its weights are not in git: put the checkpoint at models/dinov2-catreid-ft.pt or point
CAT_FINETUNED_WEIGHTS at it.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import torch
from PIL import Image


@dataclass(frozen=True)
class EncoderSpec:
    name: str
    model_id: str
    dim: int
    version_prefix: str
    # Bump when the pipeline changes so old vectors (queried by embedding_version) are never mixed with new ones.
    revision: int = 1


SPECS = {
    "dinov2": EncoderSpec("dinov2", "facebook/dinov2-base", 768, "dinov2-b"),
    # v2: the pooled vector is L2-normalised before the head, as in training (v1 skipped it).
    "dinov2ft": EncoderSpec("dinov2ft", "facebook/dinov2-base+catreid-ft", 256, "dinov2ft-b", revision=2),
    "clip": EncoderSpec("clip", "clip-ViT-B-32", 512, "clip-b32"),
}
FINETUNED_WEIGHTS = os.environ.get("CAT_FINETUNED_WEIGHTS") or str(
    Path(__file__).resolve().parent / "models" / "dinov2-catreid-ft.pt")

EMBEDDING_MODEL = os.environ.get("CAT_EMBEDDING_MODEL", "dinov2").strip().lower()
if EMBEDDING_MODEL not in SPECS:
    raise ValueError(f"CAT_EMBEDDING_MODEL must be one of {sorted(SPECS)}, got {EMBEDDING_MODEL!r}")
SPEC = SPECS[EMBEDDING_MODEL]


def square(img: Image.Image) -> Image.Image:
    """Pad to a square so the processor's center crop cannot cut off ear tips or tails."""
    side = max(img.size)
    out = Image.new("RGB", (side, side), (124, 116, 104))
    out.paste(img, ((side - img.width) // 2, (side - img.height) // 2))
    return out


class ClipEncoder:
    def __init__(self) -> None:
        from sentence_transformers import SentenceTransformer

        self._model = SentenceTransformer(SPECS["clip"].model_id)

    def encode(self, image: Image.Image) -> np.ndarray:
        return np.asarray(self._model.encode(image), dtype=np.float32).reshape(-1)


class Dinov2Encoder:
    def __init__(self) -> None:
        from transformers import AutoImageProcessor, AutoModel

        model_id = SPECS["dinov2"].model_id
        self._processor = AutoImageProcessor.from_pretrained(model_id)
        self._model = AutoModel.from_pretrained(model_id).eval()

    @torch.no_grad()
    def encode(self, image: Image.Image) -> np.ndarray:
        pixels = self._processor(images=square(image), return_tensors="pt")["pixel_values"]
        return self._model(pixel_values=pixels).pooler_output[0].float().numpy()  # CLS token


class Dinov2FinetunedEncoder:
    """DINOv2-base with the fine-tuned last blocks, final norm and projection head from eval/reid/finetune.py."""

    def __init__(self) -> None:
        from torch import nn
        from transformers import AutoImageProcessor, AutoModel

        ckpt = torch.load(FINETUNED_WEIGHTS, map_location="cpu", weights_only=False)
        self._processor = AutoImageProcessor.from_pretrained(ckpt["model_id"])
        self._model = AutoModel.from_pretrained(ckpt["model_id"]).eval()
        self._head = nn.Sequential(nn.Linear(self._model.config.hidden_size, ckpt["hidden"]), nn.GELU(),
                                   nn.Dropout(0.1), nn.Linear(ckpt["hidden"], ckpt["dim"])).eval()
        state = ckpt["trained_state"]
        backbone = {k.removeprefix("backbone."): v for k, v in state.items() if k.startswith("backbone.")}
        head = {k.removeprefix("head.net."): v for k, v in state.items() if k.startswith("head.net.")}
        missing = set(backbone) - set(self._model.state_dict())
        if missing or not head:
            raise RuntimeError(f"{FINETUNED_WEIGHTS} does not match {ckpt['model_id']}: {sorted(missing)[:3]}")
        self._model.load_state_dict(backbone, strict=False)
        self._head.load_state_dict(head)

    @torch.no_grad()
    def encode(self, image: Image.Image) -> np.ndarray:
        # Training read square crops saved at 288 px (eval/reid/crop.py); resize the same way before the processor.
        pixels = self._processor(images=square(image).resize((288, 288)), return_tensors="pt")["pixel_values"]
        # Training normalises DINOv2's pooled vector before the head (eval/reid/finetune.py, CatEncoder.cls);
        # the head is not scale-invariant, so skipping it gives vectors the 0.31 threshold was never set on.
        cls = torch.nn.functional.normalize(self._model(pixel_values=pixels).pooler_output, dim=1)
        z = self._head(cls)
        return torch.nn.functional.normalize(z, dim=1)[0].float().numpy()


def load() -> ClipEncoder | Dinov2Encoder | Dinov2FinetunedEncoder:
    if EMBEDDING_MODEL == "dinov2":
        return Dinov2Encoder()
    return Dinov2FinetunedEncoder() if EMBEDDING_MODEL == "dinov2ft" else ClipEncoder()

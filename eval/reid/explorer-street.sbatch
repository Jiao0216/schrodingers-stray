#!/bin/bash
# Fine-tune again with street / shelter cats added, and compare with the previous (PetFinder-only) model.
#
# Before submitting, in /projects/schrodingers_stray/stray (ssh explorer), download the two Kaggle datasets
# (needs a Kaggle API token in ~/.kaggle on the cluster):
#   ~/kaggle-venv/bin/kaggle datasets download -d timost1234/cat-individuals -p raw
#   ~/kaggle-venv/bin/kaggle datasets download -d tobiastrein/heellostreetcat-individuals -p raw
# and keep the previous model as eval/reid/data/finetuned-petfinder.pt. Then:
#   sbatch eval/reid/explorer-street.sbatch
#
# Data:
#   training   PetFinder crops (crops.tar) + Cat Individual Images (518 shelter cats, phone photos)
#              + half of the HelloStreetCat cats (street cats at a feeder camera)
#   evaluation the original eval/cats.csv crops, and the other half of the HelloStreetCat cats (never trained on)
# Licences: Cat Individual Images is CC BY 4.0 (credit Tzu-Yuan Lin); HelloStreetCat is CC BY-NC 4.0
# (non-commercial use only). Neither dataset is committed to the repository.
#SBATCH --job-name=cat-reid-street
#SBATCH --partition=gpu
#SBATCH --gres=gpu:h200:1
#SBATCH --cpus-per-task=8
#SBATCH --mem=48G
#SBATCH --time=08:00:00
#SBATCH --output=cat-reid-street-%j.log

set -euo pipefail
cd /projects/schrodingers_stray/stray
export HF_HOME=/projects/schrodingers_stray/hf
nvidia-smi --query-gpu=name,memory.total --format=csv

W=${TMPDIR:-/tmp}/cat-street-$SLURM_JOB_ID
mkdir -p "$W/raw/ci" "$W/raw/hsc"
rm -rf /tmp/catenv && tar xf catenv.tar -C /tmp
trap 'rm -rf "$W" /tmp/catenv' EXIT
PY=/tmp/catenv/bin/python
$PY -c "import torch, sys; ok = torch.cuda.is_available(); print('cuda', ok); sys.exit(0 if ok else 'no GPU visible to PyTorch')"

tar xf crops.tar -C "$W"                                    # crops/train (PetFinder), crops/eval
unzip -q raw/cat-individuals.zip -d "$W/raw/ci"
unzip -q raw/heellostreetcat-individuals.zip -d "$W/raw/hsc"

$PY eval/reid/prepare.py catindividuals --root "$W/raw/ci" --max-photos 16 --out "$W/lists/ci.csv"
$PY eval/reid/prepare.py hellostreetcat --root "$W/raw/hsc" --max-photos 16 --out "$W/lists/hsc_train.csv" \
  --holdout-frac 0.5 --holdout-out "$W/lists/street_eval.csv"

# Detector on the GPU; keep the crops (small JPEGs) for later runs.
for name in ci hsc_train street_eval; do
  $PY eval/reid/crop.py "$W/lists/$name.csv" "$W/crops2/$name"
done
tar cf crops2.tar -C "$W" crops2

# One training list with absolute paths (cat ids are prefixed per source, so they never collide).
$PY - "$W" <<'EOF'
import csv, sys
from pathlib import Path
w = Path(sys.argv[1])
rows = []
for d in (w / "crops/train", w / "crops2/ci", w / "crops2/hsc_train"):
    with (d / "crops.csv").open(newline="") as f:
        rows += [(str((d / r["image"]).resolve()), r["cat_id"]) for r in csv.DictReader(f)]
with (w / "train_all.csv").open("w", newline="") as f:
    csv.writer(f).writerows([("image", "cat_id"), *rows])
print(f"training list: {len(rows)} photos, {len({c for _, c in rows})} cats")
EOF

$PY eval/reid/finetune.py "$W/train_all.csv" "$W/crops2/street_eval/crops.csv" \
  --extra-eval "$W/crops/eval/crops.csv" \
  --compare eval/reid/data/finetuned-petfinder.pt \
  --out eval/reid/data/finetuned-street.pt \
  --unfreeze 4 --epochs 20 --workers 8

#!/bin/bash
# Second street-cat run: same data and test sets as explorer-street.sbatch, with three fixes for what went wrong:
#   1. the match threshold is picked on 10 held-out street cats (not on adoption-style validation photos), and
#      those cats also share in picking the best epoch;
#   2. every batch holds 4 street cats (before, ~30 street cats among ~4,400 others came up about once an epoch);
#   3. street photos where no cat was detected (whole feeder-camera frames) are left out of training and of the
#      threshold set.
# The 34 test street cats are exactly the ones of the first run (prepare.py's split is seeded), so the numbers
# compare directly; they are also scored on the subset of photos with a detected cat.
#
# Needs, in /projects/schrodingers_stray/stray: crops.tar, crops2.tar and raw/heellostreetcat-individuals.zip from
# the first run, and eval/reid/data/finetuned-street.pt (the first run's model, scored alongside). Then:
#   sbatch eval/reid/explorer-street-v2.sbatch
# explorer-street-sweep.sbatch sources this file with TAG / EXTRA / COMPARE set to try other settings.
#SBATCH --job-name=cat-reid-street2
#SBATCH --partition=gpu
#SBATCH --gres=gpu:h200:1
#SBATCH --cpus-per-task=8
#SBATCH --mem=48G
#SBATCH --time=08:00:00
#SBATCH --output=cat-reid-street2-%j.log

set -euo pipefail
cd /projects/schrodingers_stray/stray
export HF_HOME=/projects/schrodingers_stray/hf
export HF_HUB_OFFLINE=1                                     # models are cached; avoids Hugging Face rate limits
TAG=${TAG:-v2}                                              # output: eval/reid/data/finetuned-street-$TAG.pt
EXTRA=${EXTRA:-}                                            # extra finetune.py options (later ones win)
COMPARE=${COMPARE:-eval/reid/data/finetuned-street.pt}
echo "run $TAG: extra options '${EXTRA}', compared with $COMPARE"
nvidia-smi --query-gpu=name,memory.total --format=csv

W=${TMPDIR:-/tmp}/cat-street2-$SLURM_JOB_ID-$TAG
mkdir -p "$W/raw/hsc" "$W/lists"
ENV=/tmp/catenv-$SLURM_JOB_ID-$TAG                         # per run, in case two runs share a node
rm -rf "$ENV" && mkdir -p "$ENV" && tar xf catenv.tar -C "$ENV" --strip-components=1
trap 'rm -rf "$W" "$ENV"' EXIT
PY=$ENV/bin/python
$PY -c "import torch, sys; ok = torch.cuda.is_available(); print('cuda', ok); sys.exit(0 if ok else 'no GPU visible to PyTorch')"

tar xf crops.tar -C "$W"                                    # crops/train (PetFinder), crops/eval (my 9 cats)
tar xf crops2.tar -C "$W"                                   # crops2/ci (shelter cats) from the first run
unzip -q raw/heellostreetcat-individuals.zip -d "$W/raw/hsc"

# Same street split as the first run, then 10 of the 33 training street cats become the threshold set.
$PY eval/reid/prepare.py hellostreetcat --root "$W/raw/hsc" --max-photos 16 --out "$W/lists/hsc_all_train.csv" \
  --holdout-frac 0.5 --holdout-out "$W/lists/street_eval.csv"
$PY - "$W/lists" <<'EOF'
import csv, random, sys
from pathlib import Path
d = Path(sys.argv[1])
with (d / "hsc_all_train.csv").open(newline="") as f:
    rows = [r for r in csv.DictReader(f) if not r["image"].startswith("#")]
cats = sorted({r["cat_id"] for r in rows})
random.Random(2).shuffle(cats)
thr = set(cats[:10])
for name, keep in (("hsc_train", lambda c: c not in thr), ("street_thr", lambda c: c in thr)):
    with (d / f"{name}.csv").open("w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["image", "cat_id"])
        w.writerows((r["image"], r["cat_id"]) for r in rows if keep(r["cat_id"]))
print(f"street cats: {len(cats) - len(thr)} training, {len(thr)} threshold set")
EOF

# Re-crop the street photos so crops.csv records whether a cat was detected (same detector and threshold as the app).
for name in hsc_train street_thr street_eval; do
  $PY eval/reid/crop.py "$W/lists/$name.csv" "$W/crops3/$name"
done
$PY - "$W" <<'EOF'
import csv, sys
from pathlib import Path
w = Path(sys.argv[1])
rows = []
for d in (w / "crops/train", w / "crops2/ci", w / "crops3/hsc_train"):
    with (d / "crops.csv").open(newline="") as f:
        rows += [(str((d / r["image"]).resolve()), r["cat_id"], r.get("detected", "")) for r in csv.DictReader(f)]
with (w / "train_all.csv").open("w", newline="") as f:
    csv.writer(f).writerows([("image", "cat_id", "detected"), *rows])
print(f"training list: {len(rows)} photos, {len({c for _, c, _ in rows})} cats")
src = w / "crops3/street_eval/crops.csv"
with src.open(newline="") as f:
    ev = list(csv.DictReader(f))
det = [r for r in ev if r["detected"] != "0"]
with (w / "crops3/street_eval/detected.csv").open("w", newline="") as f:
    csv.writer(f).writerows([("image", "cat_id"), *((r["image"], r["cat_id"]) for r in det)])
print(f"street test: {len(ev)} photos, {len(det)} with a detected cat")
EOF

$PY eval/reid/finetune.py "$W/train_all.csv" "$W/crops3/street_eval/crops.csv" \
  --extra-eval "$W/crops3/street_eval/detected.csv" \
  --extra-eval "$W/crops/eval/crops.csv" \
  --threshold-val "$W/crops3/street_thr/crops.csv" \
  --oversample hsc:4 --drop-undetected \
  --compare "$COMPARE" \
  --out "eval/reid/data/finetuned-street-$TAG.pt" \
  --unfreeze 4 --epochs 20 --workers 8 $EXTRA

#!/usr/bin/env python3
"""Build a training list (``image,cat_id``) of individual cats for the projection head.

Two sources, both written as absolute image paths so the list can live anywhere:

    # PetFinder.my Adoption Prediction (Kaggle): train.csv + train_images/, cats only (Type == 2)
    python eval/reid/prepare.py petfinder --root ~/Downloads/petfinder-adoption-prediction

    # Your own folders: one sub-folder per cat (e.g. frames from a video), named after the cat
    python eval/reid/prepare.py folders --root ~/cat_frames

    # Kaggle "Cat Individual Images" (518 shelter cats, phone photos): one folder per cat
    python eval/reid/prepare.py catindividuals --root cat_individuals_dataset --max-photos 16

    # Kaggle "HelloStreetCat Individuals" (street cats at a feeder camera): <cat>/front, <cat>/top. Hold half the
    # cats out as a street-cat evaluation set (never trained on):
    python eval/reid/prepare.py hellostreetcat --root hellostreetcat --max-photos 16 \
        --holdout-frac 0.5 --holdout-out eval/reid/data/street_eval.csv

Cats with fewer than ``--min-photos`` photos are skipped (a single photo cannot teach "same cat"). cat_ids are
prefixed with the source (``pf:``, ``dir:``, ``ci:``, ``hsc:``) so they can never collide with the evaluation set's ids.
Never put the evaluation cats (eval/cats.csv) in here: train_head.py also drops near-identical photos.
"""

from __future__ import annotations

import argparse
import csv
import random
from collections import defaultdict
from pathlib import Path

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp"}
DEFAULT_OUT = Path(__file__).resolve().parent / "data" / "train_cats.csv"


def from_petfinder(root: Path) -> dict[str, list[Path]]:
    cats = set()
    table = root / "train.csv" if (root / "train.csv").exists() else root / "train" / "train.csv"  # zip has train/
    with table.open(newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            # Cats only, and single-pet listings: a listing with Quantity > 1 shows several different cats.
            if row.get("Type", "").strip() == "2" and row.get("Quantity", "1").strip() == "1":
                cats.add(row["PetID"].strip())
    groups: dict[str, list[Path]] = defaultdict(list)
    for img in sorted((root / "train_images").glob("*.jpg")):
        pet_id = img.stem.rsplit("-", 1)[0]  # train_images/<PetID>-<n>.jpg
        if pet_id in cats:
            groups[f"pf:{pet_id}"].append(img.resolve())
    return groups


def from_folders(root: Path, prefix: str = "dir", recursive: bool = False) -> dict[str, list[Path]]:
    """One sub-folder per cat; with ``recursive``, photos in its sub-folders (e.g. front/, top/) count too."""
    groups: dict[str, list[Path]] = {}
    for d in sorted(p for p in root.iterdir() if p.is_dir()):
        files = d.rglob("*") if recursive else d.iterdir()
        imgs = sorted(p.resolve() for p in files if p.is_file() and p.suffix.lower() in IMAGE_EXTS)
        if imgs:
            groups[f"{prefix}:{d.name}"] = imgs
    return groups


def find_root(root: Path) -> Path:
    """Kaggle zips often wrap everything in one folder: descend while there is a single sub-folder and no photos."""
    while True:
        dirs = [p for p in root.iterdir() if p.is_dir()]
        photos = [p for p in root.iterdir() if p.suffix.lower() in IMAGE_EXTS]
        if len(dirs) != 1 or photos:
            return root
        root = dirs[0]


def write_list(path: Path, ids: list[str], photos: dict[str, list[Path]]) -> int:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["image", "cat_id"])
        for cid in ids:
            for img in photos[cid]:
                w.writerow([str(img), cid])
    return sum(len(photos[c]) for c in ids)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("source", choices=["petfinder", "folders", "catindividuals", "hellostreetcat"])
    ap.add_argument("--root", required=True, type=Path)
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--min-photos", type=int, default=2)
    ap.add_argument("--max-photos", type=int, default=6,
                    help="cap per cat so a few cats don't dominate (a random sample, so video frames are spread out)")
    ap.add_argument("--max-cats", type=int, default=0, help="0 = all; e.g. 500 for a quick first run")
    ap.add_argument("--holdout-frac", type=float, default=0.0,
                    help="share of cats written to --holdout-out instead of --out (an evaluation set of unseen cats)")
    ap.add_argument("--holdout-out", type=Path)
    args = ap.parse_args()
    if args.holdout_frac and not args.holdout_out:
        ap.error("--holdout-frac needs --holdout-out")

    root = args.root.expanduser()
    if args.source == "petfinder":
        groups = from_petfinder(root)
    elif args.source == "catindividuals":
        groups = from_folders(find_root(root), "ci")
    elif args.source == "hellostreetcat":
        groups = from_folders(find_root(root), "hsc", recursive=True)
    else:
        groups = from_folders(root)
    rng = random.Random(0)
    kept = {}
    for cid, imgs in groups.items():
        if len(imgs) >= args.min_photos:
            kept[cid] = sorted(rng.sample(imgs, args.max_photos)) if len(imgs) > args.max_photos else imgs
    ids = sorted(kept)
    if args.max_cats:
        random.Random(0).shuffle(ids)
        ids = sorted(ids[: args.max_cats])
    held: list[str] = []
    if args.holdout_frac:
        shuffled = ids[:]
        random.Random(1).shuffle(shuffled)
        held = sorted(shuffled[: round(len(ids) * args.holdout_frac)])
        ids = [c for c in ids if c not in set(held)]

    n_photos = write_list(args.out, ids, kept)
    print(f"{len(ids)} cats, {n_photos} photos ({len(groups) - len(kept)} cats with < {args.min_photos} photos skipped)")
    print(f"wrote {args.out}")
    if held:
        n_held = write_list(args.holdout_out, held, kept)
        print(f"held out {len(held)} cats, {n_held} photos -> {args.holdout_out}")


if __name__ == "__main__":
    main()

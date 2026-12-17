#!/bin/bash
# Parameter sweep around the v2 street run: does any setting move the street-cat numbers? Four runs in parallel,
# each the full explorer-street-v2.sbatch pipeline with one setting changed, each compared with the v2 model
# (thresholds re-picked on the same 10 street threshold cats, so every row compares fairly).
#   0  unfreeze 2   train fewer DINOv2 blocks (plain DINOv2 had the best rank-1)
#   1  unfreeze 6   train more blocks
#   2  lr 5e-4      half the learning rate
#   3  hsc:8        8 street cats per batch instead of 4
#   sbatch eval/reid/explorer-street-sweep.sbatch
#SBATCH --job-name=cat-reid-sweep
#SBATCH --partition=gpu
#SBATCH --gres=gpu:h200:1
#SBATCH --cpus-per-task=8
#SBATCH --mem=48G
#SBATCH --time=08:00:00
#SBATCH --array=0-3
#SBATCH --output=cat-reid-sweep-%A_%a.log

case "${SLURM_ARRAY_TASK_ID:?run as an array job}" in
  0) TAG=sweep-unfreeze2; EXTRA="--unfreeze 2" ;;
  1) TAG=sweep-unfreeze6; EXTRA="--unfreeze 6" ;;
  2) TAG=sweep-lr5e-4;    EXTRA="--lr 5e-4" ;;
  3) TAG=sweep-hsc8;      EXTRA="--oversample hsc:8" ;;
esac
COMPARE=eval/reid/data/finetuned-street-v2.pt
SLURM_JOB_ID=${SLURM_ARRAY_JOB_ID}_${SLURM_ARRAY_TASK_ID}
source /projects/schrodingers_stray/stray/eval/reid/explorer-street-v2.sbatch

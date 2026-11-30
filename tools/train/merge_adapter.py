"""학습한 LoRA 어댑터를 bf16 원본에 합쳐 Hugging Face 형식으로 저장한다(이슈 #223).

합친 폴더는 deploy/models/convert.sh(SOURCE_DIR)로 4비트 GGUF로 바꾼다. 합치는 방법은 모델 설정(recipe.env의 TRAIN_MERGE)이다.
- gpu: 모델 전체를 GPU(24GB)에 올려 PEFT로 합친다. 학습 서버 RAM 16GB로는 bf16 7B(약 15GB)를 올리기 빠듯하다.
- stream: 모델을 올리지 않고 safetensors 텐서를 하나씩 읽어 합쳐 조각으로 쓴다. 원본이 GPU와 RAM보다 큰 모델(bf16 12B, 약 24GB)에 쓴다.
가중치 밖의 파일(설정, 토크나이저, LICENSE)은 원본 파일을 그대로 둔다. 학습은 이것들을 바꾸지 않고, Transformers 5로 다시
저장하면 형식이 바뀌어 변환 도구(llama.cpp 이미지의 Transformers 4.57)가 토크나이저를 읽지 못하거나 RoPE 값(rope_theta)을 놓친다.

사용 예(학습 서버, 저장소의 tools/train에서):
  python merge_adapter.py --model ~/models/ax40light --adapter ~/runs/r1/adapter --out ~/merged/ax40light-r1
  python merge_adapter.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it --adapter <adapter> --out <폴더>
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
from pathlib import Path

from model_recipe import DEFAULT_RECIPE_DIR, load_recipe

# 원본에서 그대로 가져올 파일. 합친 폴더가 원본과 가중치만 달라야 운영 모델과 같은 길로 변환된다(LICENSE에 Qwen 2.5 고지)
ORIGINAL_FILES = ("config.json", "generation_config.json", "tokenizer.json", "tokenizer_config.json", "vocab.json",
                  "merges.txt", "special_tokens_map.json", "chat_template.jinja", "processor_config.json", "LICENSE",
                  "NOTICE")
# 조각 하나의 크기. 이만큼 쌓이면 파일로 쓰고 메모리를 비운다
MAX_SHARD_BYTES = 4 * 1000 ** 3
ADAPTER_KEY = re.compile(r"base_model\.model\.(?P<module>.+)\.lora_(?P<side>[AB])\.weight")
# 이 값이 기본과 다르면 「원본 + 배율 × B × A」 하나로 합쳐지지 않는다
PLAIN_LORA = {"bias": "none", "use_dora": False, "fan_in_fan_out": False, "modules_to_save": None, "rank_pattern": {},
              "alpha_pattern": {}, "lora_bias": False, "layer_replication": None, "trainable_token_indices": None}


def weight_names(folder: Path) -> set[str]:
    """safetensors 가중치 이름들. 여러 파일이면 색인에서, 한 파일이면 파일 머리에서 읽는다."""
    index = folder / "model.safetensors.index.json"
    if index.exists():
        return set(json.loads(index.read_text(encoding="utf-8"))["weight_map"])
    from safetensors import safe_open
    with safe_open(str(folder / "model.safetensors"), framework="pt") as weights:
        return set(weights.keys())


def restore_original_files(model_dir: Path, out: Path) -> None:
    """합친 폴더의 가중치 밖 파일을 원본 파일로 바꾼다. 가중치 이름이 원본과 다르면 원본 설정을 쓸 수 없어 멈춘다."""
    if weight_names(model_dir) != weight_names(out):
        raise SystemExit("합친 가중치 이름이 원본과 다르다 — 원본 설정 파일을 그대로 쓸 수 없다")
    for name in ORIGINAL_FILES:
        if (model_dir / name).exists():
            shutil.copy(model_dir / name, out / name)
    # Transformers 5가 따로 쓰는 채팅 틀 파일. 원본에 이 파일이 없으면 같은 틀이 tokenizer_config.json 안에 있다
    if not (model_dir / "chat_template.jinja").exists():
        (out / "chat_template.jinja").unlink(missing_ok=True)


def lora_scale(config: dict) -> float:
    """어댑터 설정(adapter_config.json)의 배율. 단순한 LoRA가 아니면 멈춘다."""
    if config.get("peft_type") != "LORA":
        raise SystemExit(f"LoRA 어댑터가 아니다: {config.get('peft_type')}")
    odd = {key: config[key] for key, plain in PLAIN_LORA.items() if config.get(key) not in (plain, None, False, {}, [])}
    if odd:
        raise SystemExit(f"텐서마다 합치기는 단순한 LoRA만 한다: {odd}")
    rank = config["r"] ** 0.5 if config.get("use_rslora") else config["r"]
    return config["lora_alpha"] / rank


def adapter_targets(adapter_keys, weights: set[str]) -> dict[str, dict[str, str]]:
    """원본 가중치 이름마다 어댑터의 A, B 텐서 이름. 짝이 안 맞거나 원본에 없는 가중치를 가리키면 멈춘다."""
    targets: dict[str, dict[str, str]] = {}
    for key in adapter_keys:
        match = ADAPTER_KEY.fullmatch(key)
        if not match:
            raise SystemExit(f"알 수 없는 어댑터 텐서: {key}")
        targets.setdefault(f"{match['module']}.weight", {})[match["side"]] = key
    broken = sorted(name for name, sides in targets.items() if set(sides) != {"A", "B"} or name not in weights)
    if broken or not targets:
        raise SystemExit(f"어댑터가 원본과 맞지 않는다(짝이 없거나 원본에 없는 가중치): {broken[:3]}")
    return targets


def merge_stream(model_dir: Path, adapter_dir: Path, out: Path, max_shard_bytes: int = MAX_SHARD_BYTES) -> int:
    """원본 텐서를 하나씩 읽어 「원본 + 배율 × B × A」를 원본과 같은 자료형으로 쓴다. 합친 텐서 수를 돌려준다."""
    import torch
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file

    scale = lora_scale(json.loads((adapter_dir / "adapter_config.json").read_text(encoding="utf-8")))
    adapter = load_file(str(adapter_dir / "adapter_model.safetensors"))
    index = model_dir / "model.safetensors.index.json"
    files = (sorted(set(json.loads(index.read_text(encoding="utf-8"))["weight_map"].values())) if index.exists()
             else ["model.safetensors"])
    targets = adapter_targets(adapter, weight_names(model_dir))
    out.mkdir(parents=True, exist_ok=True)
    weight_map: dict[str, str] = {}
    shard: dict[str, torch.Tensor] = {}
    shard_bytes = total_bytes = 0

    def write_shard() -> None:
        nonlocal shard, shard_bytes
        name = f"model-{len(set(weight_map.values())) + 1:05d}.safetensors"
        save_file(shard, str(out / name), metadata={"format": "pt"})
        weight_map.update(dict.fromkeys(shard, name))
        shard, shard_bytes = {}, 0

    for file in files:
        with safe_open(str(model_dir / file), framework="pt") as weights:
            for name in weights.keys():
                tensor = weights.get_tensor(name)
                if name in targets:
                    side = targets[name]
                    delta = adapter[side["B"]].float() @ adapter[side["A"]].float() * scale
                    if delta.shape != tensor.shape:
                        raise SystemExit(f"{name}의 모양이 어댑터와 다르다: {tuple(tensor.shape)} {tuple(delta.shape)}")
                    tensor = (tensor.float() + delta).to(tensor.dtype)
                size = tensor.numel() * tensor.element_size()
                if shard and shard_bytes + size > max_shard_bytes:
                    write_shard()
                shard[name] = tensor.contiguous()
                shard_bytes += size
                total_bytes += size
    write_shard()
    (out / "model.safetensors.index.json").write_text(
        json.dumps({"metadata": {"total_size": total_bytes}, "weight_map": weight_map}, indent=2), encoding="utf-8")
    return len(targets)


def merge_gpu(model_dir: str, adapter_dir: str, out: Path) -> None:
    """모델 전체를 GPU에 올려 PEFT로 합친다."""
    import torch
    from peft import PeftModel
    from transformers import AutoModelForCausalLM

    base = AutoModelForCausalLM.from_pretrained(model_dir, dtype=torch.bfloat16, device_map="cuda")
    merged = PeftModel.from_pretrained(base, adapter_dir).merge_and_unload()
    merged.save_pretrained(out, safe_serialization=True, max_shard_size="4GB")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", required=True, help="원본 모델 폴더(학습에 쓴 것과 같은 판)")
    parser.add_argument("--recipe", default=str(DEFAULT_RECIPE_DIR), help="모델 설정 폴더(deploy/models/<모델>)")
    parser.add_argument("--adapter", required=True, help="train_qlora.py가 남긴 adapter 폴더")
    parser.add_argument("--out", required=True, help="합친 모델을 둘 폴더(비어 있어야 한다)")
    args = parser.parse_args()

    recipe = load_recipe(args.recipe)
    out = Path(args.out).expanduser()
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f"{out}가 비어 있지 않다 — 다른 폴더를 주거나 비운다")
    if recipe.merge == "stream":
        count = merge_stream(Path(args.model).expanduser(), Path(args.adapter).expanduser(), out)
        if recipe.lora_modules is not None and count != recipe.lora_modules:
            raise SystemExit(f"합친 층이 {count}개다(설정은 {recipe.lora_modules}개)")
    else:
        merge_gpu(args.model, args.adapter, out)
    restore_original_files(Path(args.model).expanduser(), out)
    print(f"합침: {out}")


if __name__ == "__main__":
    main()

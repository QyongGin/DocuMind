"""QLoRA 학습(ADR-0033, 이슈 #223). 학습 서버(AWS g5.xlarge, A10G 24GB)에서 돌린다.

학습 예시를 대화형 프롬프트·답 형식으로 바꿔 답 부분만 학습한다. 원본은 4비트(NF4)로 올리고 LoRA 어댑터만 학습하며,
반복(epoch)마다 검증 몫 손실을 재 가장 낮은 반복의 어댑터를 남긴다. 결과 폴더에 어댑터, 학습 기록, 실행 기록
(run_manifest.json: 설정, 데이터 SHA256, 토크나이저 클래스와 tokenizer.json SHA256, 라이브러리 판, 걸린 시간,
최대 GPU 메모리)을 둔다. 토크나이저는 원본의 공식 tokenizer.json 규칙 그대로 부른다(official_tokenizer.py, 이슈 #280).
모델마다 다른 값(끝 토큰, LoRA 대상 층, 학습 틀)은 --recipe 폴더의 recipe.env에서 읽는다. 주지 않으면 A.X 4.0 Light다.

사용 예(학습 서버, 저장소의 tools/train에서):
  python train_qlora.py --model ~/models/ax40light --data ~/data/round-ga.jsonl --out ~/runs/r1
  한 바퀴 시험: --limit 20 --max-steps 10
  검증 몫을 따로 만든 파일로: --valid-data ~/data/valid.jsonl
  학습한 어댑터에서 이어 학습: --adapter ~/runs/r1/adapter --out ~/runs/r2
    어댑터 가중치에서 시작하고 옵티마이저와 학습률 일정은 새로 시작한다. 어댑터 설정(r, alpha, 대상 층, 기반 모델)이
    지금 인자와 다르거나 시작 어댑터가 결과 폴더 안에 있으면 학습 전에 멈춘다.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import subprocess
import sys
import time
from pathlib import Path

from data import load_examples, split_examples, to_prompt_completion
from model_recipe import ATTENTION_MODES, DEFAULT_RECIPE_DIR, load_recipe
from official_tokenizer import input_ids_of, load_tokenizer
from sliding_attention import BLOCK_SLIDING, use_block_sliding


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", required=True, help="원본 모델 폴더(Hugging Face 형식)")
    parser.add_argument("--recipe", default=str(DEFAULT_RECIPE_DIR), help="모델 설정 폴더(deploy/models/<모델>)")
    parser.add_argument("--data", required=True, help="학습 파일(JSONL, export-round 결과)")
    parser.add_argument("--out", required=True, help="결과 폴더")
    parser.add_argument("--valid-size", type=int, default=20)
    parser.add_argument("--valid-data", help="따로 만든 검증 파일(JSONL). 주면 --data 전체가 학습 몫, 이 파일이 검증 몫이다"
                                             "(--valid-size는 쓰지 않는다)")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--max-length", type=int, default=8192, help="이보다 긴 예시가 있으면 자르지 않고 멈춘다")
    parser.add_argument("--epochs", type=float, default=3.0)
    parser.add_argument("--learning-rate", type=float, default=1e-4)
    parser.add_argument("--warmup-ratio", type=float, default=0.05, help="준비 걸음 몫(전체 걸음에 곱해 반올림, 적어도 1걸음)")
    parser.add_argument("--grad-accum", type=int, default=8)
    parser.add_argument("--lora-r", type=int, default=16)
    parser.add_argument("--lora-alpha", type=int, default=32)
    parser.add_argument("--adapter", help="이어 학습할 어댑터 폴더(이 도구 결과의 adapter나 checkpoints/checkpoint-<걸음>). "
                                          "주지 않으면 새 LoRA를 만든다")
    parser.add_argument("--attention", choices=ATTENTION_MODES, help="주의 계산. 주지 않으면 모델 설정(TRAIN_ATTENTION)을 따른다")
    parser.add_argument("--limit", type=int, default=0, help="학습 몫을 앞에서 이만큼만 쓴다(한 바퀴 시험)")
    parser.add_argument("--max-steps", type=int, default=-1, help="한 바퀴 시험: 이 걸음만 학습하고 반복별 검증은 하지 않는다")
    return parser.parse_args(argv)


def sha256_of(path: str) -> str:
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def adapter_weights_sha256(adapter: Path) -> str:
    """시작 어댑터 가중치 파일의 SHA256. 이어 학습한 결과가 어느 어댑터에서 왔는지 실행 기록에 남긴다(train_dpo.py도 쓴다)."""
    return sha256_of(str(adapter / "adapter_model.safetensors"))


def lora_settings(args: argparse.Namespace, recipe) -> dict:
    """새 LoRA를 만들 때 LoraConfig에 넘기는 값. 이어 학습하면 시작 어댑터 설정이 이 값과 같아야 한다."""
    return {"r": args.lora_r, "lora_alpha": args.lora_alpha, "lora_dropout": 0.05, "target_modules": recipe.lora_targets,
            "task_type": "CAUSAL_LM"}


def adapter_config_differences(config: dict, args: argparse.Namespace, recipe) -> list[str]:
    """시작 어댑터 설정(adapter_config.json)이 지금 인자와 다른 칸. 비어 있으면 이어 학습할 수 있다."""
    expected = lora_settings(args, recipe)
    differences = []
    if config.get("peft_type") != "LORA":
        differences.append(f"peft_type: 어댑터 {config.get('peft_type')} / 지금 LORA")
    for key, option in (("r", "--lora-r"), ("lora_alpha", "--lora-alpha")):
        if config.get(key) != expected[key]:
            differences.append(f"{key}: 어댑터 {config.get(key)} / 지금 {expected[key]}({option})")
    targets = config.get("target_modules")
    # all-linear는 PEFT가 층 이름 목록으로 바꿔 저장한다. 그때는 목록이면 맞는 것으로 보고 붙은 층 수 확인에 맡긴다
    all_linear_saved = expected["target_modules"] == "all-linear" and isinstance(targets, list)
    if targets != expected["target_modules"] and not all_linear_saved:
        differences.append(f"target_modules: 어댑터 {targets} / 지금 {expected['target_modules']}(--recipe)")
    base = config.get("base_model_name_or_path")
    if not base or not inside(Path(base), Path(args.model), exact=True):
        differences.append(f"base_model_name_or_path: 어댑터 {base} / 지금 {args.model}(--model)")
    return differences


def inside(path: Path, folder: Path, exact: bool = False) -> bool:
    """path가 folder이거나(exact면 그것만) folder 안에 있는가. ~와 상대 경로, 심볼릭 링크를 풀어 견준다."""
    path, folder = path.expanduser().resolve(), folder.expanduser().resolve()
    return path == folder or (not exact and folder in path.parents)


def check_start_adapter(args: argparse.Namespace, recipe, out: Path) -> dict:
    """이어 학습할 어댑터를 학습 전에 확인하고 실행 기록에 남길 칸을 돌려준다. 결과 폴더에는 체크포인트, 어댑터, 기록을 쓰고
    오래된 체크포인트를 지우므로 시작 어댑터가 그 안에 있으면 멈춘다. 설정이 다르면 다른 칸을 모두 찍고 멈춘다."""
    adapter = Path(args.adapter).expanduser()
    if inside(adapter, out):
        raise SystemExit(f"시작 어댑터({adapter})가 결과 폴더({out}) 안에 있다 — 덮어쓰거나 지우지 않게 다른 --out을 준다")
    for name in ("adapter_config.json", "adapter_model.safetensors"):
        if not (adapter / name).is_file():
            raise SystemExit(f"시작 어댑터 폴더에 {name}이 없다: {adapter}")
    config = json.loads((adapter / "adapter_config.json").read_text(encoding="utf-8"))
    differences = adapter_config_differences(config, args, recipe)
    if differences:
        raise SystemExit("시작 어댑터 설정이 지금 인자와 달라 이어 학습하지 않는다:\n  " + "\n  ".join(differences))
    return {"path": str(adapter.resolve()), "sha256": adapter_weights_sha256(adapter),
            "config": {key: config.get(key) for key in ("r", "lora_alpha", "lora_dropout", "target_modules",
                                                        "base_model_name_or_path")}}


def sft_settings(args: argparse.Namespace, out: Path, eos_token: str, train_count: int,
                 model_init_kwargs: dict | None) -> dict:
    """SFTConfig에 넘기는 값. 한 바퀴 시험(--max-steps)이면 반복별 검증과 저장을 하지 않는다."""
    smoke = args.max_steps > 0
    steps_per_epoch = math.ceil(train_count / args.grad_accum)
    total_steps = args.max_steps if smoke else math.ceil(steps_per_epoch * args.epochs)
    return dict(
        output_dir=str(out / "checkpoints"),
        max_length=args.max_length,
        eos_token=eos_token,
        num_train_epochs=args.epochs,
        max_steps=args.max_steps,
        learning_rate=args.learning_rate,
        lr_scheduler_type="cosine",
        warmup_steps=max(1, round(total_steps * args.warmup_ratio)),
        per_device_train_batch_size=1,
        per_device_eval_batch_size=1,
        gradient_accumulation_steps=args.grad_accum,
        gradient_checkpointing=True,
        bf16=True,
        logging_steps=1 if smoke else 5,
        eval_strategy="no" if smoke else "epoch",
        save_strategy="no" if smoke else "epoch",
        load_best_model_at_end=not smoke,
        metric_for_best_model="eval_loss",
        greater_is_better=False,
        save_total_limit=None if smoke else math.ceil(args.epochs),
        seed=args.seed,
        report_to="none",
        model_init_kwargs=model_init_kwargs,
    )


def load_start_model(model: str, adapter: str, model_init_kwargs: dict, quantization, trust_remote_code: bool, seed: int):
    """원본을 TRL이 경로를 받을 때와 같은 함수와 값으로 올리고(구조 클래스, 4비트, bf16, 장치 배치가 같다) 시작 어댑터를
    학습할 수 있게 붙인다. LoRA 설정은 어댑터의 것을 쓴다(check_start_adapter에서 지금 인자와 같음을 봤다)."""
    from peft import PeftModel
    from transformers import set_seed
    from trl.trainer.utils import create_model_from_path
    set_seed(seed)
    base = create_model_from_path(model, **model_init_kwargs, quantization_config=quantization,
                                  trust_remote_code=trust_remote_code)
    return PeftModel.from_pretrained(base, adapter, is_trainable=True)


def trainer_model(args: argparse.Namespace, quantization, lora, start_model) -> dict:
    """SFTTrainer에 넘기는 모델 자리. 새로 학습하면 원본 경로, 4비트 설정, 새 LoRA 설정을 넘겨 TRL이 만들게 하고,
    이어 학습하면 시작 어댑터를 붙인 모델(start_model())을 넘긴다. 그때 4비트와 LoRA 설정은 이미 모델에 있다."""
    if args.adapter:
        return {"model": start_model(), "quantization_config": None, "peft_config": None}
    return {"model": args.model, "quantization_config": quantization, "peft_config": lora}


def tokenizer_record(model_dir: str, class_name: str, adapter: Path | None = None) -> dict:
    """실행 기록에 남길 토크나이저: 부른 클래스, 공식 tokenizer.json SHA256, 어댑터 폴더에 저장된 tokenizer.json SHA256."""
    record = {"class": class_name, "official_sha256": sha256_of(str(Path(model_dir).expanduser() / "tokenizer.json"))}
    if adapter is not None and (adapter / "tokenizer.json").exists():
        record["saved_sha256"] = sha256_of(str(adapter / "tokenizer.json"))
    return record


def example_lengths(tokenizer, examples: list[dict]) -> list[int]:
    """채팅 틀을 씌운 프롬프트와 답의 토큰 수(끝 토큰 포함)."""
    lengths = []
    for example in examples:
        lengths.append(len(input_ids_of(tokenizer.apply_chat_template(example["messages"], tokenize=True))))
    return lengths


def train_and_valid(args: argparse.Namespace) -> tuple[list[dict], list[dict]]:
    """학습 몫과 검증 몫. --valid-data가 있으면 두 파일을 그대로 쓰고, 없으면 --data에서 검증 몫을 떼어 낸다."""
    examples = load_examples(args.data)
    if args.valid_data:
        return examples, load_examples(args.valid_data)
    return split_examples(examples, valid_size=args.valid_size, seed=args.seed)


def main() -> None:
    args = parse_args()
    import torch
    from datasets import Dataset
    from peft import LoraConfig
    from transformers import BitsAndBytesConfig
    from trl import SFTConfig, SFTTrainer

    started = time.time()
    recipe = load_recipe(args.recipe)
    out = Path(args.out).expanduser()
    start_adapter = check_start_adapter(args, recipe, out) if args.adapter else None
    out.mkdir(parents=True, exist_ok=True)
    train, valid = train_and_valid(args)
    if args.limit:
        train = train[:args.limit]

    tokenizer = load_tokenizer(args.model, recipe)
    lengths = example_lengths(tokenizer, train + valid)
    too_long = [example["id"] for example, length in zip(train + valid, lengths) if length > args.max_length]
    if too_long:
        raise SystemExit(f"{len(too_long)}개 예시가 {args.max_length}토큰보다 길다(자르면 답이 잘린다): {too_long[:5]}")
    print(f"학습 {len(train)}개, 검증 {len(valid)}개, 토큰 최대 {max(lengths)}, 중앙 {sorted(lengths)[len(lengths) // 2]}")

    smoke = args.max_steps > 0
    # 새로 학습하면 TRL이 원본을 이 값으로 올린다. 이어 학습하면 load_start_model이 같은 값으로 올린다
    model_init_kwargs = {"dtype": torch.bfloat16}
    config = SFTConfig(**sft_settings(args, out, recipe.eos_token, len(train),
                                      None if args.adapter else model_init_kwargs))
    quantization = BitsAndBytesConfig(load_in_4bit=True, bnb_4bit_quant_type="nf4",
                                      bnb_4bit_compute_dtype=torch.bfloat16, bnb_4bit_use_double_quant=True)
    lora = LoraConfig(**lora_settings(args, recipe))
    trainer = SFTTrainer(
        **trainer_model(args, quantization, lora,
                        lambda: load_start_model(args.model, start_adapter["path"], model_init_kwargs, quantization,
                                                 config.trust_remote_code, args.seed)),
        args=config,
        train_dataset=Dataset.from_list([to_prompt_completion(example) for example in train]),
        eval_dataset=None if smoke else Dataset.from_list([to_prompt_completion(example) for example in valid]),
        processing_class=tokenizer,
    )
    lora_names = sorted(name for name, module in trainer.model.named_modules() if getattr(module, "lora_A", None))
    recipe.check_lora_modules(lora_names)
    print(f"LoRA가 붙은 층 {len(lora_names)}개")
    attention = args.attention or recipe.attention
    if attention == BLOCK_SLIDING:
        use_block_sliding(trainer.model.get_base_model())
    torch.cuda.reset_peak_memory_stats()
    train_started = time.time()
    trainer.train()
    train_seconds = time.time() - train_started
    trainer.save_model(str(out / "adapter"))

    manifest = {
        "args": vars(args),
        "data_sha256": sha256_of(args.data),
        "valid_data_sha256": sha256_of(args.valid_data) if args.valid_data else None,
        "train_ids": [example["id"] for example in train],
        "valid_ids": [example["id"] for example in valid],
        "token_lengths": {"max": max(lengths), "median": sorted(lengths)[len(lengths) // 2]},
        "continued": start_adapter is not None,
        "start_adapter": start_adapter,
        "recipe": recipe.directory.name,
        "lora_modules": len(lora_names),
        "attention": attention,
        "tokenizer": tokenizer_record(args.model, type(tokenizer).__name__, out / "adapter"),
        "best_checkpoint": trainer.state.best_model_checkpoint,
        "log_history": trainer.state.log_history,
        "seconds": {"train": round(train_seconds), "total": round(time.time() - started)},
        "peak_gpu_memory_gib": round(torch.cuda.max_memory_allocated() / 1024 ** 3, 2),
        "gpu": torch.cuda.get_device_name(0),
        "python": sys.version.split()[0],
        "pip_freeze": subprocess.run([sys.executable, "-m", "pip", "freeze"], capture_output=True, text=True).stdout.split(),
    }
    (out / "run_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"끝: 어댑터 {out / 'adapter'}, 학습 {manifest['seconds']['train']}초, 최대 GPU 메모리 {manifest['peak_gpu_memory_gib']}GiB")


if __name__ == "__main__":
    main()

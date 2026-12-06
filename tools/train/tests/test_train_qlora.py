"""학습 스크립트의 채팅 틀 토큰 세기(이슈 #223). 학습 라이브러리 없이 돈다."""
from __future__ import annotations

import sys
from collections import UserDict
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from train_qlora import input_ids_of  # noqa: E402


def test_input_ids_of_counts_tokens_not_keys_of_mapping_result():
    # Transformers 5의 BatchEncoding처럼 dict가 아닌 Mapping이 와도 키 개수가 아니라 토큰 번호를 꺼낸다
    encoded = UserDict({"input_ids": [25, 8, 3218, 27, 25, 10], "attention_mask": [1] * 6})

    assert input_ids_of(encoded) == [25, 8, 3218, 27, 25, 10]


def test_input_ids_of_keeps_plain_token_list():
    assert input_ids_of([25, 8, 3218]) == [25, 8, 3218]


def test_attention_option_overrides_only_when_given():
    from train_qlora import parse_args

    base = ["--model", "m", "--data", "d", "--out", "o"]
    assert parse_args(base).attention is None  # 모델 설정을 따른다
    assert parse_args(base + ["--attention", "model"]).attention == "model"


def _write_examples(path: Path, ids: list[str], with_group: bool) -> None:
    import json
    lines = []
    for example_id in ids:
        meta = {"kind": "fact", "group_id": f"g-{example_id}"} if with_group else {"kind": "fact"}
        messages = [{"role": "user", "content": f"가나대학 질문 {example_id}"}, {"role": "assistant", "content": "답"}]
        lines.append(json.dumps({"id": example_id, "messages": messages, "meta": meta}, ensure_ascii=False))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def test_valid_data_uses_whole_data_as_train_without_group_id(tmp_path):
    from train_qlora import parse_args, train_and_valid

    _write_examples(tmp_path / "train.jsonl", ["t1", "t2", "t3"], with_group=False)
    _write_examples(tmp_path / "valid.jsonl", ["v1", "v2"], with_group=False)
    args = parse_args(["--model", "m", "--data", str(tmp_path / "train.jsonl"), "--out", "o",
                       "--valid-data", str(tmp_path / "valid.jsonl"), "--valid-size", "1"])

    train, valid = train_and_valid(args)

    assert [example["id"] for example in train] == ["t1", "t2", "t3"]
    assert [example["id"] for example in valid] == ["v1", "v2"]


def test_without_valid_data_splits_valid_from_data(tmp_path):
    from train_qlora import parse_args, train_and_valid

    _write_examples(tmp_path / "train.jsonl", [f"t{number}" for number in range(10)], with_group=True)
    args = parse_args(["--model", "m", "--data", str(tmp_path / "train.jsonl"), "--out", "o", "--valid-size", "3"])

    train, valid = train_and_valid(args)

    assert args.valid_data is None
    assert len(train) == 7 and len(valid) == 3
    assert not {example["id"] for example in train} & {example["id"] for example in valid}


# 이어 학습(--adapter, 이슈 #390). 가중치 없이 설정 대조, 결과 자리 검사, 넘기는 설정만 본다

GEMMA_TARGETS = r".*\.language_model\.layers\.\d+\.(self_attn\.(q|k|v|o)_proj|mlp\.(gate|up|down)_proj)"


class Recipe:
    lora_targets = GEMMA_TARGETS


def _args(tmp_path: Path, *extra: str):
    from train_qlora import parse_args
    return parse_args(["--model", str(tmp_path / "base"), "--data", "d", "--out", str(tmp_path / "g9" / "main"), *extra])


def _write_adapter(folder: Path, base: Path, **changes) -> Path:
    import json
    config = {"peft_type": "LORA", "r": 16, "lora_alpha": 32, "lora_dropout": 0.05, "target_modules": GEMMA_TARGETS,
              "base_model_name_or_path": str(base), "task_type": "CAUSAL_LM"}
    config.update(changes)
    folder.mkdir(parents=True)
    (folder / "adapter_config.json").write_text(json.dumps(config), encoding="utf-8")
    (folder / "adapter_model.safetensors").write_bytes(b"lora weights")
    return folder


def _start(tmp_path: Path, **changes) -> Path:
    return _write_adapter(tmp_path / "g8" / "runs" / "checkpoint-139", tmp_path / "base", **changes)


def test_defaults_are_unchanged_and_adapter_is_optional():
    from train_qlora import parse_args

    args = parse_args(["--model", "m", "--data", "d", "--out", "o"])
    assert args.adapter is None
    assert (args.epochs, args.learning_rate, args.warmup_ratio, args.grad_accum, args.lora_r, args.lora_alpha,
            args.max_length, args.seed) == (3.0, 1e-4, 0.05, 8, 16, 32, 8192, 42)


def test_without_adapter_trainer_gets_model_path_quantization_and_new_lora():
    from train_qlora import parse_args, trainer_model

    args = parse_args(["--model", "m", "--data", "d", "--out", "o"])

    def never():
        raise AssertionError("어댑터 없이 모델을 직접 올리면 안 된다")

    assert trainer_model(args, "4비트", "새 LoRA", never) == {"model": "m", "quantization_config": "4비트",
                                                              "peft_config": "새 LoRA"}


def test_with_adapter_trainer_gets_loaded_model_without_new_lora():
    from train_qlora import parse_args, trainer_model

    args = parse_args(["--model", "m", "--data", "d", "--out", "o", "--adapter", "a"])

    assert trainer_model(args, "4비트", "새 LoRA", lambda: "어댑터를 붙인 모델") == {
        "model": "어댑터를 붙인 모델", "quantization_config": None, "peft_config": None}


def test_sft_settings_without_adapter_match_previous_run():
    # 12-06 학습과 같은 인자: 학습 1,105개, 2회, 누적 8 → 걸음 278, 준비 걸음 14
    from train_qlora import lora_settings, parse_args, sft_settings

    args = parse_args(["--model", "m", "--data", "d", "--out", "o", "--max-length", "15500", "--epochs", "2"])
    settings = sft_settings(args, Path("o"), "<turn|>", 1105, {"dtype": "bf16"})

    assert settings == {
        "output_dir": "o/checkpoints", "max_length": 15500, "eos_token": "<turn|>", "num_train_epochs": 2.0,
        "max_steps": -1, "learning_rate": 1e-4, "lr_scheduler_type": "cosine", "warmup_steps": 14,
        "per_device_train_batch_size": 1, "per_device_eval_batch_size": 1, "gradient_accumulation_steps": 8,
        "gradient_checkpointing": True, "bf16": True, "logging_steps": 5, "eval_strategy": "epoch",
        "save_strategy": "epoch", "load_best_model_at_end": True, "metric_for_best_model": "eval_loss",
        "greater_is_better": False, "save_total_limit": 2, "seed": 42, "report_to": "none",
        "model_init_kwargs": {"dtype": "bf16"}}
    assert lora_settings(args, Recipe) == {"r": 16, "lora_alpha": 32, "lora_dropout": 0.05,
                                           "target_modules": GEMMA_TARGETS, "task_type": "CAUSAL_LM"}


def test_smoke_run_settings_skip_eval_and_save():
    from train_qlora import parse_args, sft_settings

    args = parse_args(["--model", "m", "--data", "d", "--out", "o", "--max-steps", "4"])
    settings = sft_settings(args, Path("o"), "<turn|>", 20, None)

    assert (settings["warmup_steps"], settings["logging_steps"], settings["eval_strategy"], settings["save_strategy"],
            settings["load_best_model_at_end"], settings["save_total_limit"]) == (1, 1, "no", "no", False, None)


def test_warmup_ratio_sets_warmup_steps():
    from train_qlora import parse_args, sft_settings

    args = parse_args(["--model", "m", "--data", "d", "--out", "o", "--epochs", "1", "--warmup-ratio", "0.1"])

    assert sft_settings(args, Path("o"), "<turn|>", 300, None)["warmup_steps"] == 4  # ⌈300 / 8⌉ = 38걸음의 10%


def test_start_adapter_with_same_settings_is_recorded(tmp_path):
    import hashlib
    from train_qlora import check_start_adapter

    adapter = _start(tmp_path)
    args = _args(tmp_path, "--adapter", str(adapter))

    record = check_start_adapter(args, Recipe, Path(args.out))

    assert record["path"] == str(adapter.resolve())
    assert record["sha256"] == hashlib.sha256(b"lora weights").hexdigest()
    assert record["config"]["r"] == 16 and record["config"]["target_modules"] == GEMMA_TARGETS


@pytest.mark.parametrize("changes, args, shown", [
    ({"r": 8}, [], "r: 어댑터 8 / 지금 16(--lora-r)"),
    ({}, ["--lora-alpha", "16"], "lora_alpha: 어댑터 32 / 지금 16(--lora-alpha)"),
    ({"target_modules": "all-linear"}, [], "target_modules: 어댑터 all-linear"),
    ({"base_model_name_or_path": "/models/other"}, [], "base_model_name_or_path: 어댑터 /models/other"),
    ({"base_model_name_or_path": None}, [], "base_model_name_or_path: 어댑터 None"),
    ({"peft_type": "LOHA"}, [], "peft_type: 어댑터 LOHA"),
])
def test_start_adapter_with_different_settings_stops_before_training(tmp_path, changes, args, shown):
    from train_qlora import check_start_adapter

    adapter = _start(tmp_path, **changes)
    parsed = _args(tmp_path, "--adapter", str(adapter), *args)

    with pytest.raises(SystemExit) as stopped:
        check_start_adapter(parsed, Recipe, Path(parsed.out))

    assert shown in str(stopped.value)


def test_every_difference_is_shown_at_once(tmp_path):
    from train_qlora import check_start_adapter

    adapter = _start(tmp_path, r=8, lora_alpha=16)
    args = _args(tmp_path, "--adapter", str(adapter))

    with pytest.raises(SystemExit) as stopped:
        check_start_adapter(args, Recipe, Path(args.out))

    assert "r: 어댑터 8" in str(stopped.value) and "lora_alpha: 어댑터 16" in str(stopped.value)


def test_base_model_path_is_compared_after_expanding(tmp_path, monkeypatch):
    from train_qlora import adapter_config_differences, parse_args

    monkeypatch.setenv("HOME", str(tmp_path))
    config = {"peft_type": "LORA", "r": 16, "lora_alpha": 32, "target_modules": GEMMA_TARGETS,
              "base_model_name_or_path": str(tmp_path / "models" / "base")}
    args = parse_args(["--model", "~/models/base", "--data", "d", "--out", "o"])

    assert adapter_config_differences(config, args, Recipe) == []


def test_all_linear_saved_as_layer_names_is_accepted():
    # PEFT는 all-linear를 층 이름 목록으로 바꿔 저장한다(A.X 4.0 Light 설정)
    from train_qlora import adapter_config_differences, parse_args

    class AllLinear:
        lora_targets = "all-linear"

    config = {"peft_type": "LORA", "r": 16, "lora_alpha": 32, "target_modules": ["q_proj", "v_proj"],
              "base_model_name_or_path": "/models/base"}
    args = parse_args(["--model", "/models/base", "--data", "d", "--out", "o"])

    assert adapter_config_differences(config, args, AllLinear) == []
    assert adapter_config_differences({**config, "target_modules": "q_proj"}, args, AllLinear) != []


@pytest.mark.parametrize("inside_out", ["adapter", "checkpoints/checkpoint-139", "."])
def test_start_adapter_inside_out_folder_stops(tmp_path, inside_out):
    # 결과 폴더에는 체크포인트와 어댑터를 쓰고 오래된 체크포인트를 지운다
    from train_qlora import check_start_adapter

    out = tmp_path / "g8" / "runs" / "main"
    adapter = out / inside_out
    _write_adapter(out / "adapter", tmp_path / "base")
    args = _args(tmp_path, "--adapter", str(adapter), "--out", str(out))

    with pytest.raises(SystemExit) as stopped:
        check_start_adapter(args, Recipe, out)

    assert "결과 폴더" in str(stopped.value)


def test_start_adapter_next_to_out_folder_is_allowed(tmp_path):
    # 이름이 겹쳐도(main, main2) 다른 폴더면 된다
    from train_qlora import check_start_adapter

    adapter = _start(tmp_path)
    args = _args(tmp_path, "--adapter", str(adapter), "--out", str(adapter.parent.parent / "runs2"))

    assert check_start_adapter(args, Recipe, Path(args.out))["path"] == str(adapter.resolve())


@pytest.mark.parametrize("missing", ["adapter_config.json", "adapter_model.safetensors"])
def test_start_adapter_without_files_stops(tmp_path, missing):
    from train_qlora import check_start_adapter

    adapter = _start(tmp_path)
    (adapter / missing).unlink()
    args = _args(tmp_path, "--adapter", str(adapter))

    with pytest.raises(SystemExit) as stopped:
        check_start_adapter(args, Recipe, Path(args.out))

    assert missing in str(stopped.value)

"""학습 스크립트의 채팅 틀 토큰 세기(이슈 #223). 학습 라이브러리 없이 돈다."""
from __future__ import annotations

import sys
from collections import UserDict
from pathlib import Path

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

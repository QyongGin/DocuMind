"""학습 틀이 서빙 입력과 같은지 확인하고 바꿔 끼우기. 모델을 내려받지 않고 가나대학 글로 만든 작은 토크나이저를 쓴다.

원본 틀은 Gemma 4처럼 사고를 끄면 답 자리에 빈 사고 칸을 넣지만, 답이 있는 글에서는 그 칸을 뺀다.
"""
from __future__ import annotations

import dataclasses
import json
import shutil
import sys
from pathlib import Path

import pytest
from tokenizers import Tokenizer, decoders, models, normalizers, pre_tokenizers, trainers

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_lengths import measure, over_limits  # noqa: E402
from model_recipe import MODELS_DIR, TrainRecipe, load_recipe  # noqa: E402
from official_tokenizer import file_sha256, input_ids_of, load_tokenizer  # noqa: E402

REPO_TEMPLATE = MODELS_DIR / "gemma4-12b" / "train_chat_template.jinja"
SPECIAL_TOKENS = ["<pad>", "<eos>", "<bos>", "<|turn>", "<turn|>", "<|channel>", "<channel|>"]
OFFICIAL_TEMPLATE = (
    "{{- bos_token -}}{%- for message in messages -%}"
    "{%- set role = 'model' if message['role'] == 'assistant' else message['role'] -%}"
    "{{- '<|turn>' + role + '\\n' + (message['content'] | trim) + '<turn|>\\n' -}}{%- endfor -%}"
    "{%- if add_generation_prompt -%}{{- '<|turn>model\\n<|channel>thought\\n<channel|>' -}}{%- endif -%}")
CORPUS = ["안녕하세요 가나대학입니다", "2026학년도 1학기 등록금 1,234,500원", "| 정원 | 50 | 13 |", "user\n", "model\n", "thought\n"]
PROMPT = [{"role": "user", "content": "가나대학 정원은 몇 명인가요?"}]
ANSWER = [{"role": "assistant", "content": "정원은 50명입니다."}]


@pytest.fixture()
def model_dir(tmp_path) -> Path:
    tokenizer = Tokenizer(models.BPE(unk_token=None, byte_fallback=False))
    tokenizer.normalizer = normalizers.Replace(" ", "▁")
    tokenizer.pre_tokenizer = pre_tokenizers.ByteLevel(add_prefix_space=False, use_regex=False)
    tokenizer.decoder = decoders.ByteLevel()
    tokenizer.train_from_iterator(CORPUS * 50, trainer=trainers.BpeTrainer(
        vocab_size=500, special_tokens=SPECIAL_TOKENS, show_progress=False,
        initial_alphabet=pre_tokenizers.ByteLevel.alphabet()))
    folder = tmp_path / "model"
    folder.mkdir()
    tokenizer.save(str(folder / "tokenizer.json"))
    (folder / "chat_template.jinja").write_text(OFFICIAL_TEMPLATE, encoding="utf-8")
    (folder / "config.json").write_text(json.dumps({"model_type": "gana_unified"}), encoding="utf-8")
    (folder / "tokenizer_config.json").write_text(json.dumps({
        "tokenizer_class": "GemmaTokenizer", "bos_token": "<bos>", "eos_token": "<eos>", "pad_token": "<pad>"}), encoding="utf-8")
    return folder


@pytest.fixture()
def recipe(model_dir, tmp_path) -> TrainRecipe:
    template = tmp_path / "train_chat_template.jinja"
    shutil.copy(REPO_TEMPLATE, template)
    official = Tokenizer.from_file(str(model_dir / "tokenizer.json"))
    hello = "<bos><|turn>user\n안녕하세요<turn|>\n<|turn>model\n<|channel>thought\n<channel|>"
    return TrainRecipe(
        directory=tmp_path, eos_token="<turn|>", model_type="gana_unified", vocab_size=official.get_vocab_size(),
        expected_hello_tokens=len(official.encode(hello, add_special_tokens=False).ids),
        tokenizer_sha256=file_sha256(model_dir / "tokenizer.json"),
        official_template_sha256=file_sha256(model_dir / "chat_template.jinja"), chat_template=template)


def change_template(recipe: TrainRecipe, old: str, new: str) -> None:
    text = recipe.chat_template.read_text(encoding="utf-8")
    assert old in text
    recipe.chat_template.write_text(text.replace(old, new), encoding="utf-8")


def test_training_text_is_serving_prompt_then_answer_and_end(model_dir, recipe):
    tokenizer = load_tokenizer(model_dir, recipe)
    prompt = tokenizer.apply_chat_template(PROMPT, add_generation_prompt=True, tokenize=False)
    whole = tokenizer.apply_chat_template(PROMPT + ANSWER, tokenize=False)

    assert prompt.endswith("<|turn>model\n<|channel>thought\n<channel|>")
    assert whole == prompt + "정원은 50명입니다.<turn|>"
    ids = input_ids_of(tokenizer.apply_chat_template(PROMPT, add_generation_prompt=True, tokenize=True))
    assert input_ids_of(tokenizer.apply_chat_template(PROMPT + ANSWER, tokenize=True))[:len(ids)] == ids


def test_official_template_alone_would_drop_the_empty_thought(model_dir, recipe):
    # 이 확인이 뜻이 있으려면 원본 틀로는 프롬프트가 답까지 감싼 글의 앞부분이 아니어야 한다
    plain = dataclasses.replace(recipe, chat_template=None)
    tokenizer = load_tokenizer(model_dir, plain)
    prompt = tokenizer.apply_chat_template(PROMPT, add_generation_prompt=True, tokenize=False)

    assert not tokenizer.apply_chat_template(PROMPT + ANSWER, tokenize=False).startswith(prompt)


def test_training_template_rejects_more_turns(model_dir, recipe):
    tokenizer = load_tokenizer(model_dir, recipe)
    with pytest.raises(Exception, match="한 번"):
        tokenizer.apply_chat_template(PROMPT + ANSWER + PROMPT, tokenize=False)


@pytest.mark.parametrize("old, new, message", [
    # 답이 있을 때 빈 사고 칸을 빼는 틀(공식 틀과 같은 잘못)
    ('"<|turn>model\\n<|channel>thought\\n<channel|>" + (message', '"<|turn>model\\n" + (message', "서빙 때 보는 입력"),
    ('+ "<turn|>" -}}', '+ "<turn|>\\n" -}}', "서빙 때 보는 입력"),
    ('+ "<turn|>" -}}', '-}}', "서빙 때 보는 입력"),
    ('{{- "<|turn>model\\n<|channel>thought\\n<channel|>" -}}', '{{- "<|turn>model\\n" -}}', "프롬프트가 공식 틀과 다르다"),
    ("{{- bos_token -}}", "", "프롬프트가 공식 틀과 다르다"),
])
def test_wrong_training_template_stops(model_dir, recipe, old, new, message):
    change_template(recipe, old, new)
    with pytest.raises(SystemExit, match=message):
        load_tokenizer(model_dir, recipe)


@pytest.mark.parametrize("change, message", [
    ({"tokenizer_sha256": "0" * 64}, "tokenizer.json의 SHA256"),
    ({"official_template_sha256": "0" * 64}, "chat_template.jinja의 SHA256"),
    ({"model_type": "other"}, "모델 종류"),
    ({"vocab_size": 3}, "어휘 수"),
    ({"expected_hello_tokens": 6}, "채팅 틀 확인 실패"),
    ({"eos_token": "<끝이아님>"}, "한 토큰이 아니다"),
])
def test_wrong_model_files_or_settings_stop(model_dir, recipe, change, message):
    with pytest.raises(SystemExit, match=message):
        load_tokenizer(model_dir, dataclasses.replace(recipe, **change))


def test_missing_official_template_file_stops(model_dir, recipe):
    (model_dir / "chat_template.jinja").unlink()
    with pytest.raises(SystemExit, match="파일 없음"):
        load_tokenizer(model_dir, recipe)


def test_ax_recipe_does_not_accept_another_model(model_dir):
    with pytest.raises(SystemExit, match="채팅 틀 확인 실패"):
        load_tokenizer(model_dir, load_recipe())


def test_lengths_use_the_training_text_and_the_serving_prompt(model_dir, recipe):
    tokenizer = load_tokenizer(model_dir, recipe)
    row = measure(tokenizer, [{"id": "gana-1", "messages": PROMPT + ANSWER}])[0]
    answer = len(tokenizer.encode("정원은 50명입니다.", add_special_tokens=False))

    assert row["total"] == row["prompt"] + answer + 1  # 답과 끝 토큰 하나


def test_over_limits_checks_training_length_and_serving_context():
    rows = [{"id": "a", "total": 100, "prompt": 80}, {"id": "b", "total": 101, "prompt": 80}, {"id": "c", "total": 95, "prompt": 91}]

    assert [row["id"] for row in over_limits(rows, max_length=100)] == ["b"]
    assert [row["id"] for row in over_limits(rows, max_length=100, num_ctx=100, num_predict=10)] == ["b", "c"]
    assert [row["id"] for row in over_limits(rows, max_length=100, num_ctx=101, num_predict=10)] == ["b"]

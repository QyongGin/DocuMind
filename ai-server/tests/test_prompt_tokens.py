"""프롬프트 토크나이저 파일 확인과 토큰 세기(#274).

서버는 시작할 때 `tokenizer/ax40light/tokenizer.json`의 SHA256을 모델 설정 파일(`deploy/models/ax40light/recipe.env`)의
`TOKENIZER_SHA256`과 견주고, 파일이 없거나 해시가 다르면 뜨지 않는다. 프롬프트 상한은 문맥 길이 − 답 상한 − 채팅 틀 토큰 수다.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import unicodedata
from pathlib import Path

import pytest

import main
import prompt_tokens
from prompt_tokens import load_prompt_token_counter, nfc

AI_SERVER_DIR = Path(__file__).resolve().parent.parent
TOKENIZER = AI_SERVER_DIR / "tokenizer" / "ax40light" / "tokenizer.json"
RECIPE = AI_SERVER_DIR.parent / "deploy" / "models" / "ax40light" / "recipe.env"


def _recipe_with(tmp_path: Path, **overrides: str) -> Path:
    """저장소 모델 설정 파일을 복사해 일부 값만 바꾼다."""
    lines = []
    for line in RECIPE.read_text(encoding="utf-8").splitlines():
        key = line.split("=", 1)[0].strip()
        if key in overrides:
            value = overrides.pop(key)
            if value is None:
                continue
            line = f"{key}={value}"
        lines.append(line)
    lines += [f"{key}={value}" for key, value in overrides.items() if value is not None]
    path = tmp_path / "recipe.env"
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path


def test_repository_tokenizer_matches_recipe_hash():
    counter = load_prompt_token_counter(TOKENIZER, RECIPE)
    # 「안녕하세요」를 공식 채팅 틀로 감싼 입력은 6토큰(EXPECTED_PROMPT_TOKENS), 「안녕하세요」 자체는 1토큰
    assert counter.chat_template_tokens == 5
    assert counter.prompt_limit(12288, 512) == 11771


def test_server_limit_comes_from_settings():
    assert main.PROMPT_TOKEN_LIMIT == main.OLLAMA_NUM_CTX - main.OLLAMA_NUM_PREDICT - main.PROMPT_TOKEN_COUNTER.chat_template_tokens


def test_hash_mismatch_is_rejected(tmp_path):
    recipe = _recipe_with(tmp_path, TOKENIZER_SHA256="0" * 64)
    with pytest.raises(ValueError, match="해시가 모델 설정과 다르다"):
        load_prompt_token_counter(TOKENIZER, recipe)


def test_changed_tokenizer_file_is_rejected(tmp_path):
    changed = tmp_path / "tokenizer.json"
    shutil.copyfile(TOKENIZER, changed)
    with changed.open("ab") as handle:
        handle.write(b"\n")
    with pytest.raises(ValueError, match="해시가 모델 설정과 다르다"):
        load_prompt_token_counter(changed, RECIPE)


def test_missing_tokenizer_file_is_rejected(tmp_path):
    with pytest.raises(ValueError, match="토크나이저 파일이 없다"):
        load_prompt_token_counter(tmp_path / "tokenizer.json", RECIPE)


def test_missing_hash_or_recipe_is_rejected(tmp_path):
    with pytest.raises(ValueError, match="TOKENIZER_SHA256가 없다"):
        load_prompt_token_counter(TOKENIZER, _recipe_with(tmp_path, TOKENIZER_SHA256=None))
    with pytest.raises(ValueError, match="모델 설정 파일이 없다"):
        load_prompt_token_counter(TOKENIZER, tmp_path / "missing.env")


def test_server_does_not_start_with_wrong_hash(tmp_path):
    """해시가 다른 모델 설정으로 main을 import하면(서버 시작) 실패한다."""
    recipe = _recipe_with(tmp_path, TOKENIZER_SHA256="f" * 64)
    env = {**os.environ, "AI_MODEL_RECIPE_PATH": str(recipe), "OLLAMA_BASE_URL": "http://127.0.0.1:9"}
    env.pop("CHROMA_HOST", None)
    result = subprocess.run(
        [sys.executable, "-c", f"import sys; sys.path.insert(0, {str(AI_SERVER_DIR)!r}); import main"],
        cwd=tmp_path, env=env, capture_output=True, text=True, timeout=120,
    )
    assert result.returncode != 0
    assert "해시가 모델 설정과 다르다" in result.stderr


def test_nfc_makes_same_looking_hangul_the_same_tokens():
    # 공식 토크나이저와 llama.cpp는 정규화하지 않는다. 낱자 조합(NFD) 「가나대학」은 완성형과 다른 토큰이 되고,
    # 서버가 NFC로 바꾼 뒤에야 같은 토큰이 된다
    composed = "가나대학"
    decomposed = unicodedata.normalize("NFD", composed)
    tokenizer = main.PROMPT_TOKEN_COUNTER.tokenizer
    assert decomposed != composed
    assert tokenizer.encode(decomposed, add_special_tokens=False).ids != tokenizer.encode(composed, add_special_tokens=False).ids
    assert tokenizer.encode(nfc(decomposed), add_special_tokens=False).ids == tokenizer.encode(composed, add_special_tokens=False).ids
    assert prompt_tokens.CHAT_TEMPLATE_PROBE == "안녕하세요"


def test_digits_are_counted_with_official_rule():
    # 공식 규칙(GPT-2 정규식)은 이어진 숫자를 세 자리까지 묶는다. 숫자를 한 글자씩 자르는 파일이면 20토큰이 된다
    text = "가나대학 2027학년도 수시1차 모집 인원은 1,250명이다"
    counter = main.PROMPT_TOKEN_COUNTER
    tokens = counter.tokenizer.encode(text, add_special_tokens=False).tokens
    assert "202" in tokens and "250" in tokens
    assert counter.count(text) == 16


# 다른 모델의 토크나이저(지어낸 작은 것): 글자 하나가 한 토큰이고, 사용자 글의 앞뒤 빈칸을 지우는 채팅 틀
def _other_model(tmp_path: Path, trims: str | None = "1", template_tokens: int = 13) -> tuple[Path, Path]:
    from tokenizers import Tokenizer, models, pre_tokenizers

    letters = sorted(set("안녕하세요 가나대학등록금은얼마인\n?2026"))
    tokenizer = Tokenizer(models.WordLevel({**{letter: i for i, letter in enumerate(letters)}, "[UNK]": len(letters)}, unk_token="[UNK]"))
    tokenizer.pre_tokenizer = pre_tokenizers.Split("", "isolated")
    path = tmp_path / "other" / "tokenizer.json"
    path.parent.mkdir()
    tokenizer.save(str(path))
    recipe = path.parent / "recipe.env"
    lines = [f"EXPECTED_PROMPT_TOKENS={template_tokens + 5}", f"TOKENIZER_SHA256={prompt_tokens.file_sha256(path)}"]
    lines += [f"CHAT_TEMPLATE_TRIMS_PROMPT={trims}"] if trims is not None else []
    recipe.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path, recipe


def test_other_model_counts_with_its_own_tokenizer_and_template(tmp_path):
    counter = load_prompt_token_counter(*_other_model(tmp_path))
    assert counter.chat_template_tokens == 13
    assert counter.prompt_limit(17408, 512) == 16883
    assert counter.count("가나대학 2026") == 9  # 글자마다 한 토큰
    assert counter.count("가나대학 2026") != main.PROMPT_TOKEN_COUNTER.count("가나대학 2026")


def test_trimming_template_counts_the_text_the_model_receives(tmp_path):
    text = "\n 가나대학 \n"
    assert load_prompt_token_counter(*_other_model(tmp_path)).count(text) == 4


@pytest.mark.parametrize("trims", ["0", None])
def test_template_that_keeps_spaces_counts_them(tmp_path, trims):
    assert load_prompt_token_counter(*_other_model(tmp_path, trims)).count("\n 가나대학 \n") == 8


def test_default_model_keeps_spaces():
    assert main.PROMPT_TOKEN_COUNTER.trims_prompt is False
    assert main.PROMPT_TOKEN_COUNTER.count("가나대학\n") > main.PROMPT_TOKEN_COUNTER.count("가나대학")


def test_unknown_trim_value_is_rejected(tmp_path):
    with pytest.raises(ValueError, match="CHAT_TEMPLATE_TRIMS_PROMPT"):
        load_prompt_token_counter(*_other_model(tmp_path, trims="yes"))


def _import_main(tmp_path: Path, expression: str, **env_values: str) -> subprocess.CompletedProcess:
    env = {**os.environ, "OLLAMA_BASE_URL": "http://127.0.0.1:9", **env_values}
    env.pop("CHROMA_HOST", None)
    code = f"import sys; sys.path.insert(0, {str(AI_SERVER_DIR)!r}); import main; print('RESULT', {expression})"
    return subprocess.run([sys.executable, "-c", code], cwd=tmp_path, env=env, capture_output=True, text=True, timeout=120)


def test_server_uses_tokenizer_path_from_settings(tmp_path):
    tokenizer, recipe = _other_model(tmp_path)
    result = _import_main(
        tmp_path, "main.PROMPT_TOKEN_LIMIT, main.PROMPT_TOKEN_COUNTER.count('가나대학 2026')",
        AI_PROMPT_TOKENIZER_PATH=str(tokenizer), AI_MODEL_RECIPE_PATH=str(recipe), OLLAMA_NUM_CTX="17408", OLLAMA_NUM_PREDICT="512",
    )
    assert "RESULT 16883 9" in result.stdout.replace("(", "").replace(")", "").replace(",", ""), result.stderr[-500:]


@pytest.mark.parametrize("only", ["tokenizer", "recipe"])
def test_server_does_not_start_when_only_one_path_is_changed(tmp_path, only):
    tokenizer, recipe = _other_model(tmp_path)
    changed = {"AI_PROMPT_TOKENIZER_PATH": str(tokenizer)} if only == "tokenizer" else {"AI_MODEL_RECIPE_PATH": str(recipe)}
    result = _import_main(tmp_path, "'떴다'", **changed)
    assert result.returncode != 0 and "해시가 모델 설정과 다르다" in result.stderr


def test_empty_settings_mean_the_default_model(tmp_path):
    result = _import_main(tmp_path, "main.PROMPT_TOKENIZER_PATH.parent.name", AI_PROMPT_TOKENIZER_PATH="", AI_MODEL_RECIPE_PATH="")
    assert "RESULT ax40light" in result.stdout, result.stderr[-500:]


def test_gemma_recipe_can_be_read_by_the_server():
    recipe = prompt_tokens.read_recipe(RECIPE.parent.parent / "gemma4-12b" / "recipe.env")
    assert recipe["EXPECTED_PROMPT_TOKENS"] == "14" and recipe["CHAT_TEMPLATE_TRIMS_PROMPT"] == "1"
    assert len(recipe["TOKENIZER_SHA256"]) == 64

"""모델마다 다른 학습 설정을 `deploy/models/<모델>/recipe.env`에서 읽는다.

등록(convert.sh, import.sh)과 AI 서버가 읽는 파일과 같은 파일이라 토크나이저 해시와 채팅 틀 토큰 수가 한 곳에만 있다.
학습 코드는 모델 이름으로 갈라지지 않고 이 값만 본다. 무거운 학습 라이브러리 없이 돌아간다.
"""
from __future__ import annotations

import re
import shlex
from dataclasses import dataclass
from pathlib import Path

MODELS_DIR = Path(__file__).resolve().parents[2] / "deploy" / "models"
# --recipe를 주지 않으면 지금 운영 모델(A.X 4.0 Light)
DEFAULT_RECIPE_DIR = MODELS_DIR / "ax40light"
ALL_LINEAR = "all-linear"
MERGE_MODES = ("gpu", "stream")
# 학습 때 주의 계산. model은 모델이 고른 그대로, block_sliding은 sliding_attention.py
ATTENTION_MODES = ("model", "block_sliding")


@dataclass(frozen=True)
class TrainRecipe:
    """학습에 쓰는 모델별 설정. None인 값은 그 확인을 하지 않는다."""

    directory: Path
    eos_token: str
    expected_hello_tokens: int
    lora_targets: str = ALL_LINEAR
    lora_modules: int | None = None
    merge: str = "gpu"
    attention: str = "model"
    model_type: str | None = None
    vocab_size: int | None = None
    tokenizer_sha256: str | None = None
    official_template_sha256: str | None = None
    chat_template: Path | None = None

    def lora_target_names(self, linear_names: list[str]) -> list[str]:
        """선형 층 이름들 가운데 학습할 이름. all-linear는 PEFT가 고르므로 여기서 쓰지 않는다."""
        if self.lora_targets == ALL_LINEAR:
            raise ValueError("all-linear는 PEFT가 대상을 고른다")
        # PEFT는 target_modules가 글이면 이름 전체가 정규식에 맞는 층을 고른다
        return [name for name in linear_names if re.fullmatch(self.lora_targets, name)]

    def check_lora_modules(self, lora_names: list[str]) -> None:
        """어댑터가 붙은 층 수가 설정과 다르면 학습하지 않는다(대상 밖 층에 붙거나 빠진 것). 설정에 수가 없으면 보지 않는다."""
        if self.lora_modules is not None and len(lora_names) != self.lora_modules:
            raise SystemExit(f"LoRA가 붙은 층이 {len(lora_names)}개다(설정은 {self.lora_modules}개): {lora_names[:3]}")


def read_env(path: Path) -> dict[str, str]:
    """셸 `source`로 읽는 KEY=VALUE 줄. 따옴표와 주석은 셸 규칙대로 푼다."""
    values: dict[str, str] = {}
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        words = shlex.split(line, comments=True)
        if not words:
            continue
        if len(words) != 1 or "=" not in words[0]:
            raise ValueError(f"{path}:{number} KEY=VALUE 줄이 아니다: {line}")
        key, value = words[0].split("=", 1)
        values[key] = value
    return values


def load_recipe(directory: str | Path = DEFAULT_RECIPE_DIR) -> TrainRecipe:
    """모델 폴더의 recipe.env에서 학습 설정을 읽는다. 학습에 필요한 값이 없으면 멈춘다."""
    directory = Path(directory).expanduser()
    path = directory / "recipe.env"
    if not path.is_file():
        raise SystemExit(f"모델 설정 파일이 없다: {path}")
    values = read_env(path)
    missing = [key for key in ("EXPECTED_PROMPT_TOKENS", "TRAIN_EOS_TOKEN", "TRAIN_LORA_TARGETS", "TRAIN_MERGE")
               if not values.get(key)]
    if missing:
        raise SystemExit(f"{path}에 학습 설정이 없다: {', '.join(missing)}")
    if values["TRAIN_MERGE"] not in MERGE_MODES:
        raise SystemExit(f"{path}의 TRAIN_MERGE={values['TRAIN_MERGE']}는 {', '.join(MERGE_MODES)} 가운데 하나여야 한다")
    attention = values.get("TRAIN_ATTENTION", "model")
    if attention not in ATTENTION_MODES:
        raise SystemExit(f"{path}의 TRAIN_ATTENTION={attention}은 {', '.join(ATTENTION_MODES)} 가운데 하나여야 한다")
    # 학습 틀을 따로 두는 모델은 공식 틀과 토크나이저 파일을 함께 고정한다: 원본이 바뀌면 학습 틀도 다시 맞춰야 한다
    pinned = "TRAIN_OFFICIAL_TEMPLATE_SHA256" in values
    template = values.get("TRAIN_CHAT_TEMPLATE")
    if bool(template) != pinned or (pinned and not values.get("TOKENIZER_SHA256")):
        raise SystemExit(f"{path}: TRAIN_CHAT_TEMPLATE, TRAIN_OFFICIAL_TEMPLATE_SHA256, TOKENIZER_SHA256은 함께 둔다")
    return TrainRecipe(
        directory=directory,
        eos_token=values["TRAIN_EOS_TOKEN"],
        expected_hello_tokens=int(values["EXPECTED_PROMPT_TOKENS"]),
        lora_targets=values["TRAIN_LORA_TARGETS"],
        lora_modules=int(values["TRAIN_LORA_MODULES"]) if "TRAIN_LORA_MODULES" in values else None,
        merge=values["TRAIN_MERGE"],
        attention=attention,
        model_type=values.get("TRAIN_MODEL_TYPE"),
        vocab_size=int(values["TRAIN_VOCAB_SIZE"]) if "TRAIN_VOCAB_SIZE" in values else None,
        tokenizer_sha256=values["TOKENIZER_SHA256"].lower() if pinned else None,
        official_template_sha256=values["TRAIN_OFFICIAL_TEMPLATE_SHA256"].lower() if pinned else None,
        chat_template=directory / template if template else None,
    )

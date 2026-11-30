"""학습 토크나이저를 원본 폴더의 공식 tokenizer.json 규칙 그대로 부르고, 학습 전에 그 규칙을 확인한다(이슈 #280).

AutoTokenizer는 Transformers 5.8.0부터 config.json의 model_type(A.X 4.0 Light는 qwen2)을 보고 모델 종류별 클래스
(Qwen2Tokenizer)를 고른다. 그 클래스는 tokenizer.json에서 어휘와 병합만 가져오고 정규화(NFC)와 숫자 한 글자 분리를 자기
코드로 붙여, 공식 파일과 서빙(Ollama)이 「110」을 한 토큰으로 볼 때 학습은 세 토큰으로 본다. TokenizersBackend는
tokenizer.json을 그대로 쓴다(tokenization_utils_tokenizers.py의 convert_to_native_format: `cls is TokenizersBackend`면
파일을 고치지 않고 넘긴다). 판이 바뀌어 이 동작이 달라져도 학습 전 확인이 공식 파일로 센 값과 견줘 멈춘다.

모델마다 다른 값(끝 토큰, 채팅 틀 토큰 수, 고정할 파일 해시, 학습 틀)은 model_recipe.py의 설정에서 온다.
"""
from __future__ import annotations

import hashlib
import json
import re
import tempfile
from collections.abc import Mapping
from pathlib import Path

from model_recipe import TrainRecipe, load_recipe

# 공식 규칙과 견줄 글. 숫자 줄(학년도, 금액, 전화번호, 표 칸)과 정규화 전 한글(NFD로 쓴 「학」)을 넣는다.
# 학습 데이터의 답 대부분에 숫자가 있어 숫자를 자르는 규칙이 다르면 답 토큰이 달라진다
RULE_PROBES = (
    "가나대학 2026학년도 1학기 등록금은 1,234,500원이고 110번 강의실, 문의 02-123-4567",
    "| 구분 | 2025 | 2026 |\n| 정원 | 50 | 13 |",
    "학기 시작일은 3월 2일",
)
DIGIT_RUN = re.compile(r"\d{2,}")


def input_ids_of(encoded) -> list[int]:
    """apply_chat_template(tokenize=True) 결과에서 토큰 번호만 꺼낸다.

    Transformers 5는 dict가 아닌 BatchEncoding(Mapping)을 돌려준다. dict로 가르면 키 개수를 토큰 수로 센다.
    """
    return list(encoded["input_ids"] if isinstance(encoded, Mapping) else encoded)


def official_tokenizer(model_dir: str | Path):
    """원본 폴더의 tokenizer.json을 tokenizers 라이브러리로 그대로 읽은 것. 기대 값을 세는 기준이다."""
    from tokenizers import Tokenizer
    return Tokenizer.from_file(str(Path(model_dir).expanduser() / "tokenizer.json"))


def load_tokenizer(model_dir: str | Path, recipe: TrainRecipe | None = None):
    """학습에 쓰는 토크나이저. 공식 tokenizer.json 규칙 그대로 부르고, 채팅 틀과 자르는 규칙, 저장할 파일을 확인한다.

    recipe를 주지 않으면 기본 모델(A.X 4.0 Light) 설정이다. 학습 틀을 따로 둔 모델은 공식 파일이 설정에 적은 것인지 보고,
    학습 틀이 공식 틀과 같은 입력을 만드는지 확인한 뒤 바꿔 끼운다. 확인에 하나라도 실패하면 학습을 시작하지 않는다(SystemExit).
    """
    from transformers import TokenizersBackend
    recipe = recipe or load_recipe()
    check_model_files(model_dir, recipe)
    tokenizer = TokenizersBackend.from_pretrained(str(Path(model_dir).expanduser()))
    official = official_tokenizer(model_dir)
    if recipe.vocab_size is not None and (len(tokenizer), official.get_vocab_size()) != (recipe.vocab_size, recipe.vocab_size):
        raise SystemExit(f"어휘 수가 학습 {len(tokenizer)}, 공식 {official.get_vocab_size()}다(설정은 {recipe.vocab_size})")
    check_chat_template(tokenizer, official, recipe)
    check_saved_rules(tokenizer, official)
    if recipe.chat_template is not None:
        use_training_template(tokenizer, recipe)
    return tokenizer


def file_sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_model_files(model_dir: str | Path, recipe: TrainRecipe) -> None:
    """모델 폴더가 설정의 모델인지(모델 종류, 고정한 파일의 SHA256) 확인한다. 설정에 적지 않은 값은 보지 않는다."""
    folder = Path(model_dir).expanduser()
    if recipe.model_type is not None:
        actual = json.loads((folder / "config.json").read_text(encoding="utf-8")).get("model_type")
        if actual != recipe.model_type:
            raise SystemExit(f"모델 종류가 설정과 다르다: {folder} {actual} != {recipe.directory} {recipe.model_type}")
    for name, expected in (("tokenizer.json", recipe.tokenizer_sha256),
                           ("chat_template.jinja", recipe.official_template_sha256)):
        if expected is None:
            continue
        actual = file_sha256(folder / name) if (folder / name).is_file() else "파일 없음"
        if actual != expected:
            raise SystemExit(f"{name}의 SHA256이 설정과 다르다: {actual} != {expected}")


def _tokens(tokenizer, text: str) -> list[str]:
    return tokenizer.convert_ids_to_tokens(tokenizer.encode(text, add_special_tokens=False))


def rule_differences(tokenizer, official, text: str) -> list[str]:
    """text를 tokenizer가 공식 파일과 다르게 자르는 곳. 같으면 빈 목록.

    두 자리 이상 숫자마다 따로 견줘 어느 숫자가 어떻게 갈렸는지 적고, 숫자마다 한 글자씩 잘렸으면 그렇다고 적는다.
    숫자가 아닌 곳만 다르면 글 전체의 토큰 수를 적는다.
    """
    if tokenizer.encode(text, add_special_tokens=False) == official.encode(text, add_special_tokens=False).ids:
        return []
    differences = []
    split_runs = []
    for run in dict.fromkeys(DIGIT_RUN.findall(text)):
        ours, theirs = _tokens(tokenizer, run), official.encode(run, add_special_tokens=False).tokens
        if ours != theirs:
            differences.append(f"'{run}' 학습 {ours} / 공식 {theirs}")
            split_runs.append(len(ours) == len(run))
    if split_runs and all(split_runs):
        differences.append("숫자를 한 글자씩 자르는 규칙이 붙었다(모델 종류별 토크나이저 클래스가 불렸는지 본다)")
    if not differences:
        ours = len(tokenizer.encode(text, add_special_tokens=False))
        theirs = len(official.encode(text, add_special_tokens=False).ids)
        differences.append(f"{text!r} 학습 {ours}토큰 / 공식 {theirs}토큰(정규화나 사전 분리 규칙이 다르다)")
    return differences


def check_chat_template(tokenizer, official, recipe: TrainRecipe | None = None) -> None:
    """원본 채팅 틀이 서빙(Ollama) 틀과 같은 입력을 만드는지, 끝 토큰이 한 토큰인지, 숫자가 든 글을 공식
    tokenizer.json과 같게 자르는지 확인한다. official은 공식 파일을 그대로 읽은 tokenizers.Tokenizer다."""
    recipe = recipe or load_recipe()
    hello_ids = input_ids_of(tokenizer.apply_chat_template([{"role": "user", "content": "안녕하세요"}],
                                                           add_generation_prompt=True, tokenize=True))
    if len(hello_ids) != recipe.expected_hello_tokens:
        raise SystemExit(f"채팅 틀 확인 실패: '안녕하세요'가 {len(hello_ids)}토큰(서빙 틀은 {recipe.expected_hello_tokens}토큰)")
    if len(tokenizer.encode(recipe.eos_token, add_special_tokens=False)) != 1:
        raise SystemExit(f"끝 토큰 {recipe.eos_token}이 한 토큰이 아니다")
    for text in RULE_PROBES:
        messages = [{"role": "user", "content": text}, {"role": "assistant", "content": text}]
        ours = input_ids_of(tokenizer.apply_chat_template(messages, tokenize=True))
        expected = official.encode(tokenizer.apply_chat_template(messages, tokenize=False), add_special_tokens=False).ids
        if ours != expected:
            details = "; ".join(rule_differences(tokenizer, official, text))
            raise SystemExit(f"자르는 규칙 확인 실패: 채팅 틀을 씌운 글이 학습 {len(ours)}토큰, 공식 tokenizer.json "
                             f"{len(expected)}토큰. {details}")


def use_training_template(tokenizer, recipe: TrainRecipe) -> None:
    """학습 틀이 서빙 입력과 같은지 확인하고 토크나이저의 채팅 틀로 바꿔 끼운다.

    TRL은 프롬프트만 감싼 글과 답까지 감싼 글이 갈라지는 곳부터를 답으로 본다. 답이 있을 때 답 자리의 글을 바꾸는 공식 틀이면
    서빙 때 보는 입력의 끝이 학습에서 빠지므로, 프롬프트 뒤에 답과 끝 토큰만 이어지는 틀을 따로 둔다.
    """
    template = recipe.chat_template.read_text(encoding="utf-8")
    eos_id = tokenizer.encode(recipe.eos_token, add_special_tokens=False)
    for text in RULE_PROBES:
        prompt = [{"role": "user", "content": text}]
        served = input_ids_of(tokenizer.apply_chat_template(prompt, add_generation_prompt=True, tokenize=True))
        trained = input_ids_of(tokenizer.apply_chat_template(prompt, add_generation_prompt=True, tokenize=True,
                                                             chat_template=template))
        if trained != served:
            raise SystemExit(f"학습 틀의 프롬프트가 공식 틀과 다르다: 학습 {len(trained)}토큰, 공식 {len(served)}토큰")
        whole = input_ids_of(tokenizer.apply_chat_template(prompt + [{"role": "assistant", "content": text}], tokenize=True,
                                                           chat_template=template))
        if whole != served + tokenizer.encode(text, add_special_tokens=False) + eos_id:
            raise SystemExit("학습 틀이 프롬프트 뒤에 답과 끝 토큰만 잇지 않는다(서빙 때 보는 입력과 달라진다)")
    tokenizer.chat_template = template


def check_saved_rules(tokenizer, official) -> None:
    """학습 결과(어댑터 폴더)에 함께 저장될 tokenizer.json이 공식 파일과 같게 자르는지 확인한다."""
    from tokenizers import Tokenizer
    with tempfile.TemporaryDirectory() as folder:
        tokenizer.save_pretrained(folder)
        saved = Tokenizer.from_file(str(Path(folder) / "tokenizer.json"))
    for text in RULE_PROBES:
        if saved.encode(text, add_special_tokens=False).ids != official.encode(text, add_special_tokens=False).ids:
            raise SystemExit(f"저장할 tokenizer.json이 공식 파일과 다르게 자른다: {text!r}")

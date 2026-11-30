"""모델 설정(recipe.env) 읽기와 학습 대상 층 고르기. 학습 라이브러리 없이 돈다."""
from __future__ import annotations

import subprocess
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from model_recipe import MODELS_DIR, load_recipe, read_env  # noqa: E402

GEMMA = MODELS_DIR / "gemma4-12b"
FULL_PINS = "TOKENIZER_SHA256=AB\nTRAIN_CHAT_TEMPLATE=t.jinja\nTRAIN_OFFICIAL_TEMPLATE_SHA256=CD\n"
BASE = "EXPECTED_PROMPT_TOKENS=7\nTRAIN_EOS_TOKEN='<끝>'\nTRAIN_LORA_TARGETS=all-linear\nTRAIN_MERGE=gpu\n"


def write_recipe(folder: Path, text: str) -> Path:
    (folder / "recipe.env").write_text(text, encoding="utf-8")
    return folder


def linear_names() -> list[str]:
    """Gemma 4 12B의 선형 층 이름(원본 설정에서 나열한 것과 같은 모양). 여섯째마다 있는 전체 주의 층에는 v_proj가 없다."""
    names = []
    for layer in range(48):
        parts = ["self_attn.q_proj", "self_attn.k_proj", "self_attn.o_proj", "mlp.gate_proj", "mlp.up_proj", "mlp.down_proj"]
        if layer % 6 != 5:
            parts.append("self_attn.v_proj")
        names += [f"model.language_model.layers.{layer}.{part}" for part in parts]
    return names + ["model.embed_vision.patch_dense", "model.embed_vision.multimodal_embedder.embedding_projection",
                    "model.embed_audio.embedding_projection", "lm_head"]


def test_default_recipe_keeps_ax_training_settings():
    recipe = load_recipe()

    assert (recipe.eos_token, recipe.expected_hello_tokens) == ("<|im_end|>", 6)
    assert (recipe.lora_targets, recipe.lora_modules, recipe.merge) == ("all-linear", None, "gpu")
    assert recipe.attention == "model"  # 주의 계산을 바꾸지 않는다
    # A.X는 파일을 고정하지 않고 원본 틀로 학습한다
    assert (recipe.model_type, recipe.vocab_size, recipe.tokenizer_sha256, recipe.chat_template) == (None,) * 4


def test_gemma_recipe_trains_only_text_layers():
    recipe = load_recipe(GEMMA)
    chosen = recipe.lora_target_names(linear_names())

    assert len(chosen) == recipe.lora_modules == 328
    assert all(".language_model.layers." in name for name in chosen)
    assert not any("embed_vision" in name or "embed_audio" in name or name == "lm_head" for name in chosen)
    # 같은 이름의 층이 그림 쪽에 있거나 이름 뒤에 다른 말이 붙으면 잡지 않는다
    assert recipe.lora_target_names(["model.vision_tower.layers.0.self_attn.q_proj", f"{chosen[0]}.base_layer"]) == []
    # PEFT는 원본 이름 앞에 다른 말이 붙은 이름도 본다
    assert recipe.lora_target_names([f"base.{chosen[0]}"]) == [f"base.{chosen[0]}"]


def test_gemma_recipe_pins_files_and_serving_values():
    recipe = load_recipe(GEMMA)

    assert (recipe.eos_token, recipe.expected_hello_tokens, recipe.vocab_size) == ("<turn|>", 14, 262144)
    assert (recipe.model_type, recipe.merge, recipe.attention) == ("gemma4_unified", "stream", "block_sliding")
    assert recipe.chat_template.is_file() and len(recipe.tokenizer_sha256) == len(recipe.official_template_sha256) == 64
    modelfile = (GEMMA / "Modelfile.tmpl").read_text(encoding="utf-8")
    # 이름으로 틀을 고르는 renderer 'gemma4'는 등록 이름에 12b가 없으면 빈 사고 칸을 빼므로 큰 모델용을 못 박는다
    assert "RENDERER gemma4-large" in modelfile.splitlines() and f'stop "{recipe.eos_token}"' in modelfile


@pytest.mark.parametrize("folder", ["ax40light", "gemma4-12b"])
def test_recipe_reads_the_same_as_shell_source(folder):
    path = MODELS_DIR / folder / "recipe.env"
    for key, value in read_env(path).items():
        shell = subprocess.run(["bash", "-c", f'source "$0"; printf %s "${{{key}}}"', str(path)], capture_output=True, text=True)
        assert shell.stdout == value, key


def test_lora_module_count_mismatch_stops(tmp_path):
    recipe = load_recipe(write_recipe(tmp_path, BASE + "TRAIN_LORA_MODULES=3\n"))

    recipe.check_lora_modules(["a", "b", "c"])
    with pytest.raises(SystemExit, match="4개"):
        recipe.check_lora_modules(["a", "b", "c", "d"])
    load_recipe().check_lora_modules(["a"] * 5)  # 수를 적지 않은 모델은 보지 않는다


@pytest.mark.parametrize("text, message", [
    (BASE.replace("TRAIN_MERGE=gpu", ""), "TRAIN_MERGE"),
    (BASE.replace("TRAIN_MERGE=gpu", "TRAIN_MERGE=cpu"), "gpu, stream"),
    (BASE + "TRAIN_ATTENTION=other\n", "model, block_sliding"),
    (BASE + "TRAIN_CHAT_TEMPLATE=t.jinja\n", "함께 둔다"),
    (BASE + FULL_PINS.replace("TOKENIZER_SHA256=AB\n", ""), "함께 둔다"),
    (BASE + FULL_PINS.replace("TRAIN_CHAT_TEMPLATE=t.jinja\n", ""), "함께 둔다"),
])
def test_incomplete_recipe_stops(tmp_path, text, message):
    with pytest.raises(SystemExit, match=message):
        load_recipe(write_recipe(tmp_path, text))


def test_missing_recipe_stops(tmp_path):
    with pytest.raises(SystemExit, match="없다"):
        load_recipe(tmp_path)


def test_tokenizer_hash_alone_does_not_pin(tmp_path):
    # AI 서버가 쓰는 해시만 있는 설정(지금 A.X)은 학습 확인이 늘지 않는다
    assert load_recipe(write_recipe(tmp_path, BASE + "TOKENIZER_SHA256=ab\n")).tokenizer_sha256 is None
    assert load_recipe(write_recipe(tmp_path, BASE + FULL_PINS)).tokenizer_sha256 == "ab"

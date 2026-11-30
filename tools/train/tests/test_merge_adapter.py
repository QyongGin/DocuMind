"""합친 폴더의 가중치 밖 파일을 원본으로 되돌리기(이슈 #223). 학습 라이브러리 없이 돈다."""
from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from merge_adapter import adapter_targets, lora_scale, merge_stream, restore_original_files, weight_names  # noqa: E402

WEIGHTS = {"model.embed_tokens.weight": "model-00001.safetensors", "lm_head.weight": "model-00002.safetensors"}


def write_folder(folder: Path, files: dict[str, str], weights: dict[str, str]) -> Path:
    folder.mkdir()
    (folder / "model.safetensors.index.json").write_text(json.dumps({"weight_map": weights}), encoding="utf-8")
    for name, text in files.items():
        (folder / name).write_text(text, encoding="utf-8")
    return folder


def test_restore_original_files_keeps_original_config_and_tokenizer(tmp_path):
    original = write_folder(tmp_path / "base", {
        "config.json": '{"rope_theta": 1000000}',
        "tokenizer_config.json": '{"additional_special_tokens": ["<|user|>"]}',
        "vocab.json": "{}", "merges.txt": "#merges", "LICENSE": "Apache-2.0",
    }, WEIGHTS)
    # Transformers 5로 다시 저장한 모양: RoPE 값이 다른 칸 안으로, 특수 토큰이 목록으로, 채팅 틀이 따로 있다
    merged = write_folder(tmp_path / "merged", {
        "config.json": '{"rope_parameters": {"rope_theta": 1000000}}',
        "tokenizer_config.json": '{"extra_special_tokens": ["<|user|>"]}',
        "chat_template.jinja": "{{ messages }}",
    }, WEIGHTS)

    restore_original_files(original, merged)

    for name in ("config.json", "tokenizer_config.json", "vocab.json", "merges.txt", "LICENSE"):
        assert (merged / name).read_text(encoding="utf-8") == (original / name).read_text(encoding="utf-8")
    assert not (merged / "chat_template.jinja").exists()


def test_restore_original_files_stops_when_weight_names_differ(tmp_path):
    original = write_folder(tmp_path / "base", {"config.json": "{}"}, WEIGHTS)
    merged = write_folder(tmp_path / "merged", {"config.json": "{}"}, {"model.embed_tokens.weight": "model-00001.safetensors"})

    with pytest.raises(SystemExit):
        restore_original_files(original, merged)


def test_restore_keeps_chat_template_file_of_the_original(tmp_path):
    original = write_folder(tmp_path / "base", {"config.json": "{}", "chat_template.jinja": "원본 틀"}, WEIGHTS)
    merged = write_folder(tmp_path / "merged", {"config.json": "{}", "chat_template.jinja": "학습 틀"}, WEIGHTS)

    restore_original_files(original, merged)

    assert (merged / "chat_template.jinja").read_text(encoding="utf-8") == "원본 틀"


LORA = {"peft_type": "LORA", "r": 16, "lora_alpha": 32, "bias": "none", "use_dora": False, "modules_to_save": None,
        "rank_pattern": {}, "alpha_pattern": {}}
Q_PROJ = "base_model.model.model.language_model.layers.0.self_attn.q_proj.lora_{}.weight"


def test_lora_scale_is_alpha_over_rank():
    assert lora_scale(LORA) == 2.0
    assert lora_scale(LORA | {"use_rslora": True}) == 8.0


@pytest.mark.parametrize("odd", [{"use_dora": True}, {"bias": "all"}, {"modules_to_save": ["lm_head"]},
                                 {"rank_pattern": {"q_proj": 8}}, {"alpha_pattern": {"q_proj": 8}}, {"peft_type": "LOHA"}])
def test_lora_scale_stops_on_adapter_it_cannot_merge(odd):
    with pytest.raises(SystemExit):
        lora_scale(LORA | odd)


def test_adapter_targets_map_to_original_weight_names():
    targets = adapter_targets([Q_PROJ.format("A"), Q_PROJ.format("B")], {"model.language_model.layers.0.self_attn.q_proj.weight"})

    assert targets == {"model.language_model.layers.0.self_attn.q_proj.weight": {"A": Q_PROJ.format("A"), "B": Q_PROJ.format("B")}}


@pytest.mark.parametrize("keys, weights", [
    ([Q_PROJ.format("A")], {"model.language_model.layers.0.self_attn.q_proj.weight"}),
    ([Q_PROJ.format("A"), Q_PROJ.format("B")], {"model.layers.0.self_attn.q_proj.weight"}),
    (["base_model.model.lm_head.weight"], {"lm_head.weight"}),
    ([], {"lm_head.weight"}),
])
def test_adapter_targets_stop_when_names_do_not_match(keys, weights):
    with pytest.raises(SystemExit):
        adapter_targets(keys, weights)


def test_merge_stream_adds_scaled_product_and_keeps_the_rest(tmp_path):
    torch = pytest.importorskip("torch")  # CI에는 PyTorch가 없다. 학습 서버와 맥북에서 돈다
    from safetensors.torch import load_file, save_file

    torch.manual_seed(0)
    base, adapter, out = tmp_path / "base", tmp_path / "adapter", tmp_path / "out"
    base.mkdir()
    adapter.mkdir()
    q = "model.language_model.layers.0.self_attn.q_proj.weight"
    tensors = {q: torch.randn(6, 4).bfloat16(), "model.language_model.norm.weight": torch.randn(4).bfloat16(),
               "model.embed_vision.weight": torch.randn(5, 5).bfloat16()}
    save_file(tensors, str(base / "model.safetensors"))
    a, b = torch.randn(2, 4), torch.randn(6, 2)
    save_file({Q_PROJ.format("A"): a, Q_PROJ.format("B"): b}, str(adapter / "adapter_model.safetensors"))
    (adapter / "adapter_config.json").write_text(json.dumps(LORA | {"r": 2, "lora_alpha": 4}), encoding="utf-8")

    assert merge_stream(base, adapter, out, max_shard_bytes=60) == 1

    assert weight_names(out) == weight_names(base)
    index = json.loads((out / "model.safetensors.index.json").read_text(encoding="utf-8"))["weight_map"]
    merged = {}
    for name in sorted(set(index.values())):
        merged |= load_file(str(out / name))
    assert len(set(index.values())) > 1 and merged.keys() == index.keys()
    assert torch.equal(merged[q], (tensors[q].float() + 2.0 * b @ a).bfloat16())
    for name in tensors.keys() - {q}:
        assert torch.equal(merged[name], tensors[name]) and merged[name].dtype == torch.bfloat16

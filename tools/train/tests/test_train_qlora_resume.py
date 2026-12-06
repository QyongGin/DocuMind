"""이어 학습(--adapter, 이슈 #390)을 작은 가짜 모델로: 저장한 어댑터를 그대로 이어 받아 학습하고, 이어 학습한 어댑터를
merge_adapter.py가 받는지 본다. PyTorch, PEFT, TRL이 있어야 돈다(CI에는 없어 건너뛴다). 4비트 양자화는 GPU가 있어야 해서
여기서는 빼고 학습 서버의 4걸음 연기 시험으로 본다."""
from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest

torch = pytest.importorskip("torch")
pytest.importorskip("peft")
pytest.importorskip("trl")

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from merge_adapter import merge_stream  # noqa: E402
from train_qlora import check_start_adapter, load_start_model, parse_args  # noqa: E402

TARGETS = r".*\.layers\.\d+\.(self_attn\.(q|v)_proj|mlp\.down_proj)"


class Recipe:
    lora_targets = TARGETS


def tiny_model(folder: Path) -> Path:
    from transformers import LlamaConfig, LlamaForCausalLM

    torch.manual_seed(0)
    config = LlamaConfig(vocab_size=64, hidden_size=16, intermediate_size=32, num_hidden_layers=2, num_attention_heads=2,
                         num_key_value_heads=2, max_position_embeddings=32, architectures=["LlamaForCausalLM"])
    LlamaForCausalLM(config).save_pretrained(folder)
    return folder


def start_adapter(model_dir: Path, folder: Path) -> Path:
    """첫 학습이 남긴 것과 같은 모양의 어댑터. B가 0이면 이어 받았는지 알 수 없어 값을 채운다."""
    from peft import LoraConfig, get_peft_model
    from transformers import AutoModelForCausalLM

    model = get_peft_model(AutoModelForCausalLM.from_pretrained(model_dir),
                           LoraConfig(r=4, lora_alpha=8, lora_dropout=0.05, target_modules=TARGETS, task_type="CAUSAL_LM"))
    torch.manual_seed(1)
    with torch.no_grad():
        for name, parameter in model.named_parameters():
            if "lora_" in name:
                parameter.normal_()
    model.save_pretrained(folder)
    return folder


def lora_weights(folder: Path) -> dict:
    from safetensors.torch import load_file
    return load_file(str(folder / "adapter_model.safetensors"))


def test_continued_adapter_starts_from_saved_weights_and_merges(tmp_path):
    model_dir = tiny_model(tmp_path / "base")
    adapter = start_adapter(model_dir, tmp_path / "g8" / "checkpoint-139")
    out = tmp_path / "g9" / "main"
    args = parse_args(["--model", str(model_dir), "--data", "d", "--out", str(out), "--adapter", str(adapter),
                       "--lora-r", "4", "--lora-alpha", "8"])
    record = check_start_adapter(args, Recipe, out)

    model = load_start_model(args.model, record["path"], {"dtype": torch.float32}, None, False, args.seed)

    # 어댑터 가중치에서 시작하고, 학습하는 것은 어댑터뿐이다
    saved = lora_weights(adapter)
    state = {name.replace(".default", ""): value for name, value in model.state_dict().items() if "lora_" in name}
    assert set(state) == set(saved) and len(saved) == 2 * 3 * 2  # 층 2개 × 대상 3개 × A·B
    assert all(torch.equal(state[name], saved[name]) for name in saved)
    trainable = [name for name, parameter in model.named_parameters() if parameter.requires_grad]
    assert trainable and all("lora_" in name for name in trainable) and len(trainable) == len(saved)

    # 한 걸음 학습하고 결과 폴더의 adapter에 저장한다(trainer.save_model이 하는 일)
    optimizer = torch.optim.SGD([parameter for parameter in model.parameters() if parameter.requires_grad], lr=0.1)
    ids = torch.tensor([[1, 5, 9, 13, 17, 21]])
    model(input_ids=ids, labels=ids).loss.backward()
    optimizer.step()
    model.save_pretrained(out / "adapter")

    continued = lora_weights(out / "adapter")
    assert set(continued) == set(saved)
    assert any(not torch.equal(continued[name], saved[name]) for name in saved)
    config = json.loads((out / "adapter" / "adapter_config.json").read_text(encoding="utf-8"))
    assert (config["r"], config["lora_alpha"], config["target_modules"]) == (4, 8, TARGETS)
    assert Path(config["base_model_name_or_path"]).resolve() == model_dir.resolve()

    # merge_adapter.py의 텐서 하나씩 합치기가 이어 학습한 어댑터를 그대로 받는다
    assert merge_stream(model_dir, out / "adapter", tmp_path / "merged") == 6

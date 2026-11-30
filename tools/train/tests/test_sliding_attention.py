"""창 주의 덩이 계산이 전체 계산과 같은 값인지. PyTorch가 없는 CI에서는 건너뛰고 학습 서버와 맥북에서 돈다."""
from __future__ import annotations

import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

torch = pytest.importorskip("torch")
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from sliding_attention import block_sliding_attention, no_mask, use_block_sliding  # noqa: E402

WINDOW = 8
CAUSAL = SimpleNamespace(is_causal=True)


def states(length: int, heads: int = 4, kv_heads: int = 2, dim: int = 6):
    torch.manual_seed(length)
    return tuple(torch.randn(1, count, length, dim, dtype=torch.float64, requires_grad=True) for count in (heads, kv_heads, kv_heads))


def full_attention(query, key, value, window):
    """가리개를 씌운 전체 계산(기준). i번째 토큰은 i-window+1부터 i까지 본다."""
    length = query.shape[2]
    row, column = torch.arange(length)[:, None], torch.arange(length)[None]
    visible = (column <= row) & (column > row - (window or length))
    key, value = key.repeat_interleave(2, 1), value.repeat_interleave(2, 1)
    output = torch.nn.functional.scaled_dot_product_attention(query, key, value, attn_mask=visible[None, None], scale=1.0)
    return output.transpose(1, 2)


@pytest.mark.parametrize("window", [WINDOW, None])
@pytest.mark.parametrize("length", [1, 7, 8, 9, 15, 16, 17, 24, 41])
def test_values_and_gradients_match_full_attention(length, window):
    ours, theirs = states(length), states(length)
    out = block_sliding_attention(CAUSAL, *ours, None, scaling=1.0, sliding_window=window)[0]
    expected = full_attention(*theirs, window)
    weight = torch.randn_like(out)
    (out * weight).sum().backward()
    (expected * weight).sum().backward()

    assert torch.allclose(out, expected, atol=1e-12, rtol=0)
    for a, b in zip(ours, theirs):
        assert torch.allclose(a.grad, b.grad, atol=1e-11, rtol=0)


def test_tokens_outside_the_window_do_not_matter():
    query, key, value = (tensor.detach() for tensor in states(30))
    base = block_sliding_attention(CAUSAL, query, key, value, None, scaling=1.0, sliding_window=WINDOW)[0]
    key2, value2 = key.clone(), value.clone()
    key2[:, :, 10], value2[:, :, 10] = 5.0, 5.0
    changed = block_sliding_attention(CAUSAL, query, key2, value2, None, scaling=1.0, sliding_window=WINDOW)[0]

    moved = [i for i in range(30) if not torch.equal(base[0, i], changed[0, i])]
    assert moved == list(range(10, 10 + WINDOW))


@pytest.mark.parametrize("change", ["mask", "batch", "cache", "bidirectional"])
def test_stops_where_the_shortcut_is_not_valid(change):
    query, key, value = (tensor.detach() for tensor in states(20))
    module, mask = CAUSAL, None
    if change == "mask":
        mask = torch.ones(1, 1, 20, 20, dtype=torch.bool)
    elif change == "batch":
        query, key, value = (tensor.repeat(2, 1, 1, 1) for tensor in (query, key, value))
    elif change == "cache":
        query = query[:, :, -1:]
    else:
        module = SimpleNamespace(is_causal=False)
    with pytest.raises(ValueError):
        block_sliding_attention(module, query, key, value, mask, scaling=1.0, sliding_window=WINDOW)


def test_padding_stops_before_attention():
    assert no_mask(attention_mask=torch.ones(1, 5)) is None and no_mask() is None
    with pytest.raises(ValueError, match="패딩"):
        no_mask(attention_mask=torch.tensor([[0, 1, 1]]))


@pytest.fixture(scope="module")
def tiny_model():
    """Gemma 4와 같은 모양(창 주의 다섯 층, 전체 주의 한 층)의 작은 무작위 모델."""
    from transformers import AutoModelForCausalLM
    from transformers.models.gemma4_unified.configuration_gemma4_unified import Gemma4UnifiedConfig

    torch.manual_seed(0)
    config = Gemma4UnifiedConfig(text_config={
        "hidden_size": 32, "intermediate_size": 64, "num_hidden_layers": 6, "num_attention_heads": 4, "num_key_value_heads": 2,
        "num_global_key_value_heads": 1, "head_dim": 8, "global_head_dim": 16, "vocab_size": 200,
        "vocab_size_per_layer_input": 200, "hidden_size_per_layer_input": 0, "sliding_window": WINDOW,
        "num_kv_shared_layers": 0, "attention_k_eq_v": True, "use_bidirectional_attention": "vision",
        "layer_types": ["sliding_attention"] * 5 + ["full_attention"],
        "rope_parameters": {"full_attention": {"rope_type": "proportional", "partial_rotary_factor": 0.25, "rope_theta": 1e6},
                            "sliding_attention": {"rope_type": "default", "rope_theta": 1e4}},
    }, vision_config=None, audio_config=None)
    return AutoModelForCausalLM.from_config(config).double().eval()


@pytest.mark.parametrize("length", [5, 8, 23, 40])
def test_tiny_model_gives_the_same_logits(tiny_model, length):
    ids = torch.randint(5, 190, (1, length))
    inputs = {"input_ids": ids, "attention_mask": torch.ones_like(ids), "use_cache": False}
    with torch.no_grad():
        tiny_model.set_attn_implementation("sdpa")
        expected = tiny_model(**inputs).logits
        use_block_sliding(tiny_model)
        ours = tiny_model(**inputs).logits
        wrong = {**inputs, "attention_mask": torch.cat([torch.zeros(1, 1), torch.ones(1, length - 1)], 1).long()}
        with pytest.raises(ValueError, match="패딩"):
            tiny_model(**wrong)

    assert tiny_model.config._attn_implementation == "block_sliding"
    assert torch.allclose(ours, expected, atol=1e-6, rtol=0)

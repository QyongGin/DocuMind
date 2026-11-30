"""창 주의(sliding window attention)를 창에 드는 칸만 계산한다. 값은 sdpa와 같고 시간은 길이에 비례한다.

창 주의 층은 토큰마다 앞의 창(자기 포함 sliding_window개)만 본다. sdpa는 전체 길이 × 전체 길이를 계산하고 창 밖을 가리개로 덮어,
긴 글에서 계산 대부분을 버린다. 글을 창 크기 덩이로 자르면 토큰이 볼 수 있는 칸은 앞 덩이와 자기 덩이 안에만 있으므로 그
두 덩이에서만 계산한다. 창이 없는 층과 글이 창보다 짧을 때는 가리개 없이 인과 주의(is_causal)로 부른다.

가리개를 만들지 않으므로 묶음 1, 패딩 없음, 캐시 없음일 때만 쓴다(지도 학습의 학습과 검증). 다르면 계산하지 않고 멈춘다.
"""
from __future__ import annotations

BLOCK_SLIDING = "block_sliding"


def no_mask(*args, attention_mask=None, **kwargs):
    """Transformers가 부르는 가리개 만들기 자리. 패딩이 있으면 이 계산을 쓸 수 없어 멈춘다."""
    if attention_mask is not None and not bool(attention_mask.all()):
        raise ValueError("패딩이 있는 입력에는 창 주의 덩이 계산을 쓸 수 없다")
    return None


def block_sliding_attention(module, query, key, value, attention_mask, dropout=0.0, scaling=None, sliding_window=None,
                            **kwargs):
    """Transformers 주의 계산 자리(AttentionInterface)에 맞춘 함수. query, key, value는 (묶음, 머리, 길이, 차원)."""
    import torch
    from torch.nn.functional import pad, scaled_dot_product_attention

    if attention_mask is not None or query.shape[0] != 1 or query.shape[2] != key.shape[2]:
        raise ValueError("창 주의 덩이 계산은 묶음 1, 가리개 없음, 캐시 없음일 때만 쓴다")
    if not getattr(module, "is_causal", True):
        raise ValueError("뒤 토큰도 보는 층에는 창 주의 덩이 계산을 쓸 수 없다")
    groups = query.shape[1] // key.shape[1]
    if groups > 1:
        key, value = key.repeat_interleave(groups, dim=1), value.repeat_interleave(groups, dim=1)
    length, window = query.shape[2], sliding_window
    if window is None or length <= window:
        output = scaled_dot_product_attention(query, key, value, dropout_p=dropout, is_causal=True, scale=scaling)
        return output.transpose(1, 2).contiguous(), None

    blocks = -(-length // window)
    heads = query.shape[1]
    # 끝에 붙인 빈칸은 앞 토큰이 볼 수 없는 자리(뒤쪽)라 값에 들지 않고, 마지막에 잘라 낸다
    query, key, value = (
        pad(tensor, (0, 0, 0, blocks * window - length))[0].reshape(heads, blocks, window, -1).transpose(0, 1)
        for tensor in (query, key, value))
    first = scaled_dot_product_attention(query[:1], key[:1], value[:1], dropout_p=dropout, is_causal=True, scale=scaling)
    row = torch.arange(window, device=query.device)[:, None] + window
    column = torch.arange(2 * window, device=query.device)[None]
    visible = (column <= row) & (column > row - window)
    key, value = (torch.cat([tensor[:-1], tensor[1:]], dim=2) for tensor in (key, value))
    rest = scaled_dot_product_attention(query[1:], key, value, attn_mask=visible[None, None], dropout_p=dropout, scale=scaling)
    output = torch.cat([first, rest]).transpose(0, 1).reshape(1, heads, blocks * window, -1)[:, :, :length]
    return output.transpose(1, 2).contiguous(), None


def use_block_sliding(model) -> None:
    """모델의 주의 계산을 창 주의 덩이 계산으로 바꾼다."""
    from transformers import AttentionInterface
    from transformers.masking_utils import AttentionMaskInterface

    AttentionInterface.register(BLOCK_SLIDING, block_sliding_attention)
    AttentionMaskInterface.register(BLOCK_SLIDING, no_mask)
    model.set_attn_implementation(BLOCK_SLIDING)

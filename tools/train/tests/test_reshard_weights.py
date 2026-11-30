"""파일 하나짜리 가중치를 조각으로 나누기. 값이 바이트까지 같은지 본다. PyTorch 없이 돈다."""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

import numpy as np
import pytest
from safetensors.numpy import load_file, save_file

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from merge_adapter import weight_names  # noqa: E402
from reshard_weights import plan_shards, reshard  # noqa: E402

TENSORS = {f"model.layers.{n}.weight": np.arange(n, n + 50, dtype=np.float32) for n in range(5)} | {
    "model.norm.weight": np.ones(3, dtype=np.float16)}


@pytest.fixture()
def model_dir(tmp_path) -> Path:
    folder = tmp_path / "model"
    folder.mkdir()
    save_file(TENSORS, str(folder / "model.safetensors"))
    (folder / "config.json").write_text('{"model_type": "gana"}', encoding="utf-8")
    (folder / ".cache").mkdir()
    return folder


def test_shards_hold_the_same_bytes_and_files(model_dir, tmp_path):
    out = tmp_path / "out"
    names = reshard(model_dir, out, max_bytes=450)

    merged = {}
    for name in names:
        shard = load_file(str(out / name))
        assert sum(tensor.nbytes for tensor in shard.values()) <= 450
        merged |= shard
    assert len(names) > 1 and merged.keys() == TENSORS.keys() == weight_names(out)
    for key, tensor in TENSORS.items():
        assert merged[key].dtype == tensor.dtype and merged[key].tobytes() == tensor.tobytes()
    assert (out / "config.json").read_text(encoding="utf-8") == '{"model_type": "gana"}'
    assert not (out / "model.safetensors").exists()
    record = json.loads((out / "reshard.json").read_text(encoding="utf-8"))
    assert record["sha256"] == hashlib.sha256((model_dir / "model.safetensors").read_bytes()).hexdigest()


def test_one_big_tensor_gets_its_own_shard():
    header = {"a": {"data_offsets": [0, 10]}, "big": {"data_offsets": [10, 110]}, "b": {"data_offsets": [110, 120]}}

    assert plan_shards(header, 50) == [["a"], ["big"], ["b"]]
    assert plan_shards(header, 120) == [["a", "big", "b"]]


def test_reshard_stops_on_sharded_source_or_used_folder(model_dir, tmp_path):
    (model_dir / "model.safetensors.index.json").write_text("{}", encoding="utf-8")
    with pytest.raises(SystemExit, match="하나짜리"):
        reshard(model_dir, tmp_path / "out")
    (model_dir / "model.safetensors.index.json").unlink()
    used = tmp_path / "used"
    used.mkdir()
    (used / "x").write_text("", encoding="utf-8")
    with pytest.raises(SystemExit, match="비어 있지"):
        reshard(model_dir, used)


def test_short_source_file_stops(model_dir, tmp_path):
    path = model_dir / "model.safetensors"
    path.write_bytes(path.read_bytes()[:-4])
    with pytest.raises(SystemExit, match="짧다"):
        reshard(model_dir, tmp_path / "out")

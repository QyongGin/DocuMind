"""파일 하나짜리 원본 가중치(safetensors)를 여러 조각으로 나눈다. 값은 바이트까지 그대로다.

Transformers는 가중치 파일을 통째로 메모리에 사상(mmap)하는데, RAM 16GB인 학습 서버에서는 파일 하나가 약 24GB면 사상이
거절된다("unable to mmap ... Cannot allocate memory"). 조각이 4GB면 열린다. 서버의 메모리 설정은 바꾸지 않는다.
가중치 밖의 파일은 그대로 복사하고, 원본 파일의 SHA256을 reshard.json에 남긴다. 학습 라이브러리 없이 돌아간다.

사용 예(학습 서버, 저장소의 tools/train에서):
  python reshard_weights.py --model ~/models/gemma-4-12B-it --out ~/models/gemma-4-12B-it-sharded
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import struct
from pathlib import Path

SINGLE_FILE = "model.safetensors"
INDEX_FILE = "model.safetensors.index.json"
BLOCK = 16 * 1024 ** 2
MAX_SHARD_BYTES = 4 * 1000 ** 3


def read_header(path: Path) -> tuple[dict, int]:
    """safetensors 머리(텐서 이름마다 자료형, 모양, 위치)와 데이터가 시작하는 곳."""
    with path.open("rb") as file:
        length = struct.unpack("<Q", file.read(8))[0]
        header = json.loads(file.read(length))
    header.pop("__metadata__", None)
    return header, 8 + length


def plan_shards(header: dict, max_bytes: int) -> list[list[str]]:
    """텐서를 파일에 놓인 순서대로 max_bytes 안에서 묶는다. 텐서 하나가 더 크면 혼자 한 조각이다."""
    shards: list[list[str]] = []
    used = 0
    for name in sorted(header, key=lambda name: header[name]["data_offsets"][0]):
        start, end = header[name]["data_offsets"]
        if not shards or used + end - start > max_bytes:
            shards.append([])
            used = 0
        shards[-1].append(name)
        used += end - start
    return shards


def copy_range(source, target, start: int, size: int) -> None:
    source.seek(start)
    while size:
        block = source.read(min(BLOCK, size))
        if not block:
            raise SystemExit("가중치 파일이 머리에 적힌 것보다 짧다")
        target.write(block)
        size -= len(block)


def reshard(model_dir: Path, out: Path, max_bytes: int = MAX_SHARD_BYTES) -> list[str]:
    """조각 파일들과 색인을 쓰고 나머지 파일을 복사한다. 조각 파일 이름을 돌려준다."""
    source_path = model_dir / SINGLE_FILE
    if not source_path.is_file() or (model_dir / INDEX_FILE).exists():
        raise SystemExit(f"{model_dir}는 {SINGLE_FILE} 하나짜리 원본이 아니다")
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f"{out}가 비어 있지 않다 — 다른 폴더를 주거나 비운다")
    out.mkdir(parents=True, exist_ok=True)
    header, data_start = read_header(source_path)
    shards = plan_shards(header, max_bytes)
    weight_map: dict[str, str] = {}
    with source_path.open("rb") as source:
        for number, names in enumerate(shards, start=1):
            file_name = f"model-{number:05d}-of-{len(shards):05d}.safetensors"
            offset, shard_header = 0, {"__metadata__": {"format": "pt"}}
            for name in names:
                start, end = header[name]["data_offsets"]
                shard_header[name] = {**header[name], "data_offsets": [offset, offset + end - start]}
                offset += end - start
            raw = json.dumps(shard_header, separators=(",", ":")).encode()
            raw += b" " * (-len(raw) % 8)
            with (out / file_name).open("wb") as target:
                target.write(struct.pack("<Q", len(raw)) + raw)
                for name in names:
                    start, end = header[name]["data_offsets"]
                    copy_range(source, target, data_start + start, end - start)
            weight_map.update(dict.fromkeys(names, file_name))
    total = sum(end - start for start, end in (entry["data_offsets"] for entry in header.values()))
    (out / INDEX_FILE).write_text(json.dumps({"metadata": {"total_size": total}, "weight_map": weight_map}, indent=2),
                                  encoding="utf-8")
    for path in model_dir.iterdir():
        if path.is_file() and path.name != SINGLE_FILE:
            shutil.copy(path, out / path.name)
    with source_path.open("rb") as source:
        sha256 = hashlib.file_digest(source, "sha256").hexdigest()
    (out / "reshard.json").write_text(json.dumps({"source": SINGLE_FILE, "sha256": sha256, "shards": len(shards)}),
                                      encoding="utf-8")
    return sorted(set(weight_map.values()))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", required=True, help="파일 하나짜리 원본 모델 폴더")
    parser.add_argument("--out", required=True, help="조각 폴더(비어 있어야 한다)")
    args = parser.parse_args()
    names = reshard(Path(args.model).expanduser(), Path(args.out).expanduser())
    print(f"조각 {len(names)}개: {args.out}")


if __name__ == "__main__":
    main()

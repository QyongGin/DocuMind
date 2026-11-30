#!/usr/bin/env bash
# 공식 원본(Hugging Face, 커밋 고정)을 Ollama에 올릴 4비트 GGUF로 바꾼다(ADR-0036).
#
# 사용법(데스크탑 WSL, 저장소 루트에서): deploy/models/convert.sh deploy/models/ax40light
# 학습한 모델(학습 서버에서 합친 Hugging Face 폴더)은 SOURCE_DIR로 그 폴더를 주면 내려받지 않고 그 폴더를 바꾼다:
#   SOURCE_DIR=~/merged/ax40light-r1 deploy/models/convert.sh deploy/models/ax40light-r1
# 결과: Docker 볼륨 model_work 안 <NAME>/ 폴더에 <NAME>-<QUANT>.gguf, 원본 LICENSE·config.json·tokenizer_config.json,
#       SHA256SUMS, LLAMA_CPP_VERSION. 원본(약 14.5GB)과 16비트 GGUF(약 13.8GB)는 변환 뒤 지운다.
# 시간: 원본 내려받기 포함 약 8분(RTX 4070 Super 데스크탑, 2026-10-01).
#
# 환경값: MODEL_VOLUME(기본 model_work, 절대 경로면 그 폴더), LLAMA_CPP_IMAGE(기본은 아래 고정 판), SOURCE_DIR(내려받는 대신 바꿀 로컬 폴더)
set -euo pipefail

dir=${1:?"모델 폴더를 준다. 예: deploy/models/ax40light"}
# shellcheck source=/dev/null
source "$dir/recipe.env"
: "${NAME:?recipe.env에 NAME이 없다}" "${QUANT:?recipe.env에 QUANT가 없다}"
SOURCE_DIR=${SOURCE_DIR:-}
if [ -z "$SOURCE_DIR" ]; then
  : "${HF_REPO:?recipe.env에 HF_REPO가 없다(학습한 모델이면 SOURCE_DIR를 준다)}" "${HF_REVISION:?recipe.env에 HF_REVISION이 없다}"
elif [ ! -f "$SOURCE_DIR/config.json" ]; then
  echo "SOURCE_DIR에 config.json이 없다: $SOURCE_DIR" >&2
  exit 1
fi

# 변환 도구 판을 고정한다: 같은 원본·같은 도구면 같은 파일(같은 SHA256)이 나온다.
# build 11312(커밋 0c1e57098), 2026-10-01 A.X 변환에 쓴 이미지와 같은 지문.
LLAMA_CPP_IMAGE=${LLAMA_CPP_IMAGE:-ghcr.io/ggml-org/llama.cpp:full-b11312@sha256:f9c7815efe7ac3fddfc4d162f8b353f01752dc61896681810f3a5c430b96c3de}
VOLUME=${MODEL_VOLUME:-model_work}
gguf="$NAME-$QUANT.gguf"

# MODEL_VOLUME가 절대 경로면 그 폴더를 그대로 쓴다(학습 서버에서 결과 파일을 바로 옮길 때)
case "$VOLUME" in
  /*) mkdir -p "$VOLUME" ;;
  *) docker volume create "$VOLUME" > /dev/null ;;
esac
if docker run --rm -v "$VOLUME":/work --entrypoint test "$LLAMA_CPP_IMAGE" -e "/work/$NAME/$gguf" < /dev/null; then
  echo "이미 있음: 볼륨 $VOLUME 의 $NAME/$gguf — 다시 만들려면 그 파일을 먼저 옮기거나 다른 MODEL_VOLUME을 쓴다" >&2
  exit 1
fi

source_mount=()
if [ -n "$SOURCE_DIR" ]; then
  source_mount=(-v "$(cd "$SOURCE_DIR" && pwd)":/src:ro -e SOURCE=/src)
fi
docker run --rm -i -v "$VOLUME":/work ${source_mount[@]+"${source_mount[@]}"} \
  -v "$(cd "${TEMPLATE_DIR:-$dir}" && pwd)":/recipe:ro \
  -e NAME="$NAME" -e HF_REPO="${HF_REPO:-}" -e HF_REVISION="${HF_REVISION:-}" -e QUANT="$QUANT" \
  --entrypoint bash "$LLAMA_CPP_IMAGE" -s <<'INNER'
set -euo pipefail
out=/work/$NAME
mkdir -p "$out"
if [ -n "${SOURCE:-}" ]; then
  src=$SOURCE
else
  python3 - <<'PY'
import os
from huggingface_hub import snapshot_download

snapshot_download(os.environ["HF_REPO"], revision=os.environ["HF_REVISION"],
                  local_dir=f"/work/{os.environ['NAME']}/hf")
PY
  src=$out/hf
fi
du -sh "$src"
# 넘겨줄 때 함께 둘 원본 파일(A.X의 LICENSE에는 Qwen 2.5 고지가 들어 있다)과 변환 확인용 설정.
# 원본 저장소에 LICENSE 파일이 없는 모델은 기반 모델 폴더(recipe.env 옆)에 라이선스 전문을 둔다
license=$src/LICENSE
[ -f "$license" ] || license=/recipe/LICENSE
cp "$license" "$src/config.json" "$src/tokenizer_config.json" "$out/"
# 변환 이미지의 Transformers 4.57은 Transformers 5 형식의 tokenizer_config.json을 다르게 읽는다: extra_special_tokens가 목록이면
# 멈추고, 모델이 따로 둔 특수 토큰 칸(sot_token 등)을 특수 토큰으로 세지 않아 GGUF에서 보통 글자로 잘린다.
# 그런 원본(목록 형식)만 나머지 파일을 링크한 자리에서 두 값을 4.57 형식(이름 붙은 extra_special_tokens)으로 바꿔 읽힌다
staged=$(SRC="$src" python3 - <<'PY'
import json
import os
import pathlib

src = pathlib.Path(os.environ["SRC"])
config = json.loads((src / "tokenizer_config.json").read_text(encoding="utf-8"))
extra = config.get("extra_special_tokens")
if isinstance(extra, list):
    staged = pathlib.Path("/tmp/staged")
    staged.mkdir()
    for path in src.iterdir():
        if path.is_file() and path.name != "tokenizer_config.json":
            (staged / path.name).symlink_to(path)
    common = {"bos_token", "eos_token", "unk_token", "sep_token", "pad_token", "cls_token", "mask_token"}
    named = {key: value for key, value in config.items()
             if key.endswith("_token") and isinstance(value, str) and key not in common}
    named.update({f"extra_special_{number}_token": token for number, token in enumerate(extra)})
    config["extra_special_tokens"] = named
    (staged / "tokenizer_config.json").write_text(json.dumps(config, ensure_ascii=False), encoding="utf-8")
    print(staged)
PY
)
[ -z "$staged" ] || echo "특수 토큰 설정을 Transformers 4.57 형식으로 바꿔 읽는다: $staged"
# 아래 명령들은 표준 입력을 막는다: 이 스크립트 자체가 표준 입력으로 들어오고 있어, 읽으면 뒤 줄을 먹는다
python3 /app/convert_hf_to_gguf.py "${staged:-$src}" --outtype bf16 --outfile "$out/$NAME-bf16.gguf" < /dev/null
rm -rf "$out/hf"
/app/llama-quantize "$out/$NAME-bf16.gguf" "$out/$NAME-$QUANT.gguf" "$QUANT" < /dev/null
rm -f "$out/$NAME-bf16.gguf"
{ /app/llama-cli --version 2>&1 < /dev/null || true; } | grep -E "^(version|built with)" > "$out/LLAMA_CPP_VERSION" || true
cd "$out" && sha256sum "$NAME-$QUANT.gguf" > SHA256SUMS
ls -la "$out"
INNER

actual=$(docker run --rm -v "$VOLUME":/work --entrypoint cat "$LLAMA_CPP_IMAGE" "/work/$NAME/SHA256SUMS" < /dev/null | cut -d' ' -f1)
echo "SHA256 $actual  $gguf"
if [ -n "${EXPECTED_SHA256:-}" ]; then
  if [ "$actual" = "$EXPECTED_SHA256" ]; then
    echo "모델 대장의 SHA256과 같다"
  else
    echo "모델 대장의 SHA256($EXPECTED_SHA256)과 다르다 — 원본 커밋·변환 도구 판을 확인한다" >&2
    exit 1
  fi
fi

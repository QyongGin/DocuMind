"""학습 파일의 길이를 그 모델의 토크나이저로 다시 세어, 학습 최대 길이와 서빙 문맥을 넘는 예시를 알려 준다.

같은 글도 모델마다 토큰 수가 다르다. 기반 모델을 바꾸면 최대 길이를 이 값으로 다시 정한다. 가중치 없이 토크나이저 파일
(tokenizer.json, tokenizer_config.json, config.json, 채팅 틀)만 있으면 되고, 학습과 같은 확인과 같은 틀로 센다.
넘는 예시가 있으면 종료 코드 1이다.

사용 예(저장소의 tools/train에서):
  python check_lengths.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it --data ~/data/round.jsonl \
    --max-length 16384 --num-ctx 17408 --num-predict 512
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from data import load_examples
from model_recipe import DEFAULT_RECIPE_DIR, load_recipe
from official_tokenizer import input_ids_of, load_tokenizer


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", required=True, help="토크나이저 파일이 있는 모델 폴더")
    parser.add_argument("--recipe", default=str(DEFAULT_RECIPE_DIR), help="모델 설정 폴더(deploy/models/<모델>)")
    parser.add_argument("--data", required=True, help="학습 파일(JSONL)")
    parser.add_argument("--max-length", type=int, required=True, help="학습 최대 길이(프롬프트와 답)")
    parser.add_argument("--num-ctx", type=int, default=0, help="서빙 문맥. 주면 프롬프트와 답 상한이 이 안인지도 본다")
    parser.add_argument("--num-predict", type=int, default=512, help="서빙 답 상한")
    return parser.parse_args(argv)


def measure(tokenizer, examples: list[dict]) -> list[dict]:
    """예시마다 학습 길이(프롬프트와 답, 끝 토큰 포함)와 서빙 프롬프트 길이."""
    rows = []
    for example in examples:
        whole = input_ids_of(tokenizer.apply_chat_template(example["messages"], tokenize=True))
        prompt = input_ids_of(tokenizer.apply_chat_template(example["messages"][:1], add_generation_prompt=True, tokenize=True))
        rows.append({"id": example["id"], "total": len(whole), "prompt": len(prompt)})
    return rows


def over_limits(rows: list[dict], max_length: int, num_ctx: int = 0, num_predict: int = 512) -> list[dict]:
    """학습 최대 길이를 넘거나, 서빙에서 프롬프트와 답 상한이 문맥을 넘는 예시."""
    return [row for row in rows
            if row["total"] > max_length or (num_ctx and row["prompt"] + num_predict > num_ctx)]


def main() -> int:
    args = parse_args()
    recipe = load_recipe(args.recipe)
    tokenizer = load_tokenizer(args.model, recipe)
    rows = measure(tokenizer, load_examples(Path(args.data).expanduser()))
    totals = sorted(row["total"] for row in rows)
    print(f"{recipe.directory.name}: 예시 {len(rows)}개, 토큰 중앙 {totals[len(totals) // 2]}, "
          f"95% {totals[int(len(totals) * 0.95)]}, 최대 {totals[-1]}, 합 {sum(totals)}")
    over = over_limits(rows, args.max_length, args.num_ctx, args.num_predict)
    for row in sorted(over, key=lambda row: -row["total"]):
        print(f"넘음 {row['id']}: 학습 {row['total']}토큰(최대 {args.max_length}), 프롬프트 {row['prompt']}토큰")
    print(f"넘는 예시 {len(over)}개")
    return 1 if over else 0


if __name__ == "__main__":
    sys.exit(main())

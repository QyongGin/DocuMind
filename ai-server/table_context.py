"""관리자 표 주석 검토 재료(#343): 표 번호마다 표 머리와 앞쪽 행, 표 앞 줄과 뒤 줄, 되풀이 수, 줄마다 주석 후보.

표 범위는 주석 대장을 넣을 때(`notes_ledger.apply_notes_ledger`)와 같다: 그 표 번호 하나만 가진 원문 청크 가운데 첫 청크에서 앞
줄을, 끝 청크에서 뒤 줄을 읽는다.

- 앞 줄: 앞 글 청크를 거꾸로 읽어 앞 표 청크나 글자 있는 제목 줄(넣음)에서 멈추고, 표 청크 안 첫 표 줄 앞의 줄을 잇는다.
- 뒤 줄: 표 청크 끝 표 줄 뒤의 줄과 다음 글 청크. 다음 표 청크나 글자 있는 제목 줄(넣음)에서 멈춘다. 번호는 원문 순서다
  (표 청크로 옮긴 주석 줄이 먼저, 그다음 글 청크 순서. 복사한 주석 줄은 글 청크 자리에 둔다).
- 줄은 공백을 지운 글자(key, 대장이 줄을 찾는 열쇠와 같음)가 같으면 한 번만 둔다. 표 줄과 글자 없는 제목 줄은 뺀다.
- 되풀이 수: 같은 문서의 다른 표 몇 개의 같은 쪽(앞은 앞, 뒤는 뒤) 줄에 똑같이 나오는지. 안내 문구처럼 표마다 붙은 줄을 가린다.
- 주석 후보: 지금은 기호 규칙(`table_blocks.is_note_line`)만. 지금 색인처럼 표 뒤 줄에만 쓴다(표 앞 범례는 후보를 내지 않음).
  후보의 출처를 source에 둔다(후보가 아니면 None).

순수 함수다. 블록을 색인에서 읽는 일은 `main.py`가 한다. 블록 하나: {chunk_index, text, table_numbers, title}.
"""

from __future__ import annotations

import re
from collections import Counter

from table_blocks import is_note_line
from table_numbering import _ROW, _squash, has_table_rows

BEFORE_MAX = 8   # 표 앞 줄 수 한도
AFTER_MAX = 14   # 표 뒤 줄 수 한도
HEAD_ROWS = 7    # 표 머리와 앞쪽 행 수
SYMBOL_RULE = "symbol_rule"

_HEADING = re.compile(r"^\s*#+\s*\S")
_EMPTY_HEADING = re.compile(r"^\s*#+\s*$")


def _skip(line: str) -> bool:
    return not line.strip() or bool(_EMPTY_HEADING.match(line)) or bool(_ROW.match(line))


def _is_table_block(block: dict) -> bool:
    return bool(block.get("table_numbers")) or has_table_rows(block.get("text") or "")


def _lines_before(blocks: list[dict], first: int, first_lines: list[str], first_row: int) -> list[str]:
    out: list[str] = []
    seen: set[str] = set()
    stop = False
    k = first - 1
    while k >= 0 and not stop and len(out) < BEFORE_MAX:
        if _is_table_block(blocks[k]):
            break
        for line in reversed((blocks[k].get("text") or "").split("\n")):
            if _skip(line) or _squash(line) in seen:
                continue
            seen.add(_squash(line))
            out.append(line.strip())
            if _HEADING.match(line):
                stop = True
                break
            if len(out) >= BEFORE_MAX:
                break
        k -= 1
    out.reverse()
    for line in first_lines[:first_row]:
        if not _skip(line) and _squash(line) not in seen:
            seen.add(_squash(line))
            out.append(line.strip())
    return out


def _lines_after(blocks: list[dict], last: int, last_lines: list[str], last_row: int) -> list[str]:
    # 색인은 표 바로 뒤 주석 줄을 표 청크로 옮기고, 글 줄 뒤의 주석 줄은 표 청크에 복사한다(글 청크에도 남는다).
    # 그래서 표 청크 끝 줄 가운데 뒤 글 청크에 없는 줄(옮긴 줄)이 먼저고, 그다음은 뒤 글 청크의 원문 순서를 따른다
    tail = [line.strip() for line in last_lines[last_row + 1:] if not _skip(line)]
    rest: list[str] = []
    stop = False
    k = last + 1
    while k < len(blocks) and not stop and len(rest) < AFTER_MAX:
        if _is_table_block(blocks[k]):
            break
        for line in (blocks[k].get("text") or "").split("\n"):
            if _skip(line):
                continue
            rest.append(line.strip())
            if _HEADING.match(line):
                stop = True
                break
            if len(rest) >= AFTER_MAX:
                break
        k += 1
    later = {_squash(line) for line in rest}
    unique: list[str] = []
    seen: set[str] = set()
    for line in [line for line in tail if _squash(line) not in later] + rest:
        if _squash(line) not in seen:
            seen.add(_squash(line))
            unique.append(line)
    return unique[:AFTER_MAX]


def _numbered(lines: list[str], symbol_rule: bool) -> list[dict]:
    out = []
    for n, text in enumerate(lines, start=1):
        candidate = symbol_rule and is_note_line(text)
        out.append({"n": n, "text": text, "key": _squash(text), "candidate": candidate,
                    "source": SYMBOL_RULE if candidate else None})
    return out


def _add_repeats(items: list[dict]) -> None:
    """줄마다 같은 문서의 다른 표 몇 개의 같은 쪽 줄에 똑같이 나오는지. 둘 이상 나오는 줄만 {줄 번호: 다른 표 수}로 둔다."""
    for side, key in (("before", "lines_before"), ("after", "lines_after")):
        count = Counter(k for item in items for k in {line["key"] for line in item[key]})
        for item in items:
            item.setdefault("repeats", {})[side] = {
                str(line["n"]): count[line["key"]] - 1 for line in item[key] if count[line["key"]] > 1
            }


def table_contexts(blocks: list[dict]) -> list[dict]:
    """문서 하나의 원문 청크 블록(아무 순서)으로 표 번호마다 검토 재료를 만든다. 표 번호 순서로 돌려준다.

    그 번호 하나만 가진 청크가 없거나(다른 표와 한 청크에 섞임) 청크에 표 줄이 없는 표는 뺀다.
    """
    ordered = sorted(blocks, key=lambda block: block["chunk_index"])
    numbers = sorted({number for block in ordered for number in block.get("table_numbers") or ()})
    items = []
    for number in numbers:
        own = [k for k, block in enumerate(ordered) if list(dict.fromkeys(block.get("table_numbers") or ())) == [number]]
        if not own:
            continue
        first, last = own[0], own[-1]
        first_lines = (ordered[first].get("text") or "").split("\n")
        last_lines = (ordered[last].get("text") or "").split("\n")
        first_rows = [k for k, line in enumerate(first_lines) if _ROW.match(line)]
        last_rows = [k for k, line in enumerate(last_lines) if _ROW.match(line)]
        if not first_rows or not last_rows:
            continue
        rows = [line for k in own for line in (ordered[k].get("text") or "").split("\n") if _ROW.match(line)]
        items.append({
            "table_number": number,
            "title": ordered[first].get("title") or "",
            "head_rows": rows[:HEAD_ROWS],
            "rows_total": len(rows),
            "lines_before": _numbered(_lines_before(ordered, first, first_lines, first_rows[0]), symbol_rule=False),
            "lines_after": _numbered(_lines_after(ordered, last, last_lines, last_rows[-1]), symbol_rule=True),
        })
    _add_repeats(items)
    return items

"""주석 대장(#337): 문서마다 판정한 표 주석 목록을 색인 입력으로 받아 표 청크에 그 주석을 복사한다.

주석 대장은 문서 하나에 대해 표 번호마다 그 표의 주석 줄을 원문 글자 그대로 적은 목록이다. 표 뒤 줄(after)과 표 앞 줄(before)을
따로 둔다. 대장이 있는 문서는 기호 규칙(줄이 ※, * 등으로 시작) 대신 이 목록으로만 표의 주석을 정한다.

    {"reviewed": {"after": true, "before": false},
     "tables": {"3": {"after": ["※ 상기 일정은 변동될 수 있음"], "before": []}}}

이 모듈은 글과 표 번호만 받는 순수 함수다. 청크를 만들고 메타데이터를 저장하는 일은 `main.py`가 한다.
특정 문서, 학과명, 낱말을 조건으로 쓰지 않는다. 줄은 공백(과 줄바꿈 표시)을 지운 글자가 같으면 같은 줄로 본다.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, Sequence

from table_numbering import _ROW, _squash

# 대장으로 주석을 정한 문서의 모든 색인 항목에 참(True)으로 단다. 없으면 기호 규칙으로 정한 문서다
NOTES_REVIEWED_METADATA_KEY = "notes_reviewed"
# 표 청크에 복사한 주석 줄(문자열 배열, 청크 글의 순서). 표 번호는 한 청크에 하나라서 줄이 어느 표의 것인지는 청크로 정해진다
TABLE_NOTES_METADATA_KEY = "table_notes"

AFTER, BEFORE = "after", "before"


@dataclass(frozen=True)
class MissingNote:
    """대장에 있으나 색인에 넣지 못한 줄. reason: line_not_found(원문에 그 줄이 없음), table_not_found(그 번호의 표 청크가 없음)."""

    table: int
    side: str
    line: str
    reason: str


@dataclass
class NotesLedger:
    """문서 하나의 주석 대장. after·before는 표 번호 → 주석 줄. missing은 색인하며 못 넣은 줄을 모은다(색인 결과에 수를 남긴다)."""

    after: dict[int, list[str]]
    before: dict[int, list[str]]
    missing: list[MissingNote] = field(default_factory=list)


def parse_notes_ledger(raw: str | None) -> NotesLedger | None:
    """업로드 Form 값(JSON 글)을 대장으로 읽는다. 값이 없거나 표 뒤 줄을 판정하지 않은 대장이면 None(기호 규칙을 쓴다).

    모양이 틀리면 ValueError.
    """
    if raw is None or not str(raw).strip():
        return None
    try:
        data = json.loads(raw)
    except ValueError as error:
        raise ValueError(f"주석 대장이 JSON이 아닙니다: {error}") from error
    if not isinstance(data, dict):
        raise ValueError("주석 대장은 JSON 객체여야 합니다")
    reviewed = data.get("reviewed", {"after": True})
    if not isinstance(reviewed, dict):
        raise ValueError("reviewed는 객체여야 합니다")
    tables = data.get("tables", {})
    if not isinstance(tables, dict):
        raise ValueError("tables는 객체여야 합니다")
    after: dict[int, list[str]] = {}
    before: dict[int, list[str]] = {}
    for key, value in tables.items():
        try:
            number = int(key)
        except (TypeError, ValueError) as error:
            raise ValueError(f"표 번호가 정수가 아닙니다: {key}") from error
        if not isinstance(value, dict):
            raise ValueError(f"표 {key}의 값은 객체여야 합니다")
        for side, target in ((AFTER, after), (BEFORE, before)):
            lines = value.get(side) or []
            if not isinstance(lines, list) or not all(isinstance(line, str) for line in lines):
                raise ValueError(f"표 {key}의 {side}는 글 배열이어야 합니다")
            if lines:
                target[number] = list(lines)
    if not reviewed.get(AFTER):
        return None
    return NotesLedger(after=after, before=before)


def apply_notes_ledger(
    texts: Sequence[str],
    numbers: Sequence[Sequence[int]],
    ledger: NotesLedger,
) -> tuple[list[str], list[list[str]]]:
    """청크 글(texts, 색인 순서)과 청크마다 표 번호(numbers)를 받아 대장의 주석을 표 청크에 복사한다.

    표 번호마다 그 번호 하나만 가진 청크 가운데 첫 청크에 표 앞 주석을, 끝 청크에 표 뒤 주석을 넣는다(쪽을 넘거나 조각으로
    나뉜 표에도 한 번만). 줄은 원문(청크 글의 표 줄이 아닌 줄)에서 공백을 지운 글자가 같은 줄을 찾아 그 글을 복사한다.
    표 뒤 줄은 표 뒤 청크에서 가장 앞에 있는 것을, 표 앞 줄은 표 앞 청크에서 가장 가까운 것을 먼저 고르고, 없으면 문서 어디든
    처음 나온 것을 쓴다. 복사한 줄은 원문 순서로 두고, 이미 그 청크의 같은 자리에 있는 줄은 다시 넣지 않는다.
    못 찾은 줄은 ledger.missing에 더한다. (새 청크 글, 청크마다 복사한 주석 줄)을 돌려준다.
    """
    lines = [(text or "").split("\n") for text in texts]
    positions: dict[str, list[tuple[int, int]]] = {}
    for chunk, chunk_lines in enumerate(lines):
        for row, line in enumerate(chunk_lines):
            key = _squash(line)
            if key and not _ROW.match(line):
                positions.setdefault(key, []).append((chunk, row))

    new_texts = list(texts)
    chunk_notes: list[list[str]] = [[] for _ in texts]
    for number in sorted(set(ledger.after) | set(ledger.before)):
        own = [chunk for chunk, chunk_numbers in enumerate(numbers) if list(dict.fromkeys(chunk_numbers)) == [number]]
        if not own:
            for side, entries in ((BEFORE, ledger.before), (AFTER, ledger.after)):
                ledger.missing += [MissingNote(number, side, line, "table_not_found") for line in entries.get(number, [])]
            continue
        first, last = own[0], own[-1]
        found_before = _find(ledger.before.get(number, []), positions, lines, ledger, number, BEFORE,
                             prefer=lambda place: place[0] < first, nearest_last=True)
        found_after = _find(ledger.after.get(number, []), positions, lines, ledger, number, AFTER,
                            prefer=lambda place: place[0] > last, nearest_last=False)
        if found_before:
            new_texts[first] = _insert_before_table(new_texts[first], found_before)
            chunk_notes[first] += found_before
        if found_after:
            new_texts[last] = _append_after_table(new_texts[last], found_after)
            chunk_notes[last] += found_after
    return new_texts, chunk_notes


def _find(entries: Sequence[str], positions: dict[str, list[tuple[int, int]]], lines: list[list[str]],
          ledger: NotesLedger, number: int, side: str, prefer, nearest_last: bool) -> list[str]:
    """대장 줄마다 원문에서 찾은 줄의 글. 원문 순서로 정렬하고 같은 자리는 한 번만 둔다."""
    found: dict[tuple[int, int], str] = {}
    for entry in entries:
        places = positions.get(_squash(entry), [])
        preferred = [place for place in places if prefer(place)]
        pool = preferred or places
        if not pool:
            ledger.missing.append(MissingNote(number, side, entry, "line_not_found"))
            continue
        chunk, row = pool[-1] if (nearest_last and preferred) else pool[0]
        found[(chunk, row)] = lines[chunk][row].strip()
    return [found[place] for place in sorted(found)]


def _insert_before_table(text: str, notes: list[str]) -> str:
    """표 앞 주석을 청크의 첫 표 줄 바로 앞에 넣는다. 표 앞에 이미 같은 줄이 있으면(표 앞 짧은 줄 복사) 넣지 않는다."""
    chunk_lines = text.split("\n")
    start = next((index for index, line in enumerate(chunk_lines) if _ROW.match(line)), len(chunk_lines))
    present = {_squash(line) for line in chunk_lines[:start]}
    new = [line for line in notes if _squash(line) not in present]
    return "\n".join(chunk_lines[:start] + new + chunk_lines[start:])


def _append_after_table(text: str, notes: list[str]) -> str:
    """표 뒤 주석을 청크 끝에 붙인다. 마지막 표 줄 뒤에 이미 같은 줄이 있으면 넣지 않는다."""
    chunk_lines = text.split("\n")
    end = max((index + 1 for index, line in enumerate(chunk_lines) if _ROW.match(line)), default=0)
    present = {_squash(line) for line in chunk_lines[end:]}
    new = [line for line in notes if _squash(line) not in present]
    return "\n".join([text.rstrip("\n"), *new]) if new else text


def chunk_notes_metadata(notes: Sequence[str]) -> dict[str, Any]:
    """청크 메타데이터에 더할 칸. Chroma는 빈 배열을 받지 않으므로 주석이 없으면 칸을 넣지 않는다."""
    return {TABLE_NOTES_METADATA_KEY: list(notes)} if notes else {}

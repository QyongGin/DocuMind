"""표 전체와 표 아래 주석을 한 근거 블록으로 조립한다(#274).

표가 여러 청크로 나뉘어 색인되면 한 조각만 검색돼도 나머지 행과 주석이 프롬프트에 없다. 색인은 표 조각이 든 청크에
문서 안 표 번호(`table_numbers`, #269)를 남기므로, 검색된 청크의 표 번호로 같은 문서의 조각을 모두 모아 표 전체를 넣는다.
이 모듈은 글과 메타데이터만 받는 순수 함수다. Chroma에서 조각을 꺼내고 머리말을 쓰고 설정을 읽는 일은 `main.py`가 한다.

규칙(특정 문서·학과명·금액을 조건으로 쓰지 않는다. 줄 모양과 메타데이터로만 가른다):

1. 표 모양: 합친 칸을 채운 표(PDF OpenDataLoader 표 원문 블록, 쪽마다 한 조각)가 있으면 그것을 쪽 순서로 잇고, 없으면 원문
   청크의 마크다운 표 조각을 청크 순서로 잇는다. 뒤 조각이 되풀이한 머리글과 청크 겹침 행은 한 번만 둔다.
2. 블록 본문은 검색된 청크 글의 원문 순서 조각이다. 조각마다 이름표를 붙인다: 표 밖 글은 「내용:」, 표 자리는 「표:」(표 전체),
   주석은 「표 아래 주석:」. 주석 뒤에 주석이 아닌 글이 이어지면 「내용:」을 다시 단다. 검색된 청크의 표 밖 글은 발췌하지 않고
   전부 넣고, 표를 채우려고 가져온 조각의 표 밖 글은 넣지 않는다.
3. 주석: 표 바로 뒤, 다음 표나 제목 줄 전까지에서 주석 표시(`※`, `*`, `＊`, `주)`, `(주)`, `주 1)` 모양)로 시작하는 줄.
   줄 머리의 글머리 기호(`-`, `·`)와 공백은 떼고 본다. 번호 각주(`1)`, `①`), `1.`, `비고`, `참고`, `단위`는 주석 표시가 아니다.
   표를 채우려고 가져온 조각 뒤의 주석(큰 표는 끝 쪽에 한 번 나온다)도 표 바로 아래에 붙인다.
   주석 대장으로 주석을 정한 문서(조각 메타데이터 `notes_reviewed`, #337)는 이 규칙을 쓰지 않는다: 색인이 표 청크에 남긴
   주석 줄(`table_notes`)만 주석이고, 표 앞 주석도 「표 아래 주석:」으로 표 뒤에 둔다. 나머지 표 밖 글은 「내용:」이다.
   주석 표시가 없는 범례도 주석이다: 표 바로 뒤에 이어지고, 줄 머리 기호가 그 표의 칸에서 표시로 쓰였고(기호만 있는 칸, 글 끝에
   붙은 기호), 주석 범위에서 그 기호로 시작하는 줄이 하나뿐인 줄. 같은 기호로 시작하는 줄이 여럿이면 글머리표로 본다.
4. 같은 표의 조각이 근거에 여럿이면 가장 높은 순위 블록 하나에 표를 한 번만 넣는다. 뒤 순위 블록은 표 줄과 주석 줄을 뺀 뒤
   (1) 남는 글이 없거나 (2) 남은 줄이 모두 그 표의 블록에 이미 든 줄(공백을 지운 글자가 똑같은 줄)이거나 (3) 새로 남는 줄이
   제목 줄(`#`으로 시작하는 줄, 색인이 청크 첫 줄에 붙인 섹션 줄)뿐이면 뺀다. 본문이 남으면 표 밖 글만 가진 블록으로 둔다.
5. 줄인 표(문맥 길이를 넘을 때만, `main.py`가 정함): 검색된 조각과 머리글, 주석. 이름표는 「표 일부:」다. 채운 표를 원문 조각으로
   줄일 때는 합친 칸이 빈 원문 머리글 대신 채운 머리글을 원문 모양으로 바꿔 붙인다(열 수가 같을 때만).
6. 머리글: 첫 머리 줄(여러 쪽에서 되풀이되면 되풀이된 줄)과 이어지는 하위 머리 줄. 하위 머리 줄은 위 줄의 가로로 합친 칸 아래에
   서로 다른 글이 놓이고, 합치지 않은 칸은 위 줄과 같거나 빈 줄이다
   (세로로 합친 칸이 있으면 나머지는 달라도 된다).
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from typing import Any, Callable, Iterable, Mapping, Sequence

from notes_ledger import NOTES_REVIEWED_METADATA_KEY, TABLE_NOTES_METADATA_KEY
from opendataloader_contract_adapter import _row_is_subheader_of_merged_header, _table_cell_has_compact_value
from table_numbering import _PIECE_MIN, _ROW, _SEP, _cells, _grams, _overlap, _row_key, _squash

TEXT, TABLE, NOTE = "text", "table", "note"
LABELS = {TEXT: "내용:", NOTE: "표 아래 주석:"}
TABLE_LABEL_FULL, TABLE_LABEL_PARTIAL = "표:", "표 일부:"
HEADING = re.compile(r"^\s*#")
# 줄 머리에서 떼는 글머리 기호와 공백
_BULLET_PREFIX = re.compile(r"^[\s\-·]+")
_LINE_BREAK = re.compile(r"<br\s*/?>", re.I)
# 주석 표시: ※, *, ＊, (주), 주), 주 1)
NOTE_MARK = re.compile(r"^(?:※|\*|＊|\(주\)|주\s*\d*\s*\))")

TableKey = tuple[str, int]


def is_note_line(line: str) -> bool:
    """주석 표시로 시작하는 줄인가. 줄 머리의 글머리 기호(-, ·)와 공백은 떼고 본다."""
    return bool(NOTE_MARK.match(_BULLET_PREFIX.sub("", line)))


def _is_symbol(char: str) -> bool:
    """표시로 쓰는 기호인가. 글자, 숫자, 공백, 문장 부호와 ASCII(마크다운 기호)는 아니다."""
    return ord(char) > 127 and unicodedata.category(char).startswith("S")


def marker_symbols(lines: Iterable[str]) -> set[str]:
    """표의 칸에서 표시로 쓰인 기호: 기호만 있는 칸의 기호와 글 끝에 붙은 기호. 글 앞의 기호는 글머리표와 가를 수 없어 세지 않는다."""
    symbols: set[str] = set()
    for line in lines:
        for cell in line.split("|"):
            for char in reversed(re.sub(r"<br\s*/?>", " ", cell, flags=re.I).strip()):
                if _is_symbol(char):
                    symbols.add(char)
                elif not char.isspace():
                    break
    return symbols


def _line_symbol(line: str) -> str:
    """줄 머리의 기호. 글머리 기호(-, ·)와 공백을 떼고 보며, 기호로 시작하지 않거나 기호뿐인 줄이면 빈 글."""
    body = _BULLET_PREFIX.sub("", line).strip()
    if not body or not _is_symbol(body[0]) or all(_is_symbol(char) or char.isspace() for char in body):
        return ""
    return body[0]


def _legend_lines(lines: Sequence[str], start: int, symbols: set[str]) -> set[int]:
    """표 바로 뒤(start부터)에 이어지는 범례 줄의 번호. 다음 표 줄이나 제목 줄 전까지를 본다."""
    if not symbols:
        return set()
    span: list[int] = []
    for index in range(start, len(lines)):
        if _ROW.match(lines[index]) or HEADING.match(lines[index]):
            break
        if lines[index].strip():
            span.append(index)
    heads = [_line_symbol(lines[index]) for index in span]
    legends: set[int] = set()
    for index, head in zip(span, heads):
        if is_note_line(lines[index]):
            continue
        if head not in symbols or heads.count(head) > 1:
            break
        legends.add(index)
    return legends


def squash(line: str) -> str:
    """같은 줄 비교용: 공백(과 줄바꿈 표시)을 모두 지운 글."""
    return _squash(line)


# ---------------------------------------------------------------- 청크 글 나누기


@dataclass(frozen=True)
class Run:
    """청크 글에서 마크다운 표 줄이 이어진 덩어리. start·end는 글의 줄 번호(end는 마지막 표 줄 다음)."""

    start: int
    end: int
    lines: tuple[str, ...]

    @property
    def keys(self) -> list[str]:
        return [_row_key(line) for line in self.lines if not _SEP.match(line) and _squash(line.replace("|", ""))]

    @property
    def is_piece(self) -> bool:
        """표 조각으로 볼 덩어리: 빈 칸이 아닌 행이 있고 두 칸 이상인 행이 있다(한 칸 상자는 표가 아니다)."""
        rows = [_cells(line) for line in self.lines if not _SEP.match(line)]
        return bool(self.keys) and max(len(row) for row in rows) >= 2


def table_runs(text: str) -> list[Run]:
    lines = (text or "").split("\n")
    out: list[Run] = []
    index = 0
    while index < len(lines):
        if _ROW.match(lines[index]):
            end = index
            while end < len(lines) and _ROW.match(lines[end]):
                end += 1
            out.append(Run(index, end, tuple(lines[index:end])))
            index = end
        else:
            index += 1
    return out


def assign_runs(text: str, numbers: Sequence[int], known_keys: Mapping[int, set[str]]) -> list[tuple[Run, int]]:
    """청크 글의 표 조각마다 표 번호를 정한다. 색인은 청크에 든 표 번호 목록만 남기므로 조각과 번호를 다시 짝 짓는다.

    번호가 하나면 모든 조각이 그 표다. 둘 이상이면 같은 문서의 다른 조각(번호가 하나뿐인 청크)에서 모은 행 열쇠와 행 절반 이상이
    같은 표로 붙이고, 못 붙인 조각은 글 순서대로 남은 번호와 짝 짓는다(번호는 로더 글 순서로 매겨져 글 순서와 같다).
    남는 조각은 바로 앞 조각의 표로 본다.
    """
    pieces = [run for run in table_runs(text) if run.is_piece]
    ordered = sorted(set(int(number) for number in numbers))
    if not pieces or not ordered:
        return []
    if len(ordered) == 1:
        return [(run, ordered[0]) for run in pieces]
    assigned: dict[int, int] = {}
    for position, run in enumerate(pieces):
        keys = run.keys
        scored = sorted(
            ((sum(1 for key in keys if key in known_keys.get(number, set())) / len(keys), number) for number in ordered),
            reverse=True,
        )
        if scored and scored[0][0] >= _PIECE_MIN:
            assigned[position] = scored[0][1]
    remaining = [number for number in ordered if number not in assigned.values()]
    for position in range(len(pieces)):
        if position not in assigned and remaining:
            assigned[position] = remaining.pop(0)
    out: list[tuple[Run, int]] = []
    for position, run in enumerate(pieces):
        number = assigned.get(position)
        if number is None:
            number = out[-1][1] if out else next(assigned[p] for p in sorted(assigned))
        out.append((run, number))
    return out


@dataclass
class Segment:
    """블록 본문의 조각 하나: 표 밖 글, 표 자리, 주석."""

    kind: str
    lines: list[str]
    table: int | None = None


def split_segments(
    text: str,
    assignments: Sequence[tuple[Run, int]],
    symbols: Mapping[int, set[str]] | None = None,
    ledger_notes: Mapping[int, set[str]] | None = None,
) -> list[Segment]:
    """청크 글을 원문 순서의 조각으로 나눈다. 표 조각 뒤 주석 범위(다음 표 조각이나 제목 줄 전까지)의 주석 표시 줄은 주석이다.

    symbols는 표 번호마다 그 표의 칸에서 표시로 쓰인 기호다(marker_symbols). 표 바로 뒤의 그 기호 범례 줄도 주석이다.
    ledger_notes는 주석 대장으로 주석을 정한 표의 번호마다 그 주석 줄(공백을 지운 글)이다(#337). 그 표는 주석 범위에서 이 줄만
    주석이고, 표 앞(앞 표의 주석 범위 밖)에 있는 이 줄은 그 표의 주석 조각으로 표 조각 앞에 둔다.
    빈 줄은 조각 경계에서 떼고, 표 밖 글 조각 안의 빈 줄은 그대로 둔다.
    """
    lines = (text or "").split("\n")
    run_at = {run.start: (run, number) for run, number in assignments}
    ledger_notes = ledger_notes or {}
    # 줄마다 그 뒤에 오는 첫 표 조각의 번호(표 앞 주석을 찾는 데 쓴다)
    next_table: list[int | None] = [None] * (len(lines) + 1)
    for index in range(len(lines) - 1, -1, -1):
        next_table[index] = run_at[index][1] if index in run_at else next_table[index + 1]
    segments: list[Segment] = []
    pending_blank = 0
    note_table: int | None = None  # 주석 범위가 열린 표
    legends: set[int] = set()  # 그 표의 범례 줄 번호
    index = 0

    def push(kind: str, line: str, table: int | None) -> None:
        nonlocal pending_blank
        last = segments[-1] if segments else None
        if last is not None and last.kind == kind and last.table == table and kind != TABLE:
            if kind == TEXT:
                last.lines += [""] * pending_blank
            last.lines.append(line)
        else:
            segments.append(Segment(kind, [line], table))
        pending_blank = 0

    while index < len(lines):
        if index in run_at:
            run, number = run_at[index]
            segments.append(Segment(TABLE, list(run.lines), number))
            pending_blank = 0
            note_table = number
            index = run.end
            legends = set() if number in ledger_notes else _legend_lines(lines, index, (symbols or {}).get(number, set()))
            continue
        line = lines[index]
        is_legend = index in legends
        upcoming = next_table[index]
        index += 1
        if not line.strip():
            pending_blank += 1
            continue
        if HEADING.match(line):
            note_table = None
        if note_table in ledger_notes:
            if _squash(line) in ledger_notes[note_table]:
                push(NOTE, line, note_table)
                continue
        elif note_table is not None and (is_legend or is_note_line(line)):
            push(NOTE, line, note_table)
            continue
        if upcoming in ledger_notes and _squash(line) in ledger_notes[upcoming]:
            push(NOTE, line, upcoming)
        else:
            push(TEXT, line, None)
    return segments


# ---------------------------------------------------------------- 표 잇기


def _overlap_rows(out: Sequence[str], lines: Sequence[str], key: Callable[[str], str]) -> int:
    for size in range(min(len(out), len(lines)), 0, -1):
        if [key(line) for line in out[-size:]] == [key(line) for line in lines[:size]]:
            return size
    return 0


def header_lines(lines: Sequence[str]) -> list[str]:
    """마크다운 표의 머리(머리 줄 + 구분 줄). 구분 줄이 없으면 첫 줄만."""
    if len(lines) >= 2 and _SEP.match(lines[1]):
        return list(lines[:2])
    return list(lines[:1])


def _line_cells(line: str) -> list[str]:
    return _cells(line) if _ROW.match(line) else _pipe_cells(line)


def _fill_merged_cells(row: Sequence[str]) -> list[str]:
    """원문 머리글에서 첫 칸에만 적힌 가로로 합친 칸을 채운다: 빈칸에 왼쪽 글을 둔다."""
    filled: list[str] = []
    for cell in row:
        filled.append(cell or (filled[-1] if filled else ""))
    return filled


def _is_subheader(row: Sequence[str], above: Sequence[str]) -> bool:
    """위 머리 줄에 이어지는 하위 머리 줄인가. above는 합친 칸을 채운 위 줄이다.

    합친 칸이 없는 열이 하나도 없으면(모든 열이 합친 칸 아래) 값이 놓인 첫 행과 가를 수 없어 하위 머리 줄로 보지 않는다.
    세로로 합친 머리글(위 줄과 글이 같은 칸)이 하나라도 있으면 나머지 합치지 않은 칸은 글이 달라도 된다(한 열짜리 묶음의 하위 머리글).
    """
    unmerged = [
        column for column, cell in enumerate(above)
        if (column == 0 or above[column - 1] != cell) and (column + 1 == len(above) or above[column + 1] != cell)
    ]
    if not unmerged or len(row) != len(above) or any(_table_cell_has_compact_value(cell) for cell in row if cell):
        return False
    if any(row[column] and row[column] == above[column] for column in unmerged):
        row = [above[column] if column in unmerged else cell for column, cell in enumerate(row)]
    return _row_is_subheader_of_merged_header(row, above)


def extend_header(full: Sequence[str], header: Sequence[str]) -> list[str]:
    """머리글에 이어지는 하위 머리 줄(두 줄까지)을 더한다. 구분 줄은 행으로 세지 않는다."""
    row_lines = [index for index, line in enumerate(full) if line.strip() and not _SEP.match(line)]
    rows = [[_LINE_BREAK.sub(" ", cell).strip() for cell in _line_cells(full[index])] for index in row_lines]
    count = known = sum(1 for line in header if line.strip() and not _SEP.match(line))
    above = _fill_merged_cells(rows[known - 1]) if 0 < known <= len(rows) else []
    # 본문이 한 줄도 남지 않으면 머리글이 아니라 표 전체다
    while above and count < min(len(rows) - 1, known + 2) and _is_subheader(rows[count], above):
        # 세로로 합친 칸(빈칸)은 위 줄의 글로 채워 다음 줄과 견준다
        above = [cell or upper for cell, upper in zip(rows[count], above)]
        count += 1
    if count == known:
        return list(header)
    return list(full[:row_lines[count - 1] + 1])


def join_raw_pieces(pieces: Iterable[Sequence[str]]) -> list[str]:
    """원문 청크 표 조각(청크 순서)을 표 하나로 잇는다. 뒤 조각이 되풀이한 머리(머리 줄 + 구분 줄)와 겹친 행은 한 번만 둔다."""
    out: list[str] = []
    header: list[str] = []
    for piece in pieces:
        lines = [line.rstrip() for line in piece]
        if not out:
            out = list(lines)
            header = lines[:2] if len(lines) >= 2 and _SEP.match(lines[1]) else []
            continue
        if header and len(lines) >= 2 and _row_key(lines[0]) == _row_key(header[0]) and _SEP.match(lines[1]):
            lines = lines[2:]
        out += lines[_overlap_rows(out, lines, _row_key):]
    return out


def join_odl_pieces(pieces: Iterable[Sequence[str]]) -> tuple[list[str], int]:
    """표 원문 블록 조각(쪽 순서)을 잇는다. 뒤 조각 앞에 되풀이된 머리 행은 뺀다. (이은 줄, 되풀이된 머리 행 수)."""
    out, repeated_header, _ = _join_odl_spans(pieces)
    return out, repeated_header


def _join_odl_spans(pieces: Iterable[Sequence[str]]) -> tuple[list[str], int, list[tuple[int, int]]]:
    """join_odl_pieces와 같이 잇고, 조각마다 이은 줄에서 그 조각의 행이 놓인 범위(시작, 끝)도 돌려준다.

    앞 조각과 겹쳐 뺀 행은 앞 조각 자리에 있으므로 범위의 시작을 그만큼 앞으로 둔다. 되풀이된 머리 행은 범위에 넣지 않는다.
    """
    out: list[str] = []
    repeated_header = 0
    spans: list[tuple[int, int]] = []
    for piece in pieces:
        lines = [line.rstrip() for line in piece if line.strip()]
        overlap = 0
        if out:
            repeated = 0
            while repeated < len(lines) and repeated < len(out) and _squash(lines[repeated]) == _squash(out[repeated]):
                repeated += 1
            repeated_header = max(repeated_header, repeated)
            lines = lines[repeated:]
            overlap = _overlap_rows(out, lines, _squash)
            lines = lines[overlap:]
        spans.append((len(out) - overlap, len(out) + len(lines)))
        out += lines
    return out, repeated_header, spans


def _pipe_cells(line: str) -> list[str]:
    return [cell.strip() for cell in line.split(" | ")]


# ---------------------------------------------------------------- 표 하나


@dataclass(frozen=True)
class RawPiece:
    """같은 표 번호가 든 원문 청크(색인 순서 chunk_index). meta는 색인 메타데이터이고 표를 잇는 데는 쓰지 않는다."""

    chunk_index: int
    text: str
    numbers: tuple[int, ...]
    meta: Mapping[str, Any] = field(default_factory=dict, compare=False, repr=False)


@dataclass(frozen=True)
class OdlPiece:
    """같은 표 번호가 든 표 원문 블록(쪽 하나). order는 (쪽, 블록 순번). meta는 색인 메타데이터이고 표를 잇는 데는 쓰지 않는다."""

    chunk_id: str
    order: tuple[int, int]
    text: str
    meta: Mapping[str, Any] = field(default_factory=dict, compare=False, repr=False)


@dataclass
class TableSource:
    """Chroma에서 꺼낸 표 하나의 조각들."""

    document_id: str
    number: int
    raw_pieces: list[RawPiece] = field(default_factory=list)
    odl_pieces: list[OdlPiece] = field(default_factory=list)


@dataclass
class AssembledTable:
    """이어 붙인 표 하나: 모양(odl/raw), 표 전체 줄, 머리글, 주석, 줄일 때 쓸 조각."""

    key: TableKey
    shape: str
    full: list[str]
    header: list[str]
    notes: list[str]
    odl_pieces: list[OdlPiece]
    symbols: set[str] = field(default_factory=set)  # 칸에서 표시로 쓰인 기호(범례를 찾는 데 쓴다)
    notes_reviewed: bool = False  # 주석을 주석 대장으로 정한 표(#337). notes는 색인이 남긴 대장 주석이다

    def partial(self, retrieved_runs: Sequence[tuple[int, Sequence[str]]], retrieved_odl_ids: set[str]) -> list[str]:
        """줄인 표: 검색된 조각(청크 순서)과 머리글. 채운 표 모양이면 검색된 원문 조각과 글이 겹치는 쪽 조각을 고른다."""
        if self.shape == "odl":
            run_grams = [_grams(cell for line in lines for cell in _cells(line)) for _, lines in retrieved_runs]
            chosen = [
                piece for piece in self.odl_pieces
                if piece.chunk_id in retrieved_odl_ids
                or any(_overlap(grams, _grams(cell for line in piece.text.split("\n") if line.strip()
                                              for cell in _pipe_cells(line))) >= _PIECE_MIN for grams in run_grams)
            ]
            if chosen:
                lines, _ = join_odl_pieces(piece.text.split("\n") for piece in chosen)
                return self._with_header(lines)
        if not retrieved_runs:
            return list(self.full)
        lines = join_raw_pieces(lines for _, lines in sorted(retrieved_runs, key=lambda item: item[0]))
        # 채운 표에서 고를 쪽이 없으면 검색된 원문 조각을 원문 모양으로 두고 머리글만 채운 것으로 바꾼다
        return self._with_header(lines) if self.shape == "raw" else self._with_filled_header(lines)

    def retrieved_only(self, retrieved_runs: Sequence[tuple[int, Sequence[str]]], retrieved_odl_ids: set[str]) -> list[str]:
        """가장 작게 줄인 표: 검색된 조각 그 자체와 머리글. 「표 일부」(partial)로도 프롬프트가 상한을 넘을 때 쓴다.

        채운 표 모양에서 partial은 검색된 조각과 글이 겹치는 표 원문 블록을 통째로 고르는데, 표 원문 블록 하나가 표 전체일 수
        있다(여러 쪽에 걸친 표). 여기서는 검색된 표 원문 블록의 행과, 같은 표에서 검색된 원문 청크의 행(블록에 합쳐진 청크 포함)을
        표의 원래 행 순서로 쓴다. 검색된 표 원문 블록이 없으면 검색된 원문 청크의 표 줄을 원문 모양 그대로 쓴다.
        검색된 조각이 없으면 머리글만 남는다.
        """
        if self.shape == "odl":
            chosen = [piece for piece in self.odl_pieces if piece.chunk_id in retrieved_odl_ids]
            if chosen:
                merged = self._odl_rows_with_runs(retrieved_odl_ids, retrieved_runs)
                if merged is not None:
                    return merged
                lines, _ = join_odl_pieces(piece.text.split("\n") for piece in chosen)
                return self._with_header(lines)
            if retrieved_runs:
                return self._with_filled_header(
                    join_raw_pieces(lines for _, lines in sorted(retrieved_runs, key=lambda item: item[0])))
            return list(self.header)
        if not retrieved_runs:
            return list(self.header)
        return self._with_header(join_raw_pieces(lines for _, lines in sorted(retrieved_runs, key=lambda item: item[0])))

    def _odl_rows_with_runs(self, retrieved_odl_ids: set[str],
                            retrieved_runs: Sequence[tuple[int, Sequence[str]]]) -> list[str] | None:
        """검색된 표 원문 블록의 행과, 같은 표에서 검색된 원문 청크의 행을 표의 원래 행 순서로 함께 쓴다(머리글 포함).

        원문 청크 행은 합친 칸이 비어 있으므로 글이 있는 칸이 모두 같은 채운 표 행에 짝 짓고 그 채운 행을 쓴다. 한 조각 안에서는
        앞 행이 짝 지은 자리 뒤에서만 찾는다. 짝이 없는 행은 원문 모양 그대로 바로 앞에 짝 지은 행 뒤에 둔다. 원문 청크 행이 모두
        검색된 표 원문 블록 안에 있으면(더할 행이 없으면) None을 돌려 검색된 표 원문 블록만 쓰게 한다.
        """
        if not retrieved_runs:
            return None
        _, _, spans = _join_odl_spans(piece.text.split("\n") for piece in self.odl_pieces)
        head = len(self.header) if [_squash(line) for line in self.full[:len(self.header)]] == [
            _squash(line) for line in self.header] else 0
        selected = {index for piece, (start, end) in zip(self.odl_pieces, spans) if piece.chunk_id in retrieved_odl_ids
                    for index in range(max(start, head), end)}
        cells = [_line_cells(line) for line in self.full]
        header_cells = [_line_cells(line) for line in self.header]
        unmatched: dict[int, list[str]] = {}  # 바로 앞에 짝 지은 행 번호(없으면 head - 1) → 짝이 없는 원문 행
        added = False
        for _, lines in sorted(retrieved_runs, key=lambda item: item[0]):
            cursor, anchor = head, head - 1
            for line in lines:
                if _SEP.match(line) or not _squash(line.replace("|", "")):
                    continue
                raw = _cells(line)
                if any(len(row) == len(raw) and _is_raw_of(raw, row) for row in header_cells):
                    continue
                match = next((index for index in range(cursor, len(self.full))
                              if len(cells[index]) == len(raw) and _is_raw_of(raw, cells[index])), None)
                if match is None:
                    unmatched.setdefault(anchor, []).append(line)
                    added = True
                    continue
                cursor, anchor = match + 1, match
                if match not in selected:
                    selected.add(match)
                    added = True
        if not added:
            return None
        out = list(self.full[:head]) + unmatched.get(head - 1, [])
        for index in sorted(selected):
            out += [self.full[index], *unmatched.get(index, [])]
        return self._with_header(out)

    def _with_filled_header(self, lines: list[str]) -> list[str]:
        """채운 표의 머리글을 마크다운 모양으로 바꿔 원문 조각의 머리글 자리에 둔다.

        원문 조각은 가로로 합친 머리글을 첫 칸에만 적고 하위 머리 줄을 본문에 둔다. 조각의 머리 줄이 이 표의 머리글이 아니면
        (앞 쪽에서 이어진 행) 본문으로 남긴다. 열 수가 다르면 짝이 맞는지 알 수 없어 그대로 둔다.
        """
        header = [_line_cells(line) for line in self.header]
        if len(lines) < 2 or not _SEP.match(lines[1]) or not header:
            return lines
        width = len(_cells(lines[0]))
        if any(len(row) != width for row in header):
            return lines
        body = list(lines[2:])
        if not _is_raw_of(_cells(lines[0]), header[0]):
            body.insert(0, lines[0])
        else:
            for row in header[1:]:
                if body and _is_raw_of(_cells(body[0]), row):
                    body.pop(0)
        first, *rest = ["|" + "|".join(row) + "|" for row in header]
        return [first, "|" + "---|" * width, *rest, *body]

    def _with_header(self, lines: list[str]) -> list[str]:
        if not self.header or not lines:
            return lines
        if [_squash(line) for line in lines[:len(self.header)]] == [_squash(line) for line in self.header]:
            return lines
        return list(self.header) + lines


def _is_raw_of(raw: Sequence[str], filled: Sequence[str]) -> bool:
    """원문 줄이 채운 줄과 같은 줄인가: 글이 있는 칸이 모두 채운 칸과 같다(합친 칸의 빈칸은 보지 않는다)."""
    pairs = [(_squash(a), _squash(b)) for a, b in zip(raw, filled) if _squash(a)]
    return bool(pairs) and all(a == b for a, b in pairs)


def document_known_keys(sources: Iterable[TableSource]) -> dict[int, set[str]]:
    """표 번호마다, 번호가 하나뿐인 원문 청크의 표 조각 행 열쇠. 표가 둘 이상 든 청크의 조각을 짝 짓는 데 쓴다."""
    known: dict[int, set[str]] = {}
    for source in sources:
        for piece in source.raw_pieces:
            if len(set(piece.numbers)) == 1:
                for run in table_runs(piece.text):
                    if run.is_piece:
                        known.setdefault(source.number, set()).update(run.keys)
    return known


def raw_pieces_with_table(source: TableSource, known_keys: Mapping[int, set[str]]) -> list[RawPiece]:
    """그 표의 행이 실제로 든 원문 청크(청크 순서). 첫 청크가 표가 시작하는 조각이다."""
    return [
        piece for piece in sorted(source.raw_pieces, key=lambda item: item.chunk_index)
        if any(number == source.number
               for _, number in assign_runs(piece.text, piece.numbers or (source.number,), known_keys))
    ]


def _notes_after(text: str, assignments: Sequence[tuple[Run, int]], number: int, symbols: set[str]) -> list[str]:
    return [
        line for segment in split_segments(text, assignments, {number: symbols})
        if segment.kind == NOTE and segment.table == number for line in segment.lines
    ]


def assemble_table(source: TableSource, known_keys: Mapping[int, set[str]]) -> AssembledTable | None:
    """표 하나의 조각을 이어 표 전체와 주석을 만든다. 조각이 없으면 None."""
    raw_runs: list[list[str]] = []
    assigned_pieces = []
    for piece in sorted(source.raw_pieces, key=lambda item: item.chunk_index):
        assignments = assign_runs(piece.text, piece.numbers or (source.number,), known_keys)
        raw_runs += [list(run.lines) for run, number in assignments if number == source.number]
        assigned_pieces.append((piece.text, assignments))
    # 범례는 끝 조각 뒤에 있고 그 기호는 앞 조각의 칸에만 있을 수 있어, 조각을 모두 본 뒤 주석을 모은다
    symbols = marker_symbols(line for run in raw_runs for line in run)
    symbols |= marker_symbols(line for piece in source.odl_pieces for line in piece.text.split("\n"))
    reviewed = any(piece.meta.get(NOTES_REVIEWED_METADATA_KEY) for piece in [*source.raw_pieces, *source.odl_pieces])
    if reviewed:
        found = ledger_notes_of(source)
    else:
        found = [line for text, assignments in assigned_pieces
                 for line in _notes_after(text, assignments, source.number, symbols)]
    notes: list[str] = []
    seen_notes: set[str] = set()
    for line in found:
        if _squash(line) not in seen_notes:
            seen_notes.add(_squash(line))
            notes.append(line)
    key = (str(source.document_id), int(source.number))
    odl_pieces = sorted(source.odl_pieces, key=lambda item: item.order)
    if odl_pieces:
        full, repeated = join_odl_pieces(piece.text.split("\n") for piece in odl_pieces)
        header = extend_header(full, full[:repeated] if repeated else full[:1])
        return AssembledTable(key, "odl", full, header, notes, odl_pieces, symbols, reviewed)
    if not raw_runs:
        return None
    full = join_raw_pieces(raw_runs)
    return AssembledTable(key, "raw", full, extend_header(full, header_lines(full)), notes, [], symbols, reviewed)


def ledger_notes_of(source: TableSource) -> list[str]:
    """색인이 주석 대장으로 표 청크에 남긴 그 표의 주석 줄(청크 순서). 표 번호가 그 표 하나인 원문 청크에서만 읽는다(#337)."""
    return [
        str(line)
        for piece in sorted(source.raw_pieces, key=lambda item: item.chunk_index)
        if set(piece.numbers) == {source.number}
        for line in (piece.meta.get(TABLE_NOTES_METADATA_KEY) or [])
    ]


def count_body_rows(table: AssembledTable) -> int:
    """머리글 줄과 구분 줄을 뺀 행 수."""
    def rows(lines: Sequence[str]) -> int:
        return sum(1 for line in lines if line.strip() and not _SEP.match(line))

    return rows(table.full) - rows(table.header)


# ---------------------------------------------------------------- 근거 블록 조립


@dataclass(frozen=True)
class Evidence:
    """검색된 근거 하나. is_odl은 표 원문 블록 근거(글 전체가 표 하나)인지다."""

    chunk_id: str
    text: str
    document_id: str
    numbers: tuple[int, ...]
    is_odl: bool = False
    section_line: str = ""


@dataclass
class PlannedBlock:
    """조립한 블록 하나. plain이면 표가 아닌 블록(머리말과 본문은 main.py가 지금 모양으로 쓴다)."""

    evidence: Evidence
    rank: int
    plain: bool
    segments: list[Segment] = field(default_factory=list)
    tables: list[TableKey] = field(default_factory=list)  # 이 블록에 넣은 표

    def text_lines(self) -> list[str]:
        return [line for segment in self.segments for line in segment.lines]


class TableBlockAssembler:
    """근거를 순위대로 받아 블록을 만든다. 같은 표는 처음 나온(가장 높은 순위) 블록 하나에만 넣는다.

    load_sources(document_id, numbers)는 그 문서의 표 번호별 조각(TableSource)을 돌려준다. 아직 꺼내지 않은 번호가 나올 때만 부른다.
    """

    def __init__(self, load_sources: Callable[[str, Sequence[int]], Mapping[int, TableSource]]):
        self._load_sources = load_sources
        self._sources: dict[str, dict[int, TableSource]] = {}
        self.tables: dict[TableKey, AssembledTable] = {}
        self.blocks: list[PlannedBlock] = []
        self.placed: dict[TableKey, PlannedBlock] = {}
        self.dropped: list[Evidence] = []
        # 표마다 검색된 조각: 원문 청크 (chunk_index, 표 줄), 표 원문 블록 id
        self.retrieved_runs: dict[TableKey, list[tuple[int, list[str]]]] = {}
        self.retrieved_odl: dict[TableKey, set[str]] = {}
        self._rank = 0

    def _tables_for(self, evidence: Evidence) -> dict[int, AssembledTable]:
        document_id = evidence.document_id
        loaded = self._sources.setdefault(document_id, {})
        missing = [number for number in evidence.numbers if number not in loaded]
        if missing:
            for number, source in (self._load_sources(document_id, missing) or {}).items():
                loaded[int(number)] = source
            for number in missing:
                loaded.setdefault(number, TableSource(document_id, number))
            known = document_known_keys(loaded.values())
            for number, source in loaded.items():
                if (document_id, number) not in self.tables:
                    table = assemble_table(source, known)
                    if table is not None:
                        self.tables[(document_id, number)] = table
        return {number: self.tables[(document_id, number)] for number in evidence.numbers
                if (document_id, number) in self.tables}

    def add(self, evidence: Evidence) -> PlannedBlock | None:
        """근거 하나를 블록으로 만든다. 뒤 순위 블록을 뺄 기준에 걸리면 None(블록 수가 늘지 않는다)."""
        self._rank += 1
        tables = self._tables_for(evidence) if evidence.numbers and evidence.document_id else {}
        if not tables:
            block = PlannedBlock(evidence, self._rank, plain=True)
            self.blocks.append(block)
            return block
        document_id = evidence.document_id
        if evidence.is_odl:
            number = next(iter(tables))
            segments = [Segment(TABLE, [line for line in evidence.text.split("\n") if line.strip()], number)]
            self.retrieved_odl.setdefault((document_id, number), set()).add(evidence.chunk_id)
        else:
            known = document_known_keys(self._sources.get(document_id, {}).values())
            assignments = assign_runs(evidence.text, evidence.numbers, known)
            ledger_notes = {number: {_squash(line) for line in table.notes}
                            for number, table in tables.items() if table.notes_reviewed}
            segments = split_segments(evidence.text, assignments,
                                      {number: table.symbols for number, table in tables.items()}, ledger_notes)
            chunk_index = _chunk_number(evidence.chunk_id)
            for run, number in assignments:
                self.retrieved_runs.setdefault((document_id, number), []).append((chunk_index, list(run.lines)))
        own = {_squash(line) for line in evidence.text.split("\n")}
        out: list[Segment] = []
        placed_here: list[TableKey] = []
        for position, segment in enumerate(segments):
            key = (document_id, segment.table) if segment.table is not None else None
            if segment.kind != TEXT and key not in self.tables:
                _append(out, Segment(TEXT, list(segment.lines)))  # 이을 표가 없으면 원문 그대로 둔다
                continue
            if segment.kind == TABLE:
                if key in self.placed or key in placed_here:
                    continue
                placed_here.append(key)
                out.append(Segment(TABLE, list(self.tables[key].full), segment.table))
                if self.tables[key].notes_reviewed:
                    # 대장 주석: 이 근거에서 표 뒤에 이어 낼 주석 줄이 아닌 것을 모두 표 바로 아래에 둔다(표 앞 주석 포함, #337)
                    following = {_squash(line) for later in segments[position + 1:]
                                 if later.kind == NOTE and later.table == segment.table for line in later.lines}
                    extra = [line for line in self.tables[key].notes if _squash(line) not in following]
                else:
                    extra = [line for line in self.tables[key].notes if _squash(line) not in own]
                if extra:
                    _append(out, Segment(NOTE, extra, segment.table))
            elif segment.kind == NOTE:
                if key in placed_here:
                    _append(out, Segment(NOTE, list(segment.lines), segment.table))
            else:
                _append(out, Segment(TEXT, list(segment.lines)))
        block = PlannedBlock(evidence, self._rank, plain=False, segments=out, tables=placed_here)
        if not placed_here and self._drop_later_block(block, tables):
            self.dropped.append(evidence)
            return None
        for key in placed_here:
            self.placed[key] = block
        self.blocks.append(block)
        return block

    def _drop_later_block(self, block: PlannedBlock, tables: Mapping[int, AssembledTable]) -> bool:
        """표가 모두 앞 블록에 들어간 뒤 순위 블록을 뺄지(4번 규칙)."""
        remaining = [line for line in block.text_lines() if line.strip()]
        if not remaining:
            return True
        owners = [self.placed[table.key] for table in tables.values() if table.key in self.placed]
        prior = {_squash(line) for owner in owners for line in owner.text_lines()}
        new = [line for line in remaining if _squash(line) not in prior]
        if not new:
            return True
        section = _squash(block.evidence.section_line)
        first = next((line for line in block.evidence.text.split("\n") if line.strip()), "")
        return all(HEADING.match(line) or (section and line == first and _squash(line) == section) for line in new)


def _append(segments: list[Segment], segment: Segment) -> None:
    """같은 이름표가 이어지면(표 자리 제외) 한 조각으로 합친다."""
    if segments and segments[-1].kind == segment.kind and segment.kind != TABLE and segments[-1].table == segment.table:
        segments[-1].lines += segment.lines
    else:
        segments.append(segment)


def _chunk_number(chunk_id: str) -> int:
    tail = str(chunk_id).rsplit("_", 1)[-1]
    return int(tail) if tail.isdigit() else 0


def table_numbers_within(block: PlannedBlock, modes: Mapping[TableKey, str],
                         reduced_lines: Mapping[TableKey, Mapping[str, list[str]]], kept_lines: int) -> list[int]:
    """블록 본문(render_body)의 앞 kept_lines줄만 남았을 때 첫 줄이라도 남은 표의 번호."""
    numbers: list[int] = []
    position = 0
    for segment in block.segments:
        lines = segment.lines
        if segment.kind == TABLE:
            key = (block.evidence.document_id, segment.table)
            mode = modes.get(key, "full")
            if mode != "full":
                lines = reduced_lines[key][mode]
            if lines and position + 2 <= kept_lines:  # 이름표 줄과 표 첫 줄
                numbers.append(segment.table)
        position += 1 + len(lines)
    return numbers


def render_body(block: PlannedBlock, modes: Mapping[TableKey, str],
                reduced_lines: Mapping[TableKey, Mapping[str, list[str]]]) -> str:
    """블록 본문을 이름표와 함께 쓴다. modes[key]가 'full'이 아니면 그 표를 reduced_lines[key][mode](「표 일부:」)로 쓴다."""
    out: list[str] = []
    document_id = block.evidence.document_id
    for segment in block.segments:
        if segment.kind == TABLE:
            key = (document_id, segment.table)
            mode = modes.get(key, "full")
            if mode != "full":
                out += [TABLE_LABEL_PARTIAL, *reduced_lines[key][mode]]
            else:
                out += [TABLE_LABEL_FULL, *segment.lines]
        else:
            out += [LABELS[segment.kind], *segment.lines]
    return "\n".join(out)

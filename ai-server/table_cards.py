"""표 하나를 찾는 데 쓰는 짧은 글(표 소개 글)을 조립된 표에서 만든다.

검색 단위가 청크면 표 하나의 글 대부분이 값이라, 무엇에 대한 표인지 묻는 질문과 글이 잘 겹치지 않는다. 소개 글은 표마다 하나이고
문서 제목, 학년도, 표 제목, 머리글, (설정으로) 행 이름, 표 아래 주석만 담는다. 값은 넣지 않는다.
이 모듈은 글만 만드는 순수 함수다. 조각을 꺼내고 저장하고 검색하는 일은 `main.py`가 한다.

규칙(특정 문서, 학과명, 금액, 표 번호를 조건으로 쓰지 않는다):

1. 머리글: 조립된 표의 머리 줄이 하나뿐이어도 이어지는 하위 머리 줄이 있으면 함께 본다(표 칸 사실과 같은 규칙
   `_table_header_row_count`). 열마다 위에서 아래로 이어 열 이름 하나로 적고, 같은 이름은 한 번만 둔다.
2. 행 이름: 본문에서 글자인 값(금액, 수, 날짜가 아닌 값)이 가장 다양한 열 가운데 가장 왼쪽 열의 값. 같은 값은 한 번만 둔다.
3. 주석: 조립된 표의 주석 줄(`assemble_table`)을 한 줄로 잇는다.
4. 값이 없는 칸은 줄을 만들지 않는다.
"""

from __future__ import annotations

import re
from typing import Iterable, Sequence

from opendataloader_contract_adapter import _is_fact_value, _table_column_paths, _table_header_row_count
from rag_contract_builders import infer_table_value_type
from table_blocks import AssembledTable
from table_numbering import _ROW, _SEP, _cells

_LINE_BREAK = re.compile(r"<br\s*/?>", re.I)
_EMPTY_COLUMN = re.compile(r"column \d+")  # _table_column_paths가 이름 없는 열에 붙이는 이름


def _clean(value: object) -> str:
    return re.sub(r"\s+", " ", _LINE_BREAK.sub(" ", str(value or ""))).strip()


def _unique(values: Iterable[str]) -> list[str]:
    return list(dict.fromkeys(value for value in values if value))


def _row_cells(line: str) -> list[str]:
    """표 한 줄의 칸 글. 마크다운 줄(`|가|나|`)과 표 원문 블록 줄(`가 | 나`)을 모두 읽는다."""
    if _ROW.match(line):
        return [_clean(cell) for cell in _cells(line)]
    # 조립할 때 줄 끝 공백을 지우므로 끝 칸이 빈 줄은 ' |'로 끝난다
    return [_clean(cell) for cell in f"{line} ".split(" | ")]


def table_rows(table: AssembledTable) -> tuple[list[list[str]], list[list[str]]]:
    """조립된 표를 머리 줄들과 본문 줄들로 나눈다. 구분 줄과 빈 줄은 뺀다."""
    def rows_of(lines: Sequence[str]) -> list[list[str]]:
        rows = [_row_cells(line) for line in lines if not _SEP.match(line)]
        return [row for row in rows if any(row)]

    rows = rows_of(table.full)
    header_count = len(rows_of(table.header))
    if rows:
        header_count = max(header_count, _table_header_row_count(rows))
    return rows[:header_count], rows[header_count:]


def column_names(header_rows: Sequence[Sequence[str]]) -> list[str]:
    """열 이름. 머리 줄이 여럿이면 위에서 아래로 ' > '로 잇는다."""
    names = (" > ".join(path) for path in _table_column_paths(header_rows))
    return _unique(name for name in names if not _EMPTY_COLUMN.fullmatch(name))


def _is_text_value(value: str) -> bool:
    return _is_fact_value(value) and infer_table_value_type(value)[0] == "text"


def row_names(body_rows: Sequence[Sequence[str]]) -> list[str]:
    """행 이름. 글자인 값이 가장 다양한 열 가운데 가장 왼쪽 열의 값이고, 글자인 열이 없으면 빈 목록이다."""
    width = max((len(row) for row in body_rows), default=0)
    columns = [[row[index] for row in body_rows if index < len(row)] for index in range(width)]
    variety = [len({value for value in values if _is_text_value(value)}) for values in columns]
    if not any(variety):
        return []
    return _unique(value for value in columns[variety.index(max(variety))] if _is_fact_value(value))


def card_text(
    table: AssembledTable,
    *,
    document_title: object,
    academic_year: object,
    table_title: object,
    include_row_names: bool,
) -> str:
    """표 하나의 소개 글. 칸마다 한 줄이고 값이 없는 칸은 줄을 만들지 않는다."""
    header_rows, body_rows = table_rows(table)
    fields = [
        ("문서", _clean(document_title)),
        ("학년도", _clean(academic_year)),
        ("표 제목", _clean(table_title)),
        ("머리글", " | ".join(column_names(header_rows))),
        ("행 이름", ", ".join(row_names(body_rows)) if include_row_names else ""),
        ("표 아래 주석", " ".join(_unique(_clean(line) for line in table.notes))),
    ]
    return "\n".join(f"{label}: {value}" for label, value in fields if value)

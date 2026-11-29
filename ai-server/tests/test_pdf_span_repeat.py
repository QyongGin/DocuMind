"""PDF 표의 세로로 합친 칸에 숨은 글 되풀이를 한 번으로 줄이는 테스트.

지은 학교(가나대학) 자료만 쓴다. 이슈 #290: 일부 PDF는 세로로 합친 칸 아래 행마다 같은 값을 흰 글씨로 숨겨 두고,
OpenDataLoader가 글 색을 보지 않고 합친 칸 안의 글을 한 문단으로 이어 「가나학과 가나학과 가나학과」 같은 칸 글이 됐다.
머리 칸과 그 아래 합친 칸이 한 칸(문단 둘)으로 붙어 나오는 경우도 있다. JSON 길(_span_row_texts)과 마크다운 길
(_collapse_pdf_markdown_span_repeats)을 각각 본다. 되풀이 수가 합친 행 수와 맞지 않으면 건드리지 않아야 한다.
"""

from __future__ import annotations

import json

import main
from langchain_core.documents import Document
from main import _collapse_pdf_markdown_span_repeats, _load_documents
from opendataloader_contract_adapter import adapt_opendataloader_json_page, repeated_unit


def _cell(row: int, col: int, paragraphs: list[str], row_span: int = 1) -> dict:
    return {
        "type": "table cell",
        "row number": row,
        "column number": col,
        "row span": row_span,
        "column span": 1,
        "kids": [{"type": "paragraph", "content": text} for text in paragraphs],
    }


def _table_rows(rows: list[list[dict]]) -> list[list[str]]:
    """칸 목록(행마다)으로 표를 만들어 어댑터에 넣고, 어댑터가 낸 표 원문 블록을 행·칸으로 돌려준다."""
    table = {
        "type": "table",
        "id": 2,
        "rows": [{"type": "table row", "row number": r, "cells": cells} for r, cells in enumerate(rows, start=1)],
    }
    page = json.dumps({"page number": 1, "kids": [{"type": "list", "id": 1, "content": "가. 모집 결과"}, table]},
                      ensure_ascii=False)
    result = adapt_opendataloader_json_page(page, document_id=7, source="가나대학.pdf")
    block = next(b for b in result.source_blocks if " | " in b.raw_text)
    return [line.split(" | ") for line in block.raw_text.split("\n")]


# ── 덩어리 되풀이 판정 ──────────────────────────────────────────


def test_repeated_unit_needs_exact_repetition_count():
    assert repeated_unit("가나학과 가나학과 가나학과", 3) == "가나학과"
    assert repeated_unit("수시 1 수시 1", 2) == "수시 1"
    assert repeated_unit("가나학과 가나학과 가나학과", 2) is None
    assert repeated_unit("가 나 가 나", 4) is None
    assert repeated_unit("가나학과", 1) is None
    assert repeated_unit("", 2) is None


# ── JSON 길 ────────────────────────────────────────────────────


def test_hidden_repeat_in_merged_cell_is_kept_once_per_row():
    rows = _table_rows([
        [_cell(1, 1, ["학과"]), _cell(1, 2, ["전형"]), _cell(1, 3, ["모집"])],
        [_cell(2, 1, ["가나학과 가나학과 가나학과"], row_span=3), _cell(2, 2, ["일반고"]), _cell(2, 3, ["30"])],
        [_cell(3, 2, ["특성화고"]), _cell(3, 3, ["12"])],
        [_cell(4, 2, ["농어촌"]), _cell(4, 3, ["2"])],
    ])

    assert rows == [
        ["학과", "전형", "모집"],
        ["가나학과", "일반고", "30"],
        ["가나학과", "특성화고", "12"],
        ["가나학과", "농어촌", "2"],
    ]


def test_header_cell_fused_with_merged_cell_below_is_split_by_row():
    # 머리 칸(머리 두 행)과 아래 합친 칸(세 행)이 row span 5인 한 칸으로 붙고, 문단 둘(머리 글, 숨은 글 3번)을 담는다
    rows = _table_rows([
        [_cell(1, 1, ["학과", "다라학과 다라학과 다라학과"], row_span=5), _cell(1, 2, ["전형"]), _cell(1, 3, ["성적"])],
        [_cell(2, 2, [""]), _cell(2, 3, ["평균"])],
        [_cell(3, 2, ["일반고"]), _cell(3, 3, ["3.1"])],
        [_cell(4, 2, ["특성화고"]), _cell(4, 3, ["2.4"])],
        [_cell(5, 2, ["농어촌"]), _cell(5, 3, ["4.0"])],
    ])

    assert [row[0] for row in rows] == ["학과", "학과", "다라학과", "다라학과", "다라학과"]


def test_same_word_by_chance_in_merged_cell_is_not_touched():
    # 되풀이 수(2)가 합친 행 수(3)와 다르면 숨은 글로 보지 않는다
    rows = _table_rows([
        [_cell(1, 1, ["구분"]), _cell(1, 2, ["비고"])],
        [_cell(2, 1, ["가나 가나"], row_span=3), _cell(2, 2, ["가"])],
        [_cell(3, 2, ["나"])],
        [_cell(4, 2, ["다"])],
    ])

    assert [row[0] for row in rows] == ["구분", "가나 가나", "가나 가나", "가나 가나"]


def test_repeated_words_in_single_row_cell_are_not_touched():
    rows = _table_rows([
        [_cell(1, 1, ["구분"]), _cell(1, 2, ["내용"])],
        [_cell(2, 1, ["가나"]), _cell(2, 2, ["예 예 예"])],
    ])

    assert rows[1] == ["가나", "예 예 예"]


def test_two_paragraph_merged_cell_without_repeat_keeps_full_text():
    # 문단이 둘이어도 마지막 문단이 되풀이가 아니면 머리 칸과 붙은 칸으로 보지 않는다
    rows = _table_rows([
        [_cell(1, 1, ["가나학과", "야간"], row_span=3), _cell(1, 2, ["30"])],
        [_cell(2, 2, ["20"])],
        [_cell(3, 2, ["10"])],
    ])

    assert [row[0] for row in rows] == ["가나학과 야간"] * 3


def test_hidden_repeat_fix_reaches_table_fact_row_path():
    table = {
        "type": "table",
        "id": 2,
        "rows": [
            {"type": "table row", "row number": 1, "cells": [_cell(1, 1, ["학과"]), _cell(1, 2, ["전형"]),
                                                              _cell(1, 3, ["모집"])]},
            {"type": "table row", "row number": 2, "cells": [_cell(2, 1, ["가나학과 가나학과"], row_span=2),
                                                              _cell(2, 2, ["일반고"]), _cell(2, 3, ["30"])]},
            {"type": "table row", "row number": 3, "cells": [_cell(3, 2, ["특성화고"]), _cell(3, 3, ["12"])]},
        ],
    }
    page = json.dumps({"page number": 1, "kids": [{"type": "list", "id": 1, "content": "가. 모집"}, table]},
                      ensure_ascii=False)
    facts = adapt_opendataloader_json_page(page, document_id=7, source="가나대학.pdf").table_facts

    assert facts
    assert all("가나학과 가나학과" not in " ".join(fact.row_header_path) for fact in facts)
    assert {fact.row_header_path[0] for fact in facts if fact.row_header_path} == {"가나학과"}


# ── 마크다운 길 ────────────────────────────────────────────────


def test_markdown_repeat_with_blank_cells_below_is_kept_once():
    markdown = "\n".join([
        "|학과|전형|모집|",
        "|---|---|---|",
        "|가나학과 가나학과 가나학과|일반고|30|",
        "| |특성화고|12|",
        "| |농어촌|2|",
    ])

    assert _collapse_pdf_markdown_span_repeats(markdown).split("\n") == [
        "|학과|전형|모집|",
        "|---|---|---|",
        "|가나학과|일반고|30|",
        "| |특성화고|12|",
        "| |농어촌|2|",
    ]


def test_markdown_fused_header_cell_is_split_and_separator_line_is_not_counted():
    # 머리 1행 다음에 구분선, 그 아래 머리 2행과 데이터 세 행. 덩어리는 데이터 첫 행으로 간다
    markdown = "\n".join([
        "|학과<br><br>다라학과 다라학과 다라학과|전형|성적|",
        "|---|---|---|",
        "| | |평균|",
        "| |일반고|3.1|",
        "| |특성화고|2.4|",
        "| |농어촌|4.0|",
    ])

    assert _collapse_pdf_markdown_span_repeats(markdown).split("\n") == [
        "|학과|전형|성적|",
        "|---|---|---|",
        "| | |평균|",
        "|다라학과|일반고|3.1|",
        "| |특성화고|2.4|",
        "| |농어촌|4.0|",
    ]


def test_markdown_repeat_without_enough_blank_cells_below_is_not_touched():
    markdown = "\n".join([
        "|구분|비고|",
        "|---|---|",
        "|가나 가나 가나|가|",
        "| |나|",
        "|다라|다|",
    ])

    assert _collapse_pdf_markdown_span_repeats(markdown) == markdown


def test_markdown_repeat_with_filled_cell_below_is_not_touched():
    markdown = "\n".join([
        "|구분|내용|",
        "|---|---|",
        "|가나|예 예|",
        "|다라|아니요|",
    ])

    assert _collapse_pdf_markdown_span_repeats(markdown) == markdown


def test_markdown_fused_cell_without_enough_blank_cells_is_not_touched():
    markdown = "\n".join([
        "|학과<br><br>가나 가나 가나|모집|",
        "|---|---|",
        "| |30|",
        "|다라학과|20|",
    ])

    assert _collapse_pdf_markdown_span_repeats(markdown) == markdown


def test_markdown_repeat_outside_table_is_not_touched():
    markdown = "가나 가나 가나\n\n|학과|모집|\n|---|---|\n|가나학과|30|"

    assert _collapse_pdf_markdown_span_repeats(markdown) == markdown


def test_pdf_loader_output_goes_through_markdown_collapse(monkeypatch):
    class FakeLoader:
        def __init__(self, file_path: str, format: str):
            assert format == "markdown"

        def load(self):
            return [Document(page_content="|학과|모집|\n|---|---|\n|가나학과 가나학과|30|\n| |20|", metadata={"page": 1})]

    monkeypatch.setattr(main, "OpenDataLoaderPDFLoader", FakeLoader)
    documents = _load_documents("/없는/가나대학.pdf", "가나대학.pdf")

    assert documents[0].page_content == "|학과|모집|\n|---|---|\n|가나학과|30|\n| |20|"
    assert documents[0].metadata == {"page": 1}

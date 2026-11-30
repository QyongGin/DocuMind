"""표 머리글(하위 머리 줄, 줄인 표의 채운 머리글)과 표 제목의 빈칸 정리. 가나대학 합성 글만 쓴다."""

from __future__ import annotations

import pytest

import main
from table_blocks import (
    OdlPiece,
    RawPiece,
    TableSource,
    assemble_table,
    count_body_rows,
    document_known_keys,
    extend_header,
)


def _assemble(raw=(), odl=()):
    source = TableSource("51", 1, [RawPiece(index, text, (1,)) for index, text in raw],
                         [OdlPiece(f"51_odl_{page}", (page, 0), text) for page, text in odl])
    return assemble_table(source, document_known_keys([source]))


FILLED = ["학과 | 수시1차 | 수시1차 | 정시 | 정시", "학과 | 일반고 | 특성화고 | 일반고 | 특성화고", "기계과 | 10 | 5 | 3 | 2", "화학과 | 8 | 4 | 2 | 1"]
RAW = ["|학과|수시1차| |정시| |", "|---|---|---|---|---|", "| |일반고|특성화고|일반고|특성화고|", "|기계과|10|5|3|2|", "|화학과|8|4|2|1|"]


# ---------------------------------------------------------------- 하위 머리 줄


def test_filled_table_keeps_both_header_lines():
    table = _assemble(odl=[(1, "\n".join(FILLED))])
    assert table.header == FILLED[:2] and table.full == FILLED and count_body_rows(table) == 2


def test_raw_table_keeps_both_header_lines_and_separator():
    table = _assemble(raw=[(0, "\n".join(RAW))])
    assert table.header == RAW[:3] and table.full == RAW and count_body_rows(table) == 2


def test_three_header_lines():
    lines = ["학과 | 수시 | 수시 | 수시 | 수시", "학과 | 농어촌 | 농어촌 | 수급자 | 수급자", "학과 | 모집 | 경쟁 | 모집 | 경쟁", "기계과 | 1 | 2.0 | 3 | 4.0"]
    assert extend_header(lines, lines[:1]) == lines[:3]
    # 세로로 합친 칸을 빈칸으로 적은 원문 모양
    raw = ["|학과|수시| | | |", "|---|---|---|---|---|", "| |농어촌| |수급자| |", "| |모집|경쟁|모집|경쟁|", "|기계과|1|2.0|3|4.0|"]
    assert extend_header(raw, raw[:2]) == raw[:2]  # 둘째 줄의 합친 칸이 비어 있으면 값이 빈 행과 가를 수 없다


def test_next_row_is_compared_with_the_subheader():
    # 하위 머리 줄 아래의 글 행을 다시 첫 머리 줄과 견주지 않는다
    lines = ["|학과|면접| |", "|---|---|---|", "| |일시|장소|", "| |오전|본관|", "|기계과|오후|별관|"]
    assert extend_header(lines, lines[:2]) == lines[:3]


def test_header_is_at_most_two_lines_longer():
    groups = ["나" * 8, "다" * 4 + "라" * 4, "마마바바사사아아", "자차카타파하거너"]
    lines = ["가 | " + " | ".join(row) for row in groups] + ["기계과 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8"]
    assert extend_header(lines, lines[:1]) == lines[:3]
    assert extend_header(lines[:3] + lines[4:], lines[:1]) == lines[:3]


def test_single_column_group_may_have_its_own_subheader():
    # 정시는 한 열뿐이라 합친 칸이 아닌데 하위 머리글이 있다. 세로로 합친 학과 열이 있으므로 머리 줄이다
    lines = ["학과 | 수시1차 | 수시1차 | 정시", "학과 | 일반고 | 특성화고 | 일반(수능)", "기계과 | 10 | 5 | 3"]
    assert extend_header(lines, lines[:1]) == lines[:2]
    other = ["학과 | 수시1차 | 수시1차 | 정시", "기계과 | 면접 | 서류 | 실기", "화학과 | 면접 | 면접 | 면접"]
    assert extend_header(other, other[:1]) == other[:1]


@pytest.mark.parametrize("lines", [
    # 합친 칸이 없는 표
    ["학과 | 정원 | 비고", "기계과 | 많음 | 없음", "화학과 | 적음 | 없음"],
    # 합친 칸 아래에 값(수)이 놓인 행
    ["학과 | 정원 | 정원", "학과 | 40 | 30", "기계과 | 가 | 나"],
    # 모든 열이 합친 칸 아래: 노선마다 두 열(정류장, 시각)인 시간표
    ["가나 1대 | 가나 1대 | 다라 1대 | 다라 1대", "정문앞 | 여섯시 | 후문앞 | 일곱시", "사거리 | 여덟시 | 역앞 | 아홉시"],
    # 표 전체가 한 칸으로 합쳐진 제목 줄
    ["모집 안내 | 모집 안내", "학과 | 정원", "기계과 | 가"],
    # 세로로 합친 칸과 같은 글이 있어도 합치지 않은 열에 값(수)이 있으면 본문이다
    ["학과 | 수시 | 수시 | 정시", "학과 | 일반고 | 특성화고 | 30", "기계과 | 가 | 나 | 다"],
    # 열 수가 다른 행
    ["학과 | 수시 | 수시 | 정시", "학과 | 일반고 | 특성화고", "기계과 | 가 | 나 | 다"],
    # 첫 칸이 빈 본문 행
    ["사진 | 이름 | 비고", " | 시약장 | 없음", " | 저울 | 있음"],
])
def test_body_row_is_not_a_header(lines):
    assert extend_header(lines, lines[:1]) == lines[:1]


def test_rows_of_other_width_or_no_body_are_left():
    assert extend_header(["가 | 나 | 나", "가 | 다", "라 | 1"], ["가 | 나 | 나"]) == ["가 | 나 | 나"]
    only = ["학과 | 수시 | 수시", "학과 | 일반고 | 특성화고"]
    assert extend_header(only, only[:1]) == only[:1]
    assert extend_header([], []) == []


def test_repeated_header_of_several_pages_is_extended_too():
    pages = [(1, "\n".join(FILLED[:3])), (2, "\n".join([FILLED[0], FILLED[3]]))]
    table = _assemble(odl=pages)
    assert table.header == FILLED[:2]


def test_line_break_in_header_cell():
    lines = ["|학과|수시<br>모집| |", "|---|---|---|", "| |일반<br>고|특성화고|", "|기계과|1|2|"]
    assert extend_header(lines, lines[:2]) == lines[:3]
    filled = ["수업<br>연한 | 수시 | 수시 | 정시", "수업 연한 | 일반고 | 특성화고 | 일반(수능)", "3년 | 가 | 나 | 다"]
    assert extend_header(filled, filled[:1]) == filled[:2]


# ---------------------------------------------------------------- 줄인 표의 머리글


MARKDOWN_HEADER = ["|학과|수시1차|수시1차|정시|정시|", "|---|---|---|---|---|", "|학과|일반고|특성화고|일반고|특성화고|"]


def _reduced(piece):
    table = _assemble(raw=[(0, "\n".join(RAW))], odl=[(1, "\n".join(FILLED))])
    return table.retrieved_only([(3, piece)], set())


def test_raw_piece_gets_the_filled_header():
    assert _reduced([RAW[0], RAW[1], RAW[4]]) == [*MARKDOWN_HEADER, RAW[4]]
    assert _reduced(RAW) == [*MARKDOWN_HEADER, *RAW[3:]]  # 원문의 하위 머리 줄은 한 번만


def test_blank_row_below_the_header_is_kept():
    blank = "| | | | | |"
    assert _reduced([RAW[0], RAW[1], blank, RAW[4]]) == [*MARKDOWN_HEADER, blank, RAW[4]]


def test_partial_reduction_gets_the_filled_header_too():
    table = _assemble(raw=[(0, "\n".join(RAW))], odl=[(1, "\n".join(FILLED))])
    # 채운 표에서 고를 쪽이 없는 조각(글이 겹치지 않음)
    piece = [RAW[0], RAW[1], "|없는학과|99|98|97|96|"]
    table.odl_pieces = []
    assert table.partial([(3, piece)], set()) == [*MARKDOWN_HEADER, piece[2]]


def test_row_in_the_header_place_stays_as_body():
    # 앞 쪽에서 이어진 조각은 첫 행이 머리 줄 자리에 있다
    assert _reduced([RAW[4], RAW[1], RAW[3]]) == [*MARKDOWN_HEADER, RAW[4], RAW[3]]


def test_piece_of_other_width_or_without_separator_is_left():
    other = ["|학과|정원|", "|---|---|", "|기계과|40|"]
    assert _reduced(other) == other
    assert _reduced([RAW[3]]) == [RAW[3]]


def test_raw_table_reduction_is_unchanged():
    table = _assemble(raw=[(0, "\n".join(RAW))])
    assert table.retrieved_only([(0, [RAW[4]])], set()) == [*RAW[:3], RAW[4]]


# ---------------------------------------------------------------- 제목


@pytest.mark.parametrize(("text", "expected"), [
    ("목      차", "목차"),
    ("요 약 문", "요약문"),
    ("가 나 대 학", "가나대학"),
    ("농 어 촌 전 형   지 원 자 격   확 인 서   [유형 1]", "농어촌전형 지원자격 확인서 [유형 1]"),
    ("입 학 지 원 서 (Application)", "입학지원서 (Application)"),
    ("2.  정원외  전형  모집인원", "2. 정원외 전형 모집인원"),
    ("제 3장 등급별 분석", "제 3장 등급별 분석"),
    ("그 외", "그 외"),
    ("가나 다 라 마대학", "가나 다 라 마대학"),
    ("Ⅲ.  면접고사", "Ⅲ. 면접고사"),
    ("모집<br>안내", "모집 안내"),
    ("  ", ""),
])
def test_clean_heading(text, expected):
    assert main._clean_heading(text) == expected


def test_title_uses_cleaned_headings_and_prompt_section_does_not():
    meta = {"Header 1": "요 약 문", "Header 2": "제 3장  분석", "Header 4": ""}
    assert main._table_title(meta) == "요약문 > 제 3장 분석"
    assert main._format_header_path(meta) == "요 약 문 > 제 3장  분석"
    assert main._table_title({}) == ""

"""표 아래 범례 줄: 주석 표시(※ 등) 없이 기호로 시작하는 줄을 표의 칸에 쓴 기호로 찾는다. 가나대학 합성 글만 쓴다."""

from __future__ import annotations

import pytest

from table_blocks import (
    NOTE,
    TEXT,
    Evidence,
    OdlPiece,
    RawPiece,
    TableBlockAssembler,
    TableSource,
    assemble_table,
    document_known_keys,
    marker_symbols,
    render_body,
)

HEADER = ["|학과|정원|면접|", "|---|---|---|"]
TABLE = "\n".join([*HEADER, "|기계과 ♣|40|○|", "|화학과|30| |"])


def _assemble(*pieces, odl=()):
    source = TableSource("51", 1, [RawPiece(index, text, numbers) for index, text, numbers in pieces], list(odl))
    sources = [source]
    return assemble_table(source, document_known_keys(sources))


def _notes(after: str, table: str = TABLE) -> list[str]:
    return _assemble((0, f"{table}\n{after}", (1,))).notes


@pytest.mark.parametrize("line", ["♣표시: 4년제 과정이 있는 학과", "♣ 4년제 과정이 있는 학과", "- ♣ : 4년제 과정", "○ 면접을 보는 학과"])
def test_line_starting_with_a_symbol_of_the_table_is_a_note(line):
    assert _notes(line) == [line]


def test_symbols_are_taken_from_cells_not_from_a_list():
    # 처음 보는 기호도 칸에 쓰였으면 범례, 칸에 없으면 범례가 아니다
    table = "\n".join([*HEADER, "|기계과|40⬟|있음|"])
    assert _notes("⬟ 정원외 포함", table) == ["⬟ 정원외 포함"]
    assert _notes("♣ 정원외 포함", table) == []


def test_several_legend_lines_and_notes_are_mixed():
    after = "♣ 4년제 과정\n\n※ 정원외 별도\n○ 면접을 보는 학과\n접수는 9월에 한다."
    assert _notes(after) == ["♣ 4년제 과정", "※ 정원외 별도", "○ 면접을 보는 학과"]


def test_bullet_list_below_the_table_is_not_a_legend():
    # 칸에 ○가 있어도 아래 글머리표 목록은 범례가 아니다(같은 기호로 시작하는 줄이 여럿)
    assert _notes("- ○ 서류는 원본으로 낸다.\n- ○ 낸 서류는 돌려주지 않는다.") == []
    assert _notes("○ 서류는 원본으로 낸다.\n♣ 4년제 과정\n○ 낸 서류는 돌려주지 않는다.") == []


def test_legend_must_follow_the_table_without_other_text():
    assert _notes("접수는 9월에 한다.\n♣ 4년제 과정") == []
    assert _notes("## 다음 절\n♣ 4년제 과정") == []
    assert _notes(f"접수 안내\n\n{TABLE}\n♣ 4년제 과정") == ["♣ 4년제 과정"]


def test_same_symbol_after_a_heading_or_the_next_table_does_not_count():
    assert _notes("♣ 4년제 과정\n## 다음 절\n♣ 다른 설명") == ["♣ 4년제 과정"]
    text = f"{TABLE}\n♣ 4년제 과정\n|은행|계좌|\n|---|---|\n|가나은행 ♣|000|\n♣ 가상 계좌"
    sources = [TableSource("51", n, [RawPiece(0, text, (1, 2))]) for n in (1, 2)]
    known = document_known_keys(sources)
    assert [assemble_table(source, known).notes for source in sources] == [["♣ 4년제 과정"], ["♣ 가상 계좌"]]


@pytest.mark.parametrize(("cell", "symbols"), [
    ("기계과 ♣", {"♣"}), ("기계과♣◈", {"♣", "◈"}), ("기계과 ♣ ◈", {"♣", "◈"}), ("○", {"○"}), ("기계과<br>♣", {"♣"}), ("♣<br/>", {"♣"}),
    ("○ 서류는 원본으로 낸다", set()), ("기계과", set()), ("", set()), ("가격 -", set()), ("3+", set()), ("예시…", set()),
])
def test_marker_symbols_of_a_cell(cell, symbols):
    assert marker_symbols([f"|학과|{cell}|"]) == symbols
    assert marker_symbols([f"학과 | {cell}"]) == symbols


def test_line_of_symbols_only_is_not_a_legend():
    assert _notes("○ ○ ○") == []


def test_symbol_in_an_earlier_piece_or_in_the_filled_table():
    # 범례는 끝 조각 뒤에, 기호는 앞 조각의 칸에만 있다
    first = (0, "\n".join([*HEADER, "|기계과 ♣|40|있음|"]), (1,))
    last = (1, "\n".join([*HEADER, "|화학과|30|없음|"]) + "\n♣ 4년제 과정", (1,))
    assert _assemble(last, first).notes == ["♣ 4년제 과정"]
    # 원문 조각의 칸에서는 기호가 빠지고 채운 표(odl)에만 남아 있다
    filled = OdlPiece("51_odl_0", (1, 0), "학과 | 정원\n기계과 ♣ | 40")
    assert _assemble((0, "|학과|정원|\n|---|---|\n|기계과|40|\n♣ 4년제 과정", (1,)), odl=[filled]).notes == ["♣ 4년제 과정"]


def test_legend_belongs_to_the_table_above_it():
    text = f"{TABLE}\n♣ 4년제 과정\n\n|은행|계좌|\n|---|---|\n|가나은행|000|\n○ 가상 계좌"
    source_one, source_two = (TableSource("51", n, [RawPiece(0, text, (1, 2))]) for n in (1, 2))
    known = document_known_keys([source_one, source_two])
    # 표 2의 칸에는 ○가 없어 범례가 아니다
    assert assemble_table(source_one, known).notes == ["♣ 4년제 과정"]
    assert assemble_table(source_two, known).notes == []


def _blocks(pieces, retrieved, odl=()):
    sources = {1: TableSource("51", 1, [RawPiece(index, text, (1,)) for index, text in pieces], list(odl))}
    assembler = TableBlockAssembler(lambda document_id, numbers: sources)
    texts = dict(pieces)
    return [assembler.add(Evidence(f"51_{index}", texts[index], "51", (1,))) for index in retrieved]


def test_block_labels_the_legend_as_a_note():
    block, = _blocks([(0, f"{TABLE}\n♣ 4년제 과정\n접수는 9월에 한다.")], [0])
    assert [(segment.kind, segment.lines) for segment in block.segments[1:]] == [
        (NOTE, ["♣ 4년제 과정"]), (TEXT, ["접수는 9월에 한다."])]
    assert render_body(block, {}, {}).split("\n")[-4:] == ["표 아래 주석:", "♣ 4년제 과정", "내용:", "접수는 9월에 한다."]


def test_legend_of_the_last_piece_comes_with_the_whole_table():
    first = (0, "\n".join([*HEADER, "|기계과 ♣|40|있음|"]))
    last = (1, "\n".join([*HEADER, "|화학과|30|없음|"]) + "\n♣ 4년제 과정")
    block, = _blocks([first, last], [0])
    assert block.segments[-1].lines == ["♣ 4년제 과정"] and block.segments[-1].kind == NOTE
    # 끝 조각이 먼저 검색돼도 그 청크에 없는 기호로 범례를 안다
    block, = _blocks([first, last], [1])
    assert [segment.kind for segment in block.segments].count(NOTE) == 1 and block.segments[-1].lines == ["♣ 4년제 과정"]


def test_block_knows_symbols_that_are_only_in_the_filled_table():
    filled = OdlPiece("51_odl_0", (1, 0), "학과 | 정원\n기계과 ♣ | 40")
    block, = _blocks([(0, "|학과|정원|\n|---|---|\n|기계과|40|\n♣ 4년제 과정\n접수 안내")], [0], [filled])
    assert [segment.kind for segment in block.segments] == ["table", NOTE, TEXT]

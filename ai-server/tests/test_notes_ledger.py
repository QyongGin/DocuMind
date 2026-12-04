"""주석 대장(#337): 문서마다 판정한 표 주석 목록을 색인 입력으로 받아 표 청크와 근거 블록의 주석을 그 목록대로 만든다.

지은 학교(가나대학) 문서와 지은 대장만 쓴다. 대장이 없는 문서는 기호 규칙(줄이 ※, * 등으로 시작) 그대로이고 출력이 한 글자도 바뀌지 않는다.
업로드와 같은 순서(정규화 → 나누기 → 중복 줄 정리 → 짧은 청크 합치기 → 겹침 → 표 번호와 원문 블록)로 만들고 실제 출력을 고정한다.
"""

from __future__ import annotations

import json
from itertools import count

import chromadb
import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
from notes_ledger import NOTES_REVIEWED_METADATA_KEY, TABLE_NOTES_METADATA_KEY, apply_notes_ledger, parse_notes_ledger
from table_blocks import RawPiece, TableSource, assemble_table, document_known_keys

DOC = 7
FILENAME = "가나대학 장학 안내.md"
GRADE_TABLE = [
    "| 구분 | 기준 | 금액 |",
    "| --- | --- | --- |",
    "| 가 | 평점 4.3 이상 | 수업료 전액 |",
    "| 나 | 평점 4.0 이상 | 수업료 절반 |",
]
WORK_TABLE = ["| 근무지 | 시급 |", "| --- | --- |", "| 도서관 | 10030 |", "| 학생식당 | 10500 |"]
GRADE_INTRO = "성적장학금은 직전 학기 성적으로 선발합니다. 신청은 따로 하지 않으며 학과에서 추천하고 결과는 학기 초에 문자로 알립니다."
MARKED_NOTE = "※ 직전 학기 15학점 이상 이수한 학생만 받습니다."
MARKED_PLAIN = "* 문의: 가나대학 학생지원팀 02-000-0000"  # 기호로 시작하지만 주석이 아닌 글
PLAIN_NOTE = "장학금은 등록금 고지서에서 먼저 뺍니다."  # 기호 없이 시작하는 주석
AFTER_TEXT = "선발된 학생은 학기 중 휴학하면 장학금을 돌려내야 합니다. 돌려낼 금액은 학생지원팀이 문자로 알립니다."
BEFORE_NOTE = "금액은 세전 기준입니다."  # 표 앞 주석. 바로 뒤에 50자를 넘는 줄이 있어 표 앞 짧은 줄로는 복사되지 않는다
WORK_INTRO = "근로장학생은 학기마다 근무지를 새로 고릅니다. 근무 시간은 수업 시간과 겹치지 않게 학생지원팀과 정하고 한 주에 20시간을 넘지 않습니다."
ABSENT_NOTE = "※ 근무 시간은 출입 기록으로 셉니다."  # 대장에는 있으나 원문에 없는 줄

TEXT = "\n".join([
    "## 1. 성적장학금", "",
    GRADE_INTRO, "",
    *GRADE_TABLE, "",
    MARKED_NOTE,
    MARKED_PLAIN,
    PLAIN_NOTE, "",
    AFTER_TEXT, "",
    "## 2. 근로장학금", "",
    BEFORE_NOTE,
    WORK_INTRO, "",
    *WORK_TABLE,
])

LEDGER = {
    "reviewed": {"after": True, "before": True},
    "tables": {
        "1": {"after": [MARKED_NOTE, PLAIN_NOTE], "before": []},
        "2": {"after": [ABSENT_NOTE], "before": [BEFORE_NOTE]},
    },
}


def _ledger(data=None):
    return parse_notes_ledger(json.dumps(LEDGER if data is None else data, ensure_ascii=False))


def _build(pages: list[Document], ledger=None):
    """업로드와 같은 순서로 청크와 원문 블록(source_blocks에 넣는 것)을 만든다."""
    docs = main._normalize_loaded_documents(pages)
    final = main._apply_overlap(
        main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs, notes_ledger=ledger))),
        notes_ledger=ledger,
    )
    _, source_docs, _, _, _ = main._build_index_documents(final, FILENAME, DOC, [], loader_docs=docs, notes_ledger=ledger)
    return source_docs


def _chunks(source_docs) -> list[tuple[str, list[str]]]:
    # 제목 분할기가 줄 끝에 붙이는 공백 두 칸은 비교에서 뺀다
    return [(doc.metadata.get("block_type"), [line.rstrip() for line in doc.page_content.split("\n")])
            for doc in source_docs]


_COUNTER = count()


def _store(source_docs, monkeypatch) -> None:
    """원문 블록을 메모리 Chroma의 source_blocks에 넣는다(배열 메타데이터도 실제 저장과 같은 길을 탄다)."""
    collection = chromadb.EphemeralClient().get_or_create_collection(f"notes_ledger_{next(_COUNTER)}")
    for doc in source_docs:
        meta = {key: value for key, value in doc.metadata.items() if value is not None and value != []}
        collection.add(ids=[f"{meta['source_parent_chunk_id']}_source"], documents=[doc.page_content],
                       embeddings=[[0.0]], metadatas=[meta])
    monkeypatch.setattr(main, "source_block_collection", collection)
    monkeypatch.setattr(main, "TABLE_BLOCK_ENABLED", True)
    monkeypatch.setattr(main, "TABLE_BLOCK_FILL_ENABLED", False)
    monkeypatch.setattr(main, "PROMPT_DATE_LINES_ENABLED", False)


def _context(source_docs, chunk_id: str, monkeypatch) -> list[str]:
    """서버의 근거 블록 조립(_build_table_block_prompt)으로 그 청크 하나를 근거로 한 프롬프트 근거 글."""
    _store(source_docs, monkeypatch)
    hit = next(doc for doc in source_docs if doc.metadata["source_parent_chunk_id"] == chunk_id)
    question = "가나대학 장학금 기준 알려줘"
    result = main._build_table_block_prompt(None, question, None, [hit.page_content], [{**hit.metadata, "chunk_role": "raw"}],
                                            [chunk_id], 8, main._analyze_query(question))
    return [line.rstrip() for line in result.context.split("\n")]


def _table_chunk_id(source_docs, number: int) -> str:
    return next(doc.metadata["source_parent_chunk_id"] for doc in source_docs
                if doc.metadata.get("table_numbers") == [number])


# ---------------------------------------------------------------- 1. 대장이 없으면 지금과 같다


def test_without_ledger_chunks_and_assembly_are_unchanged(monkeypatch):
    # 대장 기능을 넣기 전 코드로 만든 출력 그대로다(기호 규칙: ※, * 줄이 주석, 기호 없는 주석은 글 청크)
    source_docs = _build([Document(page_content=TEXT, metadata={})])

    assert _chunks(source_docs) == [
        ("text", ["## 1. 성적장학금", GRADE_INTRO]),
        ("table", ["## 1. 성적장학금", *GRADE_TABLE, MARKED_NOTE, MARKED_PLAIN]),
        ("text", [PLAIN_NOTE, AFTER_TEXT]),
        ("text", ["## 2. 근로장학금", BEFORE_NOTE, WORK_INTRO]),
        ("table", ["## 2. 근로장학금", *WORK_TABLE]),
    ]
    assert not any(NOTES_REVIEWED_METADATA_KEY in doc.metadata or TABLE_NOTES_METADATA_KEY in doc.metadata
                   for doc in source_docs)
    assert _context(source_docs, "7_1", monkeypatch) == [
        "[출처 1]", f"문서: {FILENAME}", "섹션: 1. 성적장학금",
        "내용:", "## 1. 성적장학금",
        "표:", *GRADE_TABLE,
        "표 아래 주석:", MARKED_NOTE, MARKED_PLAIN,
    ]
    assert _context(source_docs, "7_4", monkeypatch) == [
        "[출처 1]", f"문서: {FILENAME}", "섹션: 2. 근로장학금",
        "내용:", "## 2. 근로장학금",
        "표:", *WORK_TABLE,
    ]


# ---------------------------------------------------------------- 2~3, 5. 대장이 있으면 대장 줄만 주석


def test_ledger_lines_are_the_only_notes_of_table_chunks():
    source_docs = _build([Document(page_content=TEXT, metadata={})], _ledger())

    assert _chunks(source_docs) == [
        ("text", ["## 1. 성적장학금", GRADE_INTRO]),
        # 기호 없는 대장 줄이 복사되고, 대장에 없는 * 줄은 표 청크에 없다
        ("table", ["## 1. 성적장학금", *GRADE_TABLE, MARKED_NOTE, PLAIN_NOTE]),
        ("text", [MARKED_NOTE, MARKED_PLAIN, PLAIN_NOTE, AFTER_TEXT]),
        ("text", ["## 2. 근로장학금", BEFORE_NOTE, WORK_INTRO]),
        # 표 앞 주석은 표 앞에 둔다
        ("table", ["## 2. 근로장학금", BEFORE_NOTE, *WORK_TABLE]),
    ]
    notes = {doc.metadata["source_parent_chunk_id"]: doc.metadata.get(TABLE_NOTES_METADATA_KEY) for doc in source_docs}
    assert notes == {"7_0": None, "7_1": [MARKED_NOTE, PLAIN_NOTE], "7_2": None, "7_3": None, "7_4": [BEFORE_NOTE]}
    assert {doc.metadata.get(NOTES_REVIEWED_METADATA_KEY) for doc in source_docs} == {True}


def test_assembled_block_notes_come_from_ledger(monkeypatch):
    source_docs = _build([Document(page_content=TEXT, metadata={})], _ledger())

    assert _context(source_docs, "7_1", monkeypatch) == [
        "[출처 1]", f"문서: {FILENAME}", "섹션: 1. 성적장학금",
        "내용:", "## 1. 성적장학금",
        "표:", *GRADE_TABLE,
        "표 아래 주석:", MARKED_NOTE, PLAIN_NOTE,
    ]
    # 표 앞 주석도 같은 이름표로 표 뒤에 낸다(이름표와 순서는 지금 것 그대로)
    assert _context(source_docs, "7_4", monkeypatch) == [
        "[출처 1]", f"문서: {FILENAME}", "섹션: 2. 근로장학금",
        "내용:", "## 2. 근로장학금",
        "표:", *WORK_TABLE,
        "표 아래 주석:", BEFORE_NOTE,
    ]


def test_marked_line_not_in_ledger_is_not_a_note(monkeypatch):
    # 대장이 판정한 표 1에 기호 줄이 둘 있어도 대장에 있는 하나만 주석이다. 대장이 빈 문서는 주석이 없다
    empty = {"reviewed": {"after": True, "before": False}, "tables": {}}
    source_docs = _build([Document(page_content=TEXT, metadata={})], _ledger(empty))

    assert _chunks(source_docs)[1] == ("table", ["## 1. 성적장학금", *GRADE_TABLE])
    context = _context(source_docs, "7_1", monkeypatch)
    assert "표 아래 주석:" not in context
    assert MARKED_PLAIN not in context and MARKED_NOTE not in context


# ---------------------------------------------------------------- 4. 못 찾은 대장 줄


def test_ledger_line_missing_from_text_is_counted_and_indexing_goes_on():
    ledger = _ledger()
    source_docs = _build([Document(page_content=TEXT, metadata={})], ledger)

    assert len(source_docs) == 5
    assert [(missing.table, missing.side, missing.line, missing.reason) for missing in ledger.missing] == [
        (2, "after", ABSENT_NOTE, "line_not_found"),
    ]


def test_ledger_for_table_number_not_in_document_is_counted():
    ledger = _ledger({"reviewed": {"after": True, "before": False}, "tables": {"9": {"after": [PLAIN_NOTE]}}})
    _build([Document(page_content=TEXT, metadata={})], ledger)

    assert [(missing.table, missing.reason) for missing in ledger.missing] == [(9, "table_not_found")]


def test_upload_form_takes_ledger_and_reports_missing_count(monkeypatch):
    captured = {}

    async def fake_pipeline(tmp_path, filename, document_id, document_metadata=None, notes_ledger=None):
        captured["ledger"] = notes_ledger
        notes_ledger.missing.append(object())
        return 3

    monkeypatch.setattr(main, "_run_upload_pipeline", fake_pipeline)
    response = TestClient(main.app).post(
        "/documents", files={"file": ("안내.html", b"<p>a</p>", "text/html")},
        data={"document_id": "55", "notes_ledger": json.dumps(LEDGER, ensure_ascii=False)})

    assert response.status_code == 200
    assert response.json() == {"status": "success", "filename": "안내.html", "chunks": 3, "notes_ledger_missing": 1}
    assert captured["ledger"].after == {1: [MARKED_NOTE, PLAIN_NOTE], 2: [ABSENT_NOTE]}
    assert captured["ledger"].before == {2: [BEFORE_NOTE]}


def test_upload_without_ledger_answers_as_before(monkeypatch):
    captured = {}

    async def fake_pipeline(tmp_path, filename, document_id, document_metadata=None, notes_ledger=None):
        captured["ledger"] = notes_ledger
        return 3

    monkeypatch.setattr(main, "_run_upload_pipeline", fake_pipeline)
    response = TestClient(main.app).post("/documents", files={"file": ("안내.html", b"<p>a</p>", "text/html")},
                                         data={"document_id": "55"})

    assert response.json() == {"status": "success", "filename": "안내.html", "chunks": 3}
    assert captured["ledger"] is None


@pytest.mark.parametrize("raw", ["{", "[]", '{"tables": {"가": {"after": []}}}', '{"tables": {"1": {"after": "줄"}}}'])
def test_malformed_ledger_is_rejected(monkeypatch, raw):
    monkeypatch.setattr(main, "_run_upload_pipeline", lambda *args, **kwargs: pytest.fail("색인하면 안 된다"))
    response = TestClient(main.app).post("/documents", files={"file": ("안내.html", b"<p>a</p>", "text/html")},
                                         data={"document_id": "55", "notes_ledger": raw})
    assert response.status_code == 400


def test_ledger_not_reviewed_after_table_is_treated_as_no_ledger():
    assert parse_notes_ledger(json.dumps({"reviewed": {"after": False, "before": False}, "tables": {}})) is None
    assert parse_notes_ledger(None) is None and parse_notes_ledger("") is None


# ---------------------------------------------------------------- 6. 글 청크는 주석 줄을 그대로 가진다


def test_text_chunks_keep_every_line_outside_tables():
    source_docs = _build([Document(page_content=TEXT, metadata={})], _ledger())

    text_lines = {line.rstrip() for doc in source_docs if doc.metadata.get("block_type") == "text"
                  for line in doc.page_content.split("\n")}
    original = [line for line in TEXT.split("\n") if line.strip() and not line.startswith("|")]
    assert [line for line in original if line not in text_lines] == []


# ---------------------------------------------------------------- 7. 표 조회 API


def test_table_lookup_gives_ledger_notes(monkeypatch):
    source_docs = _build([Document(page_content=TEXT, metadata={})], _ledger())
    _store(source_docs, monkeypatch)

    assert main._lookup_table(DOC, 1)["table"]["notes"] == [MARKED_NOTE, PLAIN_NOTE]
    assert main._lookup_table(DOC, 2)["table"]["notes"] == [BEFORE_NOTE]


def test_table_lookup_without_ledger_keeps_marked_notes(monkeypatch):
    source_docs = _build([Document(page_content=TEXT, metadata={})])
    _store(source_docs, monkeypatch)

    assert main._lookup_table(DOC, 1)["table"]["notes"] == [MARKED_NOTE, MARKED_PLAIN]


# ---------------------------------------------------------------- 조각으로 나뉜 표, 쪽을 넘는 표


def test_large_table_pieces_get_ledger_notes_once(monkeypatch):
    head = ["| 학과 | 인원 | 지급액 |", "| --- | --- | --- |"]
    rows = [f"| 가나학과 {i}반 | {20 + i}명 | 수업료의 {10 + i}% |" for i in range(1, 41)]
    note = "지급액은 학기마다 다시 정합니다."
    text = "## 6. 장학금 지급 기준\n\n" + "\n".join(head + rows) + "\n\n" + note + "\n\n## 7. 문의\n\n학생지원팀에 묻습니다."
    ledger = _ledger({"reviewed": {"after": True, "before": False}, "tables": {"1": {"after": [note]}}})
    source_docs = _build([Document(page_content=text, metadata={})], ledger)

    pieces = [doc for doc in source_docs if doc.metadata.get("table_numbers") == [1]]
    assert len(pieces) == 2
    assert [note in doc.page_content for doc in pieces] == [False, True]
    assert ledger.missing == []
    _store(source_docs, monkeypatch)
    assert main._lookup_table(DOC, 1)["table"]["notes"] == [note]
    context = _context(source_docs, pieces[0].metadata["source_parent_chunk_id"], monkeypatch)
    assert context.count(note) == 1


def test_table_over_two_pages_gets_ledger_notes_in_its_last_chunk_only():
    # 쪽을 넘는 표는 표 번호 규칙이 두 청크에 같은 번호를 준다. 주석은 마지막 청크에 한 번만 복사한다
    texts = ["## 표\n" + "\n".join(GRADE_TABLE), "가나대학 안내 글입니다.", "\n".join(GRADE_TABLE[2:]), PLAIN_NOTE]
    ledger = _ledger({"reviewed": {"after": True, "before": False}, "tables": {"1": {"after": [PLAIN_NOTE]}}})

    new_texts, chunk_notes = apply_notes_ledger(texts, [[1], [], [1], []], ledger)

    assert new_texts == [texts[0], texts[1], texts[2] + "\n" + PLAIN_NOTE, texts[3]]
    assert chunk_notes == [[], [], [PLAIN_NOTE], []]
    pieces = [RawPiece(index, text, (1,), {NOTES_REVIEWED_METADATA_KEY: True,
                                            **({TABLE_NOTES_METADATA_KEY: notes} if notes else {})})
              for index, (text, notes) in enumerate(zip(new_texts, chunk_notes)) if index in (0, 2)]
    source = TableSource("7", 1, raw_pieces=pieces)
    assert assemble_table(source, document_known_keys([source])).notes == [PLAIN_NOTE]


def test_ledger_line_is_found_by_text_without_spaces_and_copied_as_written():
    texts = ["\n".join(GRADE_TABLE), "장학금은  등록금 고지서에서<br>먼저 뺍니다."]
    ledger = _ledger({"reviewed": {"after": True, "before": False}, "tables": {"1": {"after": [PLAIN_NOTE]}}})

    new_texts, chunk_notes = apply_notes_ledger(texts, [[1], []], ledger)

    assert chunk_notes == [["장학금은  등록금 고지서에서<br>먼저 뺍니다."], []]
    assert ledger.missing == []

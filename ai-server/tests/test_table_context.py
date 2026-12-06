"""관리자 표 주석 검토 재료(#343): 표 번호마다 표 머리, 표 앞 줄과 뒤 줄, 되풀이 수, 주석 후보.

가나대학 합성 문서만 쓴다. 표 둘이 든 「동아리 안내」를 검색에서 뺀 상태로 색인하고 GET /documents/{id}/table-context를 부른다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
import table_context
from table_numbering import _squash
from test_table_cards import Index

DOC = 881
SOURCE = "가나대학 동아리 안내.html"
CHUNKS = [
    "## 동아리 안내\n가나대학 동아리는 매년 3월에 모집합니다.\n아래 표를 참고하세요.",
    "## 동아리 현황\n|분과|동아리|회원|\n|---|---|---|\n|체육|바람길|20명|\n|음악|소리샘|30명|\n※ 회원은 3월 기준\n※ 문의: 학생지원팀",
    "가입 신청은 학생회관 2층에서 받습니다.",
    "## 동아리방 배정\n|동아리|방|\n|---|---|\n|바람길|101호|\n|소리샘|102호|\n※ 문의: 학생지원팀",
    "## 다음 안내\n졸업 앨범 촬영은 5월입니다.",
]
HEADERS = [{"Header 2": "동아리 안내"}, {"Header 2": "동아리 현황"}, {"Header 2": "동아리 현황"},
           {"Header 2": "동아리방 배정"}, {"Header 2": "다음 안내"}]


@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _upload(excluded: bool) -> None:
    docs = [Document(page_content=text, metadata=dict(headers)) for text, headers in zip(CHUNKS, HEADERS)]
    metadata = main._document_metadata_from_form(ledger_id="gana/club", search_excluded=excluded)
    main._store_document_chunks(docs, SOURCE, DOC, [], None, metadata,
                                loader_docs=[Document(page_content="\n\n".join(CHUNKS), metadata={})])


def _texts(lines: list[dict]) -> list[str]:
    return [line["text"] for line in lines]


@pytest.fixture
def contexts(index):
    _upload(excluded=True)
    response = TestClient(main.app).get(f"/documents/{DOC}/table-context")
    assert response.status_code == 200
    return {item["table_number"]: item for item in response.json()}


def test_lines_before_and_after_each_table(contexts):
    assert sorted(contexts) == [1, 2]
    first, second = contexts[1], contexts[2]
    # 앞 줄: 앞 글 청크를 거꾸로 글자 있는 제목 줄까지 읽고, 표 청크 안 표 앞 줄을 잇는다
    assert _texts(first["lines_before"]) == [
        "## 동아리 안내", "가나대학 동아리는 매년 3월에 모집합니다.", "아래 표를 참고하세요.", "## 동아리 현황"]
    # 뒤 줄: 표 청크 끝 표 줄 뒤와 다음 글 청크. 다음 표 청크에서 멈춘다
    assert _texts(first["lines_after"]) == ["※ 회원은 3월 기준", "※ 문의: 학생지원팀", "가입 신청은 학생회관 2층에서 받습니다."]
    # 앞 글 청크를 읽다가 앞 표 청크에서 멈춘다
    assert _texts(second["lines_before"]) == ["가입 신청은 학생회관 2층에서 받습니다.", "## 동아리방 배정"]
    # 글자 있는 제목 줄은 넣고 멈춘다
    assert _texts(second["lines_after"]) == ["※ 문의: 학생지원팀", "## 다음 안내"]
    assert [line["n"] for line in first["lines_before"]] == [1, 2, 3, 4]


def test_head_rows_and_header_for_matching(contexts):
    first = contexts[1]
    assert first["head_rows"] == ["|분과|동아리|회원|", "|---|---|---|", "|체육|바람길|20명|", "|음악|소리샘|30명|"]
    assert first["rows_total"] == 4
    assert first["header"][0] == "|분과|동아리|회원|"
    assert first["title"] == "동아리 현황"


def test_repeats_count_same_side_only(contexts):
    # 「문의」 줄은 두 표의 뒤 줄에 모두 있다. 「가입 신청」 줄은 표 1의 뒤, 표 2의 앞이라 세지 않는다
    assert contexts[1]["repeats"] == {"before": {}, "after": {"2": 1}}
    assert contexts[2]["repeats"] == {"before": {}, "after": {"1": 1}}


def test_note_candidates_follow_symbol_rule(contexts):
    after = {line["text"]: line for line in contexts[1]["lines_after"]}
    assert after["※ 회원은 3월 기준"]["candidate"] is True
    assert after["※ 회원은 3월 기준"]["source"] == "symbol_rule"
    plain = after["가입 신청은 학생회관 2층에서 받습니다."]
    assert (plain["candidate"], plain["source"]) == (False, None)


def test_lines_carry_squashed_key_for_ledger_matching(contexts):
    for item in contexts.values():
        for line in item["lines_before"] + item["lines_after"]:
            assert line["key"] == _squash(line["text"])


def test_same_result_when_document_is_searchable(index):
    _upload(excluded=False)
    body = TestClient(main.app).get(f"/documents/{DOC}/table-context").json()
    assert [item["table_number"] for item in body] == [1, 2]


def test_document_without_tables_is_empty(index):
    index.add("60", 0, "## 안내\n표가 없는 글", [], "가나대학 안내.html")
    assert TestClient(main.app).get("/documents/60/table-context").json() == []


def test_load_failure_is_an_error_not_empty(index, monkeypatch):
    class Broken:
        def get(self, **kwargs):
            raise RuntimeError("chroma down")

    monkeypatch.setattr(main, "source_block_collection", Broken())
    assert TestClient(main.app).get(f"/documents/{DOC}/table-context").status_code == 503


def test_line_limits_are_settings():
    blocks = [{"chunk_index": 0, "text": "\n".join(f"앞 줄 {i}" for i in range(20)), "table_numbers": [], "title": ""},
              {"chunk_index": 1, "text": "|가|나|\n|---|---|\n|1|2|", "table_numbers": [1], "title": ""},
              {"chunk_index": 2, "text": "\n".join(f"뒤 줄 {i}" for i in range(20)), "table_numbers": [], "title": ""}]
    item = table_context.table_contexts(blocks)[0]
    assert len(item["lines_before"]) == table_context.BEFORE_MAX == 8
    assert len(item["lines_after"]) == table_context.AFTER_MAX == 14
    assert item["lines_before"][-1]["text"] == "앞 줄 19"


def test_symbol_rule_marks_only_lines_after_table():
    # 지금 색인은 기호 규칙을 표 뒤 줄에만 쓴다. 표 앞 줄(범례)은 기호로 시작해도 규칙 후보가 아니다
    blocks = [{"chunk_index": 0, "text": "※ 단위: 명\n|가|나|\n|---|---|\n|1|2|\n※ 3월 기준", "table_numbers": [1], "title": ""}]
    item = table_context.table_contexts(blocks)[0]
    assert [(line["text"], line["candidate"], line["source"]) for line in item["lines_before"]] == [
        ("※ 단위: 명", False, None)]
    assert [(line["text"], line["candidate"], line["source"]) for line in item["lines_after"]] == [
        ("※ 3월 기준", True, "symbol_rule")]

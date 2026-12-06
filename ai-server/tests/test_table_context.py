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


def test_lines_after_follow_original_order_when_notes_moved_into_table_chunk():
    # 색인은 표 바로 뒤 주석 줄을 표 청크로 옮기고, 기호 없는 글 줄 뒤의 주석 줄은 표 청크에 복사한다(글 청크에도 남는다).
    # 원문 순서: ※ 한 학기, 성적 기준, ※ 신청 기간
    blocks = [
        {"chunk_index": 0, "text": "|구분|금액|\n|---|---|\n|성적|50%|\n※ 한 학기에 하나만\n※ 신청 기간은 따로 알림",
         "table_numbers": [1], "title": ""},
        {"chunk_index": 1, "text": "성적은 직전 학기 기준\n※ 신청 기간은 따로 알림", "table_numbers": [], "title": ""},
        {"chunk_index": 2, "text": "## 문의\n학생지원팀", "table_numbers": [], "title": ""},
    ]
    item = table_context.table_contexts(blocks)[0]
    assert [(line["n"], line["text"]) for line in item["lines_after"]] == [
        (1, "※ 한 학기에 하나만"), (2, "성적은 직전 학기 기준"), (3, "※ 신청 기간은 따로 알림"), (4, "## 문의")]


HTML = """<!DOCTYPE html><html><head><meta charset="utf-8"><title>가나대학 장학금 안내</title></head><body>
<h1>가나대학 장학금 안내</h1><p>가나대학은 재학생에게 교내 장학금을 지급합니다.</p>
<h2>가. 교내 장학금</h2><p>○: 지급, ×: 지급 안 함</p>
<table><tr><th>장학 구분</th><th>대상</th><th>금액</th></tr>
<tr><td>성적 우수</td><td>평점 3.5 이상</td><td>등록금 50%</td></tr>
<tr><td>근로</td><td>교내 근로 학생</td><td>시간당 1만 원</td></tr></table>
<p>※ 장학금은 한 학기에 하나만 받을 수 있음</p>
<p>성적은 직전 학기 성적을 기준으로 함</p>
<p>※ 신청 기간은 학기마다 따로 알림</p>
<h2>나. 문의</h2><p>학생지원팀</p></body></html>"""


@pytest.mark.parametrize("excluded", [True, False])
def test_uploaded_html_lines_after_keep_original_order(index, excluded):
    client = TestClient(main.app)
    response = client.post("/documents", files={"file": ("가나대학_장학금_안내.html", HTML.encode())},
                           data={"document_id": "882", "search_excluded": str(excluded).lower()})
    assert response.status_code == 200
    item = client.get("/documents/882/table-context").json()[0]
    assert _texts(item["lines_after"]) == [
        "※ 장학금은 한 학기에 하나만 받을 수 있음", "성적은 직전 학기 성적을 기준으로 함",
        "※ 신청 기간은 학기마다 따로 알림", "## 나. 문의"]
    assert [line["n"] for line in item["lines_after"]] == [1, 2, 3, 4]


def test_line_limit_counts_moved_notes_too():
    blocks = [{"chunk_index": 0, "text": "|가|나|\n|---|---|\n|1|2|\n※ 주석 1\n※ 주석 2", "table_numbers": [1], "title": ""},
              {"chunk_index": 1, "text": "\n".join(f"뒤 줄 {i}" for i in range(20)), "table_numbers": [], "title": ""}]
    lines = table_context.table_contexts(blocks)[0]["lines_after"]
    assert len(lines) == table_context.AFTER_MAX
    assert lines[0]["text"] == "※ 주석 1" and lines[-1]["text"] == "뒤 줄 11"

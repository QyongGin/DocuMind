"""관리자 문서 검토의 묶음 후보와 학년도 후보(#343): 규칙만으로 같은 종류 문서의 다른 해 판을 찾는다.

가나대학 합성 문서만 쓴다. 해마다 나오는 「등록금 납부 안내」 두 판(첨부 파일)과 같은 글의 본문, 제목이 바뀐 같은 종류 문서,
관계없는 「동아리 현황」을 섞고, 순수 함수(review_candidates)와 경로(POST /review/group-candidates)를 함께 본다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
import review_candidates as rc
from test_table_cards import Index

PAY = "|구분|납부 기간|납부 방법|\n|---|---|---|\n|1차|3월 2일|가상계좌|"
SCHOLAR = "|학과|수업료|실험실습비|\n|---|---|---|\n|기계과|300만원|20만원|"
SPLIT = "|분할 차수|납부 비율|납부 일정|\n|---|---|---|\n|1회|50%|3월|"
CLUB = "|분과|동아리|지도교수|\n|---|---|---|\n|체육|바람길|홍길동|"
BODY = "## 등록금 납부\n등록금은 지정한 가상계좌로만 납부할 수 있습니다\n분할 납부는 학생지원팀에 미리 신청해야 합니다"


def _blocks(*texts: str) -> list[dict]:
    """블록 목록. 표 줄이 든 글은 표 번호를 차례로 단다."""
    out, number = [], 0
    for text in texts:
        numbers = []
        if "|---|" in text:
            number += 1
            numbers = [number]
        out.append({"text": text, "table_numbers": numbers})
    return out


def _doc(document_id: str, title: str, *, parent_title=None, posted_at=None, board="학사공지", year=None,
         group=None, fmt="hwp", blocks=()) -> dict:
    return {"document_id": document_id, "title": title, "parent_title": parent_title, "board": board,
            "posted_at": posted_at, "academic_year": year, "group_key": group, "format": fmt, "blocks": list(blocks)}


def _docs() -> list[dict]:
    return [
        # 2025판 첨부
        _doc("1", "2025학년도 가나대학 등록금 납부 안내.hwp", parent_title="2025학년도 등록금 납부 안내",
             posted_at="2025-02-01", year=2025, group="가나-등록금", blocks=_blocks(BODY, PAY, SCHOLAR, SPLIT)),
        # 2026판 첨부(검토 대상)
        _doc("2", "2026학년도 가나대학 등록금 납부 안내.hwp", parent_title="2026학년도 등록금 납부 안내",
             posted_at="2026-02-03", group="가나-등록금", blocks=_blocks(BODY, PAY, SCHOLAR, SPLIT)),
        # 2026판과 같은 글의 본문(첨부가 아님). 같은 글이라 판으로 보지 않는다
        _doc("3", "2026학년도 등록금 납부 안내", posted_at="2026-02-03", fmt="html",
             blocks=_blocks("2026학년도 등록금 납부 안내를 붙임과 같이 알립니다")),
        # 제목이 바뀐 같은 종류 문서: 표 머리 셋이 겹친다
        _doc("4", "가나대학 학기별 수업료 안내.pdf", posted_at="2024-02-05", fmt="pdf",
             blocks=_blocks("## 수업료 안내\n이번 학기 수업료를 아래와 같이 알립니다", PAY, SCHOLAR, SPLIT)),
        # 관계없는 문서인데 묶음에 잘못 들어 있다
        _doc("5", "가나대학 동아리 현황.html", posted_at="2026-03-02", fmt="html", group="가나-등록금",
             blocks=_blocks("## 동아리 현황\n동아리 회원은 매년 삼월에 새로 모집합니다", CLUB)),
    ]


def _review(target="2", docs=None) -> dict:
    return rc.group_review(target, docs if docs is not None else _docs())


def _member(result: dict, document_id: str) -> dict | None:
    return next((m for m in result["members"] if m["document_id"] == document_id), None)


def test_title_skeleton_drops_years_and_dated_brackets():
    assert rc.title_skeleton("2025학년도 가나대학 등록금 납부 안내.hwp") == "가나대학등록금납부안내"
    assert rc.title_skeleton("[신청기간: 6.14.(금)~6.20.(목)] 26년 가나대학 장학 공고") == "가나대학장학공고"
    assert rc.title_skeleton("2025학년도 가나대학 등록금 납부 안내.hwp") == rc.title_skeleton("2026학년도 가나대학 등록금 납부 안내.pdf")


def test_finds_other_year_edition_by_title_skeleton():
    member = _member(_review(), "1")
    assert member is not None
    assert member["edition"] is True and member["signals"]["title"] is True
    assert member["evidence"]["title"] == "가나대학등록금납부안내"
    assert member["signals"]["header"] and member["signals"]["body"]
    assert member["academic_year"] == 2025


def test_finds_renamed_document_by_table_heads():
    member = _member(_review(), "4")
    assert member is not None
    assert member["signals"]["title"] is False and member["signals"]["header"] is True
    assert member["edition"] is False and member["renamed"] is True
    assert member["evidence"]["header"]["matched_tables"] == 3
    assert member["evidence"]["header"]["line"].startswith("|")


def test_body_and_attachment_of_same_post_are_not_editions():
    # 3은 2와 같은 글(상위 글 제목과 게시일이 같음)이라 제목 신호가 있어도 후보에 내지 않는다
    assert _member(_review(), "3") is None
    # 같은 본문은 다른 해의 첨부(1)와는 판이다
    assert _member(_review("3"), "1")["edition"] is True


def test_post_key_decides_same_post_when_given():
    docs = _docs()
    # 게시일이 달라도 같은 post_key면 같은 글이다
    docs[2] = {**docs[2], "posted_at": "2026-02-04", "post_key": "글-26"}
    docs[1] = {**docs[1], "post_key": "글-26"}
    assert _member(_review(docs=docs), "3") is None
    # 상위 글 제목과 게시일이 같아도 post_key가 다르면 다른 글이다
    docs[2] = {**docs[2], "posted_at": "2026-02-03", "post_key": "글-27"}
    assert _member(_review(docs=docs), "3")["signals"]["title"] is True


def test_members_are_sorted_by_signal_count():
    ids = [m["document_id"] for m in _review()["members"]]
    assert ids.index("1") < ids.index("4")
    assert "5" not in ids


def test_unrelated_document_in_same_group_is_weak():
    weak = {item["document_id"]: item for item in _review()["weak"]}
    assert set(weak) == {"5"}
    assert weak["5"]["reason"] == "weak"


def test_generic_table_head_is_not_a_signal():
    # 같은 머리의 표가 흔한 문서 수(기준 10)보다 많이 나오면 흔한 틀로 보고 신호에서 뺀다
    common = [_doc(str(100 + i), f"가나대학 공지 {i}호 {'가나다라마바사'[i % 7]}{i}", blocks=_blocks(CLUB))
              for i in range(rc.DEFAULT_SETTINGS.generic_docs + 1)]
    result = _review("100", common)
    assert all(not m["signals"]["header"] for m in result["members"])


@pytest.mark.parametrize(("doc", "year", "source"), [
    (_doc("9", "2026학년도 가나대학 등록금 납부 안내.hwp", posted_at="2025-12-30"), 2026, "제목 학년도"),
    (_doc("9", "가나대학 등록금 납부 안내.hwp", parent_title="2027학년도 등록금 안내", posted_at="2026-12-30"),
     2027, "상위 제목 학년도"),
    (_doc("9", "가나대학 등록금 납부 안내.hwp", posted_at="2026-12-30",
          blocks=_blocks("## 안내\n2027학년도 1학기 등록금 납부 일정입니다")), 2027, "본문 학년도"),
    (_doc("9", "가나대학 등록금 납부 안내.hwp", posted_at="2026-12-30"), 2026, "게시일"),
    (_doc("9", "가나대학 등록금 납부 안내.hwp"), None, None),
])
def test_year_candidate_source(doc, year, source):
    result = rc.group_review("9", [doc])
    assert (result["year"]["year"], result["year"]["source"]) == (year, source)
    if year is not None:
        picked = next(c for c in result["years"] if c["source"] == source)
        assert picked["year"] == year and picked["evidence"]


def test_member_with_close_title_and_no_tables_is_not_weak():
    docs = _docs() + [_doc("7", "2024학년도 가나대학 등록금 납부 안내.hwp", posted_at="2024-02-01", group="가나-등록금")]
    assert {item["document_id"] for item in _review(docs=docs)["weak"]} == {"5"}


# ---- 경로 -------------------------------------------------------------------------------------------------

@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _upload(index, document_id: int, filename: str, texts: list[str], excluded: bool) -> None:
    docs = [Document(page_content=text, metadata={}) for text in texts]
    metadata = main._document_metadata_from_form(ledger_id=f"gana/{document_id}", search_excluded=excluded)
    main._store_document_chunks(docs, filename, document_id, [], None, metadata,
                                loader_docs=[Document(page_content="\n\n".join(texts), metadata={})])


def _catalog_entry(doc: dict) -> dict:
    return {key: doc[key] for key in ("document_id", "title", "parent_title", "board", "posted_at", "academic_year",
                                      "group_key", "post_key") if key in doc}


def test_route_reads_blocks_from_index_including_excluded_target(index):
    docs = {doc["document_id"]: doc for doc in _docs()}
    _upload(index, 1, docs["1"]["title"], [BODY, PAY, SCHOLAR, SPLIT], excluded=False)
    # 검토 대상은 검색에서 뺀 상태로 먼저 색인된다
    _upload(index, 2, docs["2"]["title"], [BODY, PAY, SCHOLAR, SPLIT], excluded=True)
    _upload(index, 5, docs["5"]["title"], ["## 동아리 현황\n동아리 회원은 매년 삼월에 새로 모집합니다", CLUB],
            excluded=False)
    # 파일 형식만 다른 2024판: 형식은 색인의 파일명에서 읽는다
    pdf = _doc("6", "2024학년도 가나대학 등록금 납부 안내.pdf", parent_title="2024학년도 등록금 납부 안내",
               posted_at="2024-02-02", year=2024)
    _upload(index, 6, pdf["title"], [BODY, PAY, SCHOLAR, SPLIT], excluded=False)
    catalog = [_catalog_entry(doc) for doc in (docs["1"], docs["2"], docs["5"], pdf)]
    response = TestClient(main.app).post("/review/group-candidates", json={"document_id": "2", "catalog": catalog})
    assert response.status_code == 200
    body = response.json()
    assert body["document_id"] == "2" and body["method"] == "RULE"
    member = next(m for m in body["members"] if m["document_id"] == "1")
    assert member["signals"] == {"title": True, "header": True, "body": True, "board_format": True}
    other_format = next(m for m in body["members"] if m["document_id"] == "6")
    assert other_format["signals"] == {"title": True, "header": True, "body": True, "board_format": False}
    assert body["year"] == {"year": 2026, "source": "제목 학년도"}
    assert [item["document_id"] for item in body["weak"]] == ["5"]


def test_route_rejects_target_missing_from_catalog(index):
    response = TestClient(main.app).post("/review/group-candidates", json={
        "document_id": "2", "catalog": [_catalog_entry(_docs()[0])]})
    assert response.status_code == 404


def test_route_passes_post_key(index):
    docs = {doc["document_id"]: doc for doc in _docs()}
    for key in ("1", "2"):
        _upload(index, int(key), docs[key]["title"], [BODY, PAY], excluded=False)
    catalog = [{**_catalog_entry(docs[key]), "post_key": "같은-글"} for key in ("1", "2")]
    body = TestClient(main.app).post("/review/group-candidates", json={"document_id": "2", "catalog": catalog}).json()
    assert body["members"] == []

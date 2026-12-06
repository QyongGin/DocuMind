"""관리자 검사용 문서 색인 요약(#378): GET /documents/{id}/index-summary.

가나대학 합성 문서만 쓴다. 검색 문서와 검색 제외 문서를 색인하고, 네 컬렉션 항목 수와 묶음 값, 학년도, 검색 제외, 대장 표시를
견준다. 검색 제외 문서는 source_blocks에만 있어 documents 컬렉션만 보면 「색인에 없음」으로 보인다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
from test_table_cards import Index

SOURCE = "가나대학 등록금 안내.html"
TEXTS = [
    "## 등록금 안내\n가나대학 등록금은 학기마다 가상계좌로 냅니다.",
    "## 납부 일정\n|구분|기간|\n|---|---|\n|1차|3월 2일|\n|2차|3월 9일|",
]


@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _upload(document_id: int, *, excluded: bool = False, group: str | None = "가나-등록금", year: int | None = 2025) -> None:
    docs = [Document(page_content=text, metadata={}) for text in TEXTS]
    metadata = main._document_metadata_from_form(ledger_id=f"gana/{document_id}", academic_year=year,
                                                 search_excluded=excluded, group_key=group)
    main._store_document_chunks(docs, SOURCE, document_id, [], None, metadata,
                                loader_docs=[Document(page_content="\n\n".join(TEXTS), metadata={})])


def _count(chroma_collection, document_id: int) -> int:
    return len(chroma_collection.get(where={"document_id": str(document_id)}, include=[])["ids"])


def _summary(document_id: int) -> dict:
    response = TestClient(main.app).get(f"/documents/{document_id}/index-summary")
    assert response.status_code == 200
    return response.json()


def test_searchable_document_counts_every_collection(index):
    _upload(31)
    main._rebuild_table_cards([31])
    body = _summary(31)
    assert body["document_id"] == 31
    assert body["collections"] == {
        "documents": _count(main.collection, 31),
        "retrieval_chunks": _count(main.retrieval_chunk_collection, 31),
        "source_blocks": _count(main.source_block_collection, 31),
        "table_cards": _count(main.table_card_collection, 31),
    }
    assert all(body["collections"].values())
    assert body["group_keys"] == ["가나-등록금"] and body["academic_years"] == [2025]
    assert body["search_excluded"] is False and body["notes_reviewed"] is False


def test_search_excluded_document_is_counted_from_source_blocks(index):
    _upload(32, excluded=True)
    body = _summary(32)
    assert body["collections"]["documents"] == 0
    assert body["collections"]["source_blocks"] == _count(main.source_block_collection, 32) > 0
    assert body["search_excluded"] is True
    assert body["group_keys"] == ["가나-등록금"] and body["academic_years"] == [2025]


def test_missing_document_answers_zeros_not_404(index):
    assert _summary(99) == {
        "document_id": 99,
        "collections": {"documents": 0, "retrieval_chunks": 0, "source_blocks": 0, "table_cards": 0},
        "group_keys": [], "academic_years": [], "search_excluded": False, "notes_reviewed": False,
    }


def test_entries_without_value_add_null(index):
    _upload(33)
    one = main.source_block_collection.get(where={"document_id": "33"}, include=[])["ids"][0]
    main.source_block_collection.update(ids=[one], metadatas=[{"group_key": None, "academic_year": 2026}])
    body = _summary(33)
    assert body["group_keys"] == ["가나-등록금", None]
    assert body["academic_years"] == [2025, 2026]


def test_document_without_group_or_year_has_null_only(index):
    _upload(34, group=None, year=None)
    body = _summary(34)
    assert body["group_keys"] == [None] and body["academic_years"] == [None]


def test_notes_reviewed_when_any_entry_has_it(index):
    _upload(35)
    one = main.collection.get(where={"document_id": "35"}, include=[])["ids"][0]
    main.collection.update(ids=[one], metadatas=[{"notes_reviewed": True}])
    assert _summary(35)["notes_reviewed"] is True


def test_table_card_values_do_not_enter_group_and_year_lists(index):
    _upload(36)
    main._rebuild_table_cards([36])
    cards = main.table_card_collection.get(where={"document_id": "36"}, include=[])["ids"]
    main.table_card_collection.update(ids=cards, metadatas=[{"academic_year": 1999} for _ in cards])
    assert _summary(36)["academic_years"] == [2025]


def test_read_failure_is_an_error_not_zeros(index, monkeypatch):
    class Broken:
        def get(self, **kwargs):
            raise RuntimeError("chroma down")

    monkeypatch.setattr(main, "source_block_collection", Broken())
    assert TestClient(main.app).get("/documents/31/index-summary").status_code == 503

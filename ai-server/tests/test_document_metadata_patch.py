"""색인 메타데이터만 고치기(#343): PATCH /documents/{id}/metadata는 묶음 값만 고치고 글과 임베딩은 그대로 둔다.

가나대학 합성 문서만 쓴다. 「가나대학 입시 결과」 2024판과 2025판을 색인하고, 묶음 값을 고친 뒤 컬렉션마다 글, 임베딩, 다른 칸을
견주고, 질의 캐시가 새 묶음 값을 보는지(판 줄이기) 확인한다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
from test_table_cards import Index

TEXT = "## 입시 결과\n|학과|경쟁률|\n|---|---|\n|기계과|3.2|\n|전기과|2.8|\n※ 최종 등록 기준"
QUESTION = "가나대학 기계과 입시 결과 경쟁률"
COLLECTIONS = ("collection", "source_block_collection", "retrieval_chunk_collection")
# 응답의 컬렉션 이름(Chroma 이름)
NAMES = {"collection": "documents", "source_block_collection": "source_blocks",
         "retrieval_chunk_collection": "retrieval_chunks"}


@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _upload(document_id: int, year: int, group: str | None, excluded: bool = False) -> None:
    docs = [Document(page_content=TEXT, metadata={"Header 2": "입시 결과"})]
    metadata = main._document_metadata_from_form(ledger_id=f"gana/admission/{year}", academic_year=year,
                                                 group_key=group, search_excluded=excluded)
    main._store_document_chunks(docs, f"{year}학년도 가나대학 입시 결과.html", document_id, [], None, metadata,
                                loader_docs=[Document(page_content=TEXT, metadata={})])


def _snapshot(index, document_id: int) -> dict:
    out = {}
    for name in (*COLLECTIONS, "table_card_collection"):
        got = index.collections[name].get(where={"document_id": str(document_id)},
                                          include=["documents", "metadatas", "embeddings"])
        out[name] = {
            entry_id: (text, [float(x) for x in vector], meta)
            for entry_id, text, vector, meta in zip(got["ids"], got["documents"], got["embeddings"], got["metadatas"])
        }
    return out


def _patch(document_id: int, body: dict):
    return TestClient(main.app).patch(f"/documents/{document_id}/metadata", json=body)


def test_changes_only_group_key_in_every_collection(index):
    _upload(24, 2024, "가나-입시")
    before = _snapshot(index, 24)
    embedded_before = len(index.embedded)
    response = _patch(24, {"group_key": "가나-입시-결과"})
    assert response.status_code == 200
    after = _snapshot(index, 24)
    entries = sum(len(before[name]) for name in COLLECTIONS)
    assert entries > 3
    assert response.json()["updated_entries"] == entries
    assert response.json()["collections"] == {NAMES[name]: len(before[name]) for name in COLLECTIONS}
    for name in COLLECTIONS:
        assert set(after[name]) == set(before[name])
        for entry_id, (text, vector, meta) in before[name].items():
            new_text, new_vector, new_meta = after[name][entry_id]
            assert new_text == text and new_vector == vector
            assert new_meta == {**meta, "group_key": "가나-입시-결과"}
    # 표 소개 글에는 묶음 값을 싣지 않으므로 그대로다
    assert after["table_card_collection"] == before["table_card_collection"]
    assert len(index.embedded) == embedded_before


def test_null_removes_group_key(index):
    _upload(24, 2024, "가나-입시")
    response = _patch(24, {"group_key": None})
    assert response.status_code == 200
    for name in COLLECTIONS:
        metas = index.collections[name].get(where={"document_id": "24"}, include=["metadatas"])["metadatas"]
        assert metas and all("group_key" not in meta for meta in metas)
        assert all(meta["academic_year"] == 2024 for meta in metas)


def test_blank_string_also_removes_group_key(index):
    _upload(24, 2024, "가나-입시")
    assert _patch(24, {"group_key": "  "}).status_code == 200
    metas = index.collections["collection"].get(where={"document_id": "24"}, include=["metadatas"])["metadatas"]
    assert all("group_key" not in meta for meta in metas)


def test_value_is_trimmed(index):
    _upload(24, 2024, None)
    _patch(24, {"group_key": "  가나-입시 "})
    metas = index.collections["collection"].get(where={"document_id": "24"}, include=["metadatas"])["metadatas"]
    assert {meta["group_key"] for meta in metas} == {"가나-입시"}


def test_excluded_document_is_updated_in_source_blocks(index):
    _upload(23, 2023, None, excluded=True)
    response = _patch(23, {"group_key": "가나-입시"})
    assert response.json()["collections"] == {"documents": 0, "source_blocks": 1, "retrieval_chunks": 0}
    meta = index.collections["source_block_collection"].get(include=["metadatas"])["metadatas"][0]
    assert meta["group_key"] == "가나-입시" and meta["search_excluded"] is True


def test_academic_year_changes_metadata_in_four_collections_and_keeps_card_text(index):
    _upload(24, 2024, "가나-입시")
    before = _snapshot(index, 24)
    response = _patch(24, {"academic_year": 2025})
    assert response.status_code == 200
    assert response.json()["collections"] == {
        **{NAMES[name]: len(before[name]) for name in COLLECTIONS}, "table_cards": len(before["table_card_collection"])}
    after = _snapshot(index, 24)
    assert before["table_card_collection"]
    for name in (*COLLECTIONS, "table_card_collection"):
        for entry_id, (text, vector, meta) in before[name].items():
            # 글과 임베딩은 그대로다. 소개 글의 「학년도:」 줄은 backend가 /table-cards/rebuild로 다시 만든다
            assert after[name][entry_id] == (text, vector, {**meta, "academic_year": 2025})


def test_null_academic_year_is_removed_and_group_key_untouched(index):
    _upload(24, 2024, "가나-입시")
    assert _patch(24, {"academic_year": None}).status_code == 200
    for name in (*COLLECTIONS, "table_card_collection"):
        metas = index.collections[name].get(where={"document_id": "24"}, include=["metadatas"])["metadatas"]
        assert metas and all("academic_year" not in meta for meta in metas)
    metas = index.collections["collection"].get(where={"document_id": "24"}, include=["metadatas"])["metadatas"]
    assert {meta["group_key"] for meta in metas} == {"가나-입시"}


def test_empty_body_is_refused(index):
    _upload(24, 2024, "가나-입시")
    assert _patch(24, {}).status_code == 422


def test_unknown_document_is_not_found(index):
    assert _patch(404, {"group_key": "가나-입시"}).status_code == 404


def test_edition_dedup_sees_new_group_after_patch(index):
    _upload(24, 2024, "가나-입시-옛")
    _upload(25, 2025, "가나-입시")
    analysis = main._analyze_query(QUESTION)

    def dedup():
        candidates = main._lookup_bm25_raw_chunk_candidates(analysis, limit=10)
        docs = [c["document"] for c in candidates]
        metas = [c["metadata"] for c in candidates]
        ids = [c["chunk_id"] for c in candidates]
        return main._dedup_editions(QUESTION, docs, metas, ids)

    # 묶음이 달라 두 판이 모두 남는다(이때 BM25 색인이 메모리에 만들어진다)
    assert dedup()[3]["removed"] == 0
    assert _patch(24, {"group_key": "가나-입시"}).status_code == 200
    _, _, ids, info = dedup()
    assert info["removed"] == 1
    assert {chunk_id.split("_")[0] for chunk_id in ids} == {"25"}

"""검색 제외 문서(#299): 표 조회와 표 목록 조회만 되고 어느 검색에도 나오지 않는다.

가나대학 합성 문서만 쓴다. 같은 문서를 보통으로 올리면 그 검색에 나오고, 검색 제외로 올리면 나오지 않는 것을 검색기마다 견준다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
from test_table_cards import Index

DOC = 777
SOURCE = "2026학년도 가나대학 동아리 현황.html"
TABLE = "|분과|동아리|지도교수|회원|\n|---|---|---|---|\n|체육|바람길|홍길동|20명|\n|음악|소리샘|임꺽정|30명|"
TEXT = "## 동아리 현황\n" + TABLE + "\n※ 회원은 3월 기준"
QUESTION = "가나대학 바람길 동아리 회원은 몇 명이에요?"


@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _upload(excluded: bool, document_id: int = DOC) -> None:
    docs = [Document(page_content=TEXT, metadata={"Header 2": "동아리 현황"})]
    metadata = main._document_metadata_from_form(ledger_id="gana/club/2026", academic_year=2026, search_excluded=excluded)
    main._store_document_chunks(docs, SOURCE, document_id, [], None, metadata,
                                loader_docs=[Document(page_content=TEXT, metadata={})])


def _vector(index, name) -> list[str]:
    if not index.collections[name].count():
        return []
    return main._query_chroma_vectors(index.collections[name], index.embed([QUESTION])[0][0], 5, False)["ids"][0]


SEARCHES = {
    "벡터": lambda index: _vector(index, "collection"),
    "검색용 청크 벡터": lambda index: _vector(index, "retrieval_chunk_collection"),
    "BM25": lambda index: main._lookup_bm25_raw_chunk_candidates(main._analyze_query(QUESTION), limit=5),
    "표 사실": lambda index: main._lookup_lexical_table_fact_candidates(QUESTION),
    "표 소개 글": lambda index: main._search_table_cards(
        main._get_table_card_index(), index.embed([QUESTION])[0][0], main._analyze_query(QUESTION).tokens),
}


@pytest.mark.parametrize("name", SEARCHES)
def test_excluded_document_is_in_no_search(index, name):
    _upload(excluded=True)
    assert list(SEARCHES[name](index)) == []


@pytest.mark.parametrize("name", SEARCHES)
def test_same_document_is_found_when_not_excluded(index, name):
    # 위 시험이 검색이 원래 못 찾는 글이라 통과하는 것이 아님을 보인다
    _upload(excluded=False)
    assert list(SEARCHES[name](index))


def test_excluded_document_is_not_evidence_of_a_query(index):
    # 검색되는 문서가 하나 있을 때, 질문에 더 맞는 검색 제외 문서가 최종 근거에 끼지 않는다
    index.add("60", 0, "## 동아리 등록\n동아리 등록은 학생지원팀에서 합니다.", [], "가나대학 동아리 등록 안내.html")
    _upload(excluded=True)
    body = str(TestClient(main.app).post("/debug/rag-trace", json={"question": QUESTION, "top_k": 5}).json())
    assert "가나대학 동아리 등록 안내.html" in body
    assert SOURCE not in body and "홍길동" not in body


def test_table_lookup_and_list_of_excluded_document(index):
    _upload(excluded=True)
    client = TestClient(main.app)
    listed = client.get(f"/documents/{DOC}/tables").json()["tables"]
    assert [(table["table_number"], table["title"], table["row_count"]) for table in listed] == [(1, "동아리 현황", 2)]
    table = client.get(f"/documents/{DOC}/tables/1").json()["table"]
    assert table["lines"] == TABLE.split("\n") and table["notes"] == ["※ 회원은 3월 기준"]
    assert table["academic_year"] == 2026


def test_excluded_document_is_only_in_source_blocks_and_not_embedded(index):
    _upload(excluded=True)
    assert {name: collection.count() for name, collection in index.collections.items()} == {
        "collection": 0, "source_block_collection": 1, "retrieval_chunk_collection": 0, "table_card_collection": 0}
    meta = index.collections["source_block_collection"].get(include=["metadatas"])["metadatas"][0]
    assert meta["search_excluded"] is True and meta["ledger_id"] == "gana/club/2026"
    assert index.embedded == []


def test_rebuild_makes_no_card_for_excluded_document(index):
    _upload(excluded=True)
    _upload(excluded=False, document_id=778)
    result = main._rebuild_table_cards()
    assert (result["status"], result["cards"]) == ("success", 1)
    assert list(index.cards()) == ["778_table_1_card"]


def test_delete_removes_excluded_document(index):
    _upload(excluded=True)
    body = TestClient(main.app).delete(f"/documents/{DOC}").json()
    assert (body["status"], body["deleted_chunks"], body["deleted_source_blocks"]) == ("success", 0, 1)
    assert TestClient(main.app).get(f"/documents/{DOC}/tables").json()["tables"] == []


def test_store_failure_leaves_nothing(index, monkeypatch):
    class FailsAfterFirstBatch:
        calls = 0

        def add(self, **kwargs):
            self.calls += 1
            if self.calls > 1:
                raise RuntimeError("chroma down")
            index.collections["source_block_collection"].add(**kwargs)

        def __getattr__(self, name):
            return getattr(index.collections["source_block_collection"], name)

    monkeypatch.setattr(main, "source_block_collection", FailsAfterFirstBatch())
    monkeypatch.setattr(main, "EMBEDDING_BATCH_SIZE", 1)
    docs = [Document(page_content=f"## 안내 {number}\n가나대학 안내", metadata={}) for number in range(2)]
    with pytest.raises(RuntimeError):
        main._store_document_chunks(docs, SOURCE, DOC, [], None, {"search_excluded": True})
    assert index.collections["source_block_collection"].count() == 0


@pytest.mark.parametrize(("form", "expected"), [({}, None), ({"search_excluded": "true"}, True), ({"search_excluded": "false"}, None)])
def test_upload_form_passes_flag(monkeypatch, form, expected):
    captured = {}

    async def fake_pipeline(tmp_path, filename, document_id, document_metadata=None, notes_ledger=None):
        captured.update(document_metadata)
        return 1

    monkeypatch.setattr(main, "_run_upload_pipeline", fake_pipeline)
    response = TestClient(main.app).post("/documents", files={"file": ("안내.html", b"<p>a</p>", "text/html")},
                                         data={"document_id": "55", **form})
    assert response.status_code == 200
    assert captured.get("search_excluded") is expected


def test_loader_metadata_cannot_set_flag():
    doc = Document(page_content="합성 본문", metadata={"search_excluded": True})
    assert "search_excluded" not in main._build_chunk_metadata(doc, "합성.html", 101, 0, [])

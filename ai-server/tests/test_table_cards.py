"""표 소개 글 색인과 표 단위 순위 융합.

가나대학 합성 문서만 쓴다. 컬렉션은 메모리 Chroma이고, 임베딩은 정해 둔 낱말이 글에 몇 번 나오는지 세는 가짜 벡터다.
"""

from __future__ import annotations

import itertools
import json
from pathlib import Path
from types import SimpleNamespace

import chromadb
import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
import table_cards
from table_blocks import AssembledTable

FEE_DOC, CLUB_DOC = "51", "52"
FEE_SOURCE, CLUB_SOURCE = "2027학년도 가나대학 등록금 안내.pdf", "가나대학 동아리 현황.html"
FEE_SECTION = {"Header 1": "Ⅰ. 등록금", "Header 2": "1. 계열별 등록금"}
FEE_HEADER = ["|계열|학과|등록금|", "|---|---|---|"]
FEE_CARD = ("문서: 2027학년도 가나대학 등록금 안내.pdf\n학년도: 2027\n표 제목: Ⅰ. 등록금 > 1. 계열별 등록금\n"
            "머리글: 계열 | 학과 | 등록금\n표 아래 주석: ※ 입학금 별도 - * 1학기 기준")
FEE_CARD_WITH_ROWS = FEE_CARD.replace("\n표 아래 주석", "\n행 이름: 기계과, 전기과, 음악과\n표 아래 주석")
CLUB_TEXT = "## 동아리 현황\n|분과|동아리|지도교수|\n|---|---|---|\n|체육|바람길|홍길동|\n|음악|소리샘|임꺽정|"
VOCABULARY = ("등록금", "동아리", "지도교수", "학과", "입학금", "체육")
QUESTION = "가나대학 동아리 지도교수는 누구예요?"
_COUNTER = itertools.count()


def _vector(text: str) -> list[float]:
    return [float(text.count(word)) for word in VOCABULARY] + [0.1]


def _fee_piece(*rows: str, after: str = "") -> str:
    return "\n".join([*FEE_HEADER, *rows]) + after


class Index:
    """검색과 저장에 쓰는 컬렉션 넷. add는 표 조각 하나를 source_blocks와 원문 청크로 넣는다."""

    def __init__(self, monkeypatch):
        self.client = chromadb.EphemeralClient()
        # 컬렉션은 지우지 않는다(지운 컬렉션의 배열 메타데이터가 뒤 컬렉션의 조회에 섞인 적이 있다, test_table_blocks.py)
        self.collections = {}
        for name in ("collection", "source_block_collection", "retrieval_chunk_collection", "table_card_collection"):
            self.collections[name] = self.client.get_or_create_collection(f"table_cards_test_{name}_{next(_COUNTER)}")
            monkeypatch.setattr(main, name, self.collections[name])
        self.embedded: list[list[str]] = []
        monkeypatch.setattr(main, "_embed_texts", self.embed)
        monkeypatch.setattr(main, "_embed_query", lambda question: ([_vector(question)], {}))
        monkeypatch.setattr(main, "RERANKER_URL", "")
        for name, value in (("TABLE_CARD_SEARCH_ENABLED", True), ("TABLE_CARD_ROW_NAMES_ENABLED", False),
                            ("TABLE_CARD_TOP_K", 3), ("TABLE_BLOCK_ENABLED", False), ("PROMPT_DATE_LINES_ENABLED", False)):
            monkeypatch.setattr(main, name, value)
        main._invalidate_query_caches()

    def embed(self, texts):
        self.embedded.append(list(texts))
        return [_vector(text) for text in texts], {}

    def add(self, document_id, chunk_index, text, numbers, source, headers=None, **extra):
        meta = {"document_id": document_id, "source": source, "chunk_index": chunk_index, **(headers or {}), **extra}
        if numbers:
            meta["table_numbers"] = numbers
        self.collections["source_block_collection"].add(
            ids=[f"{document_id}_{chunk_index}_source"], documents=[text], embeddings=[[0.0]],
            metadatas=[{**meta, "chunk_role": "source_block"}])
        self.collections["collection"].add(
            ids=[f"{document_id}_{chunk_index}"], documents=[text], embeddings=[_vector(text)],
            metadatas=[{**meta, "chunk_role": "raw"}])

    def add_odl(self, document_id, source_index, text, numbers, page, source):
        self.collections["source_block_collection"].add(
            ids=[f"{document_id}_odl_{source_index}_source"], documents=[text], embeddings=[[0.0]], metadatas=[{
                "document_id": document_id, "source": source, "chunk_role": "source_block", "page": page, "page_start": page,
                "source_parent_chunk_id": f"{document_id}_odl_{source_index}", "table_numbers": numbers,
                "source_parent_chunk_index": main.OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET + source_index}])

    def add_fee(self):
        """표 1이 두 청크에 나뉘고 주석은 끝 조각에 있다."""
        meta = {"academic_year": 2027, "posted_at": "2027-01-15", "ledger_id": "gana/fee"}
        self.add(FEE_DOC, 3, _fee_piece("|공학|기계과|380만원|", "|공학|전기과|385만원|"), [1], FEE_SOURCE, FEE_SECTION, **meta)
        self.add(FEE_DOC, 4, _fee_piece("|예체능|음악과|420만원|", after="\n※ 입학금 별도\n- * 1학기 기준\n납부는 은행에서 합니다."),
                 [1], FEE_SOURCE, FEE_SECTION, **meta)

    def add_club(self):
        self.add(CLUB_DOC, 0, CLUB_TEXT, [1], CLUB_SOURCE, {"Header 2": "동아리 현황"}, ledger_id="gana/club")

    def cards(self) -> dict[str, str]:
        got = self.collections["table_card_collection"].get(include=["documents"])
        return dict(zip(got["ids"], got["documents"]))

    def metadata(self, card_id) -> dict:
        return self.collections["table_card_collection"].get(ids=[card_id], include=["metadatas"])["metadatas"][0]


@pytest.fixture
def index(monkeypatch):
    yield Index(monkeypatch)
    main._invalidate_query_caches()


@pytest.fixture
def filled(index):
    index.add_fee()
    index.add_club()
    main._rebuild_table_cards()
    return index


def _table(lines, header=None, notes=(), shape="raw") -> AssembledTable:
    return AssembledTable(("51", 1), shape, list(lines), list(header or lines[:1]), list(notes), [])


def _text(table, row_names=False, year=None, title="") -> str:
    return table_cards.card_text(table, document_title="가나대학 안내", academic_year=year, table_title=title,
                                 include_row_names=row_names)


# ---------------------------------------------------------------- 소개 글


def test_card_has_title_year_section_header_and_notes(filled):
    assert filled.cards()["51_table_1_card"] == FEE_CARD


def test_card_with_row_names(index, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_ROW_NAMES_ENABLED", True)
    index.add_fee()
    main._rebuild_table_cards()
    assert index.cards()["51_table_1_card"] == FEE_CARD_WITH_ROWS


def test_card_does_not_hold_values(filled):
    assert "380만원" not in filled.cards()["51_table_1_card"]
    assert "380만원" not in FEE_CARD_WITH_ROWS


def test_empty_fields_make_no_line():
    table = _table(["|분과|동아리|", "|---|---|", "|체육|바람길|"], ["|분과|동아리|", "|---|---|"])
    assert _text(table) == "문서: 가나대학 안내\n머리글: 분과 | 동아리"


def test_all_header_lines_are_used():
    # 조립된 표의 머리 줄은 첫 줄 하나지만 하위 머리 줄이 이어진다
    odl = _table(["학과 | 수시1차 | 수시1차 | 정시", "학과 | 일반고 | 특성화고 | 정시", "기계과 | 10 | 5 | 3"], shape="odl")
    assert "머리글: 학과 | 수시1차 > 일반고 | 수시1차 > 특성화고 | 정시" in _text(odl)
    raw = _table(["|학과|수시1차||", "|---|---|---|", "||일반고|특성화고|", "|기계과|10|5|"], ["|학과|수시1차||", "|---|---|---|"])
    assert "머리글: 학과 | 수시1차 > 일반고 | 특성화고" in _text(raw)
    # 여러 쪽에서 되풀이된 머리 줄(조립이 이미 찾은 것)은 하위 머리 줄 모양이 아니어도 모두 쓴다
    repeated = _table(["모집 현황", "학과 | 인원", "기계과 | 10"], ["모집 현황", "학과 | 인원"], shape="odl")
    assert "머리글: 모집 현황 > 학과 | 인원" in _text(repeated)


def test_header_line_break_and_blank_last_cell_are_cleaned():
    raw = _table(["|수업<br/>연한|학과 이름|", "|---|---|", "|3년|기계과|"], ["|수업<br/>연한|학과 이름|", "|---|---|"])
    assert "머리글: 수업 연한 | 학과 이름" in _text(raw)
    odl = _table(["분과 | 동아리 | 비고", "체육 | 바람길 |", "음악 | 소리샘 |"], shape="odl")
    assert table_cards.table_rows(odl)[1] == [["체육", "바람길", ""], ["음악", "소리샘", ""]]


@pytest.mark.parametrize(("rows", "expected"), [
    # 값이 가장 다양한 글 열: 계열(2)보다 학과(3)
    ([["공학", "기계과", "10명"], ["공학", "전기과", "20명"], ["예체능", "음악과", "30명"]], ["기계과", "전기과", "음악과"]),
    # 같으면 왼쪽
    ([["기계과", "홍길동"], ["전기과", "임꺽정"]], ["기계과", "전기과"]),
    # 금액, 수, 날짜는 글이 아니다: 금액이 더 다양해도 학과가 행 이름
    ([["1", "기계과", "380만원", "2027.3.2"], ["2", "전기과", "385만원", "2027.3.3"], ["3", "기계과", "390만원", "2027.3.4"]],
     ["기계과", "전기과"]),
    # 빈 값 표시는 글이 아니고, 고른 열의 숫자 값은 이름으로 남긴다
    ([["기계과", "-"], ["전기과", "-"], ["2027", ""]], ["기계과", "전기과", "2027"]),
    # 빈 값 표시가 여러 모양이어도 이름 열이 아니다
    ([["기계과", "-"], ["기계과", "–"], ["기계과", "ㆍ"]], ["기계과"]),
    ([["10명", "20명"], ["30명", "40명"]], []),
    ([], []),
])
def test_row_name_column(rows, expected):
    assert table_cards.row_names(rows) == expected


def test_card_is_made_from_the_same_table_as_lookup(index):
    # 표 원문 블록(odl)이 있으면 그 모양으로, 제목과 주석은 원문 청크에서. 표가 둘인 청크의 주석은 자기 표 것만
    index.add_fee()
    index.add_odl(FEE_DOC, 9, "계열 | 학과 | 등록금(원)\n공학 | 기계과 | 380만원", [1], 2, FEE_SOURCE)
    index.add(CLUB_DOC, 0, "|분과|동아리|\n|---|---|\n|체육|바람길|\n※ 체육 분과만\n\n|은행|계좌|\n|---|---|\n|가나은행|000|\n※ 가상 계좌",
              [1, 2], CLUB_SOURCE)
    main._rebuild_table_cards()
    cards = index.cards()
    assert cards["51_table_1_card"] == FEE_CARD.replace("등록금\n표 아래", "등록금(원)\n표 아래")
    assert cards["52_table_1_card"].endswith("머리글: 분과 | 동아리\n표 아래 주석: ※ 체육 분과만")
    assert cards["52_table_2_card"].endswith("머리글: 은행 | 계좌\n표 아래 주석: ※ 가상 계좌")
    for number, note in ((1, "※ 체육 분과만"), (2, "※ 가상 계좌")):
        assert main._lookup_table(52, number)["table"]["notes"] == [note]


def test_table_number_without_rows_has_no_card(index):
    index.add(CLUB_DOC, 0, "가나대학 동아리 안내", [1], CLUB_SOURCE)
    main._rebuild_table_cards()
    assert index.cards() == {}


# ---------------------------------------------------------------- 색인: 업로드, 삭제, 다시 만들기


def _upload(document_id=777):
    text = "## 동아리 현황\n|분과|동아리|\n|---|---|\n|체육|바람길|\n|음악|소리샘|"
    docs = [Document(page_content=text, metadata={"Header 2": "동아리 현황"})]
    metadata = main._document_metadata_from_form(ledger_id="gana/club", academic_year=2027, category="학생 활동")
    main._store_document_chunks(docs, CLUB_SOURCE, document_id, [], None, metadata,
                                loader_docs=[Document(page_content=text, metadata={})])


def test_upload_stores_card_with_document_metadata(index):
    _upload()
    assert index.cards() == {"777_table_1_card": "문서: 가나대학 동아리 현황.html\n학년도: 2027\n표 제목: 동아리 현황\n머리글: 분과 | 동아리"}
    meta = index.metadata("777_table_1_card")
    assert meta == {"document_id": "777", "source": CLUB_SOURCE, "chunk_role": "table_card", "table_number": 1,
                    "table_card_row_names": False, "table_card_chunk_ids": ["777_0"],
                    "ledger_id": "gana/club", "academic_year": 2027, "category": "학생 활동"}


def test_upload_makes_no_card_when_off(index, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    _upload()
    assert index.cards() == {} and index.collections["source_block_collection"].count() == 1


def test_upload_is_rolled_back_when_cards_fail(index, monkeypatch):
    store = main._store_table_cards

    def broken(document_id):
        store(document_id)
        raise RuntimeError("embedding down")

    monkeypatch.setattr(main, "_store_table_cards", broken)
    with pytest.raises(RuntimeError, match="embedding down"):
        _upload()
    assert [collection.count() for collection in index.collections.values()] == [0, 0, 0, 0]


def test_uploaded_card_is_searched_without_restart(filled):
    assert main._get_table_card_index().ids == ["51_table_1_card", "52_table_1_card"]
    _upload()
    assert main._get_table_card_index().ids == ["51_table_1_card", "52_table_1_card", "777_table_1_card"]


@pytest.mark.parametrize("enabled", [True, False])
def test_delete_document_deletes_its_cards(filled, monkeypatch, enabled):
    # 설정을 껐다 켜도 지운 문서의 소개 글이 남지 않는다
    main._get_table_card_index()
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", enabled)
    body = TestClient(main.app).delete("/documents/51").json()
    assert body["deleted_table_cards"] == 1 and "warning" not in body
    assert list(filled.cards()) == ["52_table_1_card"]
    assert main._get_table_card_index().ids == ["52_table_1_card"]


def test_card_delete_alone_refreshes_search(filled):
    # 청크를 지울 때의 무효화는 소개 글을 지우기 전이라, 그 사이의 질의가 옛 소개 글을 다시 올릴 수 있다
    main._get_table_card_index()
    assert main._delete_table_cards(51) == (1, None)
    assert main._get_table_card_index().ids == ["52_table_1_card"]


def test_delete_response_is_unchanged_when_off_and_no_card(index, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    index.add_fee()
    assert set(TestClient(main.app).delete("/documents/51").json()) == {
        "status", "deleted_chunks", "deleted_source_blocks", "deleted_retrieval_chunks"}


class Broken:
    def __getattr__(self, name):
        raise RuntimeError("chroma down")


def test_card_delete_failure_is_a_warning(filled, monkeypatch):
    monkeypatch.setattr(main, "table_card_collection", Broken())
    body = TestClient(main.app).delete("/documents/51").json()
    assert body["status"] == "success" and body["deleted_chunks"] == 2
    assert body["warning"] == "table_cards_delete_failed" and "chroma down" in body["table_cards_delete_error"]


def _rebuild(**body) -> dict:
    response = TestClient(main.app).post("/table-cards/rebuild", **({"json": body} if body else {}))
    assert response.status_code == 200
    return response.json()


def test_rebuild_fills_cards_of_indexed_documents(index, monkeypatch):
    # 설정이 꺼진 채 색인된 문서: 다시 올리지 않고 소개 글만 채운다
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    index.add_fee()
    index.add_club()
    index.add("53", 0, "가나대학 입학처는 본관에 있다.", [], "입학처.html")
    before = index.collections["collection"].get(include=["documents", "metadatas"])
    body = _rebuild()
    assert {key: body[key] for key in body if key != "elapsed"} == {
        "status": "success", "documents": 3, "documents_with_cards": 2, "cards": 2, "removed_cards": 0,
        "row_names": False, "failed": []}
    assert set(index.cards()) == {"51_table_1_card", "52_table_1_card"}
    assert index.collections["collection"].get(include=["documents", "metadatas"]) == before


def test_rebuild_after_setting_change_replaces_text(filled, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_ROW_NAMES_ENABLED", True)
    main._invalidate_query_caches()
    assert main._get_table_card_index().other_format == 2
    assert _rebuild()["row_names"] is True
    assert filled.cards()["51_table_1_card"] == FEE_CARD_WITH_ROWS
    assert main._get_table_card_index().other_format == 0
    # 벡터도 새 글의 것이다
    got = filled.collections["table_card_collection"].get(ids=["51_table_1_card"], include=["embeddings"])
    assert list(got["embeddings"][0]) == pytest.approx(_vector(FEE_CARD_WITH_ROWS))


def test_rebuild_one_document_only(index):
    index.add_fee()
    index.add_club()
    assert _rebuild(document_ids=[52, 52])["documents"] == 1
    assert list(index.cards()) == ["52_table_1_card"]


def test_rebuild_removes_cards_of_tables_and_documents_that_are_gone(filled):
    filled.collections["table_card_collection"].add(
        ids=["51_table_9_card", "99_table_1_card"], documents=["옛 표", "지워진 문서"], embeddings=[_vector("가"), _vector("나")],
        metadatas=[{"document_id": "51", "table_number": 9}, {"document_id": "99", "table_number": 1}])
    assert _rebuild(document_ids=[52])["removed_cards"] == 0
    assert _rebuild()["removed_cards"] == 2
    assert set(filled.cards()) == {"51_table_1_card", "52_table_1_card"}


def test_rebuild_failure_of_one_document_keeps_its_cards_and_continues(filled, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_ROW_NAMES_ENABLED", True)

    def embed(texts):
        if any("등록금" in text for text in texts):
            raise RuntimeError("embedding down")
        return filled.embed(texts)

    monkeypatch.setattr(main, "_embed_texts", embed)
    body = _rebuild()
    assert body["status"] == "partial" and body["cards"] == 1
    assert body["failed"] == [{"document_id": "51", "error": "RuntimeError: embedding down"}]
    assert filled.cards()["51_table_1_card"] == FEE_CARD and "행 이름" in filled.cards()["52_table_1_card"]


def test_read_failure_does_not_remove_cards(filled, monkeypatch):
    monkeypatch.setattr(main, "source_block_collection", Broken())
    with pytest.raises(RuntimeError, match="chroma down"):
        main._store_table_cards(51)
    assert set(filled.cards()) == {"51_table_1_card", "52_table_1_card"}


def test_cards_are_embedded_in_batches(index, monkeypatch):
    monkeypatch.setattr(main, "EMBEDDING_BATCH_SIZE", 2)
    for number in range(1, 6):
        index.add(CLUB_DOC, number, f"|분과{number}|동아리|\n|---|---|\n|체육{number}|바람길{number}|", [number], CLUB_SOURCE)
    main._rebuild_table_cards()
    assert [len(texts) for texts in index.embedded] == [2, 2, 1]
    got = index.collections["table_card_collection"].get(include=["documents", "embeddings"])
    assert len(got["ids"]) == 5
    for text, vector in zip(got["documents"], got["embeddings"]):
        assert list(vector) == pytest.approx(_vector(text))


# ---------------------------------------------------------------- 소개 글 검색


def _search(question=QUESTION, exclusion=None):
    return main._search_table_cards(main._get_table_card_index(), _vector(question),
                                    main._tokenize_sparse_search(question), exclusion)


def test_search_ranks_cards_by_keyword_and_vector(filled):
    ranking = _search()
    assert [(card["rank"], card["document_id"], card["table_number"]) for card in ranking] == [(1, "52", 1), (2, "51", 1)]
    assert ranking[0]["bm25_rank"] == 1 and ranking[0]["vector_rank"] == 1 and ranking[0]["bm25_score"] > 0
    assert ranking[0]["vector_similarity"] > ranking[1]["vector_similarity"]


def test_search_fuses_both_rankings(filled, monkeypatch):
    # BM25가 아무것도 못 찾아도 벡터 순위로, 벡터가 거꾸로여도 BM25가 앞선다(점수가 같으면 BM25가 앞)
    index = main._get_table_card_index()
    vector_only = main._search_table_cards(index, _vector("등록금"), [], None)
    assert [card["document_id"] for card in vector_only] == ["51", "52"]
    assert [card["bm25_rank"] for card in vector_only] == [None, None]
    tied = main._search_table_cards(index, _vector("등록금"), ["동아리"], None)
    assert [(card["document_id"], card["bm25_rank"], card["vector_rank"]) for card in tied] == [("52", 1, 2), ("51", None, 1)]
    monkeypatch.setattr(main, "_rank_sparse_records", lambda tokens, sparse, exclusion: [(1.0, sparse.records[1]), (0.5, sparse.records[0])])
    assert [card["document_id"] for card in main._search_table_cards(index, _vector("등록금"), ["가"], None)] == ["52", "51"]


def test_vectors_are_compared_by_cosine(index):
    # 길이가 긴 벡터가 앞서지 않는다
    for number, (text, vector) in enumerate((("가", [10.0, 10.0]), ("나", [0.0, 1.0])), start=1):
        index.collections["table_card_collection"].add(ids=[f"5_table_{number}_card"], documents=[text], embeddings=[vector],
                                                       metadatas=[{"document_id": "5", "table_number": number}])
    ranking = main._search_table_cards(main._get_table_card_index(), [0.0, 3.0], [], None)
    assert [(card["table_number"], card["vector_similarity"]) for card in ranking] == [(2, 1.0), (1, 0.7071)]


def test_index_order_does_not_depend_on_storage_order(index):
    for document_id, number in (("10", 2), ("9", 1), ("10", 1)):
        index.collections["table_card_collection"].add(
            ids=[f"{document_id}_table_{number}_card"], documents=["같은 글"], embeddings=[[1.0]],
            metadatas=[{"document_id": document_id, "table_number": number}])
    assert main._get_table_card_index().ids == ["9_table_1_card", "10_table_1_card", "10_table_2_card"]


def test_index_is_loaded_in_pages(filled, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_LOAD_PAGE_SIZE", 1)
    main._invalidate_query_caches()
    assert main._get_table_card_index().ids == ["51_table_1_card", "52_table_1_card"]


@pytest.mark.parametrize(("ledger_ids", "chunk_ids"), [(["gana/club"], []), ([], ["52_0"])])
def test_excluded_document_or_chunk_is_not_found_through_its_card(filled, ledger_ids, chunk_ids):
    exclusion = main.CandidateExclusion.of(ledger_ids, chunk_ids)
    assert [card["document_id"] for card in _search(exclusion=exclusion)] == ["51"]


# ---------------------------------------------------------------- 표 단위 순위 융합


def _fee_candidates(filled, *chunk_indexes):
    got = filled.collections["collection"].get(ids=[f"51_{index}" for index in chunk_indexes], include=["documents", "metadatas"])
    by_id = dict(zip(got["ids"], zip(got["documents"], got["metadatas"])))
    ids = [f"51_{index}" for index in chunk_indexes]
    return [by_id[i][0] for i in ids], [by_id[i][1] for i in ids], ids


@pytest.fixture
def query_path(filled, monkeypatch):
    """청크 검색은 등록금 표의 두 조각만 찾는다(동아리 표는 못 찾음). 그 뒤는 실제 경로다."""
    docs, metas, ids = _fee_candidates(filled, 4, 3)
    monkeypatch.setattr(main, "_query_vector_results", lambda vector, limit, include_vectors=False, **kwargs: {
        "documents": [docs], "metadatas": [metas], "ids": [ids], "distances": [[0.1, 0.2]]})
    monkeypatch.setattr(main, "_lookup_bm25_raw_chunk_candidates", lambda analysis, limit=5, **kwargs: [])
    monkeypatch.setattr(main, "_lookup_lexical_table_fact_candidates", lambda question, limit=5, **kwargs: [])
    return filled


def test_table_missed_by_chunks_is_added_from_cards(query_path):
    stages: dict = {}
    _, _, metrics = main._prepare_query(QUESTION, 5, None, stages)
    record = stages["table_cards"]
    # 같은 표의 조각 둘은 표 하나로 세고, 먼저 나온 자리(청크 4)를 쓴다
    assert record["chunk_ranking"] == [{"rank": 1, "document_id": "51", "table_number": 1, "chunk_id": "51_4"}]
    assert [(card["document_id"], card["rank"]) for card in record["card_ranking"]] == [("52", 1), ("51", 2)]
    # 51: 1/61 + 1/62, 52: 1/61
    assert record["candidates"] == [
        {"rank": 1, "document_id": "51", "table_number": 1, "chunk_rank": 1, "card_rank": 2},
        {"rank": 2, "document_id": "52", "table_number": 1, "chunk_rank": None, "card_rank": 1},
    ]
    assert metrics["table_candidates"] == [{"document_id": "51", "table_number": 1, "rank": 1},
                                           {"document_id": "52", "table_number": 1, "rank": 2}]
    assert (record["cards"], record["cards_other_format"], record["error"], record["top_k"]) == (2, 0, None, 3)


def test_only_top_k_cards_are_fused(query_path, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_TOP_K", 1)
    stages: dict = {}
    main._prepare_query(QUESTION, 5, None, stages)
    assert [(c["document_id"], c["card_rank"]) for c in stages["table_cards"]["candidates"]] == [("51", None), ("52", 1)]
    assert len(stages["table_cards"]["card_ranking"]) == 2  # 기록에는 자르기 전 순위가 남는다


def test_fused_order_follows_both_rankings(filled):
    # 지금 검색: 51 → 53 → 52, 소개 글: 52 → 51. 52는 1/63 + 1/61, 51은 1/61 + 1/62, 53은 1/62
    metas = [{"document_id": document_id, "table_numbers": [1]} for document_id in ("51", "53", "52")]
    record = main._rank_table_candidates(_vector(QUESTION), main._analyze_query(QUESTION), metas, ["51_3", "53_0", "52_0"])
    assert [c["document_id"] for c in record["candidates"]] == ["51", "52", "53"]


def test_tables_of_one_evidence_and_evidence_without_table():
    metas = [{"document_id": "51", "table_numbers": [2, 1]}, {"document_id": "51"}, {"table_numbers": [3]}, None,
             {"document_id": "52", "table_numbers": [1]}, {"document_id": "51", "table_numbers": [1, 3]}]
    ranking = main._chunk_table_ranking(metas, ["a", "b", "c", "d", "e", "f"])
    assert [(t["document_id"], t["table_number"], t["rank"], t["chunk_id"]) for t in ranking] == [
        ("51", 1, 1, "a"), ("51", 2, 2, "a"), ("52", 1, 3, "e"), ("51", 3, 4, "f")]


def test_only_evidence_in_prompt_counts_as_current_search(query_path, monkeypatch):
    docs, metas, ids = _fee_candidates(query_path, 3)
    monkeypatch.setattr(main, "_query_vector_results", lambda vector, limit, include_vectors=False: {
        "documents": [["가나대학 안내", *docs]], "metadatas": [[{"document_id": "60", "source": "안내.html"}, *metas]],
        "ids": [["60_0", *ids]], "distances": [[0.1, 0.2]]})
    stages: dict = {}
    main._prepare_query(QUESTION, 1, None, stages)
    assert stages["table_cards"]["chunk_ranking"] == []
    main._prepare_query(QUESTION, 2, None, stages)
    assert [table["document_id"] for table in stages["table_cards"]["chunk_ranking"]] == ["51"]


def test_exclusion_reaches_card_search(query_path):
    stages: dict = {}
    main._prepare_query(QUESTION, 5, None, stages, exclusion=main.CandidateExclusion.of(["gana/club"], []))
    assert [card["document_id"] for card in stages["table_cards"]["card_ranking"]] == ["51"]


def test_recorded_card_ranking_is_limited(query_path, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_RECORD_LIMIT", 1)
    stages: dict = {}
    main._prepare_query(QUESTION, 5, None, stages)
    assert len(stages["table_cards"]["card_ranking"]) == 1 and len(stages["table_cards"]["candidates"]) == 2


def test_empty_card_index_leaves_current_ranking(query_path):
    for card_id in list(query_path.cards()):
        query_path.collections["table_card_collection"].delete(ids=[card_id])
    main._invalidate_query_caches()
    stages: dict = {}
    main._prepare_query(QUESTION, 5, None, stages)
    record = stages["table_cards"]
    assert record["cards"] == 0 and record["error"] is None and record["card_ranking"] == []
    assert [c["document_id"] for c in record["candidates"]] == ["51"]


def test_card_search_failure_is_recorded_and_query_goes_on(query_path, monkeypatch):
    prompt, sources, _ = main._prepare_query(QUESTION, 5, None)
    monkeypatch.setattr(main, "table_card_collection", Broken())
    main._invalidate_query_caches()
    stages: dict = {}
    failed_prompt, failed_sources, metrics = main._prepare_query(QUESTION, 5, None, stages)
    assert (failed_prompt, failed_sources) == (prompt, sources)
    assert stages["table_cards"]["error"] == "RuntimeError: chroma down" and stages["table_cards"]["cards"] is None
    assert metrics["table_candidates"] == [{"document_id": "51", "table_number": 1, "rank": 1}]


def test_too_many_cards_is_recorded(query_path, monkeypatch):
    monkeypatch.setattr(main, "TABLE_CARD_INDEX_MAX_ENTRIES", 1)
    main._invalidate_query_caches()
    stages: dict = {}
    main._prepare_query(QUESTION, 5, None, stages)
    assert "2개" in stages["table_cards"]["error"] and len(stages["table_cards"]["candidates"]) == 1


# ---------------------------------------------------------------- 응답과 기록


class FakeLLM:
    async def ainvoke(self, prompt):
        return "아래 표에서 확인하세요.\n\n[출처 1]"

    async def agenerate(self, prompts):
        return SimpleNamespace(generations=[[SimpleNamespace(text="아래 표에서 확인하세요.", generation_info={})]])

    async def astream(self, prompt):
        yield "아래 표에서 확인하세요."


EXPECTED = [{"document_id": "51", "table_number": 1, "rank": 1}, {"document_id": "52", "table_number": 1, "rank": 2}]


def _responses(monkeypatch, **extra) -> tuple[dict, dict]:
    monkeypatch.setattr(main, "llm", FakeLLM())
    client = TestClient(main.app)
    request = {"question": QUESTION, "top_k": 3, **extra}
    answer = client.post("/query", json=request).json()
    events = [json.loads(line[len("data: "):]) for line in client.post("/query/stream", json=request).text.split("\n")
              if line.startswith("data: ")]
    return answer, events[-1]


def test_responses_carry_table_candidates_only_when_on(query_path, monkeypatch):
    answer, done = _responses(monkeypatch)
    assert answer["table_candidates"] == EXPECTED and done["table_candidates"] == EXPECTED
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    off_answer, off_done = _responses(monkeypatch)
    assert off_answer == {key: value for key, value in answer.items() if key != "table_candidates"}
    assert off_done == {key: value for key, value in done.items() if key != "table_candidates"}
    assert set(off_answer) == {"answer", "sources"} and set(off_done) == {"done", "sources"}


@pytest.mark.parametrize("table_block", [False, True])
def test_prompt_evidence_and_sources_are_the_same_on_and_off(query_path, monkeypatch, table_block):
    monkeypatch.setattr(main, "TABLE_BLOCK_ENABLED", table_block)
    on_stages, off_stages = {}, {}
    on = main._prepare_query(QUESTION, 5, None, on_stages)
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    monkeypatch.setattr(main, "_rank_table_candidates", None)  # 꺼져 있으면 부르지 않는다
    off = main._prepare_query(QUESTION, 5, None, off_stages)
    assert on[0] == off[0] and on[1] == off[1]
    on_stages.pop("table_cards")
    for stages in (on_stages, off_stages):
        (stages.get("table_block") or {}).pop("elapsed", None)
        stages["rerank"].pop("elapsed", None)
    assert on_stages == off_stages
    assert set(on[2]) - set(off[2]) == {"table_candidates", "table_card_elapsed"}


def test_eval_trace_and_answer_trace_keys(query_path, monkeypatch):
    answer, _ = _responses(monkeypatch, include_eval_trace=True, include_trace=True)
    assert [c["document_id"] for c in answer["eval_trace"]["stages"]["table_cards"]["candidates"]] == ["51", "52"]
    on_runtime, on_seconds = answer["eval_trace"]["runtime"], answer["trace"]["seconds"]
    assert (on_runtime["table_card_search"], on_runtime["table_card_row_names"], on_runtime["table_card_top_k"]) == (True, False, 3)
    assert "table_card_search" in on_seconds
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    off, _ = _responses(monkeypatch, include_eval_trace=True, include_trace=True)
    assert "table_cards" not in off["eval_trace"]["stages"]
    assert not any(key.startswith("table_card") for key in [*off["eval_trace"]["runtime"], *off["trace"]["seconds"], *off["trace"]])


def test_no_documents_response(query_path, monkeypatch):
    # 청크 검색이 빈손이어도 소개 글로 찾은 표는 후보로 남는다
    monkeypatch.setattr(main, "_query_vector_results", lambda vector, limit, include_vectors=False: {
        "documents": [[]], "metadatas": [[]], "ids": [[]], "distances": [[]]})
    answer, done = _responses(monkeypatch)
    expected = [{"document_id": "52", "table_number": 1, "rank": 1}, {"document_id": "51", "table_number": 1, "rank": 2}]
    assert answer["sources"] == [] and answer["table_candidates"] == expected and done["table_candidates"] == expected
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    answer, done = _responses(monkeypatch)
    assert set(answer) == {"answer", "sources"} and set(done) == {"done", "answer", "sources"}


def test_rag_trace_records_the_same_ranking(query_path, monkeypatch):
    client = TestClient(main.app)
    stages: dict = {}
    main._prepare_query(QUESTION, 3, None, stages)
    body = client.post("/debug/rag-trace", json={"question": QUESTION, "top_k": 3}).json()
    for key in ("card_ranking", "chunk_ranking", "candidates", "cards"):
        assert body["stages"]["table_cards"][key] == stages["table_cards"][key]
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    off = client.post("/debug/rag-trace", json={"question": QUESTION, "top_k": 3}).json()
    assert "table_cards" not in off["stages"]
    assert off["final_prompt_preview"] == body["final_prompt_preview"]


def test_defaults_are_the_same_everywhere():
    # 실행 환경의 환경값과 무관하게 코드에 적힌 기본값이 compose, 환경 예시와 같다
    root = Path(main.__file__).resolve().parents[1]
    code, compose, example = ((root / name).read_text(encoding="utf-8")
                              for name in ("ai-server/main.py", "docker-compose.yml", ".env.example"))
    for name, reader, default in (("AI_TABLE_CARD_SEARCH_ENABLED", "_env_bool", "False"),
                                  ("AI_TABLE_CARD_ROW_NAMES_ENABLED", "_env_bool", "False"),
                                  ("AI_TABLE_CARD_TOP_K", "_env_int", "3")):
        assert f'{reader}("{name}", {default})' in code
        assert f"{name}: ${{{name}:-{default.lower()}}}\n" in compose
        assert f"\n{name}={default.lower()}\n" in example

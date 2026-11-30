"""재순위에 넣는 글 모양(제목 한 줄, 표 소개 글). 가나대학 합성 글과 메모리 Chroma, 가짜 재순위 서버만 쓴다."""

from __future__ import annotations

import itertools
from pathlib import Path

import chromadb
import pytest
from langchain_core.documents import Document

import main

SOURCE = "2027학년도 가나대학 안내.pdf"
FEE = "|계열|학과|등록금|\n|---|---|---|\n|공학|기계과|380만원|\n|공학|전기과|385만원|\n|예체능|음악과|420만원|\n※ 입학금 별도"
FEE_CARD = "문서: 2027학년도 가나대학 안내.pdf\n표 제목: 등록금\n머리글: 계열 | 학과 | 등록금\n행 이름: 기계과, 전기과, 음악과\n표 아래 주석: ※ 입학금 별도"
CLUB = "|분과|동아리|\n|---|---|\n|체육|바람길|\n\n|은행|계좌|\n|---|---|\n|가나은행|000|"
CLUB_CARD = "문서: 2027학년도 가나대학 안내.pdf\n표 제목: 동아리\n머리글: 분과 | 동아리\n행 이름: 체육"
BANK_CARD = "문서: 2027학년도 가나대학 안내.pdf\n표 제목: 동아리\n머리글: 은행 | 계좌\n행 이름: 가나은행"
TEXT = "가나대학 입학처는 본관 1층에 있다."
_COUNTER = itertools.count()


@pytest.fixture
def index(monkeypatch):
    collection = chromadb.EphemeralClient().get_or_create_collection(f"rerank_input_test_{next(_COUNTER)}")
    monkeypatch.setattr(main, "source_block_collection", collection)
    monkeypatch.setattr(main, "RERANK_TITLE_CARD_INPUT_ENABLED", True)
    monkeypatch.setattr(main, "PROMPT_DATE_LINES_ENABLED", False)
    main._invalidate_rerank_card_cache()

    class Index:
        source = collection

        def add(self, chunk_index, text, numbers, header, document_id="51", **extra):
            meta = {"document_id": document_id, "source": SOURCE, "chunk_index": chunk_index, "academic_year": 2027,
                    "Header 1": header, **extra}
            if numbers:
                meta["table_numbers"] = numbers
            collection.add(ids=[f"{document_id}_{chunk_index}_source"], documents=[text], embeddings=[[0.0]],
                           metadatas=[{**meta, "chunk_role": "source_block"}])
            return text, {**meta, "chunk_role": "raw"}, f"{document_id}_{chunk_index}"

        def candidates(self):
            rows = [self.add(0, FEE, [1], "등록금"), self.add(1, CLUB, [2, 3], "동아리"), self.add(2, TEXT, [], "입학처")]
            return tuple(list(column) for column in zip(*rows))

    yield Index()
    main._invalidate_rerank_card_cache()


@pytest.fixture
def reranker(monkeypatch):
    """글마다 점수를 정한 가짜 재순위 서버. 정하지 않은 글은 0점이고, 요청 글을 남긴다."""
    state = {"scores": {}, "requests": [], "error": None, "drop": False, "extra": False}
    monkeypatch.setattr(main, "RERANKER_URL", "http://reranker.test")
    monkeypatch.setattr(main, "RERANK_CANDIDATES", 20)

    class Response:
        def __init__(self, items):
            self.items = items

        def raise_for_status(self):
            return None

        def json(self):
            return self.items

    def post(url, json=None, timeout=None):
        state["requests"].append(json["texts"])
        if state["error"]:
            raise state["error"]
        items = [{"index": i, "score": state["scores"].get(text, 0.0)} for i, text in enumerate(json["texts"])]
        items += [{"index": len(items), "score": 1.0}] if state["extra"] else []
        return Response(items[:-1] if state["drop"] else list(reversed(items)))

    monkeypatch.setattr(main.httpx, "post", post)
    return state


def titled(text):
    return f"문서: {SOURCE}\n{text}"


def test_inputs_of_text_table_and_two_tables(index):
    docs, metas, _ = index.candidates()
    assert main._rerank_inputs(docs, metas) == [
        [(None, titled(FEE)), (1, FEE_CARD)],
        [(None, titled(CLUB)), (2, CLUB_CARD), (3, BANK_CARD)],
        [(None, titled(TEXT))],
    ]


def test_card_has_row_names_and_no_year_whatever_the_card_settings(index, monkeypatch):
    docs, metas, _ = index.candidates()
    monkeypatch.setattr(main, "TABLE_CARD_ROW_NAMES_ENABLED", False)
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", False)
    card = main._rerank_inputs(docs, metas)[0][1][1]
    assert "행 이름: 기계과, 전기과, 음악과" in card and "학년도" not in card.replace("2027학년도", "")


def test_texts_are_cut_to_the_limit_and_nul_is_removed(index, monkeypatch):
    monkeypatch.setattr(main, "RERANK_DOC_CHARS", 40)
    docs, metas, _ = index.candidates()
    inputs = main._rerank_inputs(["가\x00나" + docs[0], *docs[1:]], metas)
    assert inputs[0] == [(None, titled("가나" + FEE)[:40]), (1, FEE_CARD[:40])]


def test_document_without_title_has_no_title_line(index):
    assert main._rerank_inputs([TEXT, None], [{"document_id": "51"}, {"source": ""}]) == [[(None, TEXT)], [(None, "")]]


def test_higher_of_text_and_card_is_used(index, reranker):
    docs, metas, ids = index.candidates()
    # 등록금 표는 소개 글이, 동아리 청크는 둘째 표의 소개 글이, 글 후보는 제목과 글이 가장 높다
    reranker["scores"] = {titled(FEE): 0.2, FEE_CARD: 0.7, titled(CLUB): 0.1, CLUB_CARD: 0.3, BANK_CARD: 0.9, titled(TEXT): 0.8}
    (new_docs, _, new_ids), info = main._rerank_candidates("등록금 얼마예요?", docs, metas, ids)
    assert new_ids == ["51_1", "51_2", "51_0"] and new_docs == [CLUB, TEXT, FEE]
    assert info["scores"] == {"51_0": 0.7, "51_1": 0.9, "51_2": 0.8}
    assert info["input"] == "title_card" and info["inputs"] == [
        {"chunk_id": "51_0", "used": "table_card", "table_number": 1, "title_text_score": 0.2,
         "table_card_scores": [{"table_number": 1, "score": 0.7}]},
        {"chunk_id": "51_1", "used": "table_card", "table_number": 3, "title_text_score": 0.1,
         "table_card_scores": [{"table_number": 2, "score": 0.3}, {"table_number": 3, "score": 0.9}]},
        {"chunk_id": "51_2", "used": "title_text", "table_number": None, "title_text_score": 0.8, "table_card_scores": []},
    ]
    assert info["used"] and info["candidates"] == 3 and info["error"] is None


def test_text_wins_when_it_is_higher_or_equal(index, reranker):
    docs, metas, ids = index.candidates()
    reranker["scores"] = {titled(FEE): 0.7, FEE_CARD: 0.7, titled(CLUB): 0.6, CLUB_CARD: 0.1}
    _, info = main._rerank_candidates("질문", docs, metas, ids)
    assert [entry["used"] for entry in info["inputs"]] == ["title_text"] * 3


def test_only_head_candidates_are_scored(index, reranker, monkeypatch):
    monkeypatch.setattr(main, "RERANK_CANDIDATES", 2)
    docs, metas, ids = index.candidates()
    reranker["scores"] = {CLUB_CARD: 0.9}
    (_, _, new_ids), info = main._rerank_candidates("질문", docs, metas, ids)
    assert new_ids == ["51_1", "51_0", "51_2"] and set(info["scores"]) == {"51_0", "51_1"}
    assert [entry["chunk_id"] for entry in info["inputs"]] == ["51_0", "51_1"] and titled(TEXT) not in sum(reranker["requests"], [])


def test_same_text_is_sent_once_and_requests_are_split(index, reranker, monkeypatch):
    monkeypatch.setattr(main, "RERANK_BATCH_SIZE", 2)
    docs, metas, ids = index.candidates()
    reranker["scores"] = {titled(TEXT): 0.4, BANK_CARD: 0.3}
    (_, _, new_ids), info = main._rerank_candidates("질문", [*docs, TEXT], [*metas, dict(metas[2])], [*ids, "51_9"])
    assert reranker["requests"] == [[titled(FEE), FEE_CARD], [titled(CLUB), CLUB_CARD], [BANK_CARD, titled(TEXT)]]
    assert info["scores"] == {"51_0": 0.0, "51_1": 0.3, "51_2": 0.4, "51_9": 0.4}
    assert new_ids == ["51_2", "51_9", "51_1", "51_0"]


@pytest.mark.parametrize("problem", ["error", "drop", "extra"])
def test_failure_keeps_fused_order(index, reranker, problem):
    docs, metas, ids = index.candidates()
    reranker["scores"] = {titled(TEXT): 0.9}
    reranker[problem] = main.httpx.ConnectError("꺼짐") if problem == "error" else True
    (_, _, new_ids), info = main._rerank_candidates("질문", docs, metas, ids)
    assert new_ids == ids and info["used"] is False and info["error"] and info["scores"] == {}
    assert info["input"] == "title_card" and "inputs" not in info


class Broken:
    def get(self, **kwargs):
        raise RuntimeError("chroma down")


def test_unreadable_tables_are_scored_by_text_and_retried(index, reranker, monkeypatch):
    docs, metas, ids = index.candidates()
    with monkeypatch.context() as patch:
        patch.setattr(main, "source_block_collection", Broken())
        assert main._rerank_inputs(docs, metas)[0] == [(None, titled(FEE))]
    assert main._rerank_inputs(docs, metas)[0] == [(None, titled(FEE)), (1, FEE_CARD)]


def test_table_without_rows_has_no_card(index):
    text, meta, _ = index.add(5, "표가 빠진 글", [7], "안내")
    assert main._rerank_inputs([text], [meta]) == [[(None, titled("표가 빠진 글"))]]


def test_cards_are_the_same_as_the_table_card_index(index, monkeypatch):
    # 표 둘이 든 청크의 조각은 다른 표의 행도 보고 짝 짓는다. 소개 글 색인과 글이 같아야 한다(학년도 줄만 빠짐)
    two = "\n".join(["|전형|인원|", "|---|---|", "|농어촌|12|", "다음 행은 정원외다.", "|전형|인원|", "|---|---|", "|재직자|20|", "",
                     "|학과|면접|", "|---|---|", "|기계과|있음|"])
    text, meta, _ = index.add(7, two, [2, 3], "모집")
    index.add(9, "|학과|면접|\n|---|---|\n|기계과|있음|\n|화학과|없음|", [3], "모집")
    monkeypatch.setattr(main, "TABLE_CARD_ROW_NAMES_ENABLED", True)
    cards = {doc.metadata["table_number"]: doc.page_content.replace("학년도: 2027\n", "") for doc in main._build_table_cards("51")}
    # 표 2의 본문에서 글이 가장 다양한 열은 전형이고 두 조각의 행이 모두 든다
    assert "행 이름: 농어촌, 재직자" in cards[2] and "행 이름: 기계과, 화학과" in cards[3]
    assert main._rerank_inputs([text], [meta]) == [[(None, titled(two)), (2, cards[2]), (3, cards[3])]]
    # 후보 청크에는 표 2만 있어도 표 2의 다른 청크에 함께 든 표 3의 행을 본다
    alone, alone_meta, _ = index.add(10, "|장애인|5|\n|---|---|\n|만학도|6|", [2], "모집")
    main._invalidate_rerank_card_cache()
    card = main._rerank_inputs([alone], [alone_meta])[0][1][1]
    assert all(name in card for name in ("농어촌", "재직자", "만학도")) and "기계과" not in card


def test_cards_are_read_once_until_the_index_changes(index, monkeypatch):
    docs, metas, _ = index.candidates()
    calls = []
    load = main._load_table_sources
    monkeypatch.setattr(main, "_load_table_sources", lambda document_id, numbers: calls.append((document_id, sorted(numbers))) or load(document_id, numbers))
    main._rerank_inputs(docs, metas)
    first = list(calls)
    assert first == [("51", [1, 2, 3])]  # 같은 문서의 표는 한 번에
    main._rerank_inputs(docs, metas)
    assert calls == first
    index.source.update(ids=["51_0_source"], documents=[FEE.replace("음악과", "미술과")], embeddings=[[0.0]])
    main._invalidate_query_caches()
    assert "미술과" in main._rerank_inputs(docs, metas)[0][1][1]


def test_text_built_while_the_index_changes_is_not_kept(index, monkeypatch):
    docs, metas, _ = index.candidates()
    load = main._load_table_sources

    def change_after_read(document_id, numbers):
        sources = load(document_id, numbers)
        main._invalidate_query_caches()
        return sources

    with monkeypatch.context() as patch:
        patch.setattr(main, "_load_table_sources", change_after_read)
        assert len(main._rerank_inputs(docs, metas)[0]) == 2
    assert main._rerank_card_cache == {}


def test_same_table_number_of_other_documents(index):
    text, meta, _ = index.add(0, FEE.replace("음악과", "미술과"), [1], "등록금", document_id="52")
    other, other_meta, _ = index.add(0, FEE, [1], "등록금")
    inputs = main._rerank_inputs([text, other], [meta, other_meta])
    assert "미술과" in inputs[0][1][1] and "음악과" in inputs[1][1][1]


# ---------------------------------------------------------------- 끔과 기록


def test_off_sends_chunk_text_only(index, reranker, monkeypatch):
    monkeypatch.setattr(main, "RERANK_TITLE_CARD_INPUT_ENABLED", False)
    monkeypatch.setattr(main, "_rerank_inputs", None)
    docs, metas, ids = index.candidates()
    reranker["scores"] = {TEXT: 0.9, FEE: 0.1}
    (_, _, new_ids), info = main._rerank_candidates("질문", docs, metas, ids)
    assert reranker["requests"] == [[FEE, CLUB, TEXT]] and new_ids == ["51_2", "51_0", "51_1"]
    assert set(info) == {"enabled", "used", "candidates", "elapsed", "error", "scores"}


def test_off_by_default_everywhere():
    root = Path(main.__file__).resolve().parents[1]
    name = "AI_RERANK_TITLE_CARD_INPUT_ENABLED"
    assert f'_env_bool("{name}", False)' in (root / "ai-server/main.py").read_text(encoding="utf-8")
    assert f"{name}: ${{{name}:-false}}\n" in (root / "docker-compose.yml").read_text(encoding="utf-8")
    assert f"\n{name}=false\n" in (root / ".env.example").read_text(encoding="utf-8")


def test_records_show_the_input_only_when_on(index, reranker, monkeypatch):
    docs, metas, ids = index.candidates()
    monkeypatch.setattr(main, "_embed_query", lambda question: ([[0.1, 0.2]], {}))
    monkeypatch.setattr(main, "_query_vector_results", lambda vector, limit, include_vectors=False: {
        "documents": [docs], "metadatas": [metas], "ids": [ids], "distances": [[0.1, 0.2, 0.3]]})
    monkeypatch.setattr(main, "_lookup_bm25_raw_chunk_candidates", lambda analysis, limit=5: [])
    monkeypatch.setattr(main, "_lookup_lexical_table_fact_candidates", lambda question, limit=5: [])
    monkeypatch.setattr(main, "_reranker_model_info", lambda: None)
    reranker["scores"] = {FEE_CARD: 0.9}
    stages: dict = {}
    _, _, metrics = main._prepare_query("가나대학 등록금 얼마예요?", 3, None, stages)
    trace = main._trace_query_retrieval("가나대학 등록금 얼마예요?", 3, None, False, 0)
    for record in (stages["rerank"], metrics["rerank"], trace["rerank"]):
        assert record["input"] == "title_card" and record["inputs"][0]["used"] == "table_card" and "scores" not in record
    assert main._eval_runtime_settings()["reranker"]["title_card_input"] is True
    monkeypatch.setattr(main, "RERANK_TITLE_CARD_INPUT_ENABLED", False)
    off: dict = {}
    _, _, off_metrics = main._prepare_query("가나대학 등록금 얼마예요?", 3, None, off)
    assert "input" not in off["rerank"] and "inputs" not in off_metrics["rerank"]
    assert "title_card_input" not in main._eval_runtime_settings()["reranker"]


def test_card_text_of_indexed_documents(index, monkeypatch):
    # 손으로 만든 메타데이터가 아니라 색인 코드가 만든 조각으로도 소개 글이 나온다
    text = "## 등록금\n" + FEE
    docs = [Document(page_content=text, metadata={"Header 1": "등록금"})]
    raw, source_docs, *_ = main._build_index_documents(docs, SOURCE, 77, [], None, [Document(page_content=text, metadata={})])
    for number, doc in enumerate(source_docs):
        index.source.add(ids=[f"real_{number}"], documents=[doc.page_content], embeddings=[[0.0]], metadatas=[doc.metadata])
    chunk = next(doc for doc in raw if doc.metadata.get("chunk_role") == "raw")
    inputs, = main._rerank_inputs([chunk.page_content], [chunk.metadata])
    assert [number for number, _ in inputs] == [None, 1] and "행 이름: 기계과, 전기과, 음악과" in inputs[1][1]

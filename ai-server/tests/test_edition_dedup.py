"""여러 해 판 한 판으로 줄이기(#339): 같은 묶음(group_key)이면서 학년도가 다른 판이 후보에 둘 이상이면 재순위 앞에서 한 판만 남긴다.

가나대학 합성 문서만 쓴다. 해마다 나오는 「가나대학 입시 결과」 세 판(2023~2025학년도)과 묶음이 없는 문서, 다른 묶음을 섞은 후보로
검색 순서 함수(_order_retrieval_results)를 부르고, 업로드 Form 값이 색인 메타데이터에 실리는지, 추적 기록에 남는지 본다.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main
from test_table_cards import Index

GROUP = "가나대학 입시 결과"


def _meta(doc: int, chunk: int, year: int | None = None, group: str | None = None) -> dict:
    meta = {"document_id": str(doc), "chunk_index": chunk, "chunk_role": "raw", "source": f"합성 {doc}.html"}
    if year is not None:
        meta["academic_year"] = year
    if group is not None:
        meta["group_key"] = group
    return meta


# 순위 융합 순서: 2025판, 2023판, 묶음 없는 글, 2024판, 다른 묶음 두 판(학년도 같음), 2023판 둘째 청크
CANDIDATES = [
    ("2025 입시 결과 표", _meta(25, 0, 2025, GROUP), "25_0"),
    ("2023 입시 결과 표", _meta(23, 0, 2023, GROUP), "23_0"),
    ("입학처 안내", _meta(9, 0), "9_0"),
    ("2024 입시 결과 표", _meta(24, 0, 2024, GROUP), "24_0"),
    ("기숙사 안내 1", _meta(31, 0, 2025, "가나대학 기숙사"), "31_0"),
    ("기숙사 안내 2", _meta(32, 0, 2025, "가나대학 기숙사"), "32_0"),
    ("학년도 없는 묶음 글", _meta(40, 0, None, GROUP), "40_0"),
    ("2023 입시 결과 둘째", _meta(23, 1, 2023, GROUP), "23_1"),
]


def _order(question: str, candidates=CANDIDATES) -> main.OrderedCandidates:
    docs, metas, ids = (list(column) for column in zip(*candidates))
    return main._order_retrieval_results(question, main._analyze_query(question), (docs, metas, ids), ([], [], []),
                                         ([], [], []))


@pytest.fixture
def plain(monkeypatch):
    monkeypatch.setattr(main, "RERANKER_URL", "")
    monkeypatch.setattr(main, "TABLE_FACT_RETRIEVAL_ENABLED", True)
    monkeypatch.setattr(main, "_attach_runtime_table_facts", lambda question, docs, metadatas, analysis: metadatas)
    monkeypatch.setattr(main, "_expand_table_fact_results", lambda docs, metadatas, ids: (docs, metadatas, ids))


@pytest.fixture
def on(plain, monkeypatch):
    monkeypatch.setattr(main, "EDITION_DEDUP_ENABLED", True)


def test_off_keeps_every_candidate_and_records_nothing(plain, monkeypatch):
    monkeypatch.setattr(main, "EDITION_DEDUP_ENABLED", False)
    ordered = _order("가나대학 입시 결과 알려 주세요")
    assert ordered.fused[2] == [chunk_id for _, _, chunk_id in CANDIDATES]
    assert ordered.final == ordered.fused
    assert ordered.edition is None


def test_three_editions_keep_only_the_latest_year(on):
    ordered = _order("가나대학 입시 결과 알려 주세요")
    assert ordered.fused[2] == ["25_0", "9_0", "31_0", "32_0", "40_0"]
    assert ordered.edition == {
        "removed": 3,
        "groups": [{"group_key": GROUP, "years": [2023, 2024, 2025], "kept_year": 2025}],
    }


@pytest.mark.parametrize("question", ["가나대학 2024학년도 입시 결과", "2024년 입시 결과 알려 주세요"])
def test_year_in_question_keeps_that_edition(on, question):
    ordered = _order(question)
    assert ordered.fused[2] == ["9_0", "24_0", "31_0", "32_0", "40_0"]
    assert ordered.edition["groups"][0]["kept_year"] == 2024


def test_year_not_in_candidates_falls_back_to_the_latest(on):
    ordered = _order("가나대학 2021학년도 입시 결과")
    assert ordered.edition["groups"][0]["kept_year"] == 2025
    assert "23_0" not in ordered.fused[2] and "25_0" in ordered.fused[2]


def test_documents_without_group_and_groups_with_one_year_are_untouched(on):
    # 묶음 없는 글, 학년도 없는 묶음 글, 학년도가 하나뿐인 다른 묶음 두 판은 모두 남는다
    ordered = _order("가나대학 입시 결과")
    assert {"9_0", "40_0", "31_0", "32_0"} <= set(ordered.fused[2])
    assert [group["group_key"] for group in ordered.edition["groups"]] == [GROUP]


def test_single_edition_in_candidates_changes_nothing(on):
    candidates = [CANDIDATES[0], CANDIDATES[2], CANDIDATES[4]]
    ordered = _order("가나대학 입시 결과", candidates)
    assert ordered.fused[2] == ["25_0", "9_0", "31_0"]
    assert ordered.edition == {"removed": 0, "groups": []}


def test_removed_places_are_filled_by_later_candidates_before_rerank(on, monkeypatch):
    # 재순위는 줄인 뒤 앞 후보를 매긴다. 뺀 판 자리에 뒤 순위 후보가 들어간다
    monkeypatch.setattr(main, "RERANKER_URL", "http://reranker.test")
    monkeypatch.setattr(main, "RERANK_CANDIDATES", 3)
    monkeypatch.setattr(main, "RERANK_TITLE_CARD_INPUT_ENABLED", False)
    seen = []

    def scores(question, texts):
        seen.append(list(texts))
        return [float(index) for index in range(len(texts))]

    monkeypatch.setattr(main, "_request_rerank_scores", scores)
    ordered = _order("가나대학 입시 결과")
    assert seen == [[main._rerank_text(text) for text in ("2025 입시 결과 표", "입학처 안내", "기숙사 안내 1")]]
    assert ordered.final[2][:3] == ["31_0", "9_0", "25_0"]


def test_upload_form_group_key_reaches_pipeline(monkeypatch):
    captured = {}

    async def fake_pipeline(tmp_path, filename, document_id, document_metadata=None, notes_ledger=None):
        captured["metadata"] = document_metadata
        return 1

    monkeypatch.setattr(main, "_run_upload_pipeline", fake_pipeline)
    client = TestClient(main.app)
    files = {"file": ("결과.html", "<p>합성</p>".encode("utf-8"), "text/html")}
    with_group = client.post("/documents", files=files, data={"academic_year": "2024", "group_key": f" {GROUP} "})
    assert with_group.status_code == 200
    assert captured["metadata"] == {"academic_year": 2024, "group_key": GROUP}
    without = client.post("/documents", files=files, data={"academic_year": "2024"})
    assert without.status_code == 200
    assert captured["metadata"] == {"academic_year": 2024}


def test_group_key_reaches_every_collection_and_loader_cannot_set_it(monkeypatch):
    index = Index(monkeypatch)
    try:
        text = "## 입시 결과\n|학과|경쟁률|\n|---|---|\n|간호학과|5.1|"
        docs = [Document(page_content=text, metadata={"group_key": "로더 값"})]
        metadata = main._document_metadata_from_form(academic_year=2024, group_key=GROUP)
        main._store_document_chunks(docs, "2024 입시 결과.html", 801, [], None, metadata,
                                    loader_docs=[Document(page_content=text, metadata={})])
        for name in ("collection", "source_block_collection", "retrieval_chunk_collection"):
            metas = index.collections[name].get(include=["metadatas"])["metadatas"]
            assert metas and all(meta["group_key"] == GROUP and meta["academic_year"] == 2024 for meta in metas), name
        # 없으면 칸이 없다
        main._store_document_chunks([Document(page_content=text, metadata={})], "안내.html", 802, [], None,
                                    main._document_metadata_from_form(academic_year=2024),
                                    loader_docs=[Document(page_content=text, metadata={})])
        metas = index.collections["collection"].get(where={"document_id": "802"}, include=["metadatas"])["metadatas"]
        assert metas and all("group_key" not in meta for meta in metas)
    finally:
        main._invalidate_query_caches()


def test_rag_trace_records_removed_count_and_kept_year(monkeypatch):
    index = Index(monkeypatch)
    try:
        for doc, year in ((823, 2023), (824, 2024), (825, 2025)):
            text = f"## {year}학년도 입시 결과\n|학과|경쟁률|\n|---|---|\n|간호학과|{year - 2020}.1|"
            main._store_document_chunks([Document(page_content=text, metadata={})], f"{year} 입시 결과.html", doc, [],
                                        None, main._document_metadata_from_form(academic_year=year, group_key=GROUP),
                                        loader_docs=[Document(page_content=text, metadata={})])
        client = TestClient(main.app)
        question = "가나대학 간호학과 입시 결과 경쟁률"
        monkeypatch.setattr(main, "EDITION_DEDUP_ENABLED", False)
        off = client.post("/debug/rag-trace", json={"question": question, "top_k": 8}).json()
        assert "edition_dedup" not in off
        off_docs = {c["chunk_id"].split("_")[0] for c in off["stages"]["final_candidates"]}
        assert off_docs == {"823", "824", "825"}

        monkeypatch.setattr(main, "EDITION_DEDUP_ENABLED", True)
        main._invalidate_query_caches()
        body = client.post("/debug/rag-trace", json={"question": question, "top_k": 8}).json()
        assert body["edition_dedup"]["groups"] == [{"group_key": GROUP, "years": [2023, 2024, 2025], "kept_year": 2025}]
        assert body["edition_dedup"]["removed"] > 0
        assert {c["chunk_id"].split("_")[0] for c in body["stages"]["final_candidates"]} == {"825"}
    finally:
        main._invalidate_query_caches()


def test_default_is_off_in_code_compose_and_env_example():
    from pathlib import Path

    root = Path(main.__file__).resolve().parents[1]
    code, compose, example = ((root / name).read_text(encoding="utf-8")
                              for name in ("ai-server/main.py", "docker-compose.yml", ".env.example"))
    assert '_env_bool("AI_EDITION_DEDUP_ENABLED", False)' in code
    assert "AI_EDITION_DEDUP_ENABLED: ${AI_EDITION_DEDUP_ENABLED:-false}\n" in compose
    assert "\nAI_EDITION_DEDUP_ENABLED=false\n" in example


# ── 두 자리 학년도(#341) ────────────────────────────────────────────

@pytest.mark.parametrize("question", ["24학년도 가나대학 입시 결과 경쟁률?", "24년도 입시 결과 알려 주세요", "입시 결과 24 학년도"])
def test_two_digit_year_keeps_that_edition(on, question):
    ordered = _order(question)
    assert ordered.edition["groups"][0]["kept_year"] == 2024
    assert "24_0" in ordered.fused[2] and "25_0" not in ordered.fused[2]


def test_student_id_year_is_not_read(on):
    # 「23학번」은 입학 연도라 해로 읽지 않는다 → 가장 큰 학년도
    assert main._question_years("23학번 입시 결과") == set()
    assert _order("23학번인데 입시 결과 알려 주세요").edition["groups"][0]["kept_year"] == 2025


def test_two_digit_year_alone_with_nyeon_is_not_read(on):
    assert main._question_years("23년 입시 결과") == set()


def test_four_digit_year_wins_over_two_digit(on):
    assert main._question_years("2023학년도와 24학년도 입시 결과") == {2023}
    assert _order("2023학년도와 24학년도 입시 결과").edition["groups"][0]["kept_year"] == 2023


def test_two_digit_year_not_in_group_falls_back_to_the_latest(on):
    assert _order("21학년도 입시 결과").edition["groups"][0]["kept_year"] == 2025


def test_digits_of_a_longer_number_are_not_read_as_two_digit():
    # 앞이 숫자인 두 자리(「124학년도」의 24)는 두 자리 학년도로 읽지 않는다. 네 자리 읽기는 #340 그대로
    assert main._question_years("124학년도") == set()
    assert main._question_years("2024학년도") == {2024}


def _years_340(question: str) -> set[int]:
    # #340(21296d8)의 질문 해 읽기 그대로
    import re
    return {int(year) for year in re.findall(r"(20\d{2})\s*(?:학년도|년)", question or "")}


QUESTIONS_WITHOUT_SHORT_YEAR = [
    "가나대학 입시 결과 알려 주세요", "가나대학 2024학년도 입시 결과", "2024년 입시 결과", "2023년도 입시 결과",
    "2023학년도와 2025학년도 입시 결과", "23학번 장학금", "23년 입시 결과", "입시 결과 2024", "3학년도 등록금",
    "수시 1차 경쟁률 5.1대 1이면?", "2021학년도 결과", "", "지난해 결과 24", "24명 모집 학년", "2025 년 결과",
]


@pytest.mark.parametrize("question", QUESTIONS_WITHOUT_SHORT_YEAR)
def test_without_two_digit_year_pattern_result_is_the_same_as_340(on, monkeypatch, question):
    # 두 자리 학년도 무늬가 없는 질문은 #340과 해 읽기와 줄인 결과가 글자까지 같다
    assert main._QUESTION_SHORT_YEAR.search(question) is None
    assert main._question_years(question) == _years_340(question)
    now = _order(question)
    monkeypatch.setattr(main, "_question_years", _years_340)
    before = _order(question)
    assert (now.fused, now.final, now.edition) == (before.fused, before.final, before.edition)


def test_random_questions_without_two_digit_pattern_read_the_same_years():
    import random

    rng = random.Random(341)
    pieces = ["가나", "대학", "학년도", "년", "년도", "학번", " ", "20", "2024", "24", "1", "결과", "?", "제"]
    checked = 0
    for _ in range(5000):
        question = "".join(rng.choice(pieces) for _ in range(rng.randint(1, 8)))
        if main._QUESTION_SHORT_YEAR.search(question) is None:
            assert main._question_years(question) == _years_340(question), question
            checked += 1
    assert checked > 1000

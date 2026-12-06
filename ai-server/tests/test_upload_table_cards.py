"""업로드 끝의 표 소개 글(#379): 표 소개 글 검색이나 재순위 소개 글 입력 가운데 하나라도 켜져 있으면 그 문서의 소개 글을 만든다.

가나대학 합성 문서만 쓴다. 두 설정이 모두 꺼져 있으면 지금과 같아야 하므로(소개 글 없음, 임베딩 요청 그대로) 그 경우도 고정한다.
"""

from __future__ import annotations

import pytest
from langchain_core.documents import Document

import main
from test_table_cards import Index

SOURCE = "가나대학 등록금 안내.html"
TEXTS = [
    "## 등록금 안내\n가나대학 등록금은 학기마다 가상계좌로 냅니다.",
    "## 납부 일정\n|구분|기간|\n|---|---|\n|1차|3월 2일|\n|2차|3월 9일|",
    "## 분할 납부\n|차수|비율|\n|---|---|\n|1회|50%|\n|2회|50%|",
]


@pytest.fixture
def index(monkeypatch):
    monkeypatch.setattr(main, "EMBED_TABLE_RAW_CHUNKS", True)
    yield Index(monkeypatch)
    main._invalidate_query_caches()


def _settings(monkeypatch, *, search: bool, rerank_input: bool) -> None:
    monkeypatch.setattr(main, "TABLE_CARD_SEARCH_ENABLED", search)
    monkeypatch.setattr(main, "RERANK_TITLE_CARD_INPUT_ENABLED", rerank_input)


def _upload(document_id: int, *, excluded: bool = False) -> None:
    docs = [Document(page_content=text, metadata={}) for text in TEXTS]
    metadata = main._document_metadata_from_form(ledger_id=f"gana/{document_id}", academic_year=2026,
                                                 search_excluded=excluded)
    main._store_document_chunks(docs, SOURCE, document_id, [], None, metadata,
                                loader_docs=[Document(page_content="\n\n".join(TEXTS), metadata={})])


def _cards(document_id: int) -> dict:
    entries = main.table_card_collection.get(where={"document_id": str(document_id)}, include=["documents", "metadatas"])
    return dict(zip(entries["ids"], entries["documents"]))


@pytest.mark.parametrize(("search", "rerank_input"), [(True, False), (False, True), (True, True)])
def test_upload_makes_cards_when_either_setting_is_on(index, monkeypatch, search, rerank_input):
    _settings(monkeypatch, search=search, rerank_input=rerank_input)
    _upload(41)
    cards = _cards(41)
    assert len(cards) == 2


def test_cards_made_on_upload_equal_rebuilt_cards(index, monkeypatch):
    _settings(monkeypatch, search=False, rerank_input=True)
    _upload(42)
    uploaded = _cards(42)
    main._rebuild_table_cards([42])
    assert _cards(42) == uploaded


def test_both_settings_off_keeps_current_upload(index, monkeypatch):
    # 두 설정이 모두 꺼져 있으면 소개 글을 만들지 않고, 임베딩 요청은 소개 글 요청만 빠진 채 켰을 때와 같다
    _settings(monkeypatch, search=False, rerank_input=False)
    _upload(43)
    assert _cards(43) == {}
    embedded_off = [list(batch) for batch in index.embedded]
    index.embedded.clear()
    _settings(monkeypatch, search=True, rerank_input=False)
    _upload(44)
    assert len(_cards(44)) == 2
    assert index.embedded[:-1] == embedded_off
    assert sorted(index.embedded[-1]) == sorted(_cards(44).values())


@pytest.mark.parametrize(("search", "rerank_input"), [(False, True), (True, False)])
def test_search_excluded_document_gets_no_cards(index, monkeypatch, search, rerank_input):
    _settings(monkeypatch, search=search, rerank_input=rerank_input)
    _upload(45, excluded=True)
    assert _cards(45) == {}


def test_card_failure_rolls_back_upload(index, monkeypatch):
    _settings(monkeypatch, search=False, rerank_input=True)

    def broken(document_id):
        raise RuntimeError("embed down")

    monkeypatch.setattr(main, "_store_table_cards", broken)
    with pytest.raises(RuntimeError):
        _upload(46)
    assert main.collection.get(where={"document_id": "46"}, include=[])["ids"] == []

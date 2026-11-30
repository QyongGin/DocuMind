"""표 조회(#292): 문서 번호와 표 번호로 표 하나의 전체를 돌려준다. 문서의 표 목록(#299)도 함께 본다.

가나대학 합성 문서만 쓴다. 표 조각은 실제 서버처럼 source_blocks 컬렉션(메모리 Chroma)에 넣고 라우트로 조회한다.
"""

from __future__ import annotations

import itertools

import chromadb
import pytest
from fastapi.testclient import TestClient
from langchain_core.documents import Document

import main

DOC = 51
SOURCE = "2027학년도 가나대학 등록금 안내.pdf"
SECTION_A = {"Header 1": "Ⅰ. 등록금", "Header 2": "1. 계열별 등록금"}
SECTION_B = {"Header 1": "Ⅰ. 등록금", "Header 2": "2. 납부 방법"}
HEADER = ["|계열|학과|등록금|", "|---|---|---|"]
_COUNTER = itertools.count()


def _piece(*rows: str, after: str = "") -> str:
    """머리글을 되풀이한 표 조각. after는 표 뒤에 이어지는 글."""
    return "\n".join([*HEADER, *rows]) + after


@pytest.fixture
def index(monkeypatch):
    """메모리 Chroma의 source_blocks 컬렉션. raw는 원문 청크 사본, odl은 PDF 표 원문 블록을 넣는다."""
    collection = chromadb.EphemeralClient().get_or_create_collection(f"table_lookup_test_{next(_COUNTER)}")
    monkeypatch.setattr(main, "source_block_collection", collection)
    monkeypatch.setattr(main, "PROMPT_DATE_LINES_ENABLED", False)

    class Index:
        source_collection = collection

        def raw(self, chunk_index, text, numbers, page=None, headers=SECTION_A, document_id=DOC, **extra):
            meta = {"document_id": str(document_id), "source": SOURCE, "chunk_index": chunk_index, "chunk_role": "source_block",
                    "academic_year": 2027, "posted_at": "2027-01-15", **headers, **extra}
            if page is not None:
                meta.update({"page": page, "page_start": page, "page_end": page})
            if numbers:
                meta["table_numbers"] = numbers
            collection.add(ids=[f"{document_id}_{chunk_index}_source"], documents=[text], embeddings=[[0.0]], metadatas=[meta])

        def odl(self, source_index, text, numbers, page, page_end=None):
            # 실제 색인과 같이 표 원문 블록에는 섹션 경로와 chunk_index가 없다
            parent_index = main.OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET + source_index
            collection.add(ids=[f"{DOC}_odl_{source_index}_source"], documents=[text], embeddings=[[0.0]], metadatas=[{
                "document_id": str(DOC), "source": SOURCE, "chunk_role": "source_block", "academic_year": 2027,
                "posted_at": "2027-01-15", "page": page, "page_start": page, "page_end": page_end or page,
                "source_parent_chunk_id": f"{DOC}_odl_{source_index}", "source_parent_chunk_index": parent_index,
                "table_numbers": numbers,
            }])

        def get(self, table_number, document_id=DOC):
            response = TestClient(main.app).get(f"/documents/{document_id}/tables/{table_number}")
            assert response.status_code == 200
            return response.json()

        def list(self, document_id=DOC):
            response = TestClient(main.app).get(f"/documents/{document_id}/tables")
            assert response.status_code == 200
            return response.json()

        def block_prompt(self, *chunk_indexes):
            """같은 조각이 검색됐을 때의 표 블록 프롬프트(조회 결과와 견주는 데 쓴다)."""
            monkeypatch.setattr(main, "TABLE_BLOCK_ENABLED", True)
            docs, metas, ids = [], [], []
            for chunk_index in chunk_indexes:
                got = collection.get(ids=[f"{DOC}_{chunk_index}_source"], include=["documents", "metadatas"])
                docs.append(got["documents"][0])
                metas.append({**got["metadatas"][0], "chunk_role": "raw"})
                ids.append(f"{DOC}_{chunk_index}")
            question = "가나대학 계열별 등록금 얼마예요?"
            return main._build_table_block_prompt(None, question, None, docs, metas, ids, 8, main._analyze_query(question))

    # 컬렉션은 지우지 않는다(지운 컬렉션의 배열 메타데이터가 뒤 컬렉션의 $contains 조회에 섞인 적이 있다, test_table_blocks.py)
    return Index()


def _block_tables(context: str) -> list[list[str]]:
    """프롬프트의 「표:」 자리마다 표 줄."""
    out = []
    for part in context.split("\n표:\n")[1:]:
        lines = part.split("\n")
        end = next((i for i, line in enumerate(lines) if " | " not in line and not line.startswith("|")), len(lines))
        out.append(lines[:end])
    return out


# ---------------------------------------------------------------- 표 전체


def test_table_split_over_chunks_and_pages_is_whole(index):
    # 표 1이 세 청크(2~4쪽)에 나뉘고 주석은 끝 조각에만 있다. 청크 4는 앞 청크의 끝 행을 겹쳐 담았다.
    # 표가 시작하는 조각은 청크 3이다(색인에 넣은 순서는 뒤섞여 있다)
    index.raw(5, _piece("|예체능|음악과|420만원|", after="\n※ 입학금 별도\n- * 1학기 기준\n납부는 은행에서 합니다."), [1], 4, SECTION_B)
    index.raw(3, "## 1. 계열별 등록금\n단위는 만원이다.\n" + _piece("|공학|기계과|380만원|"), [1], 2)
    index.raw(4, _piece("|공학|기계과|380만원|", "|자연|화학과|350만원|"), [1], 3, SECTION_B)
    body = index.get(1)
    assert body == {
        "document_id": DOC,
        "table_number": 1,
        "table": {
            "title": "Ⅰ. 등록금 > 1. 계열별 등록금",
            "source": SOURCE,
            "academic_year": 2027,
            "posted_at": "2027-01-15",
            "page_start": 2,
            "page_end": 4,
            "shape": "raw",
            "header": HEADER,
            "lines": [*HEADER, "|공학|기계과|380만원|", "|자연|화학과|350만원|", "|예체능|음악과|420만원|"],
            "notes": ["※ 입학금 별도", "- * 1학기 기준"],
        },
        "reason": None,
    }
    for chunk_index in (3, 4, 5):
        prompt = index.block_prompt(chunk_index)
        assert _block_tables(prompt.context) == [body["table"]["lines"]]
        assert "표 아래 주석:\n" + "\n".join(body["table"]["notes"]) in prompt.context


def test_filled_table_blocks_are_joined_in_page_order(index):
    # PDF 표 원문 블록이 있으면 그 모양으로 쪽 순서로 잇는다. 제목은 섹션 경로가 있는 원문 청크에서 읽고,
    # 쪽은 표 원문 블록의 쪽이다(원문 청크의 쪽 범위는 어림이라 쓰지 않는다)
    index.odl(8, "계열 | 학과 | 등록금\n자연 | 화학과 | 350만원", [1], 3, 4)
    index.odl(9, "계열 | 학과 | 등록금\n공학 | 기계과 | 380만원", [1], 2)
    index.raw(3, _piece("|공학|기계과|380만원|"), [1], 1)
    index.raw(4, _piece("|자연|화학과|350만원|", after="\n※ 입학금 별도"), [1], 9, SECTION_B)
    body = index.get(1)
    table = body["table"]
    assert table["shape"] == "odl"
    assert table["header"] == ["계열 | 학과 | 등록금"]
    assert table["lines"] == ["계열 | 학과 | 등록금", "공학 | 기계과 | 380만원", "자연 | 화학과 | 350만원"]
    assert table["notes"] == ["※ 입학금 별도"]
    assert (table["title"], table["page_start"], table["page_end"]) == ("Ⅰ. 등록금 > 1. 계열별 등록금", 2, 4)
    assert _block_tables(index.block_prompt(3).context) == [table["lines"]]


def test_filled_table_block_without_raw_piece(index):
    index.odl(0, "계열 | 학과 | 등록금\n공학 | 기계과 | 380만원", [1], 2)
    table = index.get(1)["table"]
    assert table["lines"] == ["계열 | 학과 | 등록금", "공학 | 기계과 | 380만원"] and table["notes"] == []
    assert (table["title"], table["source"], table["academic_year"]) == ("", SOURCE, 2027)


TWO_TABLES = "\n".join([
    *HEADER, "|공학|기계과|380만원|", "※ 입학금 별도",
    "", "|은행|계좌|", "|---|---|", "|가나은행|000-00|", "※ 가상 계좌만 가능",
])


def test_chunk_with_two_tables(index):
    index.raw(3, TWO_TABLES, [1, 2], 2)
    first, second = index.get(1)["table"], index.get(2)["table"]
    assert first["lines"] == [*HEADER, "|공학|기계과|380만원|"] and first["notes"] == ["※ 입학금 별도"]
    assert second["lines"] == ["|은행|계좌|", "|---|---|", "|가나은행|000-00|"] and second["notes"] == ["※ 가상 계좌만 가능"]
    assert _block_tables(index.block_prompt(3).context) == [first["lines"], second["lines"]]


def test_two_table_chunk_uses_rows_of_the_other_table(index):
    # 청크 7에 표 2 조각, 표 2의 이어지는 조각, 표 3 조각이 있다. 표 2만 꺼내 조립하면 이어지는 조각이 남은 번호 3으로 붙는다.
    # 표 3의 행(청크 9)도 봐야 블록 조립과 같은 표가 된다
    index.raw(7, "\n".join(["|전형|인원|", "|---|---|", "|농어촌|12|", "다음 행은 정원외다.", "|전형|인원|", "|---|---|",
                            "|재직자|20|", "", "|학과|면접|", "|---|---|", "|기계과|있음|"]), [2, 3], 5)
    index.raw(9, "|학과|면접|\n|---|---|\n|기계과|있음|\n|화학과|없음|", [3], 6, SECTION_B)
    second, third = index.get(2)["table"], index.get(3)["table"]
    assert second["lines"] == ["|전형|인원|", "|---|---|", "|농어촌|12|", "|재직자|20|"]
    assert third["lines"] == ["|학과|면접|", "|---|---|", "|기계과|있음|", "|화학과|없음|"]
    assert (third["title"], third["page_start"], third["page_end"]) == ("Ⅰ. 등록금 > 1. 계열별 등록금", 5, 6)
    assert _block_tables(index.block_prompt(7).context) == [second["lines"], third["lines"]]


def test_title_and_pages_come_from_chunks_that_hold_the_rows(index):
    # 청크 3은 표 번호 1이 적혀 있지만 실제 행은 표 2뿐이다. 표 1의 제목과 쪽은 행이 든 청크 4의 것이다
    index.raw(3, "|은행|계좌|\n|---|---|\n|가나은행|000-00|", [1, 2], 1, SECTION_B)
    index.raw(4, _piece("|공학|기계과|380만원|"), [1], 2)
    index.raw(5, "|은행|계좌|\n|---|---|\n|가나은행|000-00|", [2], 3, SECTION_B)
    table = index.get(1)["table"]
    assert table["lines"] == [*HEADER, "|공학|기계과|380만원|"]
    assert (table["title"], table["page_start"], table["page_end"]) == ("Ⅰ. 등록금 > 1. 계열별 등록금", 2, 2)


def test_large_table_reduced_in_prompt_is_whole_in_lookup(index):
    rows = [f"|가계열|가학과{number}|{1000 + number}만원|" for number in range(1000)]
    for chunk in range(40):
        text = _piece(*rows[chunk * 25:(chunk + 1) * 25], after="\n※ 입학금 별도" if chunk == 39 else "")
        index.raw(chunk, text, [1], chunk + 1)
    prompt = index.block_prompt(12)
    assert prompt.info["partial_tables"] == [f"{DOC}:1"] and rows[0] not in prompt.context
    table = index.get(1)["table"]
    assert table["lines"] == [*HEADER, *rows] and table["notes"] == ["※ 입학금 별도"]
    assert (table["page_start"], table["page_end"]) == (1, 40)


def test_same_table_number_of_another_document_is_not_mixed(index):
    index.raw(0, _piece("|공학|기계과|380만원|"), [1], 1)
    index.raw(0, _piece("|공학|기계과|999만원|"), [1], 1, document_id=52)
    assert index.get(1)["table"]["lines"] == [*HEADER, "|공학|기계과|380만원|"]


def test_document_values_missing_from_index_are_null(index):
    # 쪽이 없는 형식(html 등)이고 학년도, 게시일, 섹션 경로가 없는 문서
    index.source_collection.add(ids=["53_0_source"], documents=[_piece("|공학|기계과|380만원|")], embeddings=[[0.0]],
                                metadatas=[{"document_id": "53", "source": "안내.html", "chunk_index": 0, "table_numbers": [1]}])
    table = index.get(1, document_id=53)["table"]
    assert (table["title"], table["source"]) == ("", "안내.html")
    assert [table[key] for key in ("academic_year", "posted_at", "page_start", "page_end")] == [None] * 4


def test_lookup_of_real_index_documents(index):
    # 손으로 만든 메타데이터가 아니라 색인 코드가 만든 조각으로도 제목, 학년도, 게시일이 나온다
    chunks = [
        Document(page_content="## 1. 계열별 등록금\n" + _piece("|공학|기계과|380만원|", "|공학|전기과|385만원|"), metadata=SECTION_A),
        Document(page_content=_piece("|자연|화학과|350만원|", "|자연|물리과|355만원|", after="\n※ 입학금 별도"), metadata=SECTION_A),
    ]
    loader = [Document(page_content="## 1. 계열별 등록금\n" + _piece(
        "|공학|기계과|380만원|", "|공학|전기과|385만원|", "|자연|화학과|350만원|", "|자연|물리과|355만원|",
        after="\n※ 입학금 별도"), metadata={})]
    _, source_docs, _, _, _ = main._build_index_documents(chunks, SOURCE, DOC, [], None, loader)
    main._apply_document_metadata(source_docs, main._document_metadata_from_form(posted_at="2027-01-15", academic_year=2027))
    for number, doc in enumerate(source_docs):
        index.source_collection.add(ids=[f"real_{number}"], documents=[doc.page_content], embeddings=[[0.0]],
                                    metadatas=[doc.metadata])
    table = index.get(1)["table"]
    assert table["lines"] == [*HEADER, "|공학|기계과|380만원|", "|공학|전기과|385만원|", "|자연|화학과|350만원|",
                              "|자연|물리과|355만원|"]
    assert table["notes"] == ["※ 입학금 별도"]
    assert (table["title"], table["source"]) == ("Ⅰ. 등록금 > 1. 계열별 등록금", SOURCE)
    assert (table["academic_year"], table["posted_at"]) == (2027, "2027-01-15")


# ---------------------------------------------------------------- 없음과 이유


def test_unknown_table_number(index):
    index.raw(0, _piece("|공학|기계과|380만원|"), [1], 1)
    assert index.get(9) == {"document_id": DOC, "table_number": 9, "table": None, "reason": "table_not_found"}


def test_document_without_tables_and_unknown_document(index):
    index.raw(0, "가나대학 등록금은 학기마다 납부합니다.", [], 1)
    assert index.get(1) == {"document_id": DOC, "table_number": 1, "table": None, "reason": "table_not_found"}
    assert index.get(1, document_id=99)["reason"] == "table_not_found"


def test_pieces_without_table_rows_are_not_found(index):
    # 표 번호는 있는데 글에 표 줄이 없다(색인이 어긋난 경우)
    index.raw(0, "가나대학 등록금 안내", [1], 1)
    assert index.get(1)["reason"] == "table_not_found"


def test_read_failure_is_reported_as_reason(index, monkeypatch):
    index.raw(0, _piece("|공학|기계과|380만원|"), [1], 1)

    class Broken:
        def get(self, **kwargs):
            raise RuntimeError("chroma down")

    monkeypatch.setattr(main, "source_block_collection", Broken())
    assert index.get(1) == {"document_id": DOC, "table_number": 1, "table": None, "reason": "load_failed"}


def test_read_failure_of_neighbor_table_is_reported(index, monkeypatch):
    # 함께 적힌 표의 조각을 못 읽으면 짝 짓기가 달라질 수 있어 만들다 만 표를 주지 않는다
    index.raw(3, TWO_TABLES, [1, 2], 2)
    load = main._load_table_sources
    monkeypatch.setattr(main, "_load_table_sources",
                        lambda document_id, numbers: load(document_id, numbers) if list(numbers) == [1] else {})
    assert index.get(1) == {"document_id": DOC, "table_number": 1, "table": None, "reason": "load_failed"}


def test_table_number_must_be_integer(index):
    assert TestClient(main.app).get(f"/documents/{DOC}/tables/first").status_code == 422


# ---------------------------------------------------------------- 문서의 표 목록


def test_list_has_every_table_in_number_order(index):
    # 표 2(원문 청크 하나)와 쪽을 넘는 표 1(표 원문 블록). 색인에 넣은 순서는 뒤섞여 있다. 주석과 행은 목록에 없다
    index.raw(9, "|은행|계좌|\n|---|---|\n|가나은행|000-00|\n|다라은행|111-11|\n※ 가상 계좌만 가능", [2], 5, SECTION_B)
    index.odl(8, "계열 | 학과 | 등록금\n계열 | 학과 | 1학기\n자연 | 화학과 | 350만원", [1], 3)
    index.odl(9, "계열 | 학과 | 등록금\n계열 | 학과 | 1학기\n공학 | 기계과 | 380만원", [1], 2)
    index.raw(3, _piece("|공학|기계과|380만원|"), [1], 1)
    assert index.list() == {"document_id": DOC, "reason": None, "tables": [
        {"table_number": 1, "title": "Ⅰ. 등록금 > 1. 계열별 등록금", "header": ["계열 | 학과 | 등록금", "계열 | 학과 | 1학기"],
         "page_start": 2, "row_count": 2},
        {"table_number": 2, "title": "Ⅰ. 등록금 > 2. 납부 방법", "header": ["|은행|계좌|", "|---|---|"],
         "page_start": 5, "row_count": 2},
    ]}


def test_list_agrees_with_lookup(index):
    # 표 둘이 든 청크, 여러 청크에 나뉜 표, 쪽이 없는 조각. 목록의 제목, 머리글, 시작 쪽, 행 수는 표 하나 조회와 같다
    index.raw(3, TWO_TABLES, [1, 2], 2)
    index.raw(4, _piece("|자연|화학과|350만원|"), [1], 3, SECTION_B)
    index.raw(7, "|학과|면접|\n|---|---|\n|기계과|있음|", [3])
    listed = index.list()["tables"]
    assert [table["table_number"] for table in listed] == [1, 2, 3]
    for table in listed:
        whole = index.get(table["table_number"])["table"]
        assert {key: table[key] for key in ("title", "header", "page_start")} == {
            key: whole[key] for key in ("title", "header", "page_start")}
        assert table["row_count"] == len(whole["lines"]) - len(whole["header"])
    assert listed[2]["page_start"] is None


def test_list_is_per_document_and_skips_numbers_without_rows(index):
    index.raw(0, _piece("|공학|기계과|380만원|"), [1], 1)
    index.raw(1, "가나대학 등록금 안내", [2], 1)
    index.raw(0, _piece("|공학|기계과|999만원|"), [5], 1, document_id=52)
    assert [table["table_number"] for table in index.list()["tables"]] == [1]
    assert [table["table_number"] for table in index.list(52)["tables"]] == [5]


def test_separator_lines_inside_a_table_are_not_rows(index):
    # 뒤 조각의 머리글이 달라 표 가운데에 구분 줄이 남은 표
    index.raw(3, _piece("|공학|기계과|380만원|"), [1], 1)
    index.raw(4, "|계열|학과|2학기|\n|---|---|---|\n|자연|화학과|350만원|", [1], 2)
    assert index.get(1)["table"]["lines"].count("|---|---|---|") == 2
    assert index.list()["tables"][0]["row_count"] == 3


def test_list_of_document_without_tables(index):
    index.raw(0, "가나대학 등록금은 학기마다 납부합니다.", [], 1)
    assert index.list() == {"document_id": DOC, "tables": [], "reason": None}
    assert index.list(99) == {"document_id": 99, "tables": [], "reason": None}


def test_list_read_failure_is_reported(index, monkeypatch):
    class Broken:
        def get(self, **kwargs):
            raise RuntimeError("chroma down")

    monkeypatch.setattr(main, "source_block_collection", Broken())
    assert index.list() == {"document_id": DOC, "tables": [], "reason": "load_failed"}

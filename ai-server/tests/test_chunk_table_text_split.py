"""색인 청크에서 표와 표 밖 글을 가르는 테스트(#331).

지은 학교(가나대학) 자료만 쓴다. 표 청크에 표 밖 글이 섞이면 모델이 인용한 근거가 표인지 글인지 서버가 가를 수 없다.
업로드와 같은 순서(정규화 → 나누기 → 중복 줄 정리 → 짧은 청크 합치기 → 겹침)로 청크를 만들고, 청크 글과 `block_type`을 고정한다.
"""

from __future__ import annotations

import hashlib

from langchain_core.documents import Document


def _chunks(text: str) -> list[tuple[str | None, list[str]]]:
    import main

    docs = main._normalize_loaded_documents([Document(page_content=text, metadata={})])
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))
    # 제목 분할기가 줄 끝에 붙이는 공백 두 칸은 비교에서 뺀다
    return [(doc.metadata.get("block_type"), [line.rstrip() for line in doc.page_content.split("\n")]) for doc in final]


FEE_TABLE = [
    "| 회차 | 납부기간 | 금액 |",
    "| --- | --- | --- |",
    "| 1차 | 2월 3일 ~ 2월 7일 | 등록금의 50% |",
    "| 2차 | 3월 10일 ~ 3월 14일 | 등록금의 25% |",
    "| 3차 | 4월 7일 ~ 4월 11일 | 등록금의 25% |",
]


def test_short_section_with_text_table_text_becomes_three_kinds_of_chunks():
    # 800자 이하 구간: 지금까지는 제목, 표, 주석, 뒤 글이 한 청크였다
    text = "\n".join([
        "# 가나대학 등록금 분할납부 안내", "",
        "등록금 분할납부를 신청한 학생은 아래 일정에 맞춰 납부합니다. 신용카드 납부는 할 수 없습니다.", "",
        "## 1. 분할납부 기간", "",
        *FEE_TABLE, "",
        "※ 회차를 놓치면 다음 회차에 함께 냅니다.", "",
        "납부 확인은 가나대학 포털에서 할 수 있습니다. 문의는 재무팀(02-000-0000)으로 합니다.", "",
        "## 2. 신청 방법", "",
        "가나대학 포털에서 신청서를 내고 학생지원팀 승인을 받습니다.",
    ])

    assert _chunks(text) == [
        ("text", ["# 가나대학 등록금 분할납부 안내",
                  "등록금 분할납부를 신청한 학생은 아래 일정에 맞춰 납부합니다. 신용카드 납부는 할 수 없습니다."]),
        ("table", ["## 1. 분할납부 기간", *FEE_TABLE, "※ 회차를 놓치면 다음 회차에 함께 냅니다."]),
        # 표 뒤 글: 앞 표 청크의 주석이나 표 줄이 겹침으로 들어오지 않는다
        ("text", ["납부 확인은 가나대학 포털에서 할 수 있습니다. 문의는 재무팀(02-000-0000)으로 합니다."]),
        ("text", ["## 2. 신청 방법", "가나대학 포털에서 신청서를 내고 학생지원팀 승인을 받습니다."]),
    ]


SCHOLARSHIP_TABLE = [
    "| 구분 | 기준 | 금액 |",
    "| --- | --- | --- |",
    "| 가 | 평점 4.3 이상 | 수업료 전액 |",
    "| 나 | 평점 4.0 이상 | 수업료 절반 |",
]


def test_short_text_before_table_is_not_merged_into_table_chunk():
    # 300자 미만 글을 뒤 표 청크에 합치던 예외가 없다. 표 청크는 가장 가까운 제목 줄을 함께 갖는다
    text = "\n".join([
        "## 성적장학금", "",
        "성적장학금은 직전 학기 성적으로 선발합니다. 신청은 따로 하지 않으며 학과에서 추천하고 선발 결과는 학기 초에 알립니다.", "",
        *SCHOLARSHIP_TABLE,
    ])

    assert _chunks(text) == [
        ("text", ["## 성적장학금",
                  "성적장학금은 직전 학기 성적으로 선발합니다. 신청은 따로 하지 않으며 학과에서 추천하고 선발 결과는 학기 초에 알립니다."]),
        ("table", ["## 성적장학금", *SCHOLARSHIP_TABLE]),
    ]


QUOTA_TABLE = [
    "| 학과 | 주간 | 야간 |",
    "| --- | --- | --- |",
    "| 가나학과♣ | 40 | 20 |",
    "| 다라학과 | 35 | - |",
]


def test_caption_line_before_table_and_notes_after_table_go_into_table_chunk():
    text = "\n".join([
        "## 2. 모집인원", "",
        "아래 표는 2027학년도 정원내 모집인원입니다. 학과별 인원은 입학처 공지에 따라 바뀔 수 있으니 꼭 확인하세요.", "",
        "<표 1> 학과별 모집인원 (단위: 명)", "",
        *QUOTA_TABLE, "",
        "※ 정원외 인원은 따로 뽑습니다.",
        "♣ 표시는 야간 과정이 있는 학과입니다.", "",
        "지원 자격은 3절을 보세요.",
    ])

    assert _chunks(text) == [
        # 표 앞 짧은 줄은 표 청크에 복사하고 글 청크에도 남긴다(#333)
        ("text", ["## 2. 모집인원",
                  "아래 표는 2027학년도 정원내 모집인원입니다. 학과별 인원은 입학처 공지에 따라 바뀔 수 있으니 꼭 확인하세요.",
                  "<표 1> 학과별 모집인원 (단위: 명)"]),
        ("table", ["## 2. 모집인원", "<표 1> 학과별 모집인원 (단위: 명)", *QUOTA_TABLE,
                   "※ 정원외 인원은 따로 뽑습니다.", "♣ 표시는 야간 과정이 있는 학과입니다."]),
        ("text", ["지원 자격은 3절을 보세요."]),
    ]


DORM_TABLE = ["| 항목 | 금액 |", "| --- | --- |", "| 기숙사비 | 900000 |", "| 식비 | 450000 |"]


def _line_of(length: int) -> str:
    # 공백을 지운 글자 수가 length인 줄
    words = "가나대학 기숙사 생활비 안내 "
    line = ""
    while len(line.replace(" ", "")) < length:
        line += words[len(line) % len(words)]
    return line.rstrip()


def test_text_line_up_to_fifty_chars_before_table_goes_with_table():
    line = _line_of(50)
    assert len(line.replace(" ", "")) == 50

    assert _chunks(line + "\n\n" + "\n".join(DORM_TABLE)) == [("table", [line, *DORM_TABLE])]


def test_text_over_fifty_chars_before_table_stays_in_text_chunk():
    # 제목 줄이 없는 글(PDF 쪽처럼): 표 청크 앞에 앞 글 끝이 겹침으로 붙지 않는다
    line = _line_of(51)
    assert len(line.replace(" ", "")) == 51

    assert _chunks(line + "\n\n" + "\n".join(DORM_TABLE)) == [("text", [line]), ("table", DORM_TABLE)]


def test_text_after_table_has_no_table_or_note_lines_from_overlap():
    text = "\n".join([
        *FEE_TABLE, "",
        "※ 회차를 놓치면 다음 회차에 함께 냅니다.", "",
        "납부 확인은 가나대학 포털에서 할 수 있습니다. 분할납부를 취소하려면 재무팀에 알리고 남은 금액을 한 번에 냅니다.",
    ])

    chunks = _chunks(text)

    assert [kind for kind, _ in chunks] == ["table", "text"]
    text_lines = chunks[1][1]
    assert not any(line.startswith("|") for line in text_lines)
    assert "※ 회차를 놓치면 다음 회차에 함께 냅니다." not in text_lines


def test_table_over_chunk_size_is_split_into_pieces_that_repeat_header_rows():
    # 기존 동작 유지: 행 묶음으로 나누고 조각마다 머리 줄을 되풀이한다. 제목 줄은 첫 조각에만
    head = ["| 학과 | 인원 | 지급액 |", "| --- | --- | --- |"]
    rows = [f"| 가나학과 {i}반 | {20 + i}명 | 수업료의 {10 + i}% |" for i in range(1, 41)]
    text = "## 6. 장학금 지급 기준\n\n" + "\n".join(head + rows) + "\n"

    chunks = _chunks(text)

    assert [kind for kind, _ in chunks] == ["table", "table"]
    assert chunks[0][1][:3] == ["## 6. 장학금 지급 기준", *head]
    assert chunks[1][1][:2] == head
    body = [[line for line in lines if line in rows] for _, lines in chunks]
    assert [len(piece) for piece in body] == [25, 15]
    assert body[0] + body[1] == rows


_PARA = ("가나대학 학생은 매 학기 수강 신청 기간에 포털에서 과목을 고릅니다. 신청한 과목은 정정 기간에 바꿀 수 있습니다. "
         "정정 기간이 지나면 철회만 할 수 있고, 철회한 과목은 성적표에 W로 남습니다. ")


def test_document_without_table_keeps_every_chunk_text():
    import main

    text = ("# 가나대학 학사 안내\n\n학사 일정과 수강 규칙을 안내합니다.\n\n## 1. 수강 신청\n\n" + _PARA * 9 +
            "\n\n## 2. 휴학\n\n휴학은 학기 시작 전에 신청합니다.\n\n## 3. 복학\n\n복학은 학기 시작 한 달 전까지 신청합니다.\n")
    docs = main._normalize_loaded_documents([Document(page_content=text, metadata={})])
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))

    # 나누기 전 코드로 만든 청크 글의 해시(글자 하나라도 바뀌면 달라진다)
    assert [hashlib.sha256(doc.page_content.encode()).hexdigest()[:16] for doc in final] == [
        "ea4852e911bbb783", "6c804d6c10c05a26", "0ce4a8ddd47edcb3",
        "a7e2a43113e7e8b3", "c7ec44fbf7c5c843", "e95cf5104ef716e4",
    ]
    assert {doc.metadata.get("block_type") for doc in final} == {"text"}


def test_block_type_reaches_source_blocks_and_retrieval_chunks():
    import main

    text = "## 성적장학금\n\n성적장학금은 학과에서 추천합니다. 결과는 학기 초에 알리고 따로 신청하지 않습니다. 추천 기준은 학과마다 같습니다.\n\n" + \
        "\n".join(SCHOLARSHIP_TABLE)
    docs = main._normalize_loaded_documents([Document(page_content=text, metadata={})])
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))
    index_docs, source_docs, retrieval_docs, _, _ = main._build_index_documents(
        final, "가나대학 장학 안내.md", 7, [], loader_docs=docs
    )

    raw = [d for d in index_docs if d.metadata["chunk_role"] == "raw"]
    for group in (raw, source_docs, retrieval_docs):
        assert [d.metadata.get("block_type") for d in group] == ["text", "table"]
    # 글 청크에는 표 번호가 없고 표 청크에만 있다
    assert [d.metadata.get("table_numbers") for d in source_docs] == [None, [1]]


# ---------------------------------------------------------------- 시험 실행 뒤 고친 규칙(#333)


def _index(text: str, filename: str = "가나대학 안내.md", document_id: int = 7):
    """업로드와 같은 순서로 청크를 만들고 원문 블록(source_blocks에 넣는 것)까지 만든다."""
    import main

    docs = main._normalize_loaded_documents([Document(page_content=text, metadata={})])
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))
    _, source_docs, _, _, _ = main._build_index_documents(final, filename, document_id, [], loader_docs=docs)
    return source_docs


def _lines(doc: Document) -> list[str]:
    return [line.rstrip() for line in doc.page_content.split("\n")]


def _note_block_lines(source_docs: list[Document], chunk_id: str, monkeypatch) -> list[str]:
    """서버의 표 블록 조립으로 근거 블록을 만들고 「표 아래 주석:」 아래 줄을 돌려준다(원문 블록은 메모리 Chroma에)."""
    import chromadb
    import main

    collection = chromadb.EphemeralClient().get_or_create_collection(f"source_blocks_split_{id(source_docs)}")
    for doc in source_docs:
        meta = {key: value for key, value in doc.metadata.items() if value is not None and value != []}
        collection.add(ids=[f"{meta['source_parent_chunk_id']}_source"], documents=[doc.page_content],
                       embeddings=[[0.0]], metadatas=[meta])
    monkeypatch.setattr(main, "source_block_collection", collection)
    monkeypatch.setattr(main, "TABLE_BLOCK_ENABLED", True)
    monkeypatch.setattr(main, "TABLE_BLOCK_FILL_ENABLED", False)
    monkeypatch.setattr(main, "PROMPT_DATE_LINES_ENABLED", False)
    hit = next(doc for doc in source_docs if doc.metadata["source_parent_chunk_id"] == chunk_id)
    meta = {**hit.metadata, "chunk_role": "raw"}
    question = "가나대학 등록금 분할납부 일정 알려줘"
    result = main._build_table_block_prompt(None, question, None, [hit.page_content], [meta], [chunk_id], 8,
                                            main._analyze_query(question))
    assert "표 아래 주석:" in result.context
    tail = result.context.split("표 아래 주석:\n", 1)[1]
    return [line.rstrip() for line in tail.split("\n") if line.strip()]


def test_short_line_before_table_is_copied_and_text_chunk_is_not_cut():
    # 표 앞 글 끝의 짧은 줄(50자 이하)은 표 청크에 복사하고 글 청크에도 남긴다. 글 청크 끝이 잘리지 않는다
    long_line = "기숙사 신청은 가나대학 포털에서 합니다. 신청 기간이 지나면 받지 않으며 선발 결과는 문자로 알립니다."
    short_line = "방문 접수는 평일 9시부터 17시까지입니다."
    text = "\n".join(["## 3. 기숙사 신청", "", long_line, short_line, "", *DORM_TABLE])

    assert _chunks(text) == [
        ("text", ["## 3. 기숙사 신청", long_line, short_line]),
        ("table", ["## 3. 기숙사 신청", short_line, *DORM_TABLE]),
    ]


def test_note_after_text_line_is_copied_into_table_chunk_and_assembled(monkeypatch):
    # 표 뒤 주석 범위는 조립과 같다: 다음 표나 제목 줄 전까지의 주석 표시 줄 전부.
    # 표에 붙은 주석은 표 청크로 옮기고, 글 줄 뒤에 떨어진 주석은 표 청크에 복사하고 글 청크에도 남긴다
    after_text = "납부 확인은 가나대학 포털에서 할 수 있습니다. 분할납부를 취소하려면 재무팀에 알리고 남은 금액을 한 번에 냅니다."
    text = "\n".join([
        "## 1. 분할납부 기간", "",
        *FEE_TABLE, "",
        "※ 회차를 놓치면 다음 회차에 함께 냅니다.", "",
        after_text,
        "※ 환불은 학기 시작 전까지만 됩니다.", "",
        "## 2. 신청 방법", "",
        "가나대학 포털에서 신청서를 내고 학생지원팀 승인을 받습니다.",
        "※ 신청서는 학기마다 한 번만 냅니다.",
    ])

    assert _chunks(text) == [
        ("table", ["## 1. 분할납부 기간", *FEE_TABLE,
                   "※ 회차를 놓치면 다음 회차에 함께 냅니다.", "※ 환불은 학기 시작 전까지만 됩니다."]),
        ("text", [after_text, "※ 환불은 학기 시작 전까지만 됩니다."]),
        ("text", ["## 2. 신청 방법", "가나대학 포털에서 신청서를 내고 학생지원팀 승인을 받습니다.",
                  "※ 신청서는 학기마다 한 번만 냅니다."]),
    ]

    source_docs = _index(text)
    table_id = next(doc.metadata["source_parent_chunk_id"] for doc in source_docs if doc.metadata.get("table_numbers"))
    notes = _note_block_lines(source_docs, table_id, monkeypatch)
    assert notes[:2] == ["※ 회차를 놓치면 다음 회차에 함께 냅니다.", "※ 환불은 학기 시작 전까지만 됩니다."]
    assert "※ 신청서는 학기마다 한 번만 냅니다." not in notes


def test_note_after_text_on_next_page_is_copied_into_table_chunk():
    # 쪽을 넘어 표 뒤 글 청크에 오는 주석: 글 줄 뒤에 떨어진 주석도 표 청크에 붙는다(제목 줄 전까지)
    import main

    after_text = "납부 확인은 가나대학 포털에서 할 수 있습니다. 분할납부를 취소하려면 재무팀에 알리고 남은 금액을 한 번에 냅니다."
    pages = [
        Document(page_content="## 1. 분할납부 기간\n\n" + "\n".join(FEE_TABLE), metadata={"page": 1}),
        Document(page_content="\n".join([after_text, "※ 환불은 학기 시작 전까지만 됩니다.", "",
                                         "## 2. 신청 방법", "", "※ 신청서는 학기마다 한 번만 냅니다."]),
                 metadata={"page": 2}),
    ]
    docs = main._normalize_loaded_documents(pages)
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))

    table = next(doc for doc in final if doc.metadata.get("block_type") == "table")
    assert _lines(table)[-1] == "※ 환불은 학기 시작 전까지만 됩니다."
    assert "※ 신청서는 학기마다 한 번만 냅니다." not in _lines(table)


SUPPORT_TABLE = [
    "| 구분 | 지원 금액 |",
    "| --- | --- |",
    "| 교재비 | 100000 |",
    "| 교통비 | 50000 |",
]


def test_two_short_tables_in_a_row_stay_two_chunks_with_one_number_each():
    # 짧은 청크 합치기는 글 청크끼리만 한다. 짧은 표 청크 둘은 합치지 않는다
    text = "\n".join([
        "## 4. 학생 지원", "",
        "<표 1> 기숙사 비용", "", *DORM_TABLE, "",
        "<표 2> 생활 지원", "", *SUPPORT_TABLE,
    ])

    source_docs = _index(text)

    assert [(doc.metadata.get("block_type"), doc.metadata.get("table_numbers")) for doc in source_docs] == [
        ("table", [1]), ("table", [2]),
    ]
    assert [_lines(doc) for doc in source_docs] == [
        ["## 4. 학생 지원", "<표 1> 기숙사 비용", *DORM_TABLE],
        ["## 4. 학생 지원", "<표 2> 생활 지원", *SUPPORT_TABLE],
    ]


def test_table_chunk_after_table_chunk_gets_no_general_overlap():
    # 일반 겹침(80자)은 글 청크끼리만 붙인다. 앞 표 청크 끝의 주석이 다음 표 청크 앞에 붙지 않는다
    text = "\n".join([
        *DORM_TABLE, "",
        "※ 기숙사비는 한 학기 금액이며 식비는 따로 냅니다.", "",
        "<표 2> 생활 지원", "", *SUPPORT_TABLE,
    ])

    assert _chunks(text) == [
        ("table", [*DORM_TABLE, "※ 기숙사비는 한 학기 금액이며 식비는 따로 냅니다."]),
        ("table", ["<표 2> 생활 지원", *SUPPORT_TABLE]),
    ]


def test_text_chunks_still_get_general_overlap():
    # 글 청크끼리의 일반 겹침은 그대로다
    import main

    para = "가나대학 도서관은 평일 9시부터 22시까지 엽니다. 시험 기간에는 24시간 엽니다. 열람실 좌석은 앱으로 예약합니다. "
    text = "# 가나대학 도서관 이용 안내\n\n" + para * 12
    docs = main._normalize_loaded_documents([Document(page_content=text, metadata={})])
    final = main._apply_overlap(main._merge_short_chunks(main._dedupe_chunk_documents(main._split_loaded_documents(docs))))

    assert len(final) >= 2
    assert {doc.metadata.get("block_type") for doc in final} == {"text"}
    tail = final[0].page_content.rstrip()[-20:]
    assert tail in final[1].page_content[: main.CHUNK_OVERLAP + 40]


# ---------------------------------------------------------------- 주석 범위의 경계(#335)


def test_notes_between_empty_heading_lines_go_into_table_chunk_and_are_assembled(monkeypatch):
    # 글자 없는 제목 줄(######)은 주석 범위의 경계가 아니다. 표 청크에는 그 줄을 넣지 않는다.
    # 글자 있는 제목 줄 아래의 주석 표시 줄은 이 표의 주석이 아니다
    text = "\n".join([
        "## 3. 전형료 감면", "",
        *FEE_TABLE, "",
        "######", "",
        "※ 면접고사료를 뺀 나머지 전형료를 감면합니다.",
        "※ 관련 서류는 서류 제출 기한 안에 냅니다.", "",
        "######", "",
        "### 4. 대리인 신청", "",
        "※ 대리인은 가족만 가능합니다.",
    ])

    chunks = _chunks(text)

    # 제목 분할기가 ###### 에서 구간을 나누므로 주석은 뒤 글 청크에서 붙는다(붙일 때 빈 줄 하나가 들어간다)
    table = [line for line in next(lines for kind, lines in chunks if kind == "table") if line]
    assert table == ["## 3. 전형료 감면", *FEE_TABLE,
                     "※ 면접고사료를 뺀 나머지 전형료를 감면합니다.", "※ 관련 서류는 서류 제출 기한 안에 냅니다."]
    assert "######" not in table

    source_docs = _index(text)
    table_id = next(doc.metadata["source_parent_chunk_id"] for doc in source_docs if doc.metadata.get("table_numbers"))
    notes = _note_block_lines(source_docs, table_id, monkeypatch)
    assert notes[:2] == ["※ 면접고사료를 뺀 나머지 전형료를 감면합니다.", "※ 관련 서류는 서류 제출 기한 안에 냅니다."]
    assert "※ 대리인은 가족만 가능합니다." not in notes


def test_note_after_one_cell_box_goes_into_table_chunk():
    # 표 줄 모양이지만 표가 아닌 줄(한 칸 상자)은 주석 범위를 닫지 않는다. 범위는 표와 글자 있는 제목 줄에서만 닫는다
    text = "\n".join([
        "## 5. 게시 허가", "",
        *DORM_TABLE, "",
        "게시문 내용",
        "| |",
        "|---|",
        "※ 게시문은 지정된 게시판에만 붙입니다.", "",
        "## 6. 집회 신고", "",
        "※ 집회는 지도교수가 참석해야 합니다.",
    ])

    chunks = _chunks(text)

    table = next(lines for kind, lines in chunks if kind == "table")
    assert table[-1] == "※ 게시문은 지정된 게시판에만 붙입니다."
    assert "| |" not in table and "※ 집회는 지도교수가 참석해야 합니다." not in table
    # 글 청크에도 그대로 남는다
    assert ("text", ["게시문 내용", "| |", "|---|", "※ 게시문은 지정된 게시판에만 붙입니다."]) in chunks

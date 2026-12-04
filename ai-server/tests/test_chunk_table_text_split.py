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
        ("text", ["## 2. 모집인원",
                  "아래 표는 2027학년도 정원내 모집인원입니다. 학과별 인원은 입학처 공지에 따라 바뀔 수 있으니 꼭 확인하세요."]),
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

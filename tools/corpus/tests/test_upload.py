"""`upload`·`origins` 명령: 행 고르기, 파일 이름, 출처·게시 정보 칸, 이어 올리기, 409·실패·연속 실패 멈춤,
이미 올린 문서 게시 정보 채우기. 네트워크 없이 가짜 백엔드로."""

import pytest

from corpus import upload


def row(doc_id, **extra):
    base = {"doc_id": doc_id, "site": "www", "kind": "attach", "url": f"https://www.example.ac.kr/{doc_id}",
            "title": "수강신청 안내.hwp", "collected_at": "2026-10-02", "format": "hwp", "topic": "학사",
            "file_path": f"raw/{doc_id}.hwp", "sha256": f"sha-{doc_id}", "index_status": "색인", "split": "학습",
            "posted_at": "2026-08-01", "academic_year": 2026}
    base.update(extra)
    return base


def add_rows(ledger, tmp_path, *rows):
    for item in rows:
        ledger.upsert(item)
        path = tmp_path / item["file_path"]
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"\xd0\xcf\x11\xe0 synthetic")


class FakeResponse:
    def __init__(self, status_code, payload):
        self.status_code = status_code
        self.payload = payload

    def json(self):
        return self.payload


class FakeBackend:
    """백엔드 API 흉내. documents 응답은 파일 이름마다 정해 둘 수 있다."""

    def __init__(self, upload_results=None, progress_steps=None):
        self.headers = {}
        self.categories = {"학사": 1}
        self.uploads = []
        self.upload_results = upload_results or {}
        self.progress_steps = progress_steps or {}
        self.next_id = 100
        self.origin_calls = []
        self.origin_error = None
        self.group_calls = []
        self.live_ledger_ids = None  # None이면 보낸 대장 ID가 모두 살아 있는 문서

    def post(self, url, json=None, files=None, data=None, timeout=None):
        if url.endswith("/api/auth/login"):
            if json["password"] != "pw":
                return FakeResponse(401, {"success": False, "message": "아이디 또는 비밀번호가 올바르지 않습니다."})
            return FakeResponse(200, {"success": True, "data": {"accessToken": "token"}})
        if url.endswith("/api/categories"):
            new_id = max(self.categories.values()) + 1
            self.categories[json["name"]] = new_id
            # 실제 백엔드(CategoryController)처럼 새로 만들면 201
            return FakeResponse(201, {"success": True, "data": {"id": new_id, "name": json["name"]}})
        if url.endswith("/api/documents"):
            filename = files["file"][0]
            self.uploads.append({"filename": filename, "fields": dict(data), "auth": self.headers.get("Authorization")})
            result = self.upload_results.get(filename)
            if result is not None:
                return result
            self.next_id += 1
            return FakeResponse(200, {"success": True, "data": {"documentId": self.next_id, "processingStatus": "PROCESSING"}})
        raise AssertionError(url)

    def put(self, url, json=None, timeout=None):
        if url.endswith("/api/admin/documents/origins"):
            if self.origin_error is not None:
                return self.origin_error
            self.origin_calls.append(json)
            ids = [item["ledgerId"] for item in json]
            found = [i for i in ids if self.live_ledger_ids is None or i in self.live_ledger_ids]
            return FakeResponse(200, {"success": True, "data": {"updated": len(found),
                                                                "missingLedgerIds": [i for i in ids if i not in found]}})
        if url.endswith("/api/admin/documents/groups"):
            self.group_calls.append(json)
            return FakeResponse(200, {"success": True, "data": {"updated": len(json), "missingLedgerIds": []}})
        raise AssertionError(url)

    def get(self, url, timeout=None):
        if url.endswith("/api/categories"):
            return FakeResponse(200, {"success": True, "data": [{"id": i, "name": n} for n, i in self.categories.items()]})
        if "/progress" in url:
            document_id = int(url.split("/")[-2])
            steps = self.progress_steps.setdefault(document_id, ["processing", "completed"])
            status = steps.pop(0) if len(steps) > 1 else steps[0]
            message = "암호가 걸린 HWP는 읽을 수 없습니다." if status == "failed" else "처리 중"
            return FakeResponse(200, {"success": True, "data": {"status": status, "message": message}})
        raise AssertionError(url)


def make_uploader(ledger, tmp_path, backend, target="service"):
    client = upload.BackendClient("http://desktop.example/", backend)
    client.login("admin", "pw")
    logs = []
    return upload.Uploader(ledger.con, tmp_path, client, target, log=logs.append, sleep=lambda _: None), logs


def test_filename_follows_content_format_and_is_safe():
    assert upload.upload_filename("공고.hwp", "hwpx") == "공고.hwpx"
    assert upload.upload_filename("학과소개(항공)", "html") == "학과소개(항공).html"
    assert upload.upload_filename("a/b\\c.PDF", "pdf") == "a b c.pdf"
    assert len(upload.upload_filename("가" * 300, "pdf")) == 204


def test_source_fields_skip_non_http_urls():
    fields = upload.source_fields(row("www/bbs/1/a1", url="local:2026 모집요강.pdf", academic_year=None, posted_at=None))
    assert fields == {"ledgerId": "www/bbs/1/a1"}
    assert upload.source_fields(row("www/bbs/1/a2"))["academicYear"] == "2026"


def test_select_rows_by_target(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             row("a/1"),
             row("a/2", index_status="보관"),
             row("a/3", format="image", file_path="raw/a/3.png"),
             row("a/4", index_status="보관", split="평가"))
    assert [r["doc_id"] for r in upload.select_rows(ledger.con, "service")] == ["a/1"]
    assert [r["doc_id"] for r in upload.select_rows(ledger.con, "dataset")] == ["a/1", "a/2"]
    assert upload.select_rows(ledger.con, "service", ["html"]) == []


def test_dataset_keeps_one_version_per_group(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             # 유효한 판이 있는 묶음은 그 판만
             row("fee/2024", index_status="보관", group_id="공지:등록금납부안내", posted_at="2024-02-01"),
             row("fee/2026", group_id="공지:등록금납부안내", posted_at="2026-02-01"),
             # 게시일이 없는 유효한 안내 페이지도 게시일이 있는 보관 판보다 앞선다
             row("page/2019", index_status="보관", group_id="페이지:학과소개", posted_at="2019-03-01"),
             row("page/now", group_id="페이지:학과소개", posted_at=None),
             # 유효한 판이 없는 묶음은 게시일이 가장 늦은 보관 판(같은 날 글과 첨부는 함께)
             row("fest/2023", index_status="보관", group_id="공지:축제안내", posted_at="2023-05-01"),
             row("fest/2025", index_status="보관", group_id="공지:축제안내", posted_at="2025-05-01"),
             row("fest/2025-a1", index_status="보관", group_id="공지:축제안내", posted_at="2025-05-01"),
             # 게시일이 없는 판은 게시일이 있는 판에 진다
             row("old/1", index_status="보관", group_id="공지:옛안내", posted_at=None),
             row("old/2", index_status="보관", group_id="공지:옛안내", posted_at="2020-01-01"),
             # 내용 중복으로 제외된 행과 평가 몫은 넣지 않는다
             row("dup/1", index_status="제외", group_id="공지:중복"),
             row("eval/1", split="평가", group_id="공지:평가"))

    assert [r["doc_id"] for r in upload.select_rows(ledger.con, "dataset")] == [
        "fee/2026", "fest/2025", "fest/2025-a1", "old/2", "page/now"]
    # 서비스 대상은 묶음과 상관없이 유효한 판 전부
    assert [r["doc_id"] for r in upload.select_rows(ledger.con, "service")] == ["eval/1", "fee/2026", "page/now"]


def test_upload_waits_records_and_resumes(ledger, tmp_path):
    add_rows(ledger, tmp_path, row("a/1", topic="입시"), row("a/2", title="일정표.hwp"))
    backend = FakeBackend()
    uploader, logs = make_uploader(ledger, tmp_path, backend)

    counts = uploader.run(upload.select_rows(ledger.con, "service"))

    assert counts == {"ready": 2, "exists": 0, "failed": 0, "skipped_done": 0}
    first = backend.uploads[0]
    assert first["auth"] == "Bearer token"
    assert first["fields"] == {"ledgerId": "a/1", "sourceUrl": "https://www.example.ac.kr/a/1",
                               "sourcePostedAt": "2026-08-01", "academicYear": "2026", "categoryId": "2",
                               "originSite": "www", "originSiteName": "학교", "originTitle": "수강신청 안내.hwp"}
    assert backend.categories["입시"] == 2  # 없던 주제는 카테고리로 만들었다
    assert ledger.get("a/1")["uploaded_document_id"] == 101  # 서비스 대상은 대장 칸도 채운다

    again = make_uploader(ledger, tmp_path, backend)[0].run(upload.select_rows(ledger.con, "service"))
    assert again["skipped_done"] == 2 and len(backend.uploads) == 2


def test_duplicate_and_failures_are_recorded(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             row("a/1", title="같은 파일.hwp"),
             row("a/2", title="형식 오류.hwp"),
             row("a/3", title="암호.hwp"))
    backend = FakeBackend(
        upload_results={
            "같은 파일.hwp": upload_conflict(77),
            "형식 오류.hwp": FakeResponse(400, {"success": False, "message": "지원하지 않는 파일 형식입니다."}),
        },
        progress_steps={101: ["processing", "failed"]},
    )
    uploader, _ = make_uploader(ledger, tmp_path, backend)

    counts = uploader.run(upload.select_rows(ledger.con, "service"))

    assert counts["exists"] == 1 and counts["failed"] == 2
    statuses = dict(ledger.con.execute("SELECT doc_id, status FROM uploads").fetchall())
    reasons = dict(ledger.con.execute("SELECT doc_id, reason FROM uploads").fetchall())
    assert statuses == {"a/1": "exists", "a/2": "failed", "a/3": "failed"}
    assert ledger.get("a/1")["uploaded_document_id"] == 77
    assert "지원하지 않는" in reasons["a/2"] and "암호" in reasons["a/3"]

    # 실패한 행은 기본으로 건너뛰고, --retry-failed면 다시 올린다
    retry = make_uploader(ledger, tmp_path, FakeBackend())[0]
    assert retry.run(upload.select_rows(ledger.con, "service"))["skipped_done"] == 3
    assert retry.run(upload.select_rows(ledger.con, "service"), retry_failed=True)["ready"] == 2


def upload_conflict(existing_id):
    return FakeResponse(409, {"success": False, "message": "이미 올린 문서입니다: x",
                              "data": {"documentId": existing_id, "originalName": "x"}})


def test_same_file_rows_upload_once_for_dataset(ledger, tmp_path):
    add_rows(ledger, tmp_path, row("a/1", sha256="same"), row("a/2", sha256="same", file_path="raw/a/2.hwp"))
    backend = FakeBackend()
    uploader, _ = make_uploader(ledger, tmp_path, backend, target="dataset")

    counts = uploader.run(upload.select_rows(ledger.con, "dataset"))

    assert len(backend.uploads) == 1 and counts == {"ready": 1, "exists": 1, "failed": 0, "skipped_done": 0}
    ids = dict(ledger.con.execute("SELECT doc_id, document_id FROM uploads WHERE target='dataset'").fetchall())
    assert ids == {"a/1": 101, "a/2": 101}
    assert ledger.get("a/1")["uploaded_document_id"] is None  # 데이터셋 대상은 대장의 서비스 칸을 건드리지 않는다


def test_stops_after_five_consecutive_failures(ledger, tmp_path):
    rows = [row(f"a/{i}", title=f"문서{i}.hwp") for i in range(7)]
    add_rows(ledger, tmp_path, *rows)
    failing = {f"문서{i}.hwp": FakeResponse(500, {"success": False, "message": "AI 서버 문서 처리 중 오류가 발생했습니다."})
               for i in range(7)}
    uploader, _ = make_uploader(ledger, tmp_path, FakeBackend(upload_results=failing))

    with pytest.raises(upload.UploadStop, match="연속 5번"):
        uploader.run(upload.select_rows(ledger.con, "service"))
    assert ledger.con.execute("SELECT count(*) FROM uploads").fetchone()[0] == 5


def test_wrong_password_and_expired_token_stop(ledger, tmp_path):
    with pytest.raises(upload.UploadStop, match="로그인 실패"):
        upload.BackendClient("http://desktop.example", FakeBackend()).login("admin", "틀림")

    add_rows(ledger, tmp_path, row("a/1"))
    expired = FakeBackend(upload_results={"수강신청 안내.hwp": FakeResponse(401, {"success": False})})
    uploader, _ = make_uploader(ledger, tmp_path, expired)
    with pytest.raises(upload.UploadStop, match="권한"):
        uploader.run(upload.select_rows(ledger.con, "service"))


def test_site_names_use_main_names_and_page_title_suffix(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             row("www/1", kind="page", title="총장인사말"),
             row("cs/1", site="cs", kind="page", title="학과소개(가나소프트웨어학과)"),
             row("cs/2", site="cs", kind="page", title="교과과정(가나소프트웨어학과)"),
             row("cs/3", site="cs", kind="page", title="오시는 길"),
             row("art/1", site="art", kind="page", title="공지사항"))
    # 이름을 찾지 못한 사이트(art)는 빠진다
    assert upload.site_names(ledger.con) == {"www": "학교", "ipsi": "입학", "cs": "가나소프트웨어학과"}


def test_origin_links_attachment_to_its_post(ledger, tmp_path):
    post = row("www/bbs/11/1", kind="post", board="학사(11)", title="2학기 수강신청 안내",
               url="https://www.ganada.ac.kr/bbs/11/1")
    attachment = row("www/bbs/11/1/a1", parent_id="www/bbs/11/1", board="학사(11)", title="수강신청서.hwp")
    orphan = row("www/bbs/11/2/a1", parent_id="www/bbs/11/2", board="학사(11)", title="신청서.hwp")
    add_rows(ledger, tmp_path, post, attachment, orphan)
    origins = upload.Origins(ledger.con)

    assert origins.of(attachment) == {"site": "www", "siteName": "학교", "board": "학사(11)", "title": "수강신청서.hwp",
                                      "parentTitle": "2학기 수강신청 안내",
                                      "parentUrl": "https://www.ganada.ac.kr/bbs/11/1"}
    # 게시글이 대장에 없으면 게시글 칸을 비운다(화면이 첨부 파일 자체로 연결한다)
    assert "parentTitle" not in origins.of(orphan)
    assert "parentTitle" not in origins.of(post)
    assert upload.origin_fields({"site": "www", "parentUrl": "https://x.example"}) == {
        "originSite": "www", "originParentUrl": "https://x.example"}


def test_upload_sends_origin_fields(ledger, tmp_path):
    add_rows(ledger, tmp_path, row("a/1", board="학사(11)"))
    backend = FakeBackend()
    uploader, _ = make_uploader(ledger, tmp_path, backend)

    uploader.run(upload.select_rows(ledger.con, "service"))

    fields = backend.uploads[0]["fields"]
    assert (fields["originSite"], fields["originSiteName"], fields["originBoard"], fields["originTitle"]) == (
        "www", "학교", "학사(11)", "수강신청 안내.hwp")


def test_fill_origins_sends_uploaded_documents_in_batches(ledger, tmp_path):
    add_rows(ledger, tmp_path, row("a/1"), row("a/2"), row("a/3"))
    backend = FakeBackend()
    uploader, _ = make_uploader(ledger, tmp_path, backend)
    uploader.record(row("a/1"), upload.Result("ready", 101))
    uploader.record(row("a/2"), upload.Result("exists", 102))
    uploader.record(row("a/3"), upload.Result("failed", reason="처리 실패"))
    backend.live_ledger_ids = {"a/1"}  # a/2는 백엔드에서 지운 문서

    updates = upload.origin_updates(ledger.con, "service")
    result = upload.fill_origins(uploader.client, updates, batch=1)

    # 실패한 행은 보내지 않는다
    assert [item["ledgerId"] for item in updates] == ["a/1", "a/2"]
    assert result == {"sent": 2, "updated": 1, "missing": ["a/2"]}
    assert len(backend.origin_calls) == 2
    assert backend.origin_calls[0][0]["siteName"] == "학교"


def test_fill_origins_stops_when_a_batch_is_rejected(ledger, tmp_path):
    backend = FakeBackend()
    backend.origin_error = FakeResponse(400, {"success": False, "message": "게시글 주소는 http 또는 https로 시작해야 합니다."})
    uploader, _ = make_uploader(ledger, tmp_path, backend)

    with pytest.raises(upload.UploadStop, match="게시글 주소"):
        upload.fill_origins(uploader.client, [{"ledgerId": "a/1"}])


def test_group_key_drops_only_year_parts():
    assert upload.group_key({"group_id": "모집요강:신입생:2027"}) == "모집요강:신입생"
    assert upload.group_key({"group_id": "모집요강:신입생:2027:확인서"}) == "모집요강:신입생:확인서"
    assert upload.group_key({"group_id": "입시결과:지원/성적현황"}) == "입시결과:지원/성적현황"
    # 연도처럼 보여도 마디 전체가 아니면 남긴다
    assert upload.group_key({"group_id": "공지:2027안내:20271"}) == "공지:2027안내:20271"
    assert upload.group_key({"group_id": None}) is None and upload.group_key({}) is None


def test_upload_sends_group_key_and_only_editions_are_search_excluded(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             row("guide/2027", group_id="모집요강:신입생:2027", academic_year=2027),
             row("guide/2026", group_id="모집요강:신입생:2026", academic_year=2026, index_status="보관"))
    fields = {}
    for target in ("service", "editions"):
        backend = FakeBackend()
        uploader, _ = make_uploader(ledger, tmp_path, backend, target)
        uploader.run(upload.select_rows(ledger.con, target))
        fields[target] = [call["fields"] for call in backend.uploads]
    assert [(f["ledgerId"], f["groupKey"], f.get("searchExcluded")) for f in fields["service"]] == [
        ("guide/2027", "모집요강:신입생", None)]
    assert [(f["ledgerId"], f["groupKey"], f.get("searchExcluded")) for f in fields["editions"]] == [
        ("guide/2026", "모집요강:신입생", "true")]
    # 지난해 판은 서비스 문서 번호 칸을 바꾸지 않는다
    assert ledger.get("guide/2026")["uploaded_document_id"] is None


def test_editions_are_past_versions_of_service_documents(ledger, tmp_path):
    add_rows(ledger, tmp_path,
             row("fee/2027", group_id="공지:등록금", academic_year=2027),
             row("fee/2026", group_id="공지:등록금", academic_year=2026, index_status="보관"),
             row("fee/2027-old", group_id="공지:등록금", academic_year=2027, index_status="보관"),  # 같은 해
             row("fee/unknown", group_id="공지:등록금", academic_year=None, index_status="보관"),  # 학년도 모름
             row("fee/held", group_id="공지:등록금", academic_year=2025, index_status="보관", pii_status="보류"),
             row("fee/dup", group_id="공지:등록금", academic_year=2024, index_status="제외"),
             row("fest/2025", group_id="공지:축제", academic_year=2025, index_status="보관"))  # 서비스에 같은 묶음 없음
    assert [r["doc_id"] for r in upload.select_rows(ledger.con, "editions")] == ["fee/2026"]


def test_fill_groups_sends_uploaded_documents_in_batches(ledger, tmp_path):
    add_rows(ledger, tmp_path, row("a/1", group_id="모집요강:신입생:2027"), row("a/2"), row("a/3", group_id="공지:a"))
    backend = FakeBackend()
    uploader, _ = make_uploader(ledger, tmp_path, backend)
    uploader.record(row("a/1"), upload.Result("ready", 101))
    uploader.record(row("a/2"), upload.Result("exists", 102))
    uploader.record(row("a/3"), upload.Result("failed", reason="처리 실패"))

    updates = upload.group_updates(ledger.con, "service")
    result = upload.fill_groups(uploader.client, updates, batch=1)

    assert updates == [{"ledgerId": "a/1", "groupKey": "모집요강:신입생"}, {"ledgerId": "a/2", "groupKey": None}]
    assert result == {"sent": 2, "updated": 2, "missing": []}
    assert backend.group_calls == [[updates[0]], [updates[1]]]

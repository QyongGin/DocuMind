"""`notes` 명령: 주석 대장 파일 읽기, 200문서씩 나눠 넣기, 줄 수 대조. 네트워크 없이 가짜 백엔드로.

대장은 지어낸 가나대학 문서의 것만 쓴다."""

import json

import pytest

from corpus import cli, notes, upload


def ledger_of(document_id: int, after: list[str], before: list[str] | None = None) -> dict:
    return {"reviewed": {"after": True, "before": True},
            "tables": {"1": {"after": after, "before": before or []}, "2": {"after": [], "before": None}}}


SAMPLE = {
    "512": ledger_of(512, ["※ 가나대학 장학금은 중복하여 받을 수 없음", "※ 성적은 직전 학기 기준임"], ["(단위: 원)"]),
    "513": {"reviewed": {"after": True}, "tables": {"3": {"after": ["※ 일정은 바뀔 수 있음"]}}},
    "514": {"reviewed": {"after": False, "before": False}, "tables": {}},
}


class FakeResponse:
    def __init__(self, status_code, payload):
        self.status_code = status_code
        self.payload = payload

    def json(self):
        return self.payload


class FakeNotesBackend:
    """대장 넣기 API 흉내: 받은 묶음을 적고, 줄 수를 백엔드처럼 센다(missing은 살아 있는 문서가 없는 번호)."""

    def __init__(self, missing=(), line_shortfall=0, status=200):
        self.headers = {}
        self.calls = []
        self.missing = {str(item) for item in missing}
        self.line_shortfall = line_shortfall
        self.status = status

    def post(self, url, json=None, timeout=None):
        assert url.endswith("/api/auth/login")
        if json["password"] != "pw":
            return FakeResponse(401, {"success": False, "message": "아이디 또는 비밀번호가 올바르지 않습니다."})
        return FakeResponse(200, {"success": True, "data": {"accessToken": "token"}})

    def put(self, url, json=None, timeout=None):
        assert url.endswith("/api/admin/notes-ledgers")
        self.calls.append({"body": json, "auth": self.headers.get("Authorization")})
        if self.status != 200:
            return FakeResponse(self.status, {"success": False, "message": "주석 대장 모양이 올바르지 않아요.",
                                              "code": "NOTES_LEDGER_INVALID", "detail": {"documentId": 512}})
        found = {key: value for key, value in json["ledgers"].items() if key not in self.missing}
        after, before = notes.count_lines(found)
        return FakeResponse(200, {"success": True, "data": {
            "changeId": len(self.calls), "documents": len(found), "afterLines": after - self.line_shortfall,
            "beforeLines": before, "missingDocumentIds": [int(key) for key in json["ledgers"] if key in self.missing]}})


def write_ledger(tmp_path, data) -> str:
    path = tmp_path / "ledger.json"
    path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    return str(path)


def test_read_ledger_counts_documents_and_lines(tmp_path):
    ledgers = notes.read_ledger(write_ledger(tmp_path, SAMPLE))

    assert list(ledgers) == ["512", "513", "514"]
    assert notes.count_lines(ledgers) == (3, 1)


@pytest.mark.parametrize("data", [
    [],
    {"가나": {"tables": {}}},
    {"0": {"tables": {}}},
    {"512": []},
    {"512": {"tables": {"1": {"after": "※ 한 줄"}}}},
    {"512": {"tables": []}},
])
def test_read_ledger_rejects_wrong_shape(tmp_path, data):
    with pytest.raises(notes.NotesStop):
        notes.read_ledger(write_ledger(tmp_path, data))


def test_batches_split_by_200_documents_in_file_order():
    ledgers = {str(document_id): ledger_of(document_id, ["※ 줄"]) for document_id in range(1, 451)}

    batches = notes.batches(ledgers)

    assert [len(batch) for batch in batches] == [200, 200, 50]
    assert list(batches[0])[0] == "1" and list(batches[2])[-1] == "450"


def test_import_sends_batches_with_already_indexed_and_sums_counts():
    ledgers = {str(document_id): ledger_of(document_id, ["※ 줄"], ["단위"]) for document_id in range(1, 251)}
    backend = FakeNotesBackend()
    client = upload.BackendClient("http://가나대학.example", backend)

    result = notes.import_ledgers(client, ledgers)

    assert [len(call["body"]["ledgers"]) for call in backend.calls] == [200, 50]
    assert all(call["body"]["origin"] == "IMPORTED" and call["body"]["alreadyIndexed"] is True for call in backend.calls)
    assert result == {"documents": 250, "afterLines": 250, "beforeLines": 250, "missing": [], "changeIds": [1, 2]}


def test_import_stops_when_backend_rejects_a_batch():
    backend = FakeNotesBackend(status=400)
    client = upload.BackendClient("http://가나대학.example", backend)

    with pytest.raises(upload.UploadStop, match="주석 대장 모양"):
        notes.import_ledgers(client, dict(SAMPLE))


def run_cli(tmp_path, monkeypatch, backend, *extra):
    monkeypatch.setattr(cli.requests, "Session", lambda: backend)
    monkeypatch.setenv("DOCUMIND_ADMIN_PASSWORD", "pw")
    monkeypatch.delenv("DOCUMIND_ADMIN_TOKEN", raising=False)
    return cli.main(["notes", "--ledger", write_ledger(tmp_path, SAMPLE), "--base-url", "http://가나대학.example",
                     "--yes", *extra])


def test_cli_exits_0_when_line_counts_match(tmp_path, monkeypatch, capsys):
    backend = FakeNotesBackend()

    assert run_cli(tmp_path, monkeypatch, backend) == 0
    out = capsys.readouterr().out
    assert "주석 3" in out and "범례 1" in out
    assert backend.calls[0]["auth"] == "Bearer token"
    assert "pw" not in out and "token" not in out


def test_cli_exits_1_when_line_counts_differ(tmp_path, monkeypatch, capsys):
    backend = FakeNotesBackend(line_shortfall=1)

    assert run_cli(tmp_path, monkeypatch, backend) == 1
    assert "줄 수가 달라요" in capsys.readouterr().err


def test_cli_exits_1_when_documents_are_missing(tmp_path, monkeypatch, capsys):
    backend = FakeNotesBackend(missing=[513])

    assert run_cli(tmp_path, monkeypatch, backend) == 1
    assert "513" in capsys.readouterr().err


def test_cli_dry_run_sends_nothing(tmp_path, monkeypatch, capsys):
    backend = FakeNotesBackend()

    assert run_cli(tmp_path, monkeypatch, backend, "--dry-run") == 0
    assert backend.calls == []
    assert "문서 3" in capsys.readouterr().out


def test_cli_uses_token_from_environment_without_login(tmp_path, monkeypatch):
    backend = FakeNotesBackend()
    monkeypatch.setattr(cli.requests, "Session", lambda: backend)
    monkeypatch.setenv("DOCUMIND_ADMIN_TOKEN", "env-token")

    assert cli.main(["notes", "--ledger", write_ledger(tmp_path, SAMPLE), "--base-url", "http://가나대학.example",
                     "--yes"]) == 0
    assert backend.calls[0]["auth"] == "Bearer env-token"

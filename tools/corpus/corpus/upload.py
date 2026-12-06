"""대장 행을 서비스 백엔드 API로 올린다(`python -m corpus upload`, 이슈 #126 결정 3).

- 올릴 행: `service`(서비스 색인, index_status='색인') / `dataset`(데이터셋용 색인, 학습 몫·개인정보 통과 중
  묶음마다 한 판 — 유효한 판이 있으면 그 판, 없으면 게시일이 가장 늦은 보관 판, ADR-0038) /
  `editions`(서비스 색인 문서의 지난해 판. 검색 제외로 올려 표의 해 버튼에만 쓴다, #299)
- 로그인: 관리자 비밀번호는 실행할 때 입력한다(저장하지 않음). 환경변수 DOCUMIND_ADMIN_PASSWORD가 있으면 그 값
- 한 문서씩 올리고 진행률로 처리가 끝날 때까지 기다린 뒤 다음 문서로 간다. 백엔드 문서 처리 실행기가
  스레드 1개·대기열 20칸이라, 기다리지 않고 보내면 거절된다
- 결과는 대장의 `uploads` 표(대상·대장 ID·문서 번호·상태·이유, 스키마는 ledger.py)에 적어 다시 실행하면 이어 올린다
- 409(같은 파일)는 'exists', 실패는 'failed'(이유 포함)로 적는다. 실패가 연속 5번이면 멈춘다
- 파일 이름은 대장 제목에 내용 형식의 확장자를 붙인 것, 주제는 같은 이름의 카테고리(없으면 만든다)
- 게시 정보(사이트·게시판·제목·첨부의 게시글)를 함께 보내 답 화면의 '참고한 문서'에 쓴다(ADR-0051). 이미 올린 문서는
  `python -m corpus origins`가 관리자 API로 채운다
"""

from __future__ import annotations

import re
import sqlite3
import time
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

USER_AGENT = "DocuMind-corpus-uploader/0.1"
UPLOAD_FORMATS = ("html", "pdf", "hwp", "hwpx", "docx", "xlsx", "pptx")
EXTENSION_BY_FORMAT = {fmt: fmt for fmt in UPLOAD_FORMATS}
MIME_BY_FORMAT = {
    "html": "text/html",
    "pdf": "application/pdf",
    "hwp": "application/x-hwp",
    "hwpx": "application/hwp+zip",
    "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "pptx": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
}
KNOWN_EXTENSIONS = re.compile(r"\.(html?|pdf|hwpx?|docx|xlsx|pptx)$", re.IGNORECASE)
MAX_CONSECUTIVE_FAILURES = 5
# 대표 사이트 두 곳의 사람이 읽는 이름(docs/project/챗봇-답변-형식.md §3 '참고한 문서 만드는 법').
# 학과 사이트는 그 사이트 페이지 제목 끝 괄호 안 이름을 쓴다(예: '학과소개(AI소프트웨어학과)')
MAIN_SITE_NAMES = {"www": "학교", "ipsi": "입학"}
TITLE_SITE_NAME = re.compile(r"\(([^()]+)\)\s*$")
ORIGIN_BATCH = 500  # 게시 정보 채우기 한 번에 보내는 수(관리자 API는 1,000개까지 받는다)
POLL_SECONDS = 2.0
DOCUMENT_TIMEOUT_SECONDS = 30 * 60

# 대상별로 올릴 행. 글을 꺼낼 수 있는 형식만, 원본 파일이 있는 행만.
# 데이터셋은 이 조건으로 고른 뒤 묶음마다 한 판만 남긴다(one_version_per_group). '제외' 행(내용 중복·빈 파일)은 넣지 않는다
SELECTIONS = {
    "service": "index_status = '색인'",
    "dataset": "split = '학습' AND pii_status = '통과' AND index_status IN ('색인', '보관')",
    # 서비스 색인에 있는 문서의 지난해 판(표의 해 버튼용, #299). 이 조건으로 고른 뒤 past_editions가 거른다
    "editions": "pii_status = '통과' AND index_status = '보관' AND academic_year IS NOT NULL",
}
# 검색 제외로 올리는 대상. 표 조회만 되고 답의 근거로 검색되지 않는다
SEARCH_EXCLUDED_TARGETS = {"editions"}
# 묶음 이름 속 연도 마디(예: '모집요강:신입생:2027'). 같은 종류 문서의 여러 해 판을 묶을 때 뺀다
GROUP_YEAR = re.compile(r":20\d{2}(?=:|$)")

class UploadStop(Exception):
    """더 올리면 안 되는 상황(로그인 실패·권한·연속 실패)."""


@dataclass(frozen=True)
class Result:
    status: str  # ready | exists | failed
    document_id: int | None = None
    reason: str | None = None


def upload_filename(title: str, fmt: str) -> str:
    """대장 제목에서 문서 확장자를 떼고 내용 형식의 확장자를 붙인다(예: '.hwp'로 올린 HWPX → '.hwpx').

    백엔드는 확장자와 파일 서명이 맞아야 받는다. 경로 구분자·제어 문자는 바꾸고 200자로 줄인다.
    """
    base = KNOWN_EXTENSIONS.sub("", title.strip()) or "문서"
    base = re.sub(r"[\x00-\x1f/\\]", " ", base)
    base = re.sub(r"\s+", " ", base).strip()[:200]
    return f"{base}.{EXTENSION_BY_FORMAT[fmt]}"


def select_rows(con: sqlite3.Connection, target: str, formats: list[str] | None = None) -> list[dict]:
    """대상의 올릴 행을 대장 ID 순서로 고른다."""
    allowed = [fmt for fmt in (formats or UPLOAD_FORMATS) if fmt in UPLOAD_FORMATS]
    placeholders = ",".join("?" * len(allowed))
    query = (
        f"SELECT * FROM ledger WHERE {SELECTIONS[target]} AND file_path IS NOT NULL "
        f"AND format IN ({placeholders}) ORDER BY doc_id"
    )
    con.row_factory = sqlite3.Row
    rows = [dict(row) for row in con.execute(query, allowed)]
    if target == "dataset":
        return one_version_per_group(rows)
    if target == "editions":
        return past_editions(con, rows)
    return rows


def group_key(row: dict) -> str | None:
    """같은 종류 문서의 여러 해 판을 묶는 값: 대장의 묶음 이름에서 연도 마디를 뺀 것. 대장의 묶음 이름은 바꾸지 않는다
    (평가셋이 연도 끝말로 지난해 판을 찾는다)."""
    return GROUP_YEAR.sub("", row.get("group_id") or "") or None


def past_editions(con: sqlite3.Connection, rows: list[dict]) -> list[dict]:
    """서비스 색인에 같은 묶음의 다른 학년도 문서가 있는 행만 남긴다. 순서는 그대로 둔다."""
    years: dict[str, set[int]] = defaultdict(set)
    for group_id, year in con.execute(
            f"SELECT group_id, academic_year FROM ledger WHERE {SELECTIONS['service']} AND academic_year IS NOT NULL"):
        key = group_key({"group_id": group_id})
        if key:
            years[key].add(year)
    return [row for row in rows if years.get(group_key(row) or "", set()) - {row["academic_year"]}]


def one_version_per_group(rows: list[dict]) -> list[dict]:
    """묶음마다 한 판만 남긴다(ADR-0038). 순서는 그대로 둔다.

    유효한 판('색인')이 있는 묶음은 그 행들, 없는 묶음은 게시일이 가장 늦은 보관 행들(같은 날 올린 글과 첨부는 함께).
    같은 안내의 옛 판이 근거 블록을 채우지 않게 해 서비스 색인과 같은 모양을 만든다. 묶음이 없는 행은 그대로 둔다.
    """
    groups: dict[str, list[dict]] = {}
    for row in rows:
        if row.get("group_id"):
            groups.setdefault(row["group_id"], []).append(row)
    keep: set[str] = set()
    for members in groups.values():
        live = [row for row in members if row["index_status"] == "색인"]
        if live:
            keep.update(row["doc_id"] for row in live)
            continue
        latest = max(row.get("posted_at") or "" for row in members)
        keep.update(row["doc_id"] for row in members if (row.get("posted_at") or "") == latest)
    return [row for row in rows if not row.get("group_id") or row["doc_id"] in keep]


def source_fields(row: dict) -> dict:
    """업로드 API의 출처 칸(대장 ID·원래 주소·게시일·학년도)과 묶음 값. http(s)가 아닌 주소(local: 등)는 보내지 않는다."""
    fields = {"ledgerId": row["doc_id"]}
    url = row.get("url") or ""
    if url.startswith(("http://", "https://")):
        fields["sourceUrl"] = url
    if row.get("posted_at"):
        fields["sourcePostedAt"] = row["posted_at"]
    if row.get("academic_year"):
        fields["academicYear"] = str(row["academic_year"])
    key = group_key(row)
    if key:
        fields["groupKey"] = key
    return fields


def site_names(con: sqlite3.Connection) -> dict[str, str]:
    """사이트 코드마다 사람이 읽는 이름. 대표 사이트는 MAIN_SITE_NAMES, 그 밖의 사이트는 그 사이트 페이지 제목 끝
    괄호 안 이름 중 가장 많은 것. 이름을 찾지 못한 사이트는 빠진다."""
    names = dict(MAIN_SITE_NAMES)
    found: dict[str, Counter] = defaultdict(Counter)
    for site, title in con.execute("SELECT site, title FROM ledger WHERE kind = 'page'"):
        match = TITLE_SITE_NAME.search(title or "")
        if site not in MAIN_SITE_NAMES and match:
            found[site][match.group(1).strip()] += 1
    names.update({site: counts.most_common(1)[0][0] for site, counts in found.items()})
    return names


class Origins:
    """대장 행의 게시 정보(사이트·게시판·제목·첨부의 게시글, ADR-0051). 업로드 칸과 이미 올린 문서 채우기가 같은 값을 쓴다."""

    def __init__(self, con: sqlite3.Connection):
        self.con = con
        self.names = site_names(con)

    def of(self, row: dict) -> dict:
        """관리자 API 이름(site·siteName·board·title·parentTitle·parentUrl)으로 게시 정보. 값이 없는 칸은 뺀다.
        첨부 파일은 대장에 있는 게시글의 제목과 주소를 붙인다(없으면 화면이 첨부 파일 자체로 연결한다)."""
        parent = None
        if row.get("kind") == "attach" and row.get("parent_id"):
            parent = self.con.execute("SELECT title, url FROM ledger WHERE doc_id = ?", (row["parent_id"],)).fetchone()
        parent_url = (parent[1] or "") if parent else ""
        values = {"site": row.get("site"), "siteName": self.names.get(row.get("site")), "board": row.get("board"),
                  "title": row.get("title"), "parentTitle": parent[0] if parent else None,
                  "parentUrl": parent_url if parent_url.startswith(("http://", "https://")) else None}
        return {key: value for key, value in values.items() if value}


def origin_fields(origin: dict) -> dict:
    """게시 정보를 업로드 API의 칸 이름(originSite·originSiteName 등)으로 바꾼다."""
    return {"origin" + key[0].upper() + key[1:]: value for key, value in origin.items()}


def origin_updates(con: sqlite3.Connection, target: str) -> list[dict]:
    """이미 올린 문서(uploads 표에서 ready·exists)마다 대장 ID와 게시 정보. 관리자 API에 그대로 보낸다."""
    con.row_factory = sqlite3.Row
    rows = [dict(row) for row in con.execute(
        "SELECT l.* FROM uploads u JOIN ledger l ON l.doc_id = u.doc_id "
        "WHERE u.target = ? AND u.status IN ('ready', 'exists') ORDER BY l.doc_id", (target,))]
    origins = Origins(con)
    return [{"ledgerId": row["doc_id"], **origins.of(row)} for row in rows]


def group_updates(con: sqlite3.Connection, target: str) -> list[dict]:
    """이미 올린 문서(uploads 표에서 ready·exists)마다 대장 ID와 묶음 값. 관리자 API에 그대로 보낸다."""
    con.row_factory = sqlite3.Row
    rows = [dict(row) for row in con.execute(
        "SELECT l.doc_id, l.group_id FROM uploads u JOIN ledger l ON l.doc_id = u.doc_id "
        "WHERE u.target = ? AND u.status IN ('ready', 'exists') ORDER BY l.doc_id", (target,))]
    return [{"ledgerId": row["doc_id"], "groupKey": group_key(row)} for row in rows]


def fill_origins(client: "BackendClient", updates: list[dict], batch: int = ORIGIN_BATCH) -> dict:
    """게시 정보를 나눠 관리자 API로 채운다(_fill)."""
    return _fill(client.update_origins, "게시 정보", updates, batch)


def fill_groups(client: "BackendClient", updates: list[dict], batch: int = ORIGIN_BATCH) -> dict:
    """묶음 값을 나눠 관리자 API로 채운다(_fill)."""
    return _fill(client.update_groups, "묶음 값", updates, batch)


def _fill(send, name: str, updates: list[dict], batch: int) -> dict:
    """batch개씩 나눠 보낸다. 실패하면 UploadStop(앞에 보낸 것은 이미 바뀐 채로 남는다).

    돌려주는 값: 보낸 대장 ID 수, 바뀐 문서 수, 살아 있는 문서가 없는 대장 ID."""
    updated, missing = 0, []
    for start in range(0, len(updates), batch):
        response = send(updates[start:start + batch])
        BackendClient._raise_for_auth(response)
        if response.status_code != 200:
            raise UploadStop(f"{name} 채우기 실패({start + 1}번째부터): {_message(response)}")
        data = response.json()["data"]
        updated += data["updated"]
        missing += data["missingLedgerIds"]
    return {"sent": len(updates), "updated": updated, "missing": missing}


class BackendClient:
    """백엔드 API(화면의 `/api` 경로)를 부른다. 요청 하나가 실패하면 예외 대신 응답을 그대로 돌려준다."""

    def __init__(self, base_url: str, session):
        self.base_url = base_url.rstrip("/")
        self.session = session
        self.session.headers.update({"User-Agent": USER_AGENT})

    def login(self, username: str, password: str) -> None:
        response = self.session.post(f"{self.base_url}/api/auth/login",
                                     json={"username": username, "password": password}, timeout=30)
        if response.status_code != 200:
            raise UploadStop(f"로그인 실패({response.status_code}). 아이디·비밀번호와 주소를 확인하세요.")
        token = response.json()["data"]["accessToken"]
        self.session.headers.update({"Authorization": f"Bearer {token}"})

    def use_token(self, token: str) -> None:
        """로그인 대신 이미 받은 관리자 토큰을 쓴다(값은 출력하지 않는다)."""
        self.session.headers.update({"Authorization": f"Bearer {token}"})

    def category_ids(self, names: set[str]) -> dict[str, int]:
        """이름 → 카테고리 번호. 없는 이름은 만든다."""
        response = self.session.get(f"{self.base_url}/api/categories", timeout=30)
        self._raise_for_auth(response)
        ids = {item["name"]: item["id"] for item in response.json()["data"]}
        for name in sorted(names - set(ids)):
            created = self.session.post(f"{self.base_url}/api/categories", json={"name": name}, timeout=30)
            self._raise_for_auth(created)
            # 백엔드는 새로 만들면 201 Created를 돌려준다(CategoryController)
            if not 200 <= created.status_code < 300:
                raise UploadStop(f"카테고리 '{name}'를 만들지 못했습니다({created.status_code}).")
            ids[name] = created.json()["data"]["id"]
        return ids

    def upload(self, path: Path, filename: str, mime: str, fields: dict):
        with open(path, "rb") as file:
            return self.session.post(
                f"{self.base_url}/api/documents",
                files={"file": (filename, file, mime)},
                data=fields,
                timeout=(10, 900),
            )

    def progress(self, document_id: int):
        return self.session.get(f"{self.base_url}/api/documents/{document_id}/progress", timeout=30)

    def update_origins(self, updates: list[dict]):
        """이미 올린 문서의 게시 정보를 대장 ID로 채운다(관리자 API, ADR-0051)."""
        return self.session.put(f"{self.base_url}/api/admin/documents/origins", json=updates, timeout=60)

    def update_groups(self, updates: list[dict]):
        """이미 올린 문서의 묶음 값을 대장 ID로 채운다(관리자 API, #299). 다시 색인하지 않는다."""
        return self.session.put(f"{self.base_url}/api/admin/documents/groups", json=updates, timeout=60)

    def import_notes_ledgers(self, payload: dict):
        """주석 대장을 DB로 넣는다(관리자 API, #365). 다시 색인하지 않고 이미 있는 대장은 덮어쓴다."""
        return self.session.put(f"{self.base_url}/api/admin/notes-ledgers", json=payload, timeout=120)

    def chunks(self, document_id: int):
        """문서의 색인 청크(관리자 문서 점검 화면과 같은 API). 평가셋 색인 글 내보내기에 쓴다."""
        return self.session.get(f"{self.base_url}/api/documents/{document_id}/chunks", timeout=60)

    @staticmethod
    def _raise_for_auth(response) -> None:
        if response.status_code in (401, 403):
            raise UploadStop(f"권한 오류({response.status_code}). 다시 로그인해 이어서 실행하세요.")


def _message(response) -> str:
    try:
        return response.json().get("message") or f"HTTP {response.status_code}"
    except ValueError:
        return f"HTTP {response.status_code}"


class Uploader:
    def __init__(self, con: sqlite3.Connection, corpus_root: Path, client: BackendClient, target: str,
                 log: Callable[[str], None] = print, sleep: Callable[[float], None] = time.sleep,
                 clock: Callable[[], float] = time.monotonic):
        self.con = con
        self.root = corpus_root
        self.client = client
        self.target = target
        self.log = log
        self.sleep = sleep
        self.clock = clock
        self.origins = Origins(con)

    def done_ids(self, retry_failed: bool) -> set[str]:
        statuses = ("ready", "exists") if retry_failed else ("ready", "exists", "failed")
        rows = self.con.execute(
            f"SELECT doc_id FROM uploads WHERE target = ? AND status IN ({','.join('?' * len(statuses))})",
            (self.target, *statuses),
        )
        return {row[0] for row in rows}

    def record(self, row: dict, result: Result) -> None:
        self.con.execute(
            "INSERT OR REPLACE INTO uploads (target, doc_id, sha256, document_id, status, reason, base_url, at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, datetime('now', 'localtime'))",
            (self.target, row["doc_id"], row.get("sha256"), result.document_id, result.status, result.reason,
             self.client.base_url),
        )
        if self.target == "service" and result.document_id is not None and result.status in ("ready", "exists"):
            self.con.execute("UPDATE ledger SET uploaded_document_id = ? WHERE doc_id = ?",
                             (result.document_id, row["doc_id"]))
        self.con.commit()

    def wait(self, document_id: int) -> Result:
        """처리가 끝날 때까지 진행률을 본다."""
        deadline = self.clock() + DOCUMENT_TIMEOUT_SECONDS
        while self.clock() < deadline:
            response = self.client.progress(document_id)
            BackendClient._raise_for_auth(response)
            if response.status_code == 200:
                data = response.json()["data"]
                if data.get("status") == "completed":
                    return Result("ready", document_id)
                if data.get("status") == "failed":
                    return Result("failed", document_id, data.get("message"))
            self.sleep(POLL_SECONDS)
        return Result("failed", document_id, "처리 시간 초과(30분)")

    def upload_one(self, row: dict, category_id: int | None) -> Result:
        fields = source_fields(row) | origin_fields(self.origins.of(row))
        if self.target in SEARCH_EXCLUDED_TARGETS:
            fields["searchExcluded"] = "true"
        if category_id is not None:
            fields["categoryId"] = str(category_id)
        filename = upload_filename(row["title"], row["format"])
        try:
            response = self.client.upload(self.root / row["file_path"], filename, MIME_BY_FORMAT[row["format"]], fields)
        except OSError as error:
            return Result("failed", reason=f"보내지 못함: {error.__class__.__name__}")
        BackendClient._raise_for_auth(response)
        if response.status_code == 409:
            existing = (response.json().get("data") or {}).get("documentId")
            return Result("exists", existing, _message(response))
        if response.status_code != 200:
            return Result("failed", reason=_message(response))
        data = response.json()["data"]
        document_id = data["documentId"]
        if data.get("processingStatus") == "PROCESSING":
            return self.wait(document_id)
        if data.get("processingStatus") == "FAILED":
            return Result("failed", document_id, "처리 실패")
        return Result("ready", document_id)

    def run(self, rows: list[dict], retry_failed: bool = False, limit: int | None = None) -> dict:
        done = self.done_ids(retry_failed)
        pending = [row for row in rows if row["doc_id"] not in done]
        if limit is not None:
            pending = pending[:limit]
        counts = {"ready": 0, "exists": 0, "failed": 0, "skipped_done": sum(1 for row in rows if row["doc_id"] in done)}
        categories = self.client.category_ids({row["topic"] for row in pending if row.get("topic")})
        uploaded_by_sha: dict[str, int] = {}
        consecutive_failures = 0
        for number, row in enumerate(pending, start=1):
            started = self.clock()
            sha = row.get("sha256")
            if sha and sha in uploaded_by_sha:
                # 같은 파일을 여러 대장 행이 가리킨다(데이터셋 몫). 한 번만 올리고 나머지는 같은 문서로 적는다
                result = Result("exists", uploaded_by_sha[sha], "같은 파일을 이번 실행에서 이미 올림")
            else:
                result = self.upload_one(row, categories.get(row.get("topic")))
            if sha and result.document_id is not None and result.status in ("ready", "exists"):
                uploaded_by_sha[sha] = result.document_id
            self.record(row, result)
            counts[result.status] += 1
            label = f"#{result.document_id}" if result.document_id is not None else "-"
            reason = f" · {result.reason}" if result.status == "failed" and result.reason else ""
            self.log(f"[{number}/{len(pending)}] {result.status} {label} {row['doc_id']}"
                     f" ({self.clock() - started:.1f}s){reason}")
            consecutive_failures = consecutive_failures + 1 if result.status == "failed" else 0
            if consecutive_failures >= MAX_CONSECUTIVE_FAILURES:
                raise UploadStop(f"연속 {MAX_CONSECUTIVE_FAILURES}번 실패해 멈춥니다. 서버 상태를 확인한 뒤 다시 실행하세요"
                                 " (끝난 문서는 건너뛰고, 실패한 문서는 --retry-failed로 다시 올림).")
        return counts

"""`notes` 명령: 주석 대장 파일을 backend DB로 넣는다(관리자 API `PUT /api/admin/notes-ledgers`).

대장 파일 모양: `{"<backend 문서 번호>": {"reviewed": {"after": bool, "before": bool}, "tables": {"<표 번호>": {"after": [줄], "before": [줄]}}}}`.
서비스 색인에는 이미 그 대장으로 들어가 있으므로 API는 다시 색인하지 않고(`alreadyIndexed: true`), 이미 있는 대장은 덮어써서
같은 파일을 두 번 넣어도 결과가 같다. 넣은 뒤 응답의 줄 수를 파일에서 센 줄 수와 견준다.
"""

import json
from pathlib import Path

from .upload import BackendClient, UploadStop, _message

BATCH = 200
SIDES = ("after", "before")


class NotesStop(Exception):
    """대장 파일을 읽지 못해 멈출 때(모양이 틀림)."""


def read_ledger(path: str | Path) -> dict[str, dict]:
    """대장 파일을 읽어 문서 번호(글자) → 대장으로 돌려준다. 파일 순서를 지킨다.

    문서 번호는 양의 정수 글자, 값은 객체, `tables`는 객체, 줄은 글 배열이어야 한다(그 밖의 세부 검사는 API가 한다)."""
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise NotesStop(f"대장 파일을 읽지 못했어요: {error}") from error
    if not isinstance(data, dict):
        raise NotesStop("대장 파일은 문서 번호를 열쇠로 하는 JSON 객체여야 해요.")
    for key, ledger in data.items():
        if not key.isdigit() or int(key) <= 0:
            raise NotesStop(f"문서 번호가 양의 정수가 아니에요: {key}")
        if not isinstance(ledger, dict) or not isinstance(ledger.get("tables", {}), dict):
            raise NotesStop(f"문서 {key}의 대장 모양이 틀렸어요(객체와 tables 객체).")
        for table, lines in ledger.get("tables", {}).items():
            for side in SIDES:
                value = (lines or {}).get(side) if isinstance(lines, dict) else None
                if value is not None and not isinstance(value, list):
                    raise NotesStop(f"문서 {key} 표 {table}의 {side}는 글 배열이어야 해요.")
    return data


def count_lines(ledgers: dict[str, dict]) -> tuple[int, int]:
    """(주석 줄 수, 범례 줄 수). backend와 같이 없거나 null인 쪽은 0줄로 센다."""
    totals = {side: 0 for side in SIDES}
    for ledger in ledgers.values():
        for lines in ledger.get("tables", {}).values():
            for side in SIDES:
                totals[side] += len((lines or {}).get(side) or [])
    return totals["after"], totals["before"]


def batches(ledgers: dict[str, dict], size: int = BATCH) -> list[dict[str, dict]]:
    """파일 순서대로 size문서씩 나눈다(API 한 번의 상한 200)."""
    items = list(ledgers.items())
    return [dict(items[start:start + size]) for start in range(0, len(items), size)]


def import_ledgers(client: BackendClient, ledgers: dict[str, dict], size: int = BATCH) -> dict:
    """나눠 넣고 응답을 더한다. 한 묶음이라도 거절되면 UploadStop(앞 묶음은 이미 들어간 채로 남는다. 다시 실행하면 덮어씀).

    돌려주는 값: 넣은 문서 수, 주석과 범례 줄 수, 살아 있는 문서가 없는 번호, 반영 기록 번호."""
    result = {"documents": 0, "afterLines": 0, "beforeLines": 0, "missing": [], "changeIds": []}
    sent = 0
    for batch in batches(ledgers, size):
        response = client.import_notes_ledgers(
            {"origin": "IMPORTED", "alreadyIndexed": True, "ledgers": batch})
        BackendClient._raise_for_auth(response)
        if response.status_code != 200:
            raise UploadStop(f"대장 넣기 실패({sent + 1}번째 문서부터): {_message(response)} {_detail(response)}".strip())
        data = response.json()["data"]
        for key in ("documents", "afterLines", "beforeLines"):
            result[key] += data[key]
        result["missing"] += data["missingDocumentIds"]
        result["changeIds"].append(data["changeId"])
        sent += len(batch)
    return result


def _detail(response) -> str:
    try:
        detail = response.json().get("detail")
    except ValueError:
        return ""
    return f"({json.dumps(detail, ensure_ascii=False)})" if detail else ""

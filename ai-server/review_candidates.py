"""관리자 문서 검토의 묶음 후보와 학년도 후보(#343). 같은 종류 문서의 「해만 다른 판」을 구조 신호로 찾는다.

후보만 낸다. 정하는 것은 관리자다. 모델을 부르지 않고, 특정 문서명, 학과명, 낱말 목록을 조건으로 쓰지 않는다. 쓰는 신호는 넷이다:
제목 뼈대(숫자와 시간 단위를 지운 제목), 표 머리 줄 겹침, 본문 줄 겹침, 게시판과 파일 형식(보조, 혼자서는 후보를 내지 않음).
같은 글(본문과 첨부)끼리는 판으로 보지 않는다.

이 모듈은 값만 받는 순수 함수다. 블록을 색인에서 읽는 일과 경로는 `main.py`가 한다. 문서 하나의 모양(dict):

    document_id   문서 번호(str)
    title         제목(첨부면 파일명), parent_title 첨부면 상위 글 제목
    board, format 게시판, 파일 형식(없으면 None)
    posted_at     'YYYY-MM-DD' 또는 None
    post_key      같은 글(본문과 첨부)이 같은 값을 가지는 열쇠(선택). 없으면 (글 제목, 게시일)로 가린다
    academic_year, group_key  backend가 지금 가진 값(없으면 None)
    blocks        원문 블록 목록(색인 순서): {text, table_numbers}. 표 번호가 있거나 표 줄이 든 블록이 표 블록이다
"""

from __future__ import annotations

import itertools
import re
from collections import defaultdict
from dataclasses import dataclass

from table_numbering import has_table_rows


@dataclass(frozen=True)
class CandidateSettings:
    """후보 규칙의 기준값. 가나대학이 아닌 실제 문서 881개를 보고 정한 판단값이며 한 곳에서만 바꾼다."""

    min_skeleton: int = 6          # 이보다 짧은 제목 뼈대(「공고」, 「신청서」)는 제목 신호를 내지 않는다
    header_min: float = 0.5        # 표 머리 두 글자 조각 자카드. backend TableMatcher의 머리 겹침 기준과 같다
    header_min_grams: int = 4      # 이보다 짧은 머리(「구분 | 내용」)는 신호로 쓰지 않는다
    body_min: float = 0.3          # 본문 줄 집합 자카드
    min_line: int = 10             # 본문 줄은 숫자와 기호를 뺀 뒤 이 글자 수 이상만 본다
    generic_docs: int = 10         # 이보다 많은 문서에 나오는 표 머리나 본문 줄은 흔한 틀로 보고 뺀다
    body_head_chars: int = 400     # 학년도를 찾는 본문 첫머리 글자 수
    header_many: int = 3           # 표 머리가 이만큼 이상, 그리고
    header_many_share: float = 0.5  # 두 문서 중 표가 많은 쪽 표 수의 이만큼 이상 겹치면 「표 머리 많이 겹침」
    weak_title: float = 0.3        # 묶음 안 제목 가까움이 이보다 낮고 표 머리와 본문 신호도 없으면 약한 구성원
    misplaced_title: float = 0.5   # 같은 글에 붙었는데 다른 글 제목과 이만큼 가까우면 다른 갈래로 낸다
    evidence_chars: int = 120      # 근거 줄 길이


DEFAULT_SETTINGS = CandidateSettings()
METHOD = "RULE"  # 후보를 낸 방법. 나중에 모델 후보를 붙이면 값을 더한다


# ---- 제목 뼈대 ---------------------------------------------------------------------------------------------
_EXT = re.compile(r"\.[A-Za-z0-9]{2,5}$")
# 시간을 가리키는 숫자와 단위. 숫자가 붙은 단위만 지운다(단위 낱말만 있는 것은 남긴다)
_TIME = [
    re.compile(r"(?:19|20)\d{2}\s*(?:학년도|년도|년|학기)?"),
    re.compile(r"(?<!\d)'?\d{2}\s*(?:학년도|년도|년)"),
    re.compile(r"\d+\s*(?:학기|차|회|기|월|일|분기|주차)"),
    re.compile(r"[상하]반기"),
    re.compile(r"\d+"),
]
_NOT_WORD = re.compile(r"[^0-9A-Za-z가-힣]+")
_INNER_BRACKET = re.compile(r"[\[(（［]([^\[\]()（）［］]*)[\])）］]")
_DIGITS = re.compile(r"\d+")


def _drop_dated_brackets(text: str) -> str:
    """안쪽 괄호부터 풀어, 숫자가 든 괄호(날짜, 신청 기간)는 통째로 빼고 숫자가 없는 괄호는 괄호 기호만 뺀다."""
    while True:
        new = _INNER_BRACKET.sub(lambda m: " " if _DIGITS.search(m.group(1)) else f" {m.group(1)} ", text)
        if new == text:
            return text
        text = new


def title_skeleton(title: str | None) -> str:
    """제목에서 확장자, 숫자가 든 괄호, 연도와 학년도, 학기와 회차 같은 시간 숫자, 남은 숫자, 띄어쓰기와 기호를 뺀 뼈대."""
    text = _drop_dated_brackets(_EXT.sub("", title or ""))
    for pattern in _TIME:
        text = pattern.sub(" ", text)
    return _NOT_WORD.sub("", text).lower()


def _jaccard(a: frozenset, b: frozenset) -> float:
    if not a or not b:
        return 0.0
    shared = len(a & b)
    return shared / (len(a) + len(b) - shared)


def title_similarity(a: str | None, b: str | None) -> float:
    """두 제목 뼈대의 두 글자 조각 자카드(0~1)."""
    grams = [frozenset(s[i:i + 2] for i in range(len(s) - 1)) for s in (title_skeleton(a), title_skeleton(b))]
    return _jaccard(*grams)


# ---- 블록 ---------------------------------------------------------------------------------------------------
def _is_table_block(block: dict) -> bool:
    return bool(block.get("table_numbers")) or has_table_rows(block.get("text") or "")


def _text_blocks(doc: dict) -> list[str]:
    """글 블록. PDF 표 블록(odl)은 원문 블록과 겹치므로 글로 보지 않는다."""
    return [block.get("text") or "" for block in doc.get("blocks") or ()
            if not block.get("odl") and not _is_table_block(block)]


# ---- 학년도 후보 -------------------------------------------------------------------------------------------
_YEAR_PATTERNS = [  # (이름, 정규식, 두 자리인가)
    ("학년도", re.compile(r"((?:19|20)\d{2})\s*학년도"), False),
    ("학년도2", re.compile(r"(?<!\d)'?(\d{2})\s*(?:학년도|년도)"), True),
    ("년", re.compile(r"((?:19|20)\d{2})\s*(?:년도|년)"), False),
    ("수", re.compile(r"(?<!\d)(20\d{2})(?!\d)"), False),
]
# 고르는 순서: 제목의 학년도가 가장 믿을 만하고 게시일이 가장 약하다
_YEAR_ORDER = ["제목 학년도", "제목 학년도2", "본문 학년도", "본문 학년도2", "제목 년", "상위 제목 학년도",
               "상위 제목 년", "제목 수", "본문 년", "게시일"]


def _line_of(text: str, start: int, limit: int) -> str:
    left = text.rfind("\n", 0, start) + 1
    right = text.find("\n", start)
    return text[left: right if right >= 0 else len(text)].strip()[:limit]


def _body_head(doc: dict, settings: CandidateSettings) -> str:
    out: list[str] = []
    for text in _text_blocks(doc):
        out.append(text)
        if sum(len(t) for t in out) >= settings.body_head_chars:
            break
    return "\n".join(out)[:settings.body_head_chars]


def year_candidates(doc: dict, settings: CandidateSettings = DEFAULT_SETTINGS) -> dict:
    """제목, 상위 글 제목, 본문 첫머리, 게시일에서 학년도 후보를 뽑는다. 후보마다 근거 종류와 근거 줄을 함께 낸다.

    돌려주는 값: {year, source, all: [{year, source, evidence}]}. 고를 후보가 없으면 year와 source가 None이다.
    """
    found = []
    sources = [("제목", doc.get("title") or ""), ("상위 제목", doc.get("parent_title") or ""),
               ("본문", _body_head(doc, settings))]
    for where, text in sources:
        for name, pattern, short in _YEAR_PATTERNS:
            for m in pattern.finditer(text):
                year = int(m.group(1)) + (2000 if short else 0)
                if 2000 <= year <= 2099:
                    found.append({"year": year, "source": f"{where} {name}",
                                  "evidence": _line_of(text, m.start(), settings.evidence_chars)})
    posted = str(doc.get("posted_at") or "")
    if re.match(r"^\d{4}", posted):
        found.append({"year": int(posted[:4]), "source": "게시일", "evidence": posted})
    pick = None
    for source in _YEAR_ORDER:
        same = [f for f in found if f["source"] == source]
        if same:
            # 한 자리에 해가 여럿이면(「2025~2026」) 가장 큰 해. 여럿이었다는 것은 all에 남는다
            pick = max(same, key=lambda f: f["year"])
            break
    return {"year": pick["year"] if pick else None, "source": pick["source"] if pick else None, "all": found}


# ---- 표 머리 -----------------------------------------------------------------------------------------------
_SEP = re.compile(r"^\s*\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{0,}:?\s*\|?\s*$")
_ROW = re.compile(r"^\s*\|.*\|\s*$")
_NOT_HEADER_TEXT = re.compile(r"[\s|]+")


def _header_of(text: str, odl: bool = False) -> list[str]:
    """머리 줄(표 줄과 구분 줄). PDF 표 블록은 구분 줄이 없을 수 있어 칸 구분이 든 첫 줄을 머리로 본다."""
    lines = [line for line in (text or "").splitlines() if line.strip()]
    for i, line in enumerate(lines):
        if _ROW.match(line) and i + 1 < len(lines) and _SEP.match(lines[i + 1]):
            return [line, lines[i + 1]]
    if odl:
        for line in lines:
            if " | " in line:
                return [line]
    return []


def _header_grams(header: list[str]) -> frozenset:
    """머리 줄의 두 글자 조각(backend TableMatcher.grams와 같은 규칙). 해마다 바뀌는 숫자는 지우고 본다."""
    grams = set()
    for line in header:
        if _SEP.match(line):
            continue
        for cell in line.split("|"):
            text = _DIGITS.sub("", _NOT_HEADER_TEXT.sub("", cell))
            if len(text) == 1:
                grams.add(text)
            for i in range(len(text) - 1):
                grams.add(text[i:i + 2])
    return frozenset(grams)


def _table_heads(doc: dict) -> list[dict]:
    """표 번호마다 그 번호가 처음 나오는 블록의 머리 줄과 조각. 원문 블록에서 머리를 못 읽은 표는 PDF 표 블록(odl)에서 읽는다."""
    first: dict[int, dict] = {}
    for odl in (False, True):
        for block in doc.get("blocks") or ():
            if bool(block.get("odl")) != odl:
                continue
            for number in block.get("table_numbers") or ():
                if number in first:
                    continue
                header = _header_of(block.get("text") or "", odl)
                if header:
                    first[number] = {"tn": number, "header": header, "grams": _header_grams(header)}
    return [first[number] for number in sorted(first)]


# ---- 본문 줄 -----------------------------------------------------------------------------------------------
_LINE_MARK = re.compile(r"^[\s#*\->•·○●□■◦※①-⑳]+")


def _body_lines(doc: dict, settings: CandidateSettings) -> dict[str, str]:
    """글 블록의 줄을 숫자와 띄어쓰기, 기호를 빼고 모은 것(줄 열쇠 → 처음 나온 원문 줄)."""
    out: dict[str, str] = {}
    for text in _text_blocks(doc):
        for line in text.splitlines():
            key = _NOT_WORD.sub("", _DIGITS.sub("", _LINE_MARK.sub("", line)))
            if len(key) >= settings.min_line:
                out.setdefault(key, line.strip())
    return out


# ---- 준비와 짝 신호 ----------------------------------------------------------------------------------------
def _post_key(doc: dict) -> str | tuple[str, str] | None:
    """같은 글을 묶는 값. post_key(backend가 주는 같은 글 열쇠)가 있으면 그것이고, 없으면 (글 제목, 게시일)이다.

    첨부의 글 제목은 상위 글 제목이다. post_key도 게시일도 없으면 같은 글을 가리지 않는다.
    """
    given = str(doc.get("post_key") or "").strip()
    if given:
        return given
    posted = str(doc.get("posted_at") or "").strip()
    post_title = str(doc.get("parent_title") or doc.get("title") or "").strip()
    return (post_title, posted) if posted and post_title else None


def _prepare(docs: list[dict], settings: CandidateSettings) -> dict[str, dict]:
    """문서마다 뼈대, 학년도 후보, 표 머리, 본문 줄을 만들고 흔한 머리와 흔한 줄을 표시한다."""
    prep: dict[str, dict] = {}
    for doc in docs:
        lines = _body_lines(doc, settings)
        prep[str(doc["document_id"])] = {
            "skeleton": title_skeleton(doc.get("title")),
            "parent_skeleton": title_skeleton(doc.get("parent_title")) if doc.get("parent_title") else "",
            "year": year_candidates(doc, settings),
            "tables": [t for t in _table_heads(doc) if len(t["grams"]) >= settings.header_min_grams],
            "lines": lines,
            "post": _post_key(doc),
            "doc": doc,
        }
    line_df: dict[str, int] = defaultdict(int)
    for p in prep.values():
        for key in p["lines"]:
            line_df[key] += 1
    for p in prep.values():
        p["lines_kept"] = frozenset(key for key in p["lines"] if line_df[key] <= settings.generic_docs)
    # 흔한 머리: 그 머리와 겹침이 기준 이상인 표를 가진 문서 수
    tables = [(doc_id, t) for doc_id, p in prep.items() for t in p["tables"]]
    hits: dict[tuple[str, int], set] = defaultdict(set)
    for (da, ta), (db, tb) in itertools.combinations(tables, 2):
        if da == db:
            continue
        la, lb = len(ta["grams"]), len(tb["grams"])
        if min(la, lb) < settings.header_min * max(la, lb):
            continue
        if _jaccard(ta["grams"], tb["grams"]) >= settings.header_min:
            hits[(da, ta["tn"])].add(db)
            hits[(db, tb["tn"])].add(da)
    for doc_id, p in prep.items():
        for t in p["tables"]:
            t["match_docs"] = hits.get((doc_id, t["tn"]), set())
            t["generic"] = len(t["match_docs"]) + 1 > settings.generic_docs
    return prep


def _title_signal(pa: dict, pb: dict, settings: CandidateSettings) -> str | None:
    """제목 뼈대가 같으면 근거(뼈대). 첨부는 상위 글 제목의 뼈대도 본다."""
    if len(pa["skeleton"]) >= settings.min_skeleton and pa["skeleton"] == pb["skeleton"]:
        return pa["skeleton"]
    for one, other in ((pa, pb), (pb, pa)):
        parent = one["parent_skeleton"]
        if parent and len(parent) >= settings.min_skeleton and parent in (other["parent_skeleton"], other["skeleton"]):
            return "상위 글 " + parent
    return None


def _pair(a: str, b: str, prep: dict, settings: CandidateSettings) -> dict | None:
    pa, pb = prep[a], prep[b]
    da, db = pa["doc"], pb["doc"]
    signals, evidence = {}, {}
    title = _title_signal(pa, pb, settings)
    signals["title"] = title is not None
    if title is not None:
        evidence["title"] = title
    # 표 머리: 흔하지 않은 표 가운데 서로 겹침이 기준 이상인 짝 수
    matched, best, best_line = 0, 0.0, None
    for ta in pa["tables"]:
        if ta["generic"] or b not in ta["match_docs"]:
            continue
        for tb in pb["tables"]:
            if tb["generic"]:
                continue
            j = _jaccard(ta["grams"], tb["grams"])
            if j >= settings.header_min:
                matched += 1
                if j > best:
                    best, best_line = j, ta["header"][0]
                break
    signals["header"] = matched > 0
    if matched:
        evidence["header"] = {"matched_tables": matched, "tables_a": len(pa["tables"]), "tables_b": len(pb["tables"]),
                              "share": round(matched / max(len(pa["tables"]), len(pb["tables"])), 2),
                              "best": round(best, 2), "line": best_line[:settings.evidence_chars]}
    # 본문 줄
    shared = pa["lines_kept"] & pb["lines_kept"]
    j = _jaccard(pa["lines_kept"], pb["lines_kept"])
    signals["body"] = j >= settings.body_min
    if shared:
        first = next(key for key in pa["lines"] if key in shared)
        evidence["body"] = {"jaccard": round(j, 2), "shared_lines": len(shared),
                            "line": pa["lines"][first][:settings.evidence_chars]}
    # 게시판과 형식(보조)
    signals["board_format"] = bool(da.get("board")) and da.get("board") == db.get("board") and \
        da.get("format") == db.get("format")
    strong = signals["title"] + signals["header"] + signals["body"]
    if strong == 0:
        return None
    return {"a": a, "b": b, "signals": signals, "strong": strong, "n_signals": strong + signals["board_format"],
            "same_post": pa["post"] is not None and pa["post"] == pb["post"], "evidence": evidence}


def _header_many(pair: dict, settings: CandidateSettings) -> bool:
    """표 머리가 많이 겹침: 겹친 표가 기준 수 이상이고 두 문서 중 표가 많은 쪽 표 수의 기준 비율 이상."""
    h = pair["evidence"].get("header")
    return bool(h) and h["matched_tables"] >= max(settings.header_many,
                                                  settings.header_many_share * max(h["tables_a"], h["tables_b"]))


def _is_renamed(pair: dict, settings: CandidateSettings) -> bool:
    """제목은 다른데 표 머리와 본문이 함께 겹치거나 표 머리가 많이 겹치는 짝(제목이 바뀐 같은 종류 문서일 수 있음)."""
    s = pair["signals"]
    return not s["title"] and s["header"] and (s["body"] or _header_many(pair, settings))


def _year_of(p: dict) -> int | None:
    """문서 목록의 학년도, 없으면 학년도 후보."""
    year = p["doc"].get("academic_year")
    return int(year) if year is not None else p["year"]["year"]


def _member_order(pair: dict, prep: dict) -> tuple:
    """후보 순서: 신호 수, 겹친 표 수, 겹친 표 비율, 제목 가까움, 문서 번호. 구조 값만 쓴다."""
    h = pair["evidence"].get("header") or {}
    closeness = title_similarity(prep[pair["a"]]["doc"].get("title"), prep[pair["b"]]["doc"].get("title"))
    return (-pair["n_signals"], -pair["strong"], -h.get("matched_tables", 0), -h.get("share", 0.0), -closeness, pair["b"])


# ---- 묶음 안 약한 구성원 ------------------------------------------------------------------------------------
def _weak_members(members: list[str], prep: dict, pairs: dict, settings: CandidateSettings) -> list[dict]:
    """묶음 안에서 다른 구성원과 이어지는 신호가 약하거나, 같은 글에 붙었지만 다른 글 갈래와 이어지는 문서."""
    out = []
    for d in members:
        others = [o for o in members if o != d]
        if not others:
            continue
        doc = prep[d]["doc"]
        misplaced = _misplaced(d, prep, pairs, settings)
        if misplaced:
            out.append(misplaced)
            continue
        best_title, closest, linked = 0.0, None, False
        for o in others:
            t = title_similarity(doc.get("title"), prep[o]["doc"].get("title"))
            if t > best_title:
                best_title, closest = t, o
            p = pairs.get(frozenset((d, o)))
            if p and (p["signals"]["header"] or p["signals"]["body"]):
                linked = True
        if not linked and best_title < settings.weak_title:
            out.append({"document_id": d, "reason": "weak", "best_title_similarity": round(best_title, 2),
                        "closest": closest})
    return out


def _misplaced(d: str, prep: dict, pairs: dict, settings: CandidateSettings) -> dict | None:
    """첨부 제목이 자기 글 제목과는 멀고, 갈래가 다른 글(글 제목이 자기 글 제목과 먼 글)의 제목과는 가까운 문서."""
    doc = prep[d]["doc"]
    mine = doc.get("parent_title") or doc.get("title") or ""
    if not doc.get("parent_title") or title_similarity(doc.get("title"), mine) >= settings.weak_title:
        return None
    best, best_o = 0.0, None
    for o, po in prep.items():
        if o == d or (po["post"] is not None and po["post"] == prep[d]["post"]):
            continue
        theirs = po["doc"].get("parent_title") or po["doc"].get("title") or ""
        if title_similarity(mine, theirs) >= settings.weak_title:
            continue
        t = title_similarity(doc.get("title"), theirs)
        if t > best:
            best, best_o = t, o
    if best < settings.misplaced_title:
        return None
    return {"document_id": d, "reason": "misplaced", "linked_to": best_o,
            "own_post_similarity": round(title_similarity(doc.get("title"), mine), 2),
            "other_post_similarity": round(best, 2)}


# ---- 묶음 후보 ---------------------------------------------------------------------------------------------
def group_review(target_id: str, docs: list[dict], settings: CandidateSettings = DEFAULT_SETTINGS) -> dict:
    """문서 하나의 묶음 후보, 학년도 후보, 약한 구성원.

    members: 대상과 센 신호(제목, 표 머리, 본문)가 하나 이상 있는 다른 글의 문서. 신호가 많이 겹친 순이다.
      edition은 제목 뼈대가 같은 짝(해만 다른 판)이고, 제목 뼈대가 같은 짝이 없는 문서에서는 해가 다르고 표 머리가 많이 겹치는
      짝도 판이다. renamed는 제목이 다른데 표 머리가 겹치는 짝(사람이 본다). 순서는 _member_order.
    weak: 검토할 묶음(대상이 묶음 값을 가졌으면 그 묶음의 문서, 아니면 대상과 edition 후보) 안 약한 구성원.
    대상이 docs에 없으면 KeyError.
    """
    target_id = str(target_id)
    prep = _prepare(docs, settings)
    if target_id not in prep:
        raise KeyError(target_id)
    pairs: dict[frozenset, dict] = {}
    for other in prep:
        if other != target_id:
            pair = _pair(target_id, other, prep, settings)
            if pair:
                pairs[frozenset((target_id, other))] = pair
    # 제목이 해마다 바뀌어 제목 뼈대가 같은 판이 없는 문서는, 해가 다르고 표 머리가 많이 겹치는 짝을 판으로 본다.
    # 제목 판이 있는 문서에서 이 규칙을 쓰면 같은 틀의 다른 종류 문서(채용 안내의 갈래 등)가 판으로 잡힌다
    title_edition = any(p["signals"]["title"] and not p["same_post"] for p in pairs.values())
    target_year = _year_of(prep[target_id])

    def table_edition(pair: dict) -> bool:
        other_year = _year_of(prep[pair["b"]])
        return not title_edition and not pair["signals"]["title"] and _header_many(pair, settings) and \
            target_year is not None and other_year is not None and other_year != target_year

    members = []
    for pair in sorted(pairs.values(), key=lambda p: _member_order(p, prep)):
        if pair["same_post"]:
            continue
        other = prep[pair["b"]]["doc"]
        members.append({
            "document_id": pair["b"],
            "title": other.get("title"),
            "academic_year": other.get("academic_year"),
            "group_key": other.get("group_key"),
            "signals": pair["signals"],
            "edition": pair["signals"]["title"] or table_edition(pair),
            "renamed": _is_renamed(pair, settings),
            "evidence": pair["evidence"],
        })
    group_key = prep[target_id]["doc"].get("group_key")
    if group_key:
        group = [d for d, p in prep.items() if p["doc"].get("group_key") == group_key]
    else:
        group = [target_id, *(m["document_id"] for m in members if m["edition"])]
    for a, b in itertools.combinations(group, 2):
        key = frozenset((a, b))
        if key not in pairs:
            pair = _pair(a, b, prep, settings)
            if pair:
                pairs[key] = pair
    year = prep[target_id]["year"]
    return {
        "document_id": target_id,
        "method": METHOD,
        "year": {"year": year["year"], "source": year["source"]},
        "years": year["all"],
        "members": members,
        "weak": _weak_members(group, prep, pairs, settings),
    }

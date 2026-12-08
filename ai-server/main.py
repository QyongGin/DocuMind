from fastapi import FastAPI, UploadFile, File, Form, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse
from langchain_opendataloader_pdf import OpenDataLoaderPDFLoader
from langchain_text_splitters import MarkdownHeaderTextSplitter, RecursiveCharacterTextSplitter
from langchain_core.callbacks import AsyncCallbackHandler
from langchain_core.documents import Document
from langchain_ollama import OllamaLLM
from ollama import Client
from pydantic import BaseModel, Field
import chromadb
import httpx
import numpy as np
import tempfile
import os
import re
import json
import asyncio
import logging
import math
import time
from dataclasses import dataclass, replace
from datetime import date, datetime
from pathlib import Path
from threading import Lock
from zoneinfo import ZoneInfo

from rag_contract_builders import (
    build_parsed_block,
    build_query_intent,
    build_retrieval_chunk,
    build_section_node,
    build_source_block,
    build_source_citation,
    build_source_reference,
    build_table_cell_fact,
    section_path_component_is_suspect,
    section_path_quality,
    section_path_warnings,
)
from rag_contracts import SourceBlock, TableFact, contract_to_dict
from rag_table_fact_selector import (
    build_table_fact_evidence_preview,
    select_table_facts_for_question,
)
from opendataloader_contract_adapter import adapt_opendataloader_json_page, repeated_unit
from prompt_dates import (
    DEFAULT_ACADEMIC_YEAR_START_MONTH,
    DEFAULT_SECOND_SEMESTER_START_MONTH,
    date_lines as academic_date_lines,
    validate_term_months,
)
from prompt_tokens import load_prompt_token_counter, nfc as nfc_prompt
from table_blocks import (
    AssembledTable,
    Evidence as TableBlockEvidence,
    OdlPiece,
    RawPiece,
    TableBlockAssembler,
    TableSource,
    assemble_table,
    count_body_rows,
    document_known_keys,
    raw_pieces_with_table,
    HEADING as TABLE_BLOCK_HEADING,
    _legend_lines as table_legend_lines,
    is_note_line as is_table_note_line,
    marker_symbols as table_marker_symbols,
    render_body as render_table_block_body,
    table_numbers_within,
)
from table_cards import card_text
from table_context import table_contexts
from review_candidates import group_review
from notes_ledger import (
    NOTES_REVIEWED_METADATA_KEY,
    TABLE_NOTES_METADATA_KEY,
    NotesLedger,
    apply_notes_ledger,
    chunk_notes_metadata,
    parse_notes_ledger,
)
from table_numbering import (
    TABLE_NUMBERS_METADATA_KEY,
    ChunkText,
    LoaderPage,
    _ROW as TABLE_ROW_LINE,
    _squash as squash_table_text,
    has_table_rows,
    number_document_tables,
)
from format_loaders import (
    SUPPORTED_EXTENSIONS as TABLE_GRID_EXTENSIONS,
    UnsupportedDocumentError,
    load_markdown as load_table_grid_markdown,
)

try:
    from kiwipiepy import Kiwi
except ImportError:
    Kiwi = None

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
)
logger = logging.getLogger(__name__)

app = FastAPI(title="DocuMind AI Server", version="1.0.0")


def _env_int(name: str, default: int, minimum: int = 1) -> int:
    """정수 환경변수를 읽되 범위를 벗어난 값이면 기본값으로 되돌린다."""
    raw_value = os.getenv(name)
    if raw_value is None:
        return default

    try:
        value = int(raw_value)
    except ValueError:
        logger.warning("%s=%s 값이 정수가 아니어서 기본값 %s를 사용합니다.", name, raw_value, default)
        return default

    if value < minimum:
        logger.warning("%s=%s 값이 최소값 %s보다 작아서 기본값 %s를 사용합니다.", name, raw_value, minimum, default)
        return default

    return value


def _env_bool(name: str, default: bool = False) -> bool:
    """boolean 환경변수를 읽는다."""
    raw_value = os.getenv(name)
    if raw_value is None:
        return default
    return raw_value.strip().lower() in {"1", "true", "yes", "on"}


def _env_float(name: str, default: float = 0.0, minimum: float = 0.0) -> float:
    """float 환경변수를 읽는다. 파싱 실패나 최소값 미만이면 기본값을 쓴다."""
    raw_value = os.getenv(name)
    if raw_value is None:
        return default
    try:
        value = float(raw_value)
    except ValueError:
        logger.warning("%s=%s 값이 실수가 아니어서 기본값 %s를 사용합니다.", name, raw_value, default)
        return default
    if value < minimum:
        logger.warning("%s=%s 값이 최소값 %s보다 작아서 기본값 %s를 사용합니다.", name, raw_value, minimum, default)
        return default
    return value


# 환경변수로 로컬/Docker 환경 분기
# 로컬: OLLAMA_BASE_URL 미설정 시 localhost 사용
# Docker: OLLAMA_BASE_URL=http://ollama:11434
OLLAMA_BASE_URL = os.getenv("OLLAMA_BASE_URL", "http://localhost:11434")
# 생성 모델. 기본은 A.X 4.0 Light 4비트판(ADR-0034, Apache 2.0). Ollama 공개 목록에 없어
# deploy/models/README.md 절차로 공식 원본을 변환해 이 이름으로 등록한다(ADR-0036).
# Gemma 4 12B(gemma4:12b-it-qat)는 비교 기준, EXAONE 3.5는 연구용 라이선스라 기준점 비교에만 쓴다.
OLLAMA_LLM_MODEL = os.getenv("OLLAMA_LLM_MODEL", "ax40light:q4km")
# 환경변수로 임베딩 모델명 분기. VRAM이 작은 서버에서는 qwen3-embedding:4b를 우선 사용한다.
OLLAMA_EMBEDDING_MODEL = os.getenv("OLLAMA_EMBEDDING_MODEL", "qwen3-embedding:4b")
OLLAMA_KEEP_ALIVE = os.getenv("OLLAMA_KEEP_ALIVE", "30m")
# 생성 결정론화: 같은 코드가 같은 평가 점수를 내도록 temperature 기본 0.0.
# RAG 결정론 앵커(17/40)의 전제다. 0이 아니면 같은 입력에도 EXAONE 답이 흔들린다.
OLLAMA_TEMPERATURE = _env_float("OLLAMA_TEMPERATURE", 0.0)
OLLAMA_EMBEDDING_WARMUP_ON_STARTUP = _env_bool("OLLAMA_EMBEDDING_WARMUP_ON_STARTUP")
# 생성 문맥(프롬프트 + 답). 4,096에서는 긴 질문의 근거가 잘렸다(2026-10-01 실측, EXAONE 27문항 중 4개).
# 근거 8개(M2 2단계, 2026-10-15): 개발셋 최대 프롬프트 9,424토큰 + 출력 512에 처음 보는 질문을 위한 여유를 둬 12,288.
OLLAMA_NUM_CTX = _env_int("OLLAMA_NUM_CTX", 12288)
# 임베딩 문맥. 생성 문맥과 따로 둔다. 서비스 전체 색인(2026-10-04)에서 임베딩하는 글 5만여 개 중
# 2,048토큰을 넘는 것은 한 PDF의 긴 청크 2개(2,098·2,124토큰)뿐이고 나머지는 1,372토큰 이하다.
# 넘는 글은 끝부분이 잘린 채 임베딩된다(청크 길이 상한은 M2). 생성 문맥을 늘려도 임베딩 모델이
# GPU 메모리를 더 차지하지 않고, 잘리지 않는 글은 문맥 크기가 벡터를 바꾸지 않는다.
OLLAMA_EMBEDDING_NUM_CTX = _env_int("OLLAMA_EMBEDDING_NUM_CTX", 2048)
OLLAMA_NUM_PREDICT = _env_int("OLLAMA_NUM_PREDICT", 512)
OLLAMA_NUM_THREAD = _env_int("OLLAMA_NUM_THREAD", 0, minimum=0) or None
# 프롬프트 토큰 수를 세는 생성 모델 토크나이저(#274). 시작할 때 모델 설정 파일(recipe.env)의 TOKENIZER_SHA256과 견주고,
# 파일이 없거나 해시가 다르면 서버가 뜨지 않는다. Docker에서는 docker-compose.yml이 모델 설정 파일을 같은 상대 위치에 붙인다.
# 생성 모델을 바꾸면 두 파일 자리를 함께 바꾼다(기본은 A.X 4.0 Light). 하나만 바꾸면 해시가 달라 뜨지 않는다
AI_SERVER_DIR = Path(__file__).resolve().parent
PROMPT_TOKENIZER_PATH = Path(
    os.getenv("AI_PROMPT_TOKENIZER_PATH") or AI_SERVER_DIR / "tokenizer" / "ax40light" / "tokenizer.json"
)
MODEL_RECIPE_PATH = Path(
    os.getenv("AI_MODEL_RECIPE_PATH") or AI_SERVER_DIR.parent / "deploy" / "models" / "ax40light" / "recipe.env"
)
PROMPT_TOKEN_COUNTER = load_prompt_token_counter(PROMPT_TOKENIZER_PATH, MODEL_RECIPE_PATH)
# 프롬프트 상한 = 문맥 길이 - 답 상한 - 채팅 틀 토큰 수(기본 설정으로 12,288 - 512 - 5 = 11,771)
PROMPT_TOKEN_LIMIT = PROMPT_TOKEN_COUNTER.prompt_limit(OLLAMA_NUM_CTX, OLLAMA_NUM_PREDICT)
CHUNK_SIZE = _env_int("CHUNK_SIZE", 800, minimum=100)
CHUNK_OVERLAP = _env_int("CHUNK_OVERLAP", 80, minimum=0)
CHUNK_MERGE_MIN_SIZE = _env_int("CHUNK_MERGE_MIN_SIZE", 300, minimum=0)
EMBEDDING_BATCH_SIZE = _env_int("EMBEDDING_BATCH_SIZE", 64)
UPLOAD_READ_CHUNK_BYTES = _env_int("UPLOAD_READ_CHUNK_BYTES", 1024 * 1024)
# 생성 모델에 넣는 근거 청크 수(M2 2단계, 2026-10-15: 5·8·10 중 채택 기준을 넘은 가장 작은 값). 백엔드·프론트 기본값과 같게 둔다.
DEFAULT_TOP_K = _env_int("AI_DEFAULT_TOP_K", 8)
# 재순위(M2 3단계, #174): 순위 융합 후보 앞 AI_RERANK_CANDIDATES개를 재순위 서버(Hugging Face TEI의 /rerank)로 다시 매긴다.
# AI_RERANKER_URL이 비면 끈다(기본). 서버가 실패하면 순위 융합 순서를 그대로 쓴다. CPU로는 질문당 20초가 넘어 GPU 서버를 전제로 한다.
RERANKER_URL = os.getenv("AI_RERANKER_URL", "").strip().rstrip("/")
RERANK_CANDIDATES = _env_int("AI_RERANK_CANDIDATES", 20)
RERANK_DOC_CHARS = _env_int("AI_RERANK_DOC_CHARS", 1200, minimum=100)
RERANK_TIMEOUT_SECONDS = _env_float("AI_RERANK_TIMEOUT_SECONDS", 10.0, minimum=0.1)
# 재순위에 넣는 글. 끄면(기본) 청크 글만, 켜면 글 앞에 문서 제목 한 줄을 붙이고, 표가 든 후보는 표 소개 글로도 매겨 높은 점수를 쓴다.
# 표가 든 청크는 앞부분이 값뿐이라 질문과 겹치는 글이 적고, 소개 글만으로는 칸 값을 볼 수 없어 둘을 함께 쓴다
RERANK_TITLE_CARD_INPUT_ENABLED = _env_bool("AI_RERANK_TITLE_CARD_INPUT_ENABLED", False)
RERANK_BATCH_SIZE = 20  # 후보마다 글이 여럿이라 재순위 서버가 한 번에 받는 수(TEI 기본 32)를 넘지 않게 나눠 보낸다
BM25_INDEX_MAX_ENTRIES = _env_int("BM25_INDEX_MAX_ENTRIES", 50000)
# Chroma에서 많은 항목을 가져올 때 한 번에 받을 수. Chroma 내부 SQLite는 한 질의의 변수 수에 한도가 있어,
# 표 사실 45,878개를 한 번에 가져오다 "too many SQL variables"로 실패했다(2026-10-04 서비스 전체 색인).
CHROMA_GET_PAGE_SIZE = _env_int("CHROMA_GET_PAGE_SIZE", 5000)
TABLE_FACT_MAX_PER_CHUNK = _env_int("TABLE_FACT_MAX_PER_CHUNK", 40)
TABLE_FACT_MAX_CHARS = _env_int("TABLE_FACT_MAX_CHARS", 420)
EMBED_TABLE_RAW_CHUNKS = _env_bool("EMBED_TABLE_RAW_CHUNKS", True)
QUERY_RETRIEVAL_CHUNKS_ENABLED = _env_bool("QUERY_RETRIEVAL_CHUNKS_ENABLED", True)
# 프롬프트 날짜 줄(ADR-0047 결정 4, #273): 맨 위 세 줄(오늘과 학년도 학기, 지금 모집 중인 입시, 직전 입시)과
# 근거 머리말 '게시: YYYY-MM-DD'(색인 메타데이터 posted_at), '학년도: YYYY'(색인 메타데이터 academic_year).
# 기본은 꺼짐 — 개발셋으로 해가 없는지 잰 뒤(ADR-0047 측정 1단계) 켠다. 오늘은 한국 시간, 평가 요청의 as_of가 있으면 그 날짜
PROMPT_DATE_LINES_ENABLED = _env_bool("AI_PROMPT_DATE_LINES_ENABLED", False)


def _term_month_settings() -> tuple[int, int]:
    """날짜 줄 계산에 쓰는 학년도 시작 월과 2학기 시작 월. 잘못된 값이면 서버가 뜨지 않게 ValueError를 낸다.
    다른 정수 설정처럼 기본값으로 되돌리지 않는다. 틀린 월로 조용히 뜨면 모든 프롬프트의 학년도가 어긋난다."""
    months = []
    for name, default in (
        ("AI_ACADEMIC_YEAR_START_MONTH", DEFAULT_ACADEMIC_YEAR_START_MONTH),
        ("AI_SECOND_SEMESTER_START_MONTH", DEFAULT_SECOND_SEMESTER_START_MONTH),
    ):
        raw_value = (os.getenv(name) or "").strip()
        try:
            months.append(int(raw_value) if raw_value else default)
        except ValueError:
            raise ValueError(f"{name}={raw_value!r} 값이 정수가 아니다") from None
    try:
        validate_term_months(*months)
    except ValueError as exc:
        raise ValueError(
            f"AI_ACADEMIC_YEAR_START_MONTH={months[0]}, AI_SECOND_SEMESTER_START_MONTH={months[1]}: {exc}"
        ) from None
    return months[0], months[1]


ACADEMIC_YEAR_START_MONTH, SECOND_SEMESTER_START_MONTH = _term_month_settings()
# 근거 블록에 청크 원문을 늘 넣는다(M2 개선 설계 A1). 기본은 꺼짐 — 지금처럼 표 검색 정보나 질문 의도 추출 정보가 있으면
# 발췌만 넣는다. 켜면 발췌 뒤에 원문 전체를 붙여, 발췌가 답 줄을 고르지 못해도 답이 프롬프트에 남는다
CONTEXT_FULL_TEXT_ENABLED = _env_bool("AI_CONTEXT_FULL_TEXT_ENABLED", False)
# 표 블록(#274, 표 읽기 입력 틀): 표 번호(table_numbers)가 있는 근거는 같은 문서의 같은 표 조각을 모아 표 전체와 표 아래 주석을
# 한 블록으로 넣는다. 켜면 표 사실 문장('표 검색 정보')과 그것을 가리키는 지시문 두 줄, 질문 의도 추출 정보의 표 조합 줄을 빼고,
# 프롬프트를 NFC로 정규화해 토큰을 센 뒤 상한을 넘을 때만 표를 줄인다. 기본은 꺼짐 — 꺼져 있으면 프롬프트가 그 전과 같다
TABLE_BLOCK_ENABLED = _env_bool("AI_TABLE_BLOCK_ENABLED", False)
# 같은 표를 합쳐 줄어든 근거 자리를 다음 순위 근거로 채운다(표 블록이 켜졌을 때만). 기본값은 단계 B 측정 뒤 정한다
TABLE_BLOCK_FILL_ENABLED = _env_bool("AI_TABLE_BLOCK_FILL_ENABLED", False)
# 검색에 표 사실 청크를 쓴다(어휘 표 사실 검색과 벡터 검색의 표 사실 결과). 끄면 원문 청크·검색 청크만 후보가 된다
TABLE_FACT_RETRIEVAL_ENABLED = _env_bool("AI_TABLE_FACT_RETRIEVAL_ENABLED", True)
# 표 소개 글 검색: 표마다 만든 소개 글을 BM25와 벡터로 찾고, 그 앞 순위를 지금 검색의 표 순위와 순위 융합해 표 후보 순위를 낸다.
# 프롬프트와 근거는 바꾸지 않고 기록과 응답의 table_candidates에만 쓴다. 기본은 꺼짐이고, 꺼져 있으면 업로드도 소개 글을 만들지 않는다
TABLE_CARD_SEARCH_ENABLED = _env_bool("AI_TABLE_CARD_SEARCH_ENABLED", False)
# 여러 해 판 한 판으로 줄이기(#339): 순위 융합 뒤 재순위 앞에서, 같은 묶음(group_key)이면서 학년도(academic_year)가 다른 판이
# 후보에 둘 이상이면 한 판의 청크만 남긴다. 질문에 그 해가 글자로 있으면 그 판, 없으면 후보 안 가장 큰 학년도. 기본은 꺼짐
EDITION_DEDUP_ENABLED = _env_bool("AI_EDITION_DEDUP_ENABLED", False)
# 소개 글에 행 이름 목록을 넣는다. 바꾸면 POST /table-cards/rebuild로 소개 글을 다시 만들어야 한다
TABLE_CARD_ROW_NAMES_ENABLED = _env_bool("AI_TABLE_CARD_ROW_NAMES_ENABLED", False)
# 지금 검색의 표 순위와 합칠 소개 글 검색의 앞 순위 수
TABLE_CARD_TOP_K = _env_int("AI_TABLE_CARD_TOP_K", 3)
# 소개 글은 모두 메모리에 두고 견준다. 이 수를 넘으면(2,560차원 벡터로 약 100MB) 검색하지 않고 기록에 이유를 남긴다
TABLE_CARD_INDEX_MAX_ENTRIES = 10000
TABLE_CARD_LOAD_PAGE_SIZE = 200  # 벡터까지 함께 받으므로 다른 조회보다 작게 나눠 받는다
TABLE_CARD_RECORD_LIMIT = 50  # 검색 단계 기록에 남기는 소개 글 검색 순위 수
SERVICE_TIMEZONE = ZoneInfo("Asia/Seoul")
# 평가 전용 제외 목록이 있을 때 벡터 검색을 늘려 받는 상한. 빼고 남은 후보가 검색 개수에 못 미치면 두 배씩 늘린다
VECTOR_EXCLUSION_MAX_RESULTS = _env_int("AI_VECTOR_EXCLUSION_MAX_RESULTS", 400)
OPENDATALOADER_JSON_TABLE_FACTS_ENABLED = _env_bool("OPENDATALOADER_JSON_TABLE_FACTS_ENABLED", False)

if CHUNK_OVERLAP >= CHUNK_SIZE:
    logger.warning(
        "CHUNK_OVERLAP=%s 값이 CHUNK_SIZE=%s 이상이라서 overlap을 0으로 조정합니다.",
        CHUNK_OVERLAP,
        CHUNK_SIZE
    )
    CHUNK_OVERLAP = 0

ollama_client = Client(host=OLLAMA_BASE_URL)

# 질의응답에 사용할 LLM. 임베딩 모델과 분리해 별도 관리
# 사고 모드는 끈다(Ollama think=false). 켜져 있으면 답 앞에 생각 글을 만들어 느려지고,
# 모델마다 기본값이 달라 같은 조건으로 비교할 수 없다.
llm = OllamaLLM(
    model=OLLAMA_LLM_MODEL,
    base_url=OLLAMA_BASE_URL,
    temperature=OLLAMA_TEMPERATURE,
    keep_alive=OLLAMA_KEEP_ALIVE,
    num_ctx=OLLAMA_NUM_CTX,
    num_predict=OLLAMA_NUM_PREDICT,
    num_thread=OLLAMA_NUM_THREAD,
    reasoning=False,
)

# 환경변수로 ChromaDB 모드 분기
# 로컬: CHROMA_HOST 미설정 시 in-process PersistentClient 사용
# Docker: CHROMA_HOST=chromadb 설정 시 서버 모드 HttpClient 사용
CHROMA_HOST = os.getenv("CHROMA_HOST")
CHROMA_PORT = int(os.getenv("CHROMA_PORT", "8000"))
if CHROMA_HOST:
    client = chromadb.HttpClient(host=CHROMA_HOST, port=CHROMA_PORT)
else:
    client = chromadb.PersistentClient(path="./chroma_db")

DOCUMENT_COLLECTION_NAME = "documents"
SOURCE_BLOCK_COLLECTION_NAME = "source_blocks"
RETRIEVAL_CHUNK_COLLECTION_NAME = "retrieval_chunks"
TABLE_CARD_COLLECTION_NAME = "table_cards"
TABLE_CARD_CHUNK_IDS_METADATA_KEY = "table_card_chunk_ids"  # 소개 글을 만든 표 조각의 청크 id
OPENDATALOADER_JSON_TABLE_FACT_SOURCE = "opendataloader_json"
OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET = 1_000_000
OPENDATALOADER_JSON_RUNTIME_TABLE_FACT_METADATA_KEYS = (
    "document_id",
    "source_block_id",
    "source_lookup_id",
    "table_fact_source",
    "table_fact_id",
    "table_fact_type",
    "table_fact_table_id",
    "table_fact_row_label",
    "table_fact_column_label",
    "table_fact_value",
    "table_fact_value_type",
    "table_fact_unit",
    "table_fact_row_index",
    "table_fact_column_index",
    "table_fact_row_header_path",
    "table_fact_column_path",
    "table_fact_header_path",
    "table_fact_caption",
    "table_fact_legend",
    "table_fact_note",
    "table_fact_confidence",
)
collection = client.get_or_create_collection(DOCUMENT_COLLECTION_NAME)
source_block_collection = client.get_or_create_collection(SOURCE_BLOCK_COLLECTION_NAME)
retrieval_chunk_collection = client.get_or_create_collection(RETRIEVAL_CHUNK_COLLECTION_NAME)
table_card_collection = client.get_or_create_collection(TABLE_CARD_COLLECTION_NAME)

_progress_lock = Lock()
_kiwi_lock = Lock()
_bm25_index_lock = Lock()
_table_fact_cache_lock = Lock()
_table_card_index_lock = Lock()
_rerank_card_cache_lock = Lock()
# 임베딩 요청을 한 줄로 세워, 질문 임베딩 직전에 Ollama가 마지막으로 계산한 글을 알 수 있게 한다(_embed_query).
_embedding_lock = Lock()
_last_embedded_text: str | None = None
# Ollama 입력 캐시를 비울 때 보내는 짧은 글. 질문의 첫 글자와 다른 것을 고른다.
EMBEDDING_CACHE_RESET_TEXTS = ("∎", "∴")
_kiwi_analyzer = None
_bm25_sparse_index = None
_table_fact_cache = None
_table_card_index = None
# 재순위에 넣는 표 소개 글: (문서 번호, 표 번호) → 글(만들 수 없는 표는 빈 글). 문서가 바뀌면 통째로 새 dict로 바꾼다
_rerank_card_cache: dict[tuple[str, int], str] = {}
_document_progress: dict[int, dict] = {}

logger.info(
    "[startup] ollama_base_url=%s llm_model=%s llm_temperature=%s embedding_model=%s keep_alive=%s embedding_warmup=%s num_ctx=%s embedding_num_ctx=%s num_predict=%s num_thread=%s chunk_size=%s chunk_overlap=%s chunk_merge_min_size=%s embedding_batch_size=%s default_top_k=%s reranker_url=%s rerank_candidates=%s bm25_index_max_entries=%s embed_table_raw_chunks=%s query_retrieval_chunks_enabled=%s opendataloader_json_table_facts_enabled=%s chroma_host=%s chroma_port=%s",
    OLLAMA_BASE_URL,
    OLLAMA_LLM_MODEL,
    OLLAMA_TEMPERATURE,
    OLLAMA_EMBEDDING_MODEL,
    OLLAMA_KEEP_ALIVE,
    OLLAMA_EMBEDDING_WARMUP_ON_STARTUP,
    OLLAMA_NUM_CTX,
    OLLAMA_EMBEDDING_NUM_CTX,
    OLLAMA_NUM_PREDICT,
    OLLAMA_NUM_THREAD or "auto",
    CHUNK_SIZE,
    CHUNK_OVERLAP,
    CHUNK_MERGE_MIN_SIZE,
    EMBEDDING_BATCH_SIZE,
    DEFAULT_TOP_K,
    RERANKER_URL or "off",
    RERANK_CANDIDATES,
    BM25_INDEX_MAX_ENTRIES,
    EMBED_TABLE_RAW_CHUNKS,
    QUERY_RETRIEVAL_CHUNKS_ENABLED,
    OPENDATALOADER_JSON_TABLE_FACTS_ENABLED,
    CHROMA_HOST or "persistent",
    CHROMA_PORT
)

# Two-Pass 청킹 설정
# 1단계: 마크다운 헤더(# ~ ######) 경계에서 분할, 헤더 경로를 메타데이터로 자동 부여
# PDF 파서가 실제 소제목을 ######로 내보내는 경우가 있어 H6까지 주제 경계로 반영한다.
_MD_HEADERS = [
    ("#", "Header 1"),
    ("##", "Header 2"),
    ("###", "Header 3"),
    ("####", "Header 4"),
    ("#####", "Header 5"),
    ("######", "Header 6"),
]
HEADER_METADATA_KEYS = tuple(header_key for _, header_key in _MD_HEADERS)
SOURCE_RESPONSE_AREA_HEADER_PATTERN = re.compile(
    r"^[\d\s,./~:·ㆍ+-]+(?:㎡|m²|M²|m2|M2|제곱미터|평)$"
)
_md_splitter = MarkdownHeaderTextSplitter(headers_to_split_on=_MD_HEADERS, strip_headers=False)

# 2단계: CHUNK_SIZE 초과 청크만 재분할. 내장 overlap은 서로 다른 헤더 구간 간 미적용 버그가
# 있으므로 0으로 두고 수동 후처리(_apply_overlap)로 대체한다.
_char_splitter = RecursiveCharacterTextSplitter(
    chunk_size=CHUNK_SIZE,
    chunk_overlap=0,
    length_function=len
)

# 허용 파일 확장자. Spring Boot DocumentFileType·관리자 화면 업로드 형식과 동기화 필요
ALLOWED_EXTENSIONS = {"pdf", "docx", "pptx", "xlsx", "hwp", "hwpx", "html", "htm"}

@app.exception_handler(RequestValidationError)
async def validation_exception_handler(request: Request, exc: RequestValidationError):
    logger.error(f"[422 DETAIL] {exc.errors()}")
    return JSONResponse(status_code=422, content={"detail": exc.errors()})


@app.get("/health")
def health():
    return {"status": "ok"}


def _load_documents(tmp_path: str, filename: str) -> list[Document]:
    """
    확장자에 따라 파서를 분기하고 LangChain Document 리스트를 반환한다.
    모든 파서가 Markdown 형태의 Document를 출력하므로 이후 청킹 코드는 동일하게 유지된다.
    """
    ext = filename.rsplit(".", 1)[-1].lower()
    if ext == "pdf":
        # opendataloader: 한글 PDF에 최적화, format="markdown"으로 구조 보존
        loader = OpenDataLoaderPDFLoader(file_path=tmp_path, format="markdown")
        documents = loader.load()
        for document in documents:
            document.page_content = _collapse_pdf_markdown_span_repeats(document.page_content)
        return documents
    if ext in TABLE_GRID_EXTENSIONS:
        # hwp/hwpx/html/docx: 표를 칸 주소·병합 수가 있는 격자로 만든 뒤 마크다운 표로 낸다(format_loaders).
        # DOCX의 Word 헤딩은 mammoth를 거쳐 그대로 ATX(#, ##)가 되어 MarkdownHeaderTextSplitter와 연동된다
        return [Document(page_content=load_table_grid_markdown(tmp_path, ext))]
    # pptx/xlsx: MarkItDown으로 Markdown 변환
    from markitdown import MarkItDown
    markdown = MarkItDown().convert(tmp_path).text_content
    return [Document(page_content=markdown)]


def _collapse_pdf_markdown_span_repeats(markdown: str) -> str:
    """PDF 마크다운 표에서 세로로 합친 칸의 숨은 글 되풀이를 한 번으로 줄인다(#290, JSON 길은 _span_row_texts).

    OpenDataLoader 마크다운은 합친 칸의 글을 첫 행에 두고 아래 행의 같은 열을 비운다. row span이 없으므로 아래 빈 칸 수를
    합친 행 수의 증거로 쓴다. 구분선 줄(|---|)은 행으로 세지 않는다.
    1. 칸 글이 덩어리 k번(k ≥ 2)이고 바로 아래 k−1행의 같은 열이 비었으면 덩어리 한 번만 남긴다.
    2. 「머리글<br><br>덩어리 n번」 칸(머리 칸과 아래 합친 칸이 붙은 칸)은 머리글만 남기고, 아래로 이어진 빈 칸 가운데
       마지막 n칸의 첫 칸에 덩어리를 둔다. 빈 칸이 n개보다 적으면 건드리지 않는다.
    """
    lines = markdown.split("\n")
    start = 0
    while start < len(lines):
        if not lines[start].lstrip().startswith("|"):
            start += 1
            continue
        end = start
        while end < len(lines) and lines[end].lstrip().startswith("|"):
            end += 1
        _collapse_markdown_table_span_repeats(lines, start, end)
        start = end
    return "\n".join(lines)


def _collapse_markdown_table_span_repeats(lines: list[str], start: int, end: int) -> None:
    """lines[start:end] 표 한 개에 _collapse_pdf_markdown_span_repeats의 두 규칙을 걸고, 바뀐 줄만 다시 쓴다."""
    line_cells = {index: _split_markdown_table_line(lines[index]) for index in range(start, end)}
    row_lines = [index for index in range(start, end) if not _is_markdown_separator_cells(line_cells[index])]
    rows = [line_cells[index] for index in row_lines]
    changed: set[int] = set()

    def blank_run_below(row: int, column: int) -> int:
        count = 0
        while row + count + 1 < len(rows):
            below = rows[row + count + 1]
            if column >= len(below) or below[column].strip():
                break
            count += 1
        return count

    for row, cells in enumerate(rows):
        for column, cell in enumerate(cells):
            if not cell.strip():
                continue
            head, separator, tail = cell.rpartition("<br><br>")
            if separator and head.strip():
                blanks = blank_run_below(row, column)
                for times in range(min(len(tail.split()), blanks), 1, -1):
                    unit = repeated_unit(tail, times)
                    if unit is None:
                        continue
                    cells[column] = head
                    rows[row + 1 + blanks - times][column] = unit
                    changed.update({row, row + 1 + blanks - times})
                    break
                continue
            blanks = blank_run_below(row, column)
            if not blanks:
                continue
            # 가장 잘게 나눈 덩어리의 되풀이 수 k를 보고, 아래 빈 칸이 k−1개보다 적으면 건드리지 않는다
            for times in range(len(cell.split()), 1, -1):
                unit = repeated_unit(cell, times)
                if unit is None:
                    continue
                if blanks >= times - 1:
                    cells[column] = unit
                    changed.add(row)
                break
    for row in changed:
        index = row_lines[row]
        indent = lines[index][: len(lines[index]) - len(lines[index].lstrip())]
        lines[index] = indent + "|" + "|".join(rows[row]) + "|"


def _split_markdown_table_line(line: str) -> list[str]:
    """「|가|나| |」 → ["가", "나", " "]. 칸 안 공백은 그대로 둔다(바뀌지 않은 칸을 다시 쓸 때 원래 모양을 지키려고)."""
    body = line.strip()
    if body.startswith("|"):
        body = body[1:]
    if body.endswith("|"):
        body = body[:-1]
    return body.split("|")


def _is_markdown_separator_cells(cells: list[str]) -> bool:
    return all(cell.strip() and set(cell.strip()) <= set("-:") for cell in cells)


def _load_opendataloader_json_documents(tmp_path: str, filename: str) -> list[Document]:
    """PDF를 OpenDataLoader JSON 구조 문서로 추가 로딩한다."""
    ext = filename.rsplit(".", 1)[-1].lower()
    if ext != "pdf" or not OPENDATALOADER_JSON_TABLE_FACTS_ENABLED:
        return []

    loader = OpenDataLoaderPDFLoader(file_path=tmp_path, format="json")
    return loader.load()


def _normalize_text(text: str) -> str:
    """
    opendataloader 아티팩트 제거: 한글 문장 중간에 삽입되는 과도한 개행을 정규화한다.
    MarkItDown 출력(DOCX·PPTX·XLSX)에도 같은 정규화를 적용하며 무해하다.
    """
    # 한글 사이 3개 이상 개행 제거 (파서 버그로 삽입되는 아티팩트)
    text = re.sub(r'([가-힣])\n{3,}([가-힣])', r'\1\2', text)
    # 페이지 경계의 과도한 개행 정규화 (삼중 이상 → 이중)
    text = re.sub(r'\n{3,}', '\n\n', text)
    return text


def _compact_for_page_match(text: str) -> str:
    """
    페이지 추정을 위해 공백을 제거한 비교용 문자열을 만든다.
    청킹 과정에서 개행과 공백이 정규화되어도 원본 페이지와 매칭할 수 있게 한다.
    """
    return re.sub(r'\s+', '', text)


def _build_page_lookup(raw_docs: list[Document]) -> list[dict]:
    """
    원본 로더가 제공한 페이지 metadata를 검색 가능한 형태로 보존한다.
    PDF는 OpenDataLoader가 page metadata를 제공하고, DOCX/PPTX/XLSX는 페이지 개념이 없으므로 제외된다.
    """
    page_lookup: list[dict] = []
    for doc in raw_docs:
        page = doc.metadata.get("page")
        if page is None:
            continue

        try:
            page_number = int(page)
        except (TypeError, ValueError):
            continue

        normalized_content = _compact_for_page_match(_normalize_text(doc.page_content))
        if normalized_content:
            page_lookup.append({
                "page": page_number,
                "content": normalized_content,
            })

    return page_lookup


def _sample_page_match_snippets(text: str) -> list[str]:
    """
    청크의 앞/중간/뒤 일부를 뽑아 원본 페이지와 비교한다.
    수동 overlap 때문에 앞부분이 이전 페이지에 걸칠 수 있어 여러 구간을 함께 사용한다.
    """
    compacted = _compact_for_page_match(text)
    if not compacted:
        return []

    snippet_size = min(120, len(compacted))
    starts = {0, max(0, (len(compacted) - snippet_size) // 2), max(0, len(compacted) - snippet_size)}

    snippets: list[str] = []
    for start in sorted(starts):
        snippet = compacted[start:start + snippet_size]
        if len(snippet) >= 8:
            snippets.append(snippet)

    return snippets


def _resolve_page_range(content: str, page_lookup: list[dict]) -> tuple[int | None, int | None]:
    """
    청크 내용이 어느 원본 페이지에 포함되는지 추정한다.
    여러 페이지에 걸친 overlap 청크는 page_start/page_end 범위로 반환한다.
    """
    if not page_lookup:
        return None, None

    snippets = _sample_page_match_snippets(content)
    if not snippets:
        return None, None

    matched_pages = set()
    for page in page_lookup:
        page_content = page["content"]
        if any(snippet in page_content for snippet in snippets):
            matched_pages.add(page["page"])

    if not matched_pages:
        return None, None

    return min(matched_pages), max(matched_pages)


def _normalize_loaded_documents(raw_docs: list[Document]) -> list[Document]:
    """로더가 반환한 Document의 본문은 정규화하되 metadata는 보존한다."""
    return [
        Document(page_content=_normalize_text(doc.page_content), metadata=dict(doc.metadata))
        for doc in raw_docs
        if doc.page_content and doc.page_content.strip()
    ]


def _has_page_metadata(docs: list[Document]) -> bool:
    """PDF처럼 page metadata가 있는 Document 목록인지 확인한다."""
    return any(doc.metadata.get("page") is not None for doc in docs)


def _update_active_headers(active_headers: dict[str, str], chunk_metadata: dict) -> None:
    """페이지가 바뀌어도 직전 Markdown header 경로를 이어가기 위해 현재 chunk의 header를 반영한다."""
    for level in range(1, 7):
        key = f"Header {level}"
        value = str(chunk_metadata.get(key, "")).strip()
        if not value:
            continue
        if section_path_component_is_suspect(value):
            continue

        active_headers[key] = value
        for lower_level in range(level + 1, 7):
            active_headers.pop(f"Header {lower_level}", None)


def _clean_chunk_header_metadata(chunk_metadata: dict) -> dict:
    """표 값처럼 보이는 Markdown header metadata는 청크 제목 경로에서 제외한다."""
    cleaned = dict(chunk_metadata)
    for level in range(1, 7):
        key = f"Header {level}"
        value = str(cleaned.get(key, "")).strip()
        if value and section_path_component_is_suspect(value):
            cleaned.pop(key, None)
    return cleaned


def _split_loaded_documents(docs: list[Document], notes_ledger: NotesLedger | None = None) -> list[Document]:
    """
    로더 Document를 청킹한다.
    PDF는 page metadata를 가진 raw Document를 페이지별 구조 범위로 사용하고,
    DOCX/PPTX/XLSX처럼 page 개념이 없는 문서는 기존처럼 전체 Markdown을 청킹한다.
    주석 대장(notes_ledger, #337)이 있으면 표 청크에 기호 규칙으로 주석을 옮기지 않는다(대장 주석은 표 번호를 매긴 뒤 복사한다).
    """
    if not _has_page_metadata(docs):
        full_text = "\n".join(doc.page_content for doc in docs)
        return _two_pass_split(full_text, notes_ledger)

    split_docs: list[Document] = []
    active_headers: dict[str, str] = {}
    for raw_doc in docs:
        page_chunks = _two_pass_split(raw_doc.page_content, notes_ledger)
        for chunk in page_chunks:
            chunk_metadata = _clean_chunk_header_metadata(chunk.metadata)
            _update_active_headers(active_headers, chunk_metadata)
            metadata = dict(raw_doc.metadata)
            metadata.update(active_headers)
            metadata.update(chunk_metadata)
            split_docs.append(Document(page_content=chunk.page_content, metadata=metadata))

    return split_docs


def _two_pass_split(full_text: str, notes_ledger: NotesLedger | None = None) -> list[Document]:
    """
    Two-Pass 청킹: MarkdownHeaderTextSplitter → RecursiveCharacterTextSplitter.

    1단계: 헤더 경계에서 분할해 헤더 경로 메타데이터를 부여한다.
    2단계: CHUNK_SIZE 초과 청크만 char_splitter로 재분할한다.
           split_documents()는 부모 Document의 metadata를 자식에게 복사하므로
           1단계 헤더 메타데이터가 유지된다.
    """
    header_chunks = _md_splitter.split_text(full_text)

    result: list[Document] = []
    for doc in header_chunks:
        pieces = _split_section_by_tables(doc, notes_ledger)
        if pieces is not None:
            result.extend(pieces)
        elif len(doc.page_content) > CHUNK_SIZE:
            sub_docs = _split_large_chunk_preserving_tables(doc)
            result.extend(sub_docs)
        else:
            result.append(doc)

    for doc in result:
        doc.metadata["block_type"] = _chunk_block_type(doc.page_content)
    return result


# 표 청크에 함께 넣는 표 바로 앞 줄의 글자 수 한도(공백을 지운 글자, 제목 줄과 주석 줄 제외)
TABLE_CHUNK_CAPTION_MAX_CHARS = 50


def _chunk_block_type(text: str) -> str:
    """청크 종류. 표 번호 규칙과 같은 표(두 행·두 열 이상)가 들었으면 table, 아니면 text(#331)."""
    return "table" if has_table_rows(text) else "text"


# 글자 없는 제목 줄(#만 있는 줄). PDF 파서가 표 뒤 주석을 이 줄 사이에 두는 일이 있어 주석 범위의 경계로 보지 않는다(#335)
_EMPTY_HEADING_LINE = re.compile(r"^\s*#+\s*$")


def _closes_note_range(line: str) -> bool:
    """표 뒤 주석 범위를 닫는 제목 줄인가. 글자 있는 제목 줄만 닫는다(표로 보는 덩어리는 호출하는 쪽이 본다, #335)."""
    return bool(TABLE_BLOCK_HEADING.match(line)) and not _EMPTY_HEADING_LINE.match(line)


def _table_line_runs(lines: list[str]) -> list[tuple[int, int]]:
    """표 줄이 이어진 덩어리 가운데 표로 보는 것(두 행·두 열 이상)의 (시작, 끝) 줄 번호. 끝은 마지막 표 줄 다음."""
    runs: list[tuple[int, int]] = []
    index = 0
    while index < len(lines):
        if TABLE_ROW_LINE.match(lines[index]):
            end = index
            while end < len(lines) and TABLE_ROW_LINE.match(lines[end]):
                end += 1
            if has_table_rows("\n".join(lines[index:end])):
                runs.append((index, end))
            index = end
        else:
            index += 1
    return runs


def _split_section_by_tables(doc: Document, notes_ledger: NotesLedger | None = None) -> list[Document] | None:
    """제목 구간 하나를 길이와 상관없이 표 청크와 글 청크로 나눈다(#331). 표가 없으면 None(기존 나누기를 쓴다).

    표 청크에 함께 넣는 글은 셋뿐이다: 그 표가 속한 가장 가까운 제목 줄, 표 바로 앞 짧은 줄(공백을 지운 글자 수 합이
    TABLE_CHUNK_CAPTION_MAX_CHARS 이하인 데까지), 표 뒤 주석(근거 블록 조립의 주석 규칙과 범위: 다음 표나 제목 줄 전까지의
    주석 표시 줄과 그 표의 기호 범례 줄).
    표 앞 짧은 줄은 표 청크에 복사하고 글 청크에도 남긴다(글 청크가 잘리지 않게, #333). 표 앞 글이 그 짧은 줄뿐이면 글 청크를 만들지 않는다.
    표에 바로 이어진 주석은 표 청크로 옮기고, 글 줄 뒤에 떨어진 주석은 표 청크에 복사하고 글 청크에도 남긴다(#333).
    나머지 글은 글 청크다. 제목 줄만 남는 글 청크는 만들지 않는다(제목 줄은 표 청크에 있다).
    CHUNK_SIZE를 넘는 표는 지금처럼 행 묶음으로 나누고 조각마다 머리 줄을 되풀이하며, 앞 줄은 첫 조각에, 주석은 끝 조각에 붙인다.
    주석 대장(notes_ledger)이 있으면 표 뒤 주석을 옮기지도 복사하지도 않는다. 표 뒤 글은 모두 글 청크에 남는다(#337).
    """
    lines = doc.page_content.split("\n")
    runs = _table_line_runs(lines)
    if not runs:
        return None

    out: list[Document] = []

    def text_piece(piece_lines: list[str]) -> None:
        body = [line for line in piece_lines if line.strip()]
        if not body or all(TABLE_BLOCK_HEADING.match(line) for line in body):
            return
        text = "\n".join(piece_lines).strip()
        piece = Document(page_content=text, metadata=dict(doc.metadata))
        out.extend(_split_large_chunk_preserving_tables(piece) if len(text) > CHUNK_SIZE else [piece])

    position = 0
    run_starts = {start for start, _ in runs}
    for start, end in runs:
        heading = next((lines[index] for index in range(start - 1, -1, -1) if _closes_note_range(lines[index])), "")
        # 표 바로 앞 짧은 줄: 제목 줄이나 앞 표에 닿기 전까지, 글자 수 한도 안에서
        caption_start, caption_chars = start, 0
        for index in range(start - 1, position - 1, -1):
            line = lines[index]
            if not line.strip():
                continue
            if TABLE_BLOCK_HEADING.match(line):
                break
            caption_chars += len(squash_table_text(line))
            if caption_chars > TABLE_CHUNK_CAPTION_MAX_CHARS:
                break
            caption_start = index
        # 표 뒤 주석: 근거 블록 조립과 같은 범위(다음 표나 글자 있는 제목 줄 전까지)의 주석 표시 줄과 범례 줄.
        # 표가 아닌 표 줄 모양(한 칸 상자 등)은 글로 보고, 글자 없는 제목 줄은 건너뛴다(#335).
        # 주석이 아닌 글 줄이 나오기 전까지(notes_end)는 표 청크로 옮기고, 그 뒤의 주석 줄은 복사한다
        legends = table_legend_lines(lines, end, table_marker_symbols(lines[start:end]))
        notes_end = end
        notes: list[str] = []
        moving = True
        # 주석 대장이 있으면 주석 범위를 비운다: 표 뒤 글은 모두 글 청크에 남고 주석은 대장으로 복사한다(#337)
        note_range_end = len(lines) if notes_ledger is None else end
        for index in range(end, note_range_end):
            line = lines[index]
            if not line.strip() or _EMPTY_HEADING_LINE.match(line):
                continue
            if index in run_starts or _closes_note_range(line):
                break
            if index in legends or is_table_note_line(line):
                notes.append(line)
                if moving:
                    notes_end = index + 1
            else:
                moving = False

        # 표 앞 짧은 줄은 복사한다: 앞 글에 짧은 줄 말고 남는 글이 있으면 글 청크는 짧은 줄까지 갖는다
        before = [line for line in lines[position:caption_start] if line.strip()]
        if any(not TABLE_BLOCK_HEADING.match(line) for line in before):
            text_piece(lines[position:start])
        prefix = [line for line in lines[caption_start:start] if line.strip()]
        if heading and heading not in prefix:
            prefix.insert(0, heading)
        table_text = "\n".join(lines[start:end])
        table_pieces = (
            _split_table_block(table_text, doc.metadata) if len(table_text) > CHUNK_SIZE
            else [Document(page_content=table_text, metadata=dict(doc.metadata))]
        )
        for number, piece in enumerate(table_pieces):
            piece_lines = piece.page_content.split("\n")
            if number == 0:
                piece_lines = prefix + piece_lines
            if number == len(table_pieces) - 1:
                piece_lines = piece_lines + notes
            out.append(Document(page_content="\n".join(piece_lines).strip(), metadata=dict(doc.metadata)))
        position = notes_end

    text_piece(lines[position:])
    return out


def _combine_chunk_documents(docs: list[Document]) -> Document:
    """
    인접한 짧은 청크를 하나로 합친다.
    서로 다른 헤더 metadata가 섞이면 공통으로 같은 값만 유지해 위치 정보를 과장하지 않는다.
    """
    page_content = "\n\n".join(doc.page_content for doc in docs if doc.page_content)
    common_metadata: dict = {}
    if docs:
        first_metadata = docs[0].metadata
        for key, value in first_metadata.items():
            if all(doc.metadata.get(key) == value for doc in docs[1:]):
                common_metadata[key] = value

    common_metadata["merged_chunk_count"] = len(docs)
    if any(doc.metadata.get("block_type") == "table" for doc in docs):
        common_metadata["block_type"] = "table"
    return Document(page_content=page_content, metadata=common_metadata)


def _header_signature(doc: Document) -> tuple[str, ...]:
    """청크의 상위 Markdown header 경로를 짧은 청크 병합 경계 판단용 tuple로 반환한다."""
    return tuple(str(doc.metadata.get(f"Header {level}", "")) for level in range(1, 4))


def _chunk_block_signature(doc: Document) -> str:
    """짧은 청크 병합 시 표와 일반 문단이 섞이지 않도록 block 성격을 반환한다."""
    if doc.metadata.get("block_type") == "table":
        return "table"
    return "text"


def _normalize_line_for_dedupe(line: str) -> str:
    """연속 중복 판단을 위해 line 내부 공백을 정규화한다."""
    return re.sub(r"\s+", " ", line).strip()


def _is_markdown_table_separator(line: str) -> bool:
    """Markdown table 구분선인지 확인한다."""
    stripped = line.strip()
    if "|" not in stripped or "-" not in stripped:
        return False
    cells = [cell.strip() for cell in stripped.strip("|").split("|")]
    return bool(cells) and all(re.fullmatch(r":?-{3,}:?", cell or "") for cell in cells)


def _is_markdown_table_row(line: str) -> bool:
    """Markdown table row 형태인지 확인한다."""
    stripped = line.strip()
    return stripped.startswith("|") and stripped.endswith("|") and stripped.count("|") >= 2


def _first_non_empty_line(text: str) -> str:
    """텍스트에서 첫 번째 비어 있지 않은 line을 반환한다."""
    for line in text.splitlines():
        if line.strip():
            return line.strip()
    return ""


def _starts_with_table_body_row(text: str) -> bool:
    """청크가 table header 없이 table body row로 시작하는지 확인한다."""
    first_line = _first_non_empty_line(text)
    return bool(first_line) and _is_markdown_table_row(first_line) and not _is_markdown_table_separator(first_line)


def _has_table_header_block_at_start(text: str) -> bool:
    """청크 시작부에 Markdown table header block이 이미 있는지 확인한다."""
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    return len(lines) >= 2 and _is_markdown_table_row(lines[0]) and _is_markdown_table_separator(lines[1])


def _starts_with_same_table_header_block(text: str, header_block: str) -> bool:
    """텍스트 시작부가 주어진 table header block과 같은지 확인한다."""
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    header_lines = [line.strip() for line in header_block.splitlines() if line.strip()]
    if len(lines) < 2 or len(header_lines) < 2:
        return False
    return (
        _normalize_line_for_dedupe(lines[0]) == _normalize_line_for_dedupe(header_lines[0])
        and _normalize_line_for_dedupe(lines[1]) == _normalize_line_for_dedupe(header_lines[1])
    )


def _find_active_table_header_block(text: str) -> str:
    """
    이전 청크 끝까지 이어지는 table의 마지막 header block을 찾는다.
    header 뒤에 일반 문단이 나오면 이미 끝난 표로 보고 carry-forward하지 않는다.
    """
    lines = text.splitlines()
    last_header_block = ""

    for index in range(len(lines) - 1):
        if not (_is_markdown_table_row(lines[index]) and _is_markdown_table_separator(lines[index + 1])):
            continue

        has_body_row = False
        has_non_table_after_header = False
        for tail_line in lines[index + 2:]:
            if not tail_line.strip():
                continue
            if _is_markdown_table_row(tail_line) or _is_markdown_table_separator(tail_line):
                has_body_row = has_body_row or not _is_markdown_table_separator(tail_line)
                continue
            has_non_table_after_header = True
            break

        if has_body_row and not has_non_table_after_header:
            last_header_block = f"{lines[index].strip()}\n{lines[index + 1].strip()}"

    return last_header_block


def _select_table_header_overlap(previous_text: str, current_text: str) -> str:
    """표가 청크 경계에서 이어질 때 다음 청크 앞에 붙일 table header block을 선택한다."""
    if not _starts_with_table_body_row(current_text) or _has_table_header_block_at_start(current_text):
        return ""
    return _find_active_table_header_block(previous_text)


def _contains_table_block_near_start(text: str, max_lines: int = 12) -> bool:
    """청크 시작부에 표 block이 있는지 확인한다."""
    lines = [line.strip() for line in text.splitlines() if line.strip()][:max_lines]
    table_rows = 0
    for index, line in enumerate(lines):
        if _is_markdown_table_row(line):
            table_rows += 1
        next_line_is_separator = (
            index + 1 < len(lines)
            and _is_markdown_table_row(line)
            and _is_markdown_table_separator(lines[index + 1])
        )
        if next_line_is_separator:
            return True
    return table_rows >= 3


def _is_table_like_document(doc: Document) -> bool:
    """표 청크인가. 나누기에서 모든 청크에 block_type을 단다(#331)."""
    return doc.metadata.get("block_type") == "table"


def _select_notes_from_start(table_text: str, text: str) -> str:
    """표 뒤 글의 표 주석 줄. 근거 블록 조립의 주석 규칙과 범위(표나 글자 있는 제목 줄 전까지의 주석 표시 줄, 그 표의 기호 범례 줄)를 쓴다.

    표가 아닌 표 줄 모양(한 칸 상자 등)은 범위를 닫지 않고, 글자 없는 제목 줄은 건너뛴다(#331, #333, #335).
    """
    lines = text.split("\n")
    legends = table_legend_lines(lines, 0, table_marker_symbols(table_text.split("\n")))
    run_starts = {start for start, _ in _table_line_runs(lines)}
    selected: list[str] = []
    for index, line in enumerate(lines):
        if not line.strip() or _EMPTY_HEADING_LINE.match(line):
            continue
        if index in run_starts or _closes_note_range(line):
            break
        if index in legends or is_table_note_line(line):
            selected.append(line.strip())
    return "\n".join(selected)


def _select_following_table_context(docs: list[Document], index: int) -> str:
    """연속된 표 청크 뒤 글 청크의 첫머리 주석을 현재 표 청크에 붙일 글로 고른다(쪽을 넘어 표 뒤에 오는 주석)."""
    if not _is_table_like_document(docs[index]):
        return ""

    next_index = index + 1
    while next_index < len(docs) and _is_table_like_document(docs[next_index]):
        next_index += 1

    if next_index >= len(docs):
        return ""
    return _select_notes_from_start(docs[index].page_content, docs[next_index].page_content)


def _is_markdown_table_line(line: str) -> bool:
    """Markdown table row 또는 separator line인지 확인한다."""
    stripped = line.strip()
    return _is_markdown_table_row(stripped) or _is_markdown_table_separator(stripped)


def _split_markdown_table_blocks(text: str) -> list[tuple[str, str]]:
    """Markdown 본문을 text/table block으로 나눈다."""
    blocks: list[tuple[str, str]] = []
    current_type: str | None = None
    current_lines: list[str] = []

    def flush() -> None:
        nonlocal current_type, current_lines
        if current_type and any(line.strip() for line in current_lines):
            blocks.append((current_type, "\n".join(current_lines).strip()))
        current_type = None
        current_lines = []

    for line in text.splitlines():
        line_type = "table" if _is_markdown_table_line(line) else "text"
        if current_type is None:
            current_type = line_type
        if line_type != current_type and line.strip():
            flush()
            current_type = line_type
        current_lines.append(line)

    flush()
    return blocks


def _document_with_metadata(page_content: str, metadata: dict, **extra_metadata) -> Document:
    """본문과 metadata를 함께 가진 Document를 만든다."""
    merged_metadata = dict(metadata)
    merged_metadata.update(extra_metadata)
    return Document(page_content=page_content, metadata=merged_metadata)


def _split_markdown_cells(line: str) -> list[str]:
    """Markdown table row를 cell 목록으로 분해한다."""
    stripped = line.strip()
    if stripped.startswith("|"):
        stripped = stripped[1:]
    if stripped.endswith("|"):
        stripped = stripped[:-1]
    return [_clean_table_cell(cell) for cell in stripped.split("|")]


def _clean_table_cell(cell: str) -> str:
    """표 cell 내부의 HTML 줄바꿈과 불필요한 공백을 정리한다."""
    cleaned = re.sub(r"<br\s*/?>", " ", cell, flags=re.IGNORECASE)
    cleaned = re.sub(r"<[^>]+>", " ", cleaned)
    cleaned = cleaned.replace("&nbsp;", " ")
    cleaned = re.sub(r"\s+", " ", cleaned)
    return cleaned.strip()


def _is_empty_table_cell(cell: str) -> bool:
    """Markdown 파싱 과정에서 생긴 빈 cell인지 확인한다."""
    return not cell or cell in {"-", "–", "—"} or bool(re.fullmatch(r"[-–—]+", cell))


def _normalize_table_symbol(symbol: str) -> str:
    """범례 symbol 표기를 정리한다."""
    return re.sub(r"\s+", "", symbol.strip())


def _extract_table_legends(text: str) -> dict[str, str]:
    """표 주변의 '기호 표시: 의미' 형태 범례를 추출한다."""
    legends: dict[str, str] = {}
    symbol_pattern = r"([♣■□◆◇◈●○◎△▲▣★☆※]+)"
    for raw_line in text.splitlines():
        line = re.sub(r"^[-*ㆍ·]\s*", "", raw_line.strip())
        if not line or "표시" not in line:
            continue

        match = re.search(symbol_pattern + r"\s*표시\s*[:：]?\s*(.+)", line)
        if not match:
            continue

        symbol = _normalize_table_symbol(match.group(1))
        description = match.group(2).strip()
        if not symbol or not description:
            continue
        legends[symbol] = description

    return legends


def _extract_table_caption(text: str, metadata: dict) -> str:
    """표 fact에 붙일 문서 내 표 제목 또는 섹션 경로를 찾는다."""
    caption_candidates: list[str] = []
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped:
            continue
        if _is_markdown_table_line(stripped):
            break
        if stripped.startswith("######"):
            caption_candidates.append(stripped.lstrip("#").strip())
            continue
        if re.match(r"^(표|Table)\s*\d", stripped, flags=re.IGNORECASE):
            caption_candidates.append(stripped)
            continue
        if (
            len(stripped) <= 80
            and not stripped.startswith("- ※")
            and not stripped.endswith(">")
            and len(re.findall(r"\d{4}\.\d", stripped)) < 2
        ):
            caption_candidates.append(stripped.lstrip("- ").strip())

    if caption_candidates:
        return caption_candidates[-1]

    header_path = _format_header_path(metadata)
    return header_path or "문서 표"


def _parse_markdown_table(block_text: str) -> tuple[list[list[str]], list[list[str]]]:
    """Markdown table block에서 header row와 body row를 분리한다."""
    lines = [line.strip() for line in block_text.splitlines() if _is_markdown_table_line(line)]
    if len(lines) < 2:
        return [], []

    separator_index = next((index for index, line in enumerate(lines) if _is_markdown_table_separator(line)), -1)
    if separator_index <= 0:
        return [], []

    header_rows = [_split_markdown_cells(line) for line in lines[:separator_index]]
    body_rows = [_split_markdown_cells(line) for line in lines[separator_index + 1:]]
    column_count = max((len(row) for row in header_rows + body_rows), default=0)
    if column_count == 0:
        return [], []

    padded_headers = [row + [""] * (column_count - len(row)) for row in header_rows]
    padded_body = [row + [""] * (column_count - len(row)) for row in body_rows]
    return padded_headers, padded_body


def _is_probable_subheader_row(row: list[str], header_rows: list[list[str]] | None = None) -> bool:
    """본문 첫 줄이 실제 데이터가 아니라 병합 header 보강 row인지 추정한다."""
    if header_rows and not any(
        _is_empty_table_cell(cell)
        for header_row in header_rows
        for cell in header_row
    ):
        return False

    non_empty_cells = [cell for cell in row if not _is_empty_table_cell(cell)]
    if len(non_empty_cells) < 2:
        return False
    if any(re.search(r"\d", cell) for cell in non_empty_cells):
        return False
    if any(len(cell) > 24 or len(cell.split()) >= 4 for cell in non_empty_cells):
        return False
    return True


def _compose_column_labels(header_rows: list[list[str]], subheader_row: list[str] | None = None) -> list[str]:
    """다중 header row와 보강 header row를 합쳐 column label을 만든다."""
    if not header_rows:
        return []

    column_count = len(header_rows[0])
    labels: list[str] = []
    last_seen_by_depth = [""] * len(header_rows)

    for column_index in range(column_count):
        parts: list[str] = []
        for depth, header_row in enumerate(header_rows):
            cell = header_row[column_index] if column_index < len(header_row) else ""
            if not _is_empty_table_cell(cell):
                last_seen_by_depth[depth] = cell
            value = last_seen_by_depth[depth]
            if value and value not in parts:
                parts.append(value)

        if subheader_row and column_index < len(subheader_row):
            subheader = subheader_row[column_index]
            if not _is_empty_table_cell(subheader) and subheader not in parts:
                parts.append(subheader)

        labels.append(" ".join(parts).strip() or f"열 {column_index + 1}")

    return labels


def _select_row_subject(row: list[str], column_labels: list[str]) -> tuple[str, list[str]]:
    """행 fact의 주어와 앞쪽 식별 cell 설명을 만든다."""
    descriptors: list[str] = []
    subject = ""
    preferred_subject = ""
    preferred_subject_label = ""
    for index, cell in enumerate(row):
        if _is_empty_table_cell(cell):
            continue
        label = column_labels[index] if index < len(column_labels) else f"열 {index + 1}"
        descriptors.append(f"{label}={cell}")
        if (
            any(keyword in label for keyword in ("모집단위", "학과", "항목", "요소", "구분", "전형", "프로젝트 유형"))
            and not re.fullmatch(r"[\d.,]+", cell)
        ):
            normalized_label = re.sub(r"\s+", "", label)
            if not preferred_subject:
                preferred_subject = cell
                preferred_subject_label = normalized_label
            elif normalized_label == preferred_subject_label:
                preferred_subject = cell
        if not subject and not re.fullmatch(r"[\d.,]+", cell):
            subject = cell
        if len(descriptors) >= 3:
            break

    return preferred_subject or subject or "해당 행", descriptors


def _build_symbol_facts(caption: str, row: list[str], column_labels: list[str], legends: dict[str, str]) -> list[str]:
    """범례 기호가 들어간 행을 검색 가능한 fact 문장으로 바꾼다."""
    facts: list[str] = []
    if not legends:
        return facts

    subject, descriptors = _select_row_subject(row, column_labels)
    row_text = " ".join(cell for cell in row if cell)
    descriptor_text = ", ".join(descriptors)
    for symbol, description in legends.items():
        if symbol not in row_text:
            continue
        fact = f"{caption}: {subject} 행에는 {symbol} 표시가 있으며, {symbol} 표시는 {description}를 의미한다."
        if descriptor_text:
            fact = f"{fact} 행 정보: {descriptor_text}."
        facts.append(fact)

    return facts


def _build_matrix_facts(caption: str, row: list[str], column_labels: list[str]) -> list[str]:
    """행/열/값 관계가 있는 표를 cell 단위 fact로 바꾼다."""
    facts: list[str] = []
    subject, descriptors = _select_row_subject(row, column_labels)
    descriptor_text = ", ".join(descriptor for descriptor in descriptors if not re.search(r"=[\d.,]+$", descriptor))

    for index, value in enumerate(row):
        if index >= len(column_labels) or _is_empty_table_cell(value):
            continue
        if index < 2:
            continue
        column_label = column_labels[index]
        if not column_label or column_label.startswith("열 "):
            continue
        fact = f"{caption}: {subject}의 {column_label} 값은 {value}이다."
        if descriptor_text:
            fact = f"{fact} 행 정보: {descriptor_text}."
        facts.append(fact)

    return facts


def _clean_table_subject(subject: str) -> str:
    """검색 fact의 행 주어에서 범례 기호를 제거한다."""
    return re.sub(r"\s*[♣■◈◆◇□●○▲△★☆]\s*", "", subject).strip() or subject.strip()


def _should_generate_matrix_facts(column_labels: list[str]) -> bool:
    """등급/단계 열을 가진 매트릭스 표인지 보수적으로 판단한다."""
    matrix_keywords = ("매우 낮음", "낮음", "정상", "높음", "매우 높음", "극히 높음")
    if any(any(keyword in label for keyword in matrix_keywords) for label in column_labels):
        return True
    return False


def _build_row_legend_pairs(row: list[str], legends: dict[str, str]) -> list[str]:
    """행 안의 범례 기호와 표 주변 범례 설명을 key=value 형태로 만든다."""
    if not legends:
        return []

    row_text = " ".join(cell for cell in row if cell)
    pairs: list[str] = []
    for symbol, description in legends.items():
        if symbol in row_text:
            pairs.append(f"{symbol} 표시={description}")
    return pairs


def _build_row_summary_fact(caption: str, row: list[str], column_labels: list[str], legends: dict[str, str] | None = None) -> str:
    """표의 한 행을 key=value 형태의 검색 가능한 문장으로 만든다."""
    pairs: list[str] = _build_row_legend_pairs(row, legends or {})
    subject, _ = _select_row_subject(row, column_labels)
    subject = _clean_table_subject(subject)
    for index, value in enumerate(row):
        if _is_empty_table_cell(value):
            continue
        label = column_labels[index] if index < len(column_labels) else f"열 {index + 1}"
        if label.startswith("열 "):
            continue
        pairs.append(f"{label}={value}")

    if not pairs:
        return ""
    return f"{caption}: {subject} 행 정보는 {'; '.join(pairs)}이다."


def _truncate_table_fact(fact: str) -> str:
    """너무 긴 fact는 임베딩 품질과 토큰 비용을 위해 잘라낸다."""
    normalized = re.sub(r"\s+", " ", fact).strip()
    if len(normalized) <= TABLE_FACT_MAX_CHARS:
        return normalized
    return normalized[:TABLE_FACT_MAX_CHARS].rstrip() + "..."


def _extract_table_facts(text: str, metadata: dict) -> list[str]:
    """Markdown 표에서 원본 청크와 별도로 색인할 구조화 fact를 생성한다."""
    legends = _extract_table_legends(text)
    caption = _extract_table_caption(text, metadata)
    facts: list[str] = []
    seen: set[str] = set()

    def append_fact(fact: str) -> None:
        if len(facts) >= TABLE_FACT_MAX_PER_CHUNK:
            return
        normalized = _truncate_table_fact(fact)
        if not normalized or normalized in seen:
            return
        seen.add(normalized)
        facts.append(normalized)

    for block_type, block_text in _split_markdown_table_blocks(text):
        if block_type != "table":
            continue

        header_rows, body_rows = _parse_markdown_table(block_text)
        if not header_rows or not body_rows:
            continue

        subheader_row = body_rows[0] if body_rows and _is_probable_subheader_row(body_rows[0], header_rows) else None
        data_rows = body_rows[1:] if subheader_row else body_rows
        column_labels = _compose_column_labels(header_rows, subheader_row)
        generate_matrix_facts = _should_generate_matrix_facts(column_labels)
        previous_values: dict[int, str] = {}
        table_facts: list[str] = []

        for row in data_rows:
            if not any(not _is_empty_table_cell(cell) for cell in row):
                continue

            filled_row = list(row)
            for index in range(min(2, len(filled_row))):
                if _is_empty_table_cell(filled_row[index]) and previous_values.get(index):
                    filled_row[index] = previous_values[index]
                elif not _is_empty_table_cell(filled_row[index]):
                    previous_values[index] = filled_row[index]

            row_summary = _build_row_summary_fact(caption, filled_row, column_labels, legends)
            if row_summary:
                table_facts.append(row_summary)
            else:
                table_facts.extend(_build_symbol_facts(caption, filled_row, column_labels, legends))

            if generate_matrix_facts:
                table_facts.extend(_build_matrix_facts(caption, filled_row, column_labels))

        for fact in table_facts:
            append_fact(fact)

    return facts


def _split_text_block(block_text: str, metadata: dict) -> list[Document]:
    """일반 text block은 기존 RecursiveCharacterTextSplitter로 분할한다."""
    document = Document(page_content=block_text, metadata=dict(metadata))
    if len(block_text) <= CHUNK_SIZE:
        return [document]
    return _char_splitter.split_documents([document])


def _split_table_block(block_text: str, metadata: dict) -> list[Document]:
    """
    Markdown table block은 문자 중간에서 자르지 않고 row group 단위로 분할한다.
    header row와 separator가 있으면 각 분할 table 앞에 반복한다.
    """
    lines = [line.strip() for line in block_text.splitlines() if line.strip()]
    if not lines:
        return []

    table_metadata = dict(metadata)
    table_metadata["block_type"] = "table"

    if len(block_text) <= CHUNK_SIZE:
        return [_document_with_metadata(block_text, table_metadata)]

    header_lines: list[str] = []
    body_lines = lines
    if len(lines) >= 2 and _is_markdown_table_row(lines[0]) and _is_markdown_table_separator(lines[1]):
        header_lines = lines[:2]
        body_lines = lines[2:]

    if not body_lines:
        return [_document_with_metadata(block_text, table_metadata)]

    chunks: list[Document] = []
    current_rows: list[str] = []

    def build_table(rows: list[str]) -> str:
        if header_lines:
            return "\n".join(header_lines + rows)
        return "\n".join(rows)

    for row in body_lines:
        candidate_rows = current_rows + [row]
        candidate = build_table(candidate_rows)
        if current_rows and len(candidate) > CHUNK_SIZE:
            chunks.append(_document_with_metadata(build_table(current_rows), table_metadata))
            current_rows = [row]
            continue
        current_rows = candidate_rows

    if current_rows:
        chunks.append(_document_with_metadata(build_table(current_rows), table_metadata))

    return chunks


def _split_large_chunk_preserving_tables(doc: Document) -> list[Document]:
    """큰 청크를 나눌 때 Markdown table은 row group 단위로 보존한다."""
    blocks = _split_markdown_table_blocks(doc.page_content)
    if not any(block_type == "table" for block_type, _ in blocks):
        return _char_splitter.split_documents([doc])

    split_docs: list[Document] = []
    for block_type, block_text in blocks:
        if block_type == "table":
            split_docs.extend(_split_table_block(block_text, doc.metadata))
        else:
            split_docs.extend(_split_text_block(block_text, doc.metadata))
    return split_docs


def _starts_with_structural_boundary(text: str) -> bool:
    """현재 청크가 새 장·조·부칙 같은 강한 문서 경계에서 시작하는지 확인한다."""
    first_line = _first_non_empty_line(text)
    if not first_line:
        return False

    normalized = re.sub(r"\s+", "", first_line)
    if first_line.startswith("#"):
        return True
    if normalized.startswith("부칙"):
        return True
    return bool(re.match(r"^[-*ㆍ·]?(제\d+(장|절|조|조의\d+))", normalized))


def _should_apply_general_overlap(current_text: str) -> bool:
    """표 header carry-forward와 별개로 일반 line overlap을 붙일지 판단한다."""
    return not _starts_with_structural_boundary(current_text)


def _dedupe_adjacent_lines(text: str) -> str:
    """
    같은 청크 안에서 바로 반복되는 동일 line 또는 동일 table header block만 제거한다.
    표 구조 자체는 보존하고, 페이지 반복 header/footer 후보처럼 떨어져 반복되는 line은 제거하지 않는다.
    """
    lines = text.splitlines()
    deduped: list[str] = []
    index = 0

    while index < len(lines):
        line = lines[index]
        normalized_line = _normalize_line_for_dedupe(line)

        if normalized_line and deduped and normalized_line == _normalize_line_for_dedupe(deduped[-1]):
            index += 1
            continue

        has_table_header_block = (
            index + 1 < len(lines)
            and _is_markdown_table_row(line)
            and _is_markdown_table_separator(lines[index + 1])
        )
        has_same_previous_header_block = (
            has_table_header_block
            and len(deduped) >= 2
            and normalized_line == _normalize_line_for_dedupe(deduped[-2])
            and _normalize_line_for_dedupe(lines[index + 1]) == _normalize_line_for_dedupe(deduped[-1])
        )
        if has_same_previous_header_block:
            index += 2
            continue

        deduped.append(line)
        index += 1

    return "\n".join(deduped).strip()


def _dedupe_chunk_documents(docs: list[Document]) -> list[Document]:
    """청크별 연속 중복 line을 제거하되 metadata는 유지한다."""
    return [
        Document(page_content=_dedupe_adjacent_lines(doc.page_content), metadata=doc.metadata)
        for doc in docs
    ]


def _select_long_line_suffix(line: str, max_chars: int) -> str:
    """완성된 줄 하나가 overlap 예산보다 길 때 마지막 일부를 fallback 문맥으로 선택한다."""
    normalized_line = line.strip()
    if len(normalized_line) <= max_chars:
        return normalized_line

    return normalized_line[-max_chars:].strip()


def _select_overlap_text(previous_text: str, max_chars: int) -> str:
    """이전 청크의 마지막 완성 line들을 max_chars 안에서 overlap 문맥으로 선택한다."""
    if max_chars <= 0:
        return ""

    selected: list[str] = []
    selected_length = 0
    lines = [line.rstrip() for line in previous_text.splitlines() if line.strip()]
    if lines and _is_markdown_table_line(lines[-1]):
        return ""

    for line in reversed(lines):
        normalized_line = line.strip()
        next_length = selected_length + (1 if selected else 0) + len(normalized_line)
        if selected and next_length > max_chars:
            break
        if not selected and len(normalized_line) > max_chars:
            return _select_long_line_suffix(normalized_line, max_chars)
        selected.insert(0, normalized_line)
        selected_length = next_length

    return "\n".join(selected)


def _percentile(sorted_values: list[int], percentile: int) -> int:
    """정렬된 숫자 목록에서 지정한 백분위 값을 반환한다."""
    if not sorted_values:
        return 0

    index = math.ceil((percentile / 100) * len(sorted_values)) - 1
    bounded_index = max(0, min(index, len(sorted_values) - 1))
    return sorted_values[bounded_index]


def _duplicate_line_metrics(docs: list[Document]) -> dict:
    """
    반복 header/footer 후보를 찾기 위한 line 중복 통계를 만든다.
    원문 line은 운영 로그에 남기지 않고 후보 개수와 비율만 기록한다.
    """
    line_counts: dict[str, int] = {}
    line_candidates = 0

    for doc in docs:
        for line in doc.page_content.splitlines():
            normalized_line = re.sub(r"\s+", " ", line).strip()
            if len(normalized_line) < 8 or len(normalized_line) > 120:
                continue
            line_candidates += 1
            line_counts[normalized_line] = line_counts.get(normalized_line, 0) + 1

    duplicate_counts = [count for count in line_counts.values() if count > 1]
    duplicate_occurrences = sum(count - 1 for count in duplicate_counts)
    duplicate_ratio = duplicate_occurrences / line_candidates if line_candidates else 0.0
    return {
        "line_candidates": line_candidates,
        "duplicate_line_candidates": len(duplicate_counts),
        "duplicate_line_occurrences": duplicate_occurrences,
        "duplicate_line_ratio": duplicate_ratio,
    }


def _chunk_stats(docs: list[Document]) -> dict:
    """청크 길이 분포와 반복 line 후보 통계를 계산한다."""
    lengths = sorted(len(doc.page_content) for doc in docs)
    duplicate_metrics = _duplicate_line_metrics(docs)
    short_threshold = CHUNK_MERGE_MIN_SIZE if CHUNK_MERGE_MIN_SIZE > 0 else max(1, CHUNK_SIZE // 3)

    if not lengths:
        return {
            "chunks": 0,
            "total_chars": 0,
            "avg_chars": 0.0,
            "min_chars": 0,
            "p50_chars": 0,
            "p90_chars": 0,
            "max_chars": 0,
            "short_chunks": 0,
            "short_threshold": short_threshold,
            **duplicate_metrics,
        }

    return {
        "chunks": len(lengths),
        "total_chars": sum(lengths),
        "avg_chars": sum(lengths) / len(lengths),
        "min_chars": lengths[0],
        "p50_chars": _percentile(lengths, 50),
        "p90_chars": _percentile(lengths, 90),
        "max_chars": lengths[-1],
        "short_chunks": sum(1 for length in lengths if length < short_threshold),
        "short_threshold": short_threshold,
        **duplicate_metrics,
    }


def _log_chunk_stats(document_id: int, filename: str, stage: str, docs: list[Document]) -> None:
    """청크 정책 실험 비교에 필요한 통계형 로그를 남긴다."""
    stats = _chunk_stats(docs)
    logger.info(
        "[chunk_stats] document_id=%s filename=%s stage=%s chunks=%s total_chars=%s avg_chars=%.1f min_chars=%s p50_chars=%s p90_chars=%s max_chars=%s short_chunks=%s short_threshold=%s line_candidates=%s duplicate_line_candidates=%s duplicate_line_occurrences=%s duplicate_line_ratio=%.3f",
        document_id,
        filename,
        stage,
        stats["chunks"],
        stats["total_chars"],
        stats["avg_chars"],
        stats["min_chars"],
        stats["p50_chars"],
        stats["p90_chars"],
        stats["max_chars"],
        stats["short_chunks"],
        stats["short_threshold"],
        stats["line_candidates"],
        stats["duplicate_line_candidates"],
        stats["duplicate_line_occurrences"],
        stats["duplicate_line_ratio"],
    )


def _set_document_progress(document_id: int | None, percent: int, stage: str, message: str, status: str = "processing") -> None:
    """문서 처리 진행률을 메모리에 기록한다."""
    if document_id is None:
        return

    normalized_percent = max(0, min(100, int(percent)))
    progress = {
        "document_id": document_id,
        "percent": normalized_percent,
        "stage": stage,
        "message": message,
        "status": status,
        "updated_at": time.time(),
    }
    with _progress_lock:
        _document_progress[document_id] = progress


def _get_document_progress(document_id: int) -> dict:
    """문서 처리 진행률을 조회한다."""
    with _progress_lock:
        progress = _document_progress.get(document_id)
        if progress is None:
            return {
                "document_id": document_id,
                "percent": 0,
                "stage": "unknown",
                "message": "진행 정보를 준비 중입니다.",
                "status": "unknown",
                "updated_at": time.time(),
            }
        return dict(progress)


def _merge_short_chunks(docs: list[Document]) -> list[Document]:
    """
    같은 header 경로의 짧은 인접 청크를 CHUNK_SIZE를 넘지 않는 범위에서 병합한다.
    LlamaIndex ingestion pipeline의 node 관리처럼 embedding 대상 수를 줄이는 목적이다.
    """
    if CHUNK_MERGE_MIN_SIZE <= 0:
        return docs

    merged: list[Document] = []
    buffer: list[Document] = []
    buffer_length = 0

    for doc in docs:
        if not doc.page_content.strip():
            continue

        doc_length = len(doc.page_content)
        next_length = buffer_length + (2 if buffer else 0) + doc_length
        header_changed = bool(buffer) and _header_signature(buffer[0]) != _header_signature(doc)
        # 글 청크끼리만 합친다. 표 청크는 글과도, 다른 표 청크와도 합치지 않는다(#331, #333)
        table_involved = bool(buffer) and "table" in (_chunk_block_signature(buffer[-1]), _chunk_block_signature(doc))

        if buffer and (
            header_changed
            or table_involved
            or buffer_length >= CHUNK_MERGE_MIN_SIZE
            or next_length > CHUNK_SIZE
        ):
            merged.append(_combine_chunk_documents(buffer))
            buffer = []
            buffer_length = 0

        buffer.append(doc)
        buffer_length += (2 if buffer_length else 0) + doc_length

    if buffer:
        merged.append(_combine_chunk_documents(buffer))

    return merged


def _apply_overlap(docs: list[Document], notes_ledger: NotesLedger | None = None) -> list[Document]:
    """
    이전 청크의 마지막 완성 line들을 다음 청크 앞에 prepend하는 수동 overlap 후처리.
    표가 청크 경계에서 끊기면 이전 청크의 활성 table header block도 함께 prepend한다.
    일반 겹침은 글 청크끼리만 붙인다. 표 청크 뒤 글 청크의 주석(제목 줄이나 표 전까지)은 표 청크에도 붙인다(#331, #333).
    주석 대장(notes_ledger)이 있으면 그 주석을 붙이지 않는다(대장 주석은 표 번호를 매긴 뒤 복사한다, #337).
    RecursiveCharacterTextSplitter의 내장 overlap은 서로 다른 헤더 구간 간에
    작동하지 않으므로 전체 청크 리스트에 수동으로 적용한다. 문자 중간을 자르지 않는다.
    """
    overlapped: list[Document] = []
    for i, doc in enumerate(docs):
        following_table_context = _select_following_table_context(docs, i) if notes_ledger is None else ""
        content_text = doc.page_content
        if following_table_context and following_table_context not in content_text:
            content_text = f"{content_text}\n\n{following_table_context}"

        if i == 0:
            if following_table_context:
                overlapped.append(Document(
                    page_content=_dedupe_adjacent_lines(content_text),
                    metadata=doc.metadata
                ))
                continue
            overlapped.append(doc)
        else:
            context_parts = []
            overlap_text = ""
            # 일반 겹침은 글 청크끼리만 붙인다. 표 조각 사이는 아래 머리 줄 되풀이만(#333)
            both_text = _chunk_block_signature(docs[i - 1]) == _chunk_block_signature(doc) == "text"
            if CHUNK_OVERLAP > 0 and both_text and _should_apply_general_overlap(content_text):
                overlap_text = _select_overlap_text(docs[i - 1].page_content, CHUNK_OVERLAP)

            table_header_overlap = _select_table_header_overlap(docs[i - 1].page_content, content_text)
            if table_header_overlap and not _starts_with_same_table_header_block(overlap_text, table_header_overlap):
                context_parts.append(table_header_overlap)

            if overlap_text and not table_header_overlap:
                context_parts.append(overlap_text)

            if not context_parts and not following_table_context:
                overlapped.append(doc)
                continue
            context_text = "\n\n".join(context_parts)
            combined_text = f"{context_text}\n\n{content_text}" if context_text else content_text
            overlapped.append(Document(
                page_content=_dedupe_adjacent_lines(combined_text),
                metadata=doc.metadata
            ))
    return overlapped


# 색인이 정하는 metadata 키. 로더가 붙인 같은 키가 덮어쓰면 안 된다.
# (PDF 로더는 source에 업로드 임시 파일 경로를 넣는다.)
# 업로드 때 백엔드가 넘기는 문서 단위 메타데이터(문서 대장 정보·카테고리, #126). 청크마다 같은 값을 넣는다
DOCUMENT_METADATA_KEYS = ("ledger_id", "source_url", "posted_at", "academic_year", "category_id", "category")
# 같은 종류 문서의 해만 다른 판을 묶는 값(backend documents.group_key, #339). 값이 있을 때만 메타데이터에 싣는다
GROUP_KEY_METADATA_KEY = "group_key"
# 검색 제외 문서 표시(#299). 이 문서는 표를 조회하는 source_blocks에만 있고 검색기가 읽는 컬렉션에는 없다
SEARCH_EXCLUDED_METADATA_KEY = "search_excluded"
INDEXER_OWNED_METADATA_KEYS = frozenset({
    "document_id", "source", "chunk_index", SEARCH_EXCLUDED_METADATA_KEY, NOTES_REVIEWED_METADATA_KEY,
    TABLE_NOTES_METADATA_KEY, GROUP_KEY_METADATA_KEY, *DOCUMENT_METADATA_KEYS,
})


def _document_metadata_from_form(
    ledger_id: str | None = None,
    source_url: str | None = None,
    posted_at: str | None = None,
    academic_year: int | None = None,
    category_id: int | None = None,
    category: str | None = None,
    search_excluded: bool = False,
    group_key: str | None = None,
) -> dict:
    """업로드 요청의 문서 단위 메타데이터에서 값이 있는 칸만 남긴다(Chroma 메타데이터는 None을 받지 않는다)."""
    values = {
        "ledger_id": ledger_id,
        "source_url": source_url,
        "posted_at": posted_at,
        "academic_year": academic_year,
        "category_id": category_id,
        "category": category,
        SEARCH_EXCLUDED_METADATA_KEY: True if search_excluded else None,
        GROUP_KEY_METADATA_KEY: group_key,
    }
    return {
        key: value.strip() if isinstance(value, str) else value
        for key, value in values.items()
        if value is not None and (not isinstance(value, str) or value.strip())
    }


def _apply_document_metadata(docs: list[Document], document_metadata: dict | None) -> None:
    """문서 단위 메타데이터를 모든 색인 항목(원문 청크·표 사실·source block·retrieval chunk)에 넣는다."""
    if not document_metadata:
        return
    for doc in docs:
        doc.metadata.update(document_metadata)


def _build_chunk_metadata(doc: Document, filename: str, document_id: int, chunk_index: int, page_lookup: list[dict]) -> dict:
    """
    ChromaDB에 저장할 청크 metadata를 만든다.
    Header metadata와 페이지 추정값을 함께 보존한다.
    """
    metadata: dict = {
        "document_id": str(document_id),
        "source": filename,
        "chunk_index": chunk_index,
    }
    page_start, page_end = _resolve_page_range(doc.page_content, page_lookup)
    if page_start is not None:
        metadata["page"] = page_start
        metadata["page_start"] = page_start
        metadata["page_end"] = page_end if page_end is not None else page_start
    for key, value in doc.metadata.items():
        if key in INDEXER_OWNED_METADATA_KEYS:
            continue
        if isinstance(value, (str, int, float, bool)):
            metadata[key] = value

    return metadata


def _ollama_embedding_options() -> dict:
    """Ollama embed API에 전달할 runtime options를 만든다. 문맥은 생성 문맥이 아니라 임베딩 문맥을 쓴다."""
    options = {"num_ctx": OLLAMA_EMBEDDING_NUM_CTX}
    if OLLAMA_NUM_THREAD is not None:
        options["num_thread"] = OLLAMA_NUM_THREAD
    return options


def _seconds_from_nanos(value: int | None) -> float | None:
    """Ollama가 반환한 nanosecond duration을 초 단위로 바꾼다."""
    return value / 1_000_000_000 if value is not None else None


def _format_seconds(value: float | None) -> str:
    """로그에 남길 duration 문자열을 만든다."""
    return f"{value:.2f}s" if value is not None else "n/a"


def _format_int_list(values: list[int]) -> str:
    """짧은 숫자 목록을 로그용 문자열로 만든다."""
    return ",".join(str(value) for value in values) if values else "none"


def _format_distance_list(values: list[float]) -> str:
    """Chroma distance 목록을 로그용 문자열로 만든다."""
    return ",".join(f"{value:.4f}" for value in values) if values else "none"


def _format_decimal(value: float | None) -> str:
    """소수 로그 값을 고정 폭 문자열로 만든다."""
    return f"{value:.4f}" if value is not None else "n/a"


def _round_float(value: float | int | None, digits: int = 6) -> float | None:
    """trace 응답에 넣을 실수 값을 JSON 친화적인 고정 소수로 정리한다."""
    if value is None:
        return None
    return round(float(value), digits)


def _vector_preview(vector: list[float] | None, size: int) -> list[float]:
    """긴 임베딩 벡터에서 앞부분 일부만 trace 응답에 노출한다."""
    if vector is None or size <= 0:
        return []
    return [_round_float(value) for value in list(vector)[:size]]


def _vector_norm(vector: list[float]) -> float:
    """질의 벡터의 L2 norm을 계산해 벡터가 실제 생성됐는지 확인할 수 있게 한다."""
    return math.sqrt(sum(float(value) * float(value) for value in vector))


def _collection_distance_metric() -> str:
    """Chroma collection에 명시된 distance metric을 반환한다."""
    metadata = getattr(collection, "metadata", None) or {}
    if isinstance(metadata, dict):
        return str(metadata.get("hnsw:space") or "unspecified")
    return "unspecified"


def _similarity_if_cosine(distance: float | None, metric: str) -> float | None:
    """collection이 cosine metric일 때만 distance를 similarity로 변환한다."""
    if distance is None or metric != "cosine":
        return None
    return _round_float(1 - float(distance))


def _preview_text(text: str, limit: int = 360) -> str:
    """trace 후보 목록에서 본문을 너무 길게 보내지 않도록 미리보기로 줄인다."""
    stripped = str(text).strip()
    if len(stripped) <= limit:
        return stripped
    return f"{stripped[:limit].rstrip()}..."


def _ollama_embed(texts: list[str]) -> dict:
    # Ollama embed API를 그대로 부른다. 부르는 쪽이 _embedding_lock을 잡고 있어야 한다.
    response = ollama_client.embed(
        model=OLLAMA_EMBEDDING_MODEL,
        input=texts,
        options=_ollama_embedding_options(),
        keep_alive=OLLAMA_KEEP_ALIVE,
    )
    return response.model_dump()


def _embed_texts(texts: list[str]) -> tuple[list[list[float]], dict]:
    """
    Ollama embed API로 batch embedding을 수행하고 duration metadata를 함께 반환한다.
    LangChain wrapper가 숨기는 total/load/prompt timing을 로그 분석에 사용한다.
    """
    global _last_embedded_text
    with _embedding_lock:
        response_data = _ollama_embed(texts)
        # 여러 글을 한 번에 보내면 Ollama가 마지막에 계산한 글을 알 수 없으므로 '모름'으로 둔다.
        _last_embedded_text = texts[0] if len(texts) == 1 else None
    return response_data["embeddings"], response_data


def _query_needs_cache_reset(previous_text: str | None, question: str) -> bool:
    # 직전 글을 모르거나 첫 글자가 같으면 앞부분 토큰이 겹칠 수 있다. 첫 글자가 다르면 첫 토큰부터 달라 재사용이 없다.
    return previous_text is None or previous_text[:1] == question[:1]


def _embed_query(question: str) -> tuple[list[list[float]], dict]:
    """
    질문 하나를 임베딩한다. 직전에 임베딩한 글과 앞부분이 겹칠 수 있으면 짧은 글로 Ollama 입력 캐시를 먼저 비운다.

    Ollama는 바로 앞 입력과 같은 글이나 앞부분이 겹치는 글을 받으면 앞 계산을 다시 써서 벡터가 조금 달라진다
    (2026-10-20 실측: 같은 질문을 바로 다시 보내면 cos 거리 0.0003, 거리가 거의 같은 후보의 순서가 바뀜).
    캐시를 비운 뒤 계산한 벡터는 앞 요청·순서·Ollama 재시작과 무관하게 같았다.
    """
    global _last_embedded_text
    with _embedding_lock:
        if _query_needs_cache_reset(_last_embedded_text, question):
            reset_text = next(text for text in EMBEDDING_CACHE_RESET_TEXTS if text[:1] != question[:1])
            _ollama_embed([reset_text])
        response_data = _ollama_embed([question])
        _last_embedded_text = question
    return response_data["embeddings"], response_data


def _warm_up_embedding_model() -> None:
    """첫 사용자 업로드가 Ollama cold load 시간을 떠안지 않도록 임베딩 모델을 미리 로딩한다."""
    started = time.perf_counter()
    response = ollama_client.embed(
        model=OLLAMA_EMBEDDING_MODEL,
        input=["warmup"],
        options=_ollama_embedding_options(),
        keep_alive=OLLAMA_KEEP_ALIVE,
    )
    elapsed = time.perf_counter() - started
    response_data = response.model_dump()
    logger.info(
        "[startup_embedding_warmup_done] model=%s wall=%.2fs ollama_total=%s ollama_load=%s prompt_eval=%s prompt_eval_count=%s",
        OLLAMA_EMBEDDING_MODEL,
        elapsed,
        _format_seconds(_seconds_from_nanos(response_data.get("total_duration"))),
        _format_seconds(_seconds_from_nanos(response_data.get("load_duration"))),
        _format_seconds(_seconds_from_nanos(response_data.get("prompt_eval_duration"))),
        response_data.get("prompt_eval_count", "n/a"),
    )


@dataclass(frozen=True)
class OpenDataLoaderJsonIndexArtifacts:
    """OpenDataLoader JSON에서 만든 추가 source/table_fact 색인 문서 묶음."""

    source_docs: list[Document]
    table_fact_docs: list[Document]
    diagnostics_count: int = 0
    # 쪽마다 (쪽 번호, JSON). 쪽을 넘는 표를 한 표 번호로 묶는 데 쓴다(#269).
    json_pages: tuple[tuple[int | None, dict], ...] = ()


@app.on_event("startup")
async def warm_up_embedding_model_on_startup() -> None:
    """옵션이 켜져 있으면 앱 시작 시 임베딩 모델 로딩까지 완료한다."""
    if not OLLAMA_EMBEDDING_WARMUP_ON_STARTUP:
        return

    logger.info(
        "[startup_embedding_warmup] model=%s keep_alive=%s",
        OLLAMA_EMBEDDING_MODEL,
        OLLAMA_KEEP_ALIVE,
    )
    await asyncio.to_thread(_warm_up_embedding_model)


def _empty_opendataloader_json_index_artifacts() -> OpenDataLoaderJsonIndexArtifacts:
    return OpenDataLoaderJsonIndexArtifacts(source_docs=[], table_fact_docs=[])


def _opendataloader_source_index(source_block_id: str) -> int:
    """OpenDataLoader SourceBlock id에서 전역 source 순번을 복원한다."""
    match = re.search(r":source-(\d+)$", str(source_block_id))
    if not match:
        return 0
    return int(match.group(1))


def _opendataloader_source_lookup_id(document_id: int | str, source_index: int) -> str:
    """OpenDataLoader source block을 source_blocks collection에서 찾을 id로 바꾼다."""
    return f"{document_id}_odl_{source_index}_source"


def _opendataloader_parent_chunk_id(document_id: int | str, source_index: int) -> str:
    """OpenDataLoader table_fact가 fallback 부모 원문을 가리킬 stable id를 만든다."""
    return f"{document_id}_odl_{source_index}"


def _metadata_json_array(values: tuple[str, ...] | list[str]) -> str:
    """ChromaDB metadata에 tuple/list 값을 작고 안전한 JSON 문자열로 저장한다."""
    return json.dumps([str(value) for value in values if str(value).strip()], ensure_ascii=False)


def _set_optional_metadata(metadata: dict, key: str, value: object) -> None:
    """ChromaDB가 받을 수 있는 scalar metadata만 선택적으로 넣는다."""
    if value is None:
        return
    if isinstance(value, (str, int, float, bool)):
        metadata[key] = value


def _table_fact_header_metadata(header_path: tuple[str, ...]) -> dict:
    """TableFact header_path를 기존 Header 1..6 metadata 형식으로 보존한다."""
    metadata: dict = {}
    for index, value in enumerate(header_path[:6], start=1):
        if str(value).strip():
            metadata[f"Header {index}"] = str(value).strip()
    return metadata


def _build_opendataloader_source_block_document(
    source_block: SourceBlock,
    filename: str,
    document_id: int,
) -> Document:
    """OpenDataLoader table source block을 source_blocks collection 문서로 만든다."""
    source_index = _opendataloader_source_index(source_block.source_block_id)
    source_lookup_id = _opendataloader_source_lookup_id(document_id, source_index)
    parent_chunk_id = _opendataloader_parent_chunk_id(document_id, source_index)
    parent_chunk_index = OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET + source_index
    metadata: dict = {
        "document_id": str(document_id),
        "source": filename,
        "chunk_role": "source_block",
        "parser_name": OPENDATALOADER_JSON_TABLE_FACT_SOURCE,
        "source_block_id": source_block.source_block_id,
        "source_lookup_id": source_lookup_id,
        "source_collection": SOURCE_BLOCK_COLLECTION_NAME,
        "source_parent_chunk_id": parent_chunk_id,
        "source_parent_chunk_index": parent_chunk_index,
    }
    if source_block.page_span is not None:
        metadata["page"] = source_block.page_span.start
        metadata["page_start"] = source_block.page_span.start
        metadata["page_end"] = source_block.page_span.end
    return Document(page_content=source_block.raw_text, metadata=metadata)


def _format_table_fact_index_text(table_fact: TableFact) -> str:
    """Typed TableFact를 기존 lexical table_fact 검색이 읽을 수 있는 문장으로 만든다."""
    caption = table_fact.caption or " > ".join(table_fact.header_path) or "문서 표"
    row_path = " > ".join(table_fact.row_header_path) if table_fact.row_header_path else table_fact.row_label
    column_path = " > ".join(table_fact.column_path) if table_fact.column_path else table_fact.column_label
    pairs = []
    if row_path and row_path != table_fact.row_label:
        pairs.append(f"행 경로={row_path}")
    pairs.append(f"{column_path}={table_fact.value}")
    return f"{caption}: {table_fact.row_label} 행 정보는 {'; '.join(pairs)}이다."


def _build_opendataloader_table_fact_document(
    table_fact: TableFact,
    fact_index: int,
    source_doc: Document,
) -> Document:
    """OpenDataLoader TableFact를 documents collection의 table_fact entry로 만든다."""
    source_metadata = source_doc.metadata
    source_index = _opendataloader_source_index(table_fact.source_block_id)
    metadata = dict(source_metadata)
    metadata.update(_table_fact_header_metadata(table_fact.header_path))
    metadata.update({
        "chunk_role": "table_fact",
        "parent_chunk_id": source_metadata["source_parent_chunk_id"],
        "parent_chunk_index": source_metadata["source_parent_chunk_index"],
        "parent_content": source_doc.page_content,
        "fact_index": fact_index,
        "table_fact_lookup_id": f"{source_metadata['document_id']}_odl_fact_{fact_index}",
        "table_fact_source": OPENDATALOADER_JSON_TABLE_FACT_SOURCE,
        "table_fact_id": table_fact.fact_id,
        "table_fact_type": table_fact.fact_type,
        "table_fact_table_id": table_fact.table_id,
        "table_fact_row_label": table_fact.row_label,
        "table_fact_column_label": table_fact.column_label,
        "table_fact_value": table_fact.value,
        "table_fact_value_type": table_fact.value_type,
        "table_fact_row_header_path": _metadata_json_array(table_fact.row_header_path),
        "table_fact_column_path": _metadata_json_array(table_fact.column_path),
        "table_fact_header_path": _metadata_json_array(table_fact.header_path),
        "table_fact_source_block_index": source_index,
    })
    _set_optional_metadata(metadata, "table_fact_unit", table_fact.unit)
    _set_optional_metadata(metadata, "table_fact_row_index", table_fact.row_index)
    _set_optional_metadata(metadata, "table_fact_column_index", table_fact.column_index)
    _set_optional_metadata(metadata, "table_fact_caption", table_fact.caption)
    _set_optional_metadata(metadata, "table_fact_legend", table_fact.legend)
    _set_optional_metadata(metadata, "table_fact_note", table_fact.note)
    _set_optional_metadata(metadata, "table_fact_confidence", table_fact.confidence)
    return Document(page_content=_format_table_fact_index_text(table_fact), metadata=metadata)


def _opendataloader_fact_group_key(table_fact: TableFact) -> tuple[str, str, str]:
    """같은 OpenDataLoader 표 안에서 반복되는 행 그룹을 찾기 위한 key를 만든다."""
    return (
        str(table_fact.table_id),
        str(table_fact.source_block_id),
        str(table_fact.row_label).strip(),
    )


def _opendataloader_fact_row_key(table_fact: TableFact) -> tuple[str, str, int]:
    """같은 원문 표 row에서 나온 fact를 묶기 위한 key를 만든다."""
    row_index = table_fact.row_index if table_fact.row_index is not None else -1
    return (str(table_fact.table_id), str(table_fact.source_block_id), row_index)


def _opendataloader_fact_column_sort_key(table_fact: TableFact) -> int:
    """column_index가 없는 fact도 안정적으로 정렬한다."""
    return table_fact.column_index if table_fact.column_index is not None else 10**9


def _opendataloader_value_can_extend_row_header(value: str) -> bool:
    """반복 group label 아래의 세부 행 라벨로 쓸 수 있는 짧은 text인지 본다."""
    cleaned = re.sub(r"\s+", " ", str(value or "").strip())
    if not cleaned:
        return False
    if len(cleaned) > 40 or len(cleaned.split()) > 4:
        return False
    if re.search(r"[.!?。]|다$", cleaned):
        return False
    return True


def _opendataloader_extend_row_header_path(
    table_fact: TableFact,
    detail_label: str,
) -> TableFact:
    """반복 group label과 세부 행 라벨을 TableFact row_header_path에 함께 보존한다."""
    cleaned_detail_label = str(detail_label or "").strip()
    if not cleaned_detail_label:
        return table_fact

    path: list[str] = []
    for value in (*table_fact.row_header_path, table_fact.row_label):
        cleaned = str(value or "").strip()
        if cleaned and cleaned != cleaned_detail_label and cleaned not in path:
            path.append(cleaned)
    path.append(cleaned_detail_label)

    return replace(
        table_fact,
        row_label=cleaned_detail_label,
        row_header_path=tuple(path),
    )


def _preserve_opendataloader_repeated_row_headers(
    table_facts: list[TableFact],
) -> list[TableFact]:
    """row span으로 반복된 group label과 세부 행 라벨을 색인 전에 합친다."""
    if not table_facts:
        return []

    rows_by_group: dict[tuple[str, str, str], set[int]] = {}
    facts_by_row: dict[tuple[str, str, int], list[TableFact]] = {}
    for table_fact in table_facts:
        row_key = _opendataloader_fact_row_key(table_fact)
        facts_by_row.setdefault(row_key, []).append(table_fact)
        if table_fact.row_index is not None:
            rows_by_group.setdefault(
                _opendataloader_fact_group_key(table_fact),
                set(),
            ).add(table_fact.row_index)

    detail_label_by_row: dict[tuple[str, str, int], str] = {}
    for row_key, row_facts in facts_by_row.items():
        sorted_facts = sorted(row_facts, key=_opendataloader_fact_column_sort_key)
        if len(sorted_facts) < 2:
            continue

        first_fact = sorted_facts[0]
        repeated_rows = rows_by_group.get(_opendataloader_fact_group_key(first_fact), set())
        if len(repeated_rows) < 2:
            continue

        detail_label = str(first_fact.value or "").strip()
        if detail_label == first_fact.row_label:
            continue
        if first_fact.value_type != "text":
            continue
        if not _opendataloader_value_can_extend_row_header(detail_label):
            continue

        later_facts = [
            fact for fact in sorted_facts[1:]
            if _opendataloader_fact_column_sort_key(fact) > _opendataloader_fact_column_sort_key(first_fact)
        ]
        if not later_facts:
            continue

        detail_label_by_row[row_key] = detail_label

    if not detail_label_by_row:
        return table_facts

    normalized: list[TableFact] = []
    for table_fact in table_facts:
        detail_label = detail_label_by_row.get(_opendataloader_fact_row_key(table_fact))
        if detail_label:
            normalized.append(_opendataloader_extend_row_header_path(table_fact, detail_label))
        else:
            normalized.append(table_fact)
    return normalized


def _build_opendataloader_json_index_artifacts(
    json_docs: list[Document],
    filename: str,
    document_id: int,
) -> OpenDataLoaderJsonIndexArtifacts:
    """OpenDataLoader JSON page 문서를 source/table_fact 색인 문서로 변환한다."""
    if not json_docs:
        return _empty_opendataloader_json_index_artifacts()

    block_index_offset = 0
    diagnostics_count = 0
    source_blocks_by_id: dict[str, SourceBlock] = {}
    table_facts: list[TableFact] = []

    heading_path: tuple[str, ...] = ()
    previous_table_caption: str | None = None
    json_pages: list[tuple[int | None, dict]] = []
    for json_doc in json_docs:
        json_pages.append(_opendataloader_json_page(json_doc))
        # 쪽마다 따로 읽되, 제목 경로와 쪽 끝 표의 이름은 다음 쪽으로 넘긴다(쪽을 넘는 표가 이름을 잃지 않게, #264)
        result = adapt_opendataloader_json_page(
            json_doc.page_content,
            document_id=document_id,
            source=filename,
            document_format=_document_format_from_filename(filename),
            block_index_offset=block_index_offset,
            initial_heading_path=heading_path,
            previous_table_caption=previous_table_caption,
        )
        heading_path = result.last_heading_path
        previous_table_caption = result.last_table_caption
        block_index_offset += len(result.parsed_blocks)
        diagnostics_count += len(result.diagnostics)
        for source_block in result.source_blocks:
            source_blocks_by_id[source_block.source_block_id] = source_block
        table_facts.extend(result.table_facts)

    table_facts = _preserve_opendataloader_repeated_row_headers(table_facts)
    required_source_ids = {table_fact.source_block_id for table_fact in table_facts}
    source_docs_by_id = {
        source_block_id: _build_opendataloader_source_block_document(
            source_block,
            filename,
            document_id,
        )
        for source_block_id, source_block in source_blocks_by_id.items()
        if source_block_id in required_source_ids
    }

    table_fact_docs: list[Document] = []
    for fact_index, table_fact in enumerate(table_facts):
        source_doc = source_docs_by_id.get(table_fact.source_block_id)
        if source_doc is None:
            continue
        table_fact_docs.append(
            _build_opendataloader_table_fact_document(
                table_fact,
                fact_index,
                source_doc,
            )
        )

    return OpenDataLoaderJsonIndexArtifacts(
        source_docs=list(source_docs_by_id.values()),
        table_fact_docs=table_fact_docs,
        diagnostics_count=diagnostics_count,
        json_pages=tuple(page for page in json_pages if page[1]),
    )


def _opendataloader_json_page(json_doc: Document) -> tuple[int | None, dict]:
    """OpenDataLoader JSON 쪽 문서를 (쪽 번호, JSON)으로 읽는다. 읽을 수 없으면 빈 JSON."""
    try:
        data = json.loads(json_doc.page_content)
    except (TypeError, ValueError):
        return None, {}
    if not isinstance(data, dict):
        return None, {}
    page = json_doc.metadata.get("page") or data.get("page number")
    try:
        return int(page), data
    except (TypeError, ValueError):
        return None, data


def _set_table_numbers(metadata: dict, numbers: list[int]) -> None:
    """표 번호 목록을 메타데이터에 넣는다. Chroma는 빈 배열을 받지 않으므로 표가 없으면 키를 넣지 않는다."""
    if numbers:
        metadata[TABLE_NUMBERS_METADATA_KEY] = list(numbers)


def _number_index_tables(
    loader_docs: list[Document],
    final_docs: list[Document],
    raw_metadatas: list[dict],
    document_id: int,
    opendataloader_json_artifacts: OpenDataLoaderJsonIndexArtifacts | None,
):
    """문서 안 표에 번호를 매긴다. 원문 청크는 `{document_id}_{chunk_index}`, 표 원문 블록은 부모 청크 id로 찾는다."""
    artifacts = opendataloader_json_artifacts or _empty_opendataloader_json_index_artifacts()
    return number_document_tables(
        loader_pages=[LoaderPage(doc.metadata.get("page"), doc.page_content) for doc in loader_docs],
        chunks=[
            ChunkText(
                key=f"{document_id}_{chunk_index}",
                text=doc.page_content,
                page_start=metadata.get("page_start"),
                page_end=metadata.get("page_end"),
            )
            for chunk_index, (doc, metadata) in enumerate(zip(final_docs, raw_metadatas))
        ],
        json_pages=artifacts.json_pages,
        table_blocks=[
            ChunkText(
                key=str(doc.metadata.get("source_parent_chunk_id")),
                text=doc.page_content,
                page_start=doc.metadata.get("page_start"),
            )
            for doc in artifacts.source_docs
        ],
    )


def _with_table_numbers(doc: Document, numbers: list[int]) -> Document:
    """글은 그대로 두고 표 번호만 더한 새 Document."""
    metadata = dict(doc.metadata)
    _set_table_numbers(metadata, numbers)
    return Document(page_content=doc.page_content, metadata=metadata)


def _build_index_documents(
    final_docs: list[Document],
    filename: str,
    document_id: int,
    page_lookup: list[dict],
    opendataloader_json_artifacts: OpenDataLoaderJsonIndexArtifacts | None = None,
    loader_docs: list[Document] | None = None,
    notes_ledger: NotesLedger | None = None,
) -> tuple[list[Document], list[Document], list[Document], float, int]:
    """원본 청크, 검색용 table fact, source block, retrieval chunk 문서를 함께 만든다.

    loader_docs(청크로 나누기 전 로더 글)를 주면 문서 안 표에 번호를 매겨, 표 조각이 든 항목의 메타데이터에
    `table_numbers`(정수 배열)를 더한다. 글·id·항목 수는 바뀌지 않는다(#269).
    주석 대장(notes_ledger, #337)을 주면 번호를 매긴 뒤 대장의 주석 줄을 표 청크에 복사하고, 복사한 줄을 `table_notes`에,
    대장으로 정한 문서임을 모든 항목의 `notes_reviewed`에 남긴다. 못 넣은 대장 줄은 notes_ledger.missing에 모인다.
    """
    index_docs: list[Document] = []
    source_docs: list[Document] = []
    retrieval_docs: list[Document] = []
    page_match_elapsed = 0.0
    table_fact_count = 0

    raw_metadatas: list[dict] = []
    for chunk_index, doc in enumerate(final_docs):
        metadata_start = time.perf_counter()
        raw_metadatas.append(_build_chunk_metadata(doc, filename, document_id, chunk_index, page_lookup))
        page_match_elapsed += time.perf_counter() - metadata_start

    numbering = None
    if loader_docs is not None:
        numbering = _number_index_tables(
            loader_docs, final_docs, raw_metadatas, document_id, opendataloader_json_artifacts
        )

    chunk_notes: list[list[str]] = [[] for _ in final_docs]
    if notes_ledger is not None:
        # 표 번호는 대장 주석을 복사하기 전 글로 매긴다(대장의 표 번호가 가리키는 표와 같게)
        chunk_numbers = [
            numbering.numbers_for_chunk(f"{document_id}_{chunk_index}") if numbering is not None else []
            for chunk_index in range(len(final_docs))
        ]
        noted_texts, chunk_notes = apply_notes_ledger([doc.page_content for doc in final_docs], chunk_numbers, notes_ledger)
        final_docs = [
            doc if text == doc.page_content else Document(page_content=text, metadata=doc.metadata)
            for doc, text in zip(final_docs, noted_texts)
        ]
        for chunk_index, metadata in enumerate(raw_metadatas):
            metadata[NOTES_REVIEWED_METADATA_KEY] = True
            metadata.update(chunk_notes_metadata(chunk_notes[chunk_index]))

    for chunk_index, doc in enumerate(final_docs):
        raw_metadata = raw_metadatas[chunk_index]
        raw_metadata["chunk_role"] = "raw"
        if numbering is not None:
            # 원문 청크에서 복사해 만드는 source block·retrieval chunk·표 사실도 같은 번호를 이어받는다
            _set_table_numbers(raw_metadata, numbering.numbers_for_chunk(f"{document_id}_{chunk_index}"))
        source_doc = _build_source_block_document(doc, filename, document_id, chunk_index, raw_metadata)
        source_docs.append(source_doc)
        raw_metadata["source_block_id"] = source_doc.metadata["source_block_id"]
        raw_metadata["source_lookup_id"] = source_doc.metadata["source_lookup_id"]
        retrieval_docs.append(_build_retrieval_chunk_document(
            doc,
            filename,
            document_id,
            chunk_index,
            raw_metadata,
        ))

        parent_chunk_id = f"{document_id}_{chunk_index}"
        table_facts = _extract_table_facts(doc.page_content, raw_metadata)
        should_embed_raw_chunk = EMBED_TABLE_RAW_CHUNKS or not table_facts
        if should_embed_raw_chunk:
            index_docs.append(Document(page_content=doc.page_content, metadata=raw_metadata))

        for fact_index, fact in enumerate(table_facts):
            fact_metadata = dict(raw_metadata)
            fact_metadata.update({
                "chunk_role": "table_fact",
                "parent_chunk_id": parent_chunk_id,
                "parent_chunk_index": chunk_index,
                "fact_index": fact_index,
            })
            if not should_embed_raw_chunk:
                fact_metadata["parent_content"] = doc.page_content
            index_docs.append(Document(page_content=fact, metadata=fact_metadata))
            table_fact_count += 1

    if opendataloader_json_artifacts is not None:
        odl_source_docs = opendataloader_json_artifacts.source_docs
        odl_table_fact_docs = opendataloader_json_artifacts.table_fact_docs
        if numbering is not None:
            odl_source_docs = [
                _with_table_numbers(doc, numbering.numbers_for_block(str(doc.metadata.get("source_parent_chunk_id"))))
                for doc in odl_source_docs
            ]
            odl_table_fact_docs = [
                _with_table_numbers(doc, numbering.numbers_for_block(str(doc.metadata.get("parent_chunk_id"))))
                for doc in odl_table_fact_docs
            ]
        if notes_ledger is not None:
            odl_source_docs = [_with_notes_reviewed(doc) for doc in odl_source_docs]
            odl_table_fact_docs = [_with_notes_reviewed(doc) for doc in odl_table_fact_docs]
        source_docs.extend(odl_source_docs)
        index_docs.extend(odl_table_fact_docs)
        table_fact_count += len(opendataloader_json_artifacts.table_fact_docs)

    return index_docs, source_docs, retrieval_docs, page_match_elapsed, table_fact_count


def _with_notes_reviewed(doc: Document) -> Document:
    """글은 그대로 두고 대장으로 주석을 정한 문서 표시만 더한 새 Document(#337)."""
    return Document(page_content=doc.page_content, metadata={**doc.metadata, NOTES_REVIEWED_METADATA_KEY: True})


def _document_format_from_filename(filename: str) -> str:
    """파일명 확장자를 contract document format으로 정규화한다."""
    extension = filename.rsplit(".", 1)[-1].lower() if "." in filename else ""
    return extension or "unknown"


def _source_block_lookup_id(document_id: int | str, chunk_index: int) -> str:
    """Chroma source_blocks collection에서 사용할 안정적인 source id를 만든다."""
    return f"{document_id}_{chunk_index}_source"


def _retrieval_chunk_lookup_id(document_id: int | str, chunk_index: int) -> str:
    """Chroma retrieval_chunks collection에서 사용할 안정적인 retrieval id를 만든다."""
    return f"{document_id}_{chunk_index}_retrieval"


def _build_source_block_document(
    doc: Document,
    filename: str,
    document_id: int,
    chunk_index: int,
    raw_metadata: dict,
) -> Document:
    """현재 raw chunk를 출처 전용 source_blocks collection 문서로 변환한다."""
    parsed_block = build_parsed_block(
        document_id=document_id,
        document_format=_document_format_from_filename(filename),
        text=doc.page_content,
        block_index=chunk_index,
        metadata=raw_metadata,
        block_type=str(raw_metadata.get("block_type") or "text"),
    )
    source_block = build_source_block(parsed_block, source_index=chunk_index)
    source_lookup_id = _source_block_lookup_id(document_id, chunk_index)
    source_metadata = dict(raw_metadata)
    source_metadata.update({
        "chunk_role": "source_block",
        "source_block_id": source_block.source_block_id,
        "source_lookup_id": source_lookup_id,
        "source_collection": SOURCE_BLOCK_COLLECTION_NAME,
        "source_parent_chunk_id": f"{document_id}_{chunk_index}",
    })
    return Document(page_content=source_block.raw_text, metadata=source_metadata)


def _build_retrieval_chunk_document(
    doc: Document,
    filename: str,
    document_id: int,
    chunk_index: int,
    raw_metadata: dict,
) -> Document:
    """현재 raw chunk에서 검색 전용 retrieval_chunks collection 문서를 만든다."""
    parsed_block = build_parsed_block(
        document_id=document_id,
        document_format=_document_format_from_filename(filename),
        text=doc.page_content,
        block_index=chunk_index,
        metadata=raw_metadata,
        block_type=str(raw_metadata.get("block_type") or "text"),
    )
    section_node = build_section_node(parsed_block)
    source_block = build_source_block(
        parsed_block,
        source_index=chunk_index,
        section_id=section_node.section_id if section_node else None,
    )
    retrieval_chunk = build_retrieval_chunk(
        parsed_block,
        source_block,
        section_node,
        retrieval_index=chunk_index,
    )
    retrieval_lookup_id = _retrieval_chunk_lookup_id(document_id, chunk_index)
    retrieval_metadata = dict(raw_metadata)
    retrieval_metadata.update({
        "chunk_role": "retrieval_chunk",
        "source_chunk_role": str(raw_metadata.get("chunk_role") or "raw"),
        "retrieval_chunk_id": retrieval_chunk.retrieval_chunk_id,
        "retrieval_lookup_id": retrieval_lookup_id,
        "retrieval_collection": RETRIEVAL_CHUNK_COLLECTION_NAME,
        "retrieval_strategy": retrieval_chunk.strategy,
        "retrieval_source_block_ids": json.dumps(
            list(retrieval_chunk.source_block_ids),
            ensure_ascii=False,
        ),
        "retrieval_section_ids": json.dumps(
            list(retrieval_chunk.section_ids),
            ensure_ascii=False,
        ),
        "retrieval_text_differs_from_raw": retrieval_chunk.retrieval_text != doc.page_content,
        "source_collection": SOURCE_BLOCK_COLLECTION_NAME,
        "source_parent_chunk_id": f"{document_id}_{chunk_index}",
    })
    return Document(page_content=retrieval_chunk.retrieval_text, metadata=retrieval_metadata)


def _build_index_document_id(document_id: int, metadata: dict, fallback_index: int) -> str:
    """ChromaDB에 저장할 원본 청크와 파생 fact id를 만든다."""
    if metadata.get("chunk_role") == "table_fact":
        table_fact_lookup_id = str(metadata.get("table_fact_lookup_id") or "").strip()
        if table_fact_lookup_id:
            return table_fact_lookup_id
        parent_index = metadata.get("parent_chunk_index", fallback_index)
        fact_index = metadata.get("fact_index", 0)
        return f"{document_id}_{parent_index}_fact_{fact_index}"
    chunk_index = metadata.get("chunk_index", fallback_index)
    return f"{document_id}_{chunk_index}"


def _store_document_chunks(
    final_docs: list[Document],
    filename: str,
    document_id: int,
    page_lookup: list[dict],
    opendataloader_json_artifacts: OpenDataLoaderJsonIndexArtifacts | None = None,
    document_metadata: dict | None = None,
    loader_docs: list[Document] | None = None,
    notes_ledger: NotesLedger | None = None,
) -> tuple[float, float, float, int, int, int]:
    """
    문서 청크를 batch embedding 후 ChromaDB에 batch 저장한다.
    청크별 HTTP 호출을 피하기 위해 EMBEDDING_BATCH_SIZE 단위로 묶어 처리한다.

    검색 제외 문서(#299)는 source_blocks에만 저장한다. 벡터, BM25, 표 사실, 검색용 청크, 표 소개 글 검색은 모두 다른 컬렉션을
    읽으므로, 질의 때 거르지 않아도 어느 검색에도 나오지 않는다. 임베딩도 하지 않는다.
    """
    index_docs, source_docs, retrieval_docs, page_match_elapsed, table_fact_count = _build_index_documents(
        final_docs,
        filename,
        document_id,
        page_lookup,
        opendataloader_json_artifacts,
        loader_docs,
        notes_ledger,
    )
    _apply_document_metadata([*index_docs, *source_docs, *retrieval_docs], document_metadata)
    if (document_metadata or {}).get(SEARCH_EXCLUDED_METADATA_KEY):
        return page_match_elapsed, 0.0, _store_search_excluded_document(source_docs, document_id), 0, 0, 0
    embedding_elapsed = 0.0
    chroma_elapsed = 0.0
    total_entries = len(index_docs)
    if total_entries == 0:
        return page_match_elapsed, embedding_elapsed, chroma_elapsed, 0, 0, 0

    try:
        for start in range(0, len(index_docs), EMBEDDING_BATCH_SIZE):
            batch_number = start // EMBEDDING_BATCH_SIZE + 1
            total_batches = math.ceil(len(index_docs) / EMBEDDING_BATCH_SIZE)
            batch_docs = index_docs[start:start + EMBEDDING_BATCH_SIZE]
            batch_ids = [
                _build_index_document_id(document_id, doc.metadata, start + offset)
                for offset, doc in enumerate(batch_docs)
            ]
            batch_texts = [doc.page_content for doc in batch_docs]
            batch_metadatas = [doc.metadata for doc in batch_docs]

            embedding_start = time.perf_counter()
            _set_document_progress(
                document_id,
                30 + round((start / total_entries) * 60),
                "embedding",
                f"임베딩 중입니다. ({start}/{total_entries} index entries)"
            )
            logger.info(
                "[upload_embed] document_id=%s batch=%s/%s entries=%s model=%s num_thread=%s",
                document_id,
                batch_number,
                total_batches,
                len(batch_docs),
                OLLAMA_EMBEDDING_MODEL,
                OLLAMA_NUM_THREAD or "auto"
            )
            batch_vectors, embed_metadata = _embed_texts(batch_texts)
            batch_embedding_elapsed = time.perf_counter() - embedding_start
            embedding_elapsed += batch_embedding_elapsed
            ollama_total = _seconds_from_nanos(embed_metadata.get("total_duration"))
            ollama_load = _seconds_from_nanos(embed_metadata.get("load_duration"))
            ollama_prompt_eval = _seconds_from_nanos(embed_metadata.get("prompt_eval_duration"))
            logger.info(
                "[upload_embed_done] document_id=%s batch=%s/%s wall=%.2fs ollama_total=%s ollama_load=%s prompt_eval=%s prompt_eval_count=%s",
                document_id,
                batch_number,
                total_batches,
                batch_embedding_elapsed,
                _format_seconds(ollama_total),
                _format_seconds(ollama_load),
                _format_seconds(ollama_prompt_eval),
                embed_metadata.get("prompt_eval_count")
            )

            chroma_start = time.perf_counter()
            collection.add(
                ids=batch_ids,
                embeddings=batch_vectors,
                documents=batch_texts,
                metadatas=batch_metadatas
            )
            chroma_elapsed += time.perf_counter() - chroma_start
            completed_entries = min(start + len(batch_docs), total_entries)
            _set_document_progress(
                document_id,
                30 + round((completed_entries / total_entries) * 60),
                "embedding",
                f"임베딩과 벡터 저장을 진행 중입니다. ({completed_entries}/{total_entries} index entries)"
            )

        source_store_elapsed = _store_source_blocks(source_docs)
        logger.info(
            "[source_blocks] document_id=%s entries=%s collection=%s chroma_add=%.2fs",
            document_id,
            len(source_docs),
            SOURCE_BLOCK_COLLECTION_NAME,
            source_store_elapsed,
        )
        retrieval_embedding_elapsed, retrieval_chroma_elapsed = _store_retrieval_chunks(
            retrieval_docs,
            document_id,
        )
        embedding_elapsed += retrieval_embedding_elapsed
        chroma_elapsed += retrieval_chroma_elapsed
        logger.info(
            "[retrieval_chunks] document_id=%s entries=%s collection=%s embed=%.2fs chroma_add=%.2fs",
            document_id,
            len(retrieval_docs),
            RETRIEVAL_CHUNK_COLLECTION_NAME,
            retrieval_embedding_elapsed,
            retrieval_chroma_elapsed,
        )
        if TABLE_CARD_SEARCH_ENABLED or RERANK_TITLE_CARD_INPUT_ENABLED:
            # 소개 글을 검색이나 재순위 입력으로 쓰면 만든다. 다시 색인은 지우기 때 소개 글을 지우므로 여기서 다시 생긴다.
            # 방금 저장한 source_blocks의 표 조각으로 만든다(다시 만들기와 같은 길). 실패하면 업로드 전체를 되돌린다
            table_card_start = time.perf_counter()
            stored_table_cards, _ = _store_table_cards(document_id)
            table_card_elapsed = time.perf_counter() - table_card_start
            embedding_elapsed += table_card_elapsed
            logger.info(
                "[table_cards] document_id=%s entries=%s collection=%s total=%.2fs",
                document_id,
                stored_table_cards,
                TABLE_CARD_COLLECTION_NAME,
                table_card_elapsed,
            )
    except Exception:
        _delete_table_cards(document_id)
        try:
            deleted_chunks, deleted_source_blocks, deleted_retrieval_chunks, source_blocks_delete_error, retrieval_chunks_delete_error = _delete_document_chroma_entries(
                document_id,
                tolerate_source_block_errors=True,
                tolerate_retrieval_chunk_errors=True,
            )
        except Exception:
            logger.exception("[upload_rollback_failed] document_id=%s", document_id)
        else:
            logger.exception(
                "[upload_rollback] document_id=%s deleted_chunks=%s deleted_source_blocks=%s deleted_retrieval_chunks=%s source_blocks_delete_error=%s retrieval_chunks_delete_error=%s",
                document_id,
                deleted_chunks,
                deleted_source_blocks,
                deleted_retrieval_chunks,
                source_blocks_delete_error or "none",
                retrieval_chunks_delete_error or "none",
            )
        raise

    _invalidate_query_caches()
    return page_match_elapsed, embedding_elapsed, chroma_elapsed, total_entries, table_fact_count, len(retrieval_docs)


def _store_search_excluded_document(source_docs: list[Document], document_id: int) -> float:
    """검색 제외 문서의 원문 조각을 source_blocks에 저장한다. 실패하면 저장한 것을 지운다. 걸린 초를 돌려준다."""
    try:
        elapsed = _store_source_blocks(source_docs)
    except Exception:
        logger.exception("[search_excluded] document_id=%s store failed", document_id)
        try:
            _delete_collection_entries_by_document_id(source_block_collection, document_id)
        except Exception:
            logger.exception("[upload_rollback_failed] document_id=%s", document_id)
        raise
    logger.info("[search_excluded] document_id=%s source_blocks=%s chroma_add=%.2fs", document_id, len(source_docs), elapsed)
    return elapsed


def _store_source_blocks(source_docs: list[Document]) -> float:
    """원문 출처 조각을 검색용 collection과 분리된 source_blocks collection에 저장한다."""
    if not source_docs:
        return 0.0

    started = time.perf_counter()
    for start in range(0, len(source_docs), EMBEDDING_BATCH_SIZE):
        batch_docs = source_docs[start:start + EMBEDDING_BATCH_SIZE]
        batch_ids = [str(doc.metadata["source_lookup_id"]) for doc in batch_docs]
        source_block_collection.add(
            ids=batch_ids,
            embeddings=[[0.0] for _ in batch_docs],
            documents=[doc.page_content for doc in batch_docs],
            metadatas=[doc.metadata for doc in batch_docs],
        )
    return time.perf_counter() - started


def _store_retrieval_chunks(retrieval_docs: list[Document], document_id: int) -> tuple[float, float]:
    """검색 전용 RetrievalChunk text를 별도 collection에 embedding과 함께 저장한다."""
    if not retrieval_docs:
        return 0.0, 0.0

    embedding_elapsed = 0.0
    chroma_elapsed = 0.0
    total_entries = len(retrieval_docs)
    for start in range(0, len(retrieval_docs), EMBEDDING_BATCH_SIZE):
        batch_number = start // EMBEDDING_BATCH_SIZE + 1
        total_batches = math.ceil(total_entries / EMBEDDING_BATCH_SIZE)
        batch_docs = retrieval_docs[start:start + EMBEDDING_BATCH_SIZE]
        batch_ids = [str(doc.metadata["retrieval_lookup_id"]) for doc in batch_docs]
        batch_texts = [doc.page_content for doc in batch_docs]
        batch_metadatas = [doc.metadata for doc in batch_docs]

        embedding_start = time.perf_counter()
        _set_document_progress(
            document_id,
            90 + round((start / total_entries) * 4),
            "retrieval_embedding",
            f"검색 전용 청크를 저장 중입니다. ({start}/{total_entries} retrieval chunks)"
        )
        logger.info(
            "[retrieval_embed] document_id=%s batch=%s/%s entries=%s model=%s num_thread=%s",
            document_id,
            batch_number,
            total_batches,
            len(batch_docs),
            OLLAMA_EMBEDDING_MODEL,
            OLLAMA_NUM_THREAD or "auto",
        )
        batch_vectors, embed_metadata = _embed_texts(batch_texts)
        batch_embedding_elapsed = time.perf_counter() - embedding_start
        embedding_elapsed += batch_embedding_elapsed
        logger.info(
            "[retrieval_embed_done] document_id=%s batch=%s/%s wall=%.2fs ollama_total=%s ollama_load=%s prompt_eval=%s prompt_eval_count=%s",
            document_id,
            batch_number,
            total_batches,
            batch_embedding_elapsed,
            _format_seconds(_seconds_from_nanos(embed_metadata.get("total_duration"))),
            _format_seconds(_seconds_from_nanos(embed_metadata.get("load_duration"))),
            _format_seconds(_seconds_from_nanos(embed_metadata.get("prompt_eval_duration"))),
            embed_metadata.get("prompt_eval_count"),
        )

        chroma_start = time.perf_counter()
        retrieval_chunk_collection.add(
            ids=batch_ids,
            embeddings=batch_vectors,
            documents=batch_texts,
            metadatas=batch_metadatas,
        )
        chroma_elapsed += time.perf_counter() - chroma_start
        completed_entries = min(start + len(batch_docs), total_entries)
        _set_document_progress(
            document_id,
            90 + round((completed_entries / total_entries) * 4),
            "retrieval_embedding",
            f"검색 전용 청크 저장을 진행 중입니다. ({completed_entries}/{total_entries} retrieval chunks)"
        )

    return embedding_elapsed, chroma_elapsed


def _delete_collection_entries_by_document_id(chroma_collection, document_id: int | str) -> int:
    """document_id에 연결된 ChromaDB entry를 collection 종류와 무관하게 삭제한다."""
    results = chroma_collection.get(
        where={"document_id": str(document_id)},
        include=[],
    )
    ids_to_delete = results.get("ids") or []
    if ids_to_delete:
        chroma_collection.delete(ids=ids_to_delete)
    return len(ids_to_delete)


def _delete_document_chroma_entries(
    document_id: int | str,
    *,
    tolerate_source_block_errors: bool = False,
    tolerate_retrieval_chunk_errors: bool = False,
) -> tuple[int, int, int, str | None, str | None]:
    """
    검색 index와 보조 source/retrieval store를 같은 document_id 기준으로 삭제한다.
    보조 collection 정리 실패가 FastAPI DELETE 실패로 전파되면 Spring DB 롤백과
    RAG index 부분 삭제 불일치가 생길 수 있어 API 삭제 경로에서는 warning으로 처리한다.
    """
    deleted_chunks = 0
    deleted_source_blocks = 0
    deleted_retrieval_chunks = 0
    source_blocks_delete_error: str | None = None
    retrieval_chunks_delete_error: str | None = None
    non_tolerated_aux_error: Exception | None = None

    try:
        deleted_chunks = _delete_collection_entries_by_document_id(collection, document_id)
        try:
            deleted_source_blocks = _delete_collection_entries_by_document_id(source_block_collection, document_id)
        except Exception as exc:
            source_blocks_delete_error = f"{type(exc).__name__}: {exc}"
            logger.warning(
                "[source_blocks_delete_failed] document_id=%s deleted_chunks=%s error=%s",
                document_id,
                deleted_chunks,
                source_blocks_delete_error,
                exc_info=True,
            )
            if not tolerate_source_block_errors:
                non_tolerated_aux_error = exc
        try:
            deleted_retrieval_chunks = _delete_collection_entries_by_document_id(retrieval_chunk_collection, document_id)
        except Exception as exc:
            retrieval_chunks_delete_error = f"{type(exc).__name__}: {exc}"
            logger.warning(
                "[retrieval_chunks_delete_failed] document_id=%s deleted_chunks=%s error=%s",
                document_id,
                deleted_chunks,
                retrieval_chunks_delete_error,
                exc_info=True,
            )
            if not tolerate_retrieval_chunk_errors and non_tolerated_aux_error is None:
                non_tolerated_aux_error = exc
        if non_tolerated_aux_error is not None:
            raise non_tolerated_aux_error
    finally:
        if deleted_chunks:
            _invalidate_query_caches()

    return (
        deleted_chunks,
        deleted_source_blocks,
        deleted_retrieval_chunks,
        source_blocks_delete_error,
        retrieval_chunks_delete_error,
    )


class DocumentMetadataPatch(BaseModel):
    """색인 메타데이터만 고치기(#343). 보낸 칸만 고치고, null이나 빈 글은 그 칸을 지운다."""
    group_key: str | None = None
    academic_year: int | None = None


# 메타데이터만 고칠 수 있는 칸. 둘 다 원문 청크, 검색 청크, 표 사실의 글과 임베딩에 들지 않는다
METADATA_PATCH_FIELDS = (GROUP_KEY_METADATA_KEY, "academic_year")
METADATA_PATCH_BATCH_SIZE = 500


def _metadata_patch_targets() -> dict:
    """컬렉션마다 (컬렉션, 그 컬렉션이 싣는 고칠 칸). 표 소개 글은 학년도만 싣는다(_build_table_cards).

    표 소개 글은 글에도 「학년도:」 줄이 있어 여기서는 메타데이터만 맞추고, 글과 임베딩은 부른 쪽이 /table-cards/rebuild로 다시 만든다.
    """
    return {
        DOCUMENT_COLLECTION_NAME: (collection, set(METADATA_PATCH_FIELDS)),
        SOURCE_BLOCK_COLLECTION_NAME: (source_block_collection, set(METADATA_PATCH_FIELDS)),
        RETRIEVAL_CHUNK_COLLECTION_NAME: (retrieval_chunk_collection, set(METADATA_PATCH_FIELDS)),
        TABLE_CARD_COLLECTION_NAME: (table_card_collection, {"academic_year"}),
    }


def _patch_document_metadata(document_id: int, values: dict) -> dict:
    """문서 하나의 색인 항목에서 values의 칸만 고친다. 값이 None이면 그 칸을 지운다(Chroma update는 None 칸을 지운다).

    컬렉션마다 그 컬렉션이 싣는 칸만 고친다. 글, 임베딩, 다른 칸은 그대로다. 항목이 하나도 없으면 KeyError.
    고친 뒤 질의 캐시를 비운다(BM25 색인이 메타데이터를 들고 있다). collections에는 고친 컬렉션만 있다.
    """
    document_key = str(document_id)
    plan = {}
    for name, (chroma_collection, carried) in _metadata_patch_targets().items():
        patch = {key: value for key, value in values.items() if key in carried}
        if patch:
            entry_ids = _get_collection_entries_paged(chroma_collection, where={"document_id": document_key}, include=[])["ids"]
            plan[name] = (chroma_collection, patch, entry_ids)
    if not any(entry_ids for _, _, entry_ids in plan.values()):
        raise KeyError(document_key)
    try:
        for chroma_collection, patch, entry_ids in plan.values():
            for start in range(0, len(entry_ids), METADATA_PATCH_BATCH_SIZE):
                batch = entry_ids[start:start + METADATA_PATCH_BATCH_SIZE]
                chroma_collection.update(ids=batch, metadatas=[dict(patch) for _ in batch])
    finally:
        _invalidate_query_caches()
    counts = {name: len(entry_ids) for name, (_, _, entry_ids) in plan.items()}
    logger.info("[metadata_patch] document_id=%s fields=%s counts=%s", document_key, ",".join(sorted(values)), counts)
    return {"document_id": document_key, "updated_entries": sum(counts.values()), "collections": counts,
            "fields": sorted(values)}


async def _run_upload_pipeline(
    tmp_path: str,
    filename: str,
    document_id: int,
    document_metadata: dict | None = None,
    notes_ledger: NotesLedger | None = None,
) -> int:
    """문서 전처리 파이프라인: 로딩 → 정규화 → Two-Pass 청킹 → overlap → 임베딩 → ChromaDB 저장

    주석 대장(notes_ledger, #337)을 주면 표의 주석을 대장으로 정하고, 못 넣은 대장 줄을 notes_ledger.missing에 남긴다.
    """

    def _execute() -> int:
        total_start = time.perf_counter()
        _set_document_progress(document_id, 8, "parse", "문서를 파싱하고 있습니다.")

        # 파서 분기: PDF는 OpenDataLoader, HWP·HWPX·HTML·DOCX는 format_loaders, PPTX·XLSX는 MarkItDown으로 읽는다
        parse_start = time.perf_counter()
        raw_docs = _load_documents(tmp_path, filename)
        parse_elapsed = time.perf_counter() - parse_start
        _set_document_progress(document_id, 18, "parse", "문서 파싱을 완료했습니다.")

        opendataloader_json_start = time.perf_counter()
        opendataloader_json_artifacts = _empty_opendataloader_json_index_artifacts()
        if OPENDATALOADER_JSON_TABLE_FACTS_ENABLED:
            try:
                opendataloader_json_docs = _load_opendataloader_json_documents(tmp_path, filename)
                opendataloader_json_artifacts = _build_opendataloader_json_index_artifacts(
                    opendataloader_json_docs,
                    filename,
                    document_id,
                )
            except Exception:
                logger.exception(
                    "[opendataloader_json_table_facts] document_id=%s filename=%s failed; continuing with markdown table facts",
                    document_id,
                    filename,
                )
                opendataloader_json_artifacts = _empty_opendataloader_json_index_artifacts()
        opendataloader_json_elapsed = time.perf_counter() - opendataloader_json_start
        if OPENDATALOADER_JSON_TABLE_FACTS_ENABLED:
            logger.info(
                "[opendataloader_json_table_facts] document_id=%s filename=%s source_blocks=%s table_facts=%s diagnostics=%s elapsed=%.2fs",
                document_id,
                filename,
                len(opendataloader_json_artifacts.source_docs),
                len(opendataloader_json_artifacts.table_fact_docs),
                opendataloader_json_artifacts.diagnostics_count,
                opendataloader_json_elapsed,
            )

        page_lookup_start = time.perf_counter()
        page_lookup = _build_page_lookup(raw_docs)
        page_lookup_elapsed = time.perf_counter() - page_lookup_start
        _set_document_progress(document_id, 22, "page_lookup", "페이지 정보를 분석하고 있습니다.")

        # 로더 Document 단위 정규화. PDF는 page metadata를 보존해 구조 단서로 활용한다.
        normalize_start = time.perf_counter()
        normalized_docs = _normalize_loaded_documents(raw_docs)
        normalize_elapsed = time.perf_counter() - normalize_start
        _set_document_progress(document_id, 25, "normalize", "문서 텍스트를 정리했습니다.")

        # Two-Pass 청킹 + 연속 중복 line 정리 + 수동 overlap 후처리
        split_start = time.perf_counter()
        split_docs = _split_loaded_documents(normalized_docs, notes_ledger)
        split_elapsed = time.perf_counter() - split_start
        _log_chunk_stats(document_id, filename, "split", split_docs)

        dedupe_start = time.perf_counter()
        deduped_docs = _dedupe_chunk_documents(split_docs)
        dedupe_elapsed = time.perf_counter() - dedupe_start
        _log_chunk_stats(document_id, filename, "deduped", deduped_docs)
        _set_document_progress(document_id, 28, "chunking", "문서를 청크로 나누고 있습니다.")

        merge_start = time.perf_counter()
        merged_docs = _merge_short_chunks(deduped_docs)
        merge_elapsed = time.perf_counter() - merge_start
        _log_chunk_stats(document_id, filename, "merged", merged_docs)

        overlap_start = time.perf_counter()
        final_docs = _apply_overlap(merged_docs, notes_ledger)
        overlap_elapsed = time.perf_counter() - overlap_start
        _log_chunk_stats(document_id, filename, "final", final_docs)
        _set_document_progress(document_id, 30, "chunking", f"청킹을 완료했습니다. ({len(final_docs)} chunks)")

        # 임베딩 + ChromaDB 저장. 청크별 호출 대신 batch 단위로 처리해 HTTP 왕복과 저장 오버헤드를 줄인다.
        page_match_elapsed, embedding_elapsed, chroma_elapsed, index_entries, table_fact_entries, retrieval_chunk_entries = _store_document_chunks(
            final_docs,
            filename,
            document_id,
            page_lookup,
            opendataloader_json_artifacts,
            document_metadata,
            loader_docs=raw_docs,
            notes_ledger=notes_ledger,
        )
        if notes_ledger is not None:
            logger.info("[notes_ledger] document_id=%s missing=%s", document_id, len(notes_ledger.missing))
            for missing in notes_ledger.missing:
                logger.info("[notes_ledger_missing] document_id=%s table=%s side=%s reason=%s line=%s",
                            document_id, missing.table, missing.side, missing.reason, missing.line[:80])
        _set_document_progress(document_id, 95, "chroma", "벡터 저장을 마무리하고 있습니다.")
        total_elapsed = time.perf_counter() - total_start
        logger.info(
            "[upload] document_id=%s filename=%s raw_docs=%s split_chunks=%s deduped_chunks=%s merged_chunks=%s chunks=%s index_entries=%s table_fact_entries=%s opendataloader_json_table_fact_entries=%s retrieval_chunk_entries=%s chunk_size=%s chunk_overlap=%s chunk_merge_min_size=%s table_fact_max_per_chunk=%s embed_table_raw_chunks=%s batch_size=%s parse=%.2fs opendataloader_json=%.2fs page_lookup=%.2fs normalize=%.2fs split=%.2fs dedupe=%.2fs merge=%.2fs overlap=%.2fs page_match=%.2fs embed=%.2fs chroma_add=%.2fs total=%.2fs",
            document_id,
            filename,
            len(raw_docs),
            len(split_docs),
            len(deduped_docs),
            len(merged_docs),
            len(final_docs),
            index_entries,
            table_fact_entries,
            len(opendataloader_json_artifacts.table_fact_docs),
            retrieval_chunk_entries,
            CHUNK_SIZE,
            CHUNK_OVERLAP,
            CHUNK_MERGE_MIN_SIZE,
            TABLE_FACT_MAX_PER_CHUNK,
            EMBED_TABLE_RAW_CHUNKS,
            EMBEDDING_BATCH_SIZE,
            parse_elapsed,
            opendataloader_json_elapsed,
            page_lookup_elapsed,
            normalize_elapsed,
            split_elapsed,
            dedupe_elapsed,
            merge_elapsed,
            overlap_elapsed,
            page_match_elapsed,
            embedding_elapsed,
            chroma_elapsed,
            total_elapsed
        )
        return len(final_docs)

    return await asyncio.to_thread(_execute)


@app.post("/documents")
async def upload_document(
    file: UploadFile = File(...),
    document_id: int = Form(None),
    ledger_id: str | None = Form(None),
    source_url: str | None = Form(None),
    posted_at: str | None = Form(None),
    academic_year: int | None = Form(None),
    category_id: int | None = Form(None),
    category: str | None = Form(None),
    search_excluded: bool = Form(False),
    notes_ledger: str | None = Form(None),
    group_key: str | None = Form(None),
):
    """
    문서 하나를 색인한다. search_excluded가 참이면 표 조회와 표 목록 조회만 되고 어느 검색에도 나오지 않는 문서로 넣는다(#299).
    notes_ledger(주석 대장, JSON 글, #337)를 주면 표의 주석을 기호 규칙 대신 대장으로 정하고, 응답에 원문에서 못 찾아 넣지
    못한 대장 줄 수(notes_ledger_missing)를 더한다. 주지 않으면 응답과 색인이 지금과 같다.
    group_key(같은 종류 문서의 해만 다른 판을 묶는 값, #339)를 주면 모든 색인 항목의 메타데이터에 싣는다.
    """
    _set_document_progress(document_id, 0, "upload", "파일 업로드를 준비하고 있습니다.")
    filename = file.filename or "upload"
    # 문서 대장 정보·카테고리(#126): 백엔드가 검사한 값을 받아 청크마다 메타데이터로 넣는다
    document_metadata = _document_metadata_from_form(
        ledger_id, source_url, posted_at, academic_year, category_id, category, search_excluded, group_key
    )
    try:
        ledger = parse_notes_ledger(notes_ledger)
    except ValueError as error:
        raise HTTPException(status_code=400, detail=str(error)) from error
    ext = filename.rsplit(".", 1)[-1].lower() if "." in filename else ""
    if ext not in ALLOWED_EXTENSIONS:
        raise HTTPException(
            status_code=400,
            detail=f"허용되지 않는 파일 형식입니다. 허용: {', '.join(sorted(ALLOWED_EXTENSIONS))}"
        )

    # 확장자를 임시 파일 suffix로 사용해야 파서가 형식을 올바르게 인식한다
    file_save_start = time.perf_counter()
    bytes_written = 0
    with tempfile.NamedTemporaryFile(delete=False, suffix=f".{ext}") as tmp:
        tmp_path = tmp.name
        while chunk := await file.read(UPLOAD_READ_CHUNK_BYTES):
            tmp.write(chunk)
            bytes_written += len(chunk)

    _set_document_progress(document_id, 5, "upload", "파일 저장을 완료했습니다.")
    logger.info(
        "[upload_file] document_id=%s filename=%s bytes=%s chunk_bytes=%s save=%.2fs metadata_keys=%s",
        document_id,
        filename,
        bytes_written,
        UPLOAD_READ_CHUNK_BYTES,
        time.perf_counter() - file_save_start,
        ",".join(sorted(document_metadata)) or "-",
    )

    try:
        chunk_count = await _run_upload_pipeline(tmp_path, filename, document_id, document_metadata, notes_ledger=ledger)
        _set_document_progress(document_id, 100, "completed", "문서 처리가 완료되었습니다.", status="completed")
        response = {
            "status": "success",
            "filename": filename,
            "chunks": chunk_count
        }
        if ledger is not None:
            response["notes_ledger_missing"] = len(ledger.missing)
        return response
    except UnsupportedDocumentError as error:
        # 암호·배포용 HWP처럼 내용을 읽을 수 없는 문서: 이유를 진행률과 응답에 그대로 남긴다
        logger.warning("[upload] document_id=%s filename=%s unsupported: %s", document_id, filename, error)
        _set_document_progress(document_id, 100, "failed", str(error), status="failed")
        raise HTTPException(status_code=422, detail=str(error)) from error
    except Exception:
        _set_document_progress(document_id, 100, "failed", "문서 처리에 실패했습니다.", status="failed")
        raise
    finally:
        os.unlink(tmp_path)


@app.get("/documents/{document_id}/progress")
def document_progress(document_id: int):
    """문서 처리 진행률을 반환한다."""
    return _get_document_progress(document_id)


class PinnedChunk(BaseModel):
    """평가·학습 데이터 전용(#275): 근거에 꼭 넣을 원문 청크와 그 자리(1부터, [출처 N]의 N이 되기 전 순위)."""

    chunk_id: str = Field(min_length=1)
    rank: int = Field(ge=1, le=20)


# 질의응답 요청 스키마. Pydantic BaseModel로 JSON body를 자동 파싱·검증
class QueryRequest(BaseModel):
    question: str
    top_k: int = Field(default=DEFAULT_TOP_K, ge=1, le=20)  # 검색할 유사 청크 수
    system_prompt: str | None = None  # Spring Boot 관리자 프롬프트 설정. 미전달 시 기본값 사용
    # 평가용(M1 11번 채점기): 이 답을 만든 바로 그 실행의 단계별 후보(글 전체)·프롬프트·생성 종료 이유를 함께 돌려준다.
    # 운영 경로(Spring Boot)는 보내지 않으므로 응답이 바뀌지 않는다. /query에만 있다.
    include_eval_trace: bool = False
    # 평가·학습 데이터 전용(ADR-0047·0048): 검색 후보에서 뺄 문서(대장 번호)와 원문 청크(청크 id), 프롬프트의 '오늘' 날짜.
    # 학습 예시의 근거를 질문 재료가 올라온 날의 서비스 색인 모양으로 만들고, 답이 든 청크를 빼서 답없음 예시를 만든다.
    # 운영 경로(Spring Boot)는 보내지 않으므로 응답이 바뀌지 않는다. /query에만 있다.
    exclude_ledger_ids: list[str] = Field(default_factory=list)
    exclude_chunk_ids: list[str] = Field(default_factory=list)
    as_of: date | None = None
    # 평가·학습 데이터 전용(#275): 지정한 원문 청크를 검색 결과의 정한 자리에 넣고 나머지는 검색 순서대로 조립한다.
    # 정답 청크를 근거에 꼭 넣되 자리를 바꿔 가며 학습 예시를 만든다(1차 학습은 정답이 늘 첫째여서 둘째 이후면 거절했다).
    # 운영 경로(Spring Boot)는 보내지 않으므로 응답이 바뀌지 않는다. /query에만 있다.
    pinned_chunks: list[PinnedChunk] = Field(default_factory=list)
    # 처리 기록(ADR-0052): 답 끝에 프롬프트·단계별 걸린 초·근거 후보별 검색 점수·모델 설정을 trace로 함께 돌려준다.
    # 백엔드가 답마다 저장해 관리자 개발자 모드에서 본다. /query와 /query/stream 모두 있다. 평가 실행기는 보내지 않는다.
    include_trace: bool = False


class TableCardRebuildRequest(BaseModel):
    """표 소개 글 다시 만들기(관리용). document_ids를 보내지 않으면 색인된 모든 문서를 다시 만든다."""
    document_ids: list[int] | None = None


class ReviewCatalogEntry(BaseModel):
    """묶음 후보를 셀 문서 하나(backend 문서 목록의 한 행). 표 머리와 본문 줄은 AI 서버가 색인에서 읽는다."""
    document_id: int | str
    title: str | None = None
    parent_title: str | None = None
    board: str | None = None
    posted_at: str | None = None
    academic_year: int | None = None
    group_key: str | None = None
    post_key: str | None = None  # 같은 글(본문과 첨부)이 같은 값(선택). 없으면 상위 글 제목과 게시일로 가린다


class GroupCandidatesRequest(BaseModel):
    """관리자 문서 검토(#343): 대상 문서 하나의 묶음 후보와 학년도 후보를 문서 목록 안에서 찾는다."""
    document_id: int | str
    catalog: list[ReviewCatalogEntry]


class RagTraceRequest(BaseModel):
    """RAG 검색 파이프라인을 답변 생성 없이 추적하기 위한 디버그 요청이다."""
    question: str
    top_k: int = Field(default=DEFAULT_TOP_K, ge=1, le=20)
    system_prompt: str | None = None
    include_vectors: bool = False
    vector_preview_size: int = Field(default=8, ge=0, le=32)


DEFAULT_SYSTEM_PROMPT = (
    "너는 인하공업전문대학 문서를 근거로 답변하는 안내 챗봇이다."
)


# 표 사실 문장('표 검색 정보')을 가리키는 지시문 두 줄. 표 블록이 켜지면 표 사실 문장과 함께 뺀다(#274, 명세 4절).
# 규칙 번호는 다시 매기지 않았다(3 다음이 5). 다시 매기면 프롬프트 글이 바뀌므로 입력 틀 판 번호를 올린다
TABLE_FACT_RULE = "4. 검색 근거에 '표 검색 정보'가 있으면 원본 표보다 먼저 사용해 행, 열, 값 관계를 판단한다."
TABLE_FACT_CHECK = "- [검색 근거]의 '표 검색 정보'가 있으면 표의 행/열/값 판단에 우선 사용한다."


# 입력 틀 판 번호(#275): 프롬프트의 고정 글(날짜 줄, 시스템 문장, 규칙, 근거 블록 머리말과 이름표, 답변 직전 확인)이나
# 조립 규칙을 바꾸면 올린다. 서버 응답의 실행 설정에 실려 학습 데이터 기록에 남는다 — 틀이 바뀌면 그 틀로 학습한 모델을
# 다시 맞춰야 한다. 프롬프트 전문 고정 테스트(tests/test_prompt_golden.py)가 골든 글과 판 번호의 짝을 본다
PROMPT_TEMPLATE_VERSION = 1


MANDATORY_RAG_PROMPT = (
    "필수 답변 규칙:\n"
    "1. 반드시 [검색 근거]에 있는 내용만 사용한다.\n"
    "2. [검색 근거]에 없는 절차, 조건, 날짜, 숫자, 서류, 주의사항, 조언은 만들지 않는다.\n"
    "3. 질문이 방법, 절차, 주의사항을 묻는 경우 [검색 근거]의 절차, 유의사항, 안내 문구를 우선 추출한다.\n"
    f"{TABLE_FACT_RULE}\n"
    "5. 표에서 숫자, 날짜, 인원, 점수, 기간을 답할 때는 질문의 행 이름과 열 이름에 직접 대응하는 값만 사용한다.\n"
    "6. 여러 표가 검색되면 질문의 단어와 가장 많이 겹치는 표 제목, 행 이름, 열 이름을 가진 근거를 우선한다.\n"
    "7. 질문에 없는 다른 표나 다른 섹션의 통계값을 섞지 않는다.\n"
    "8. '약', '일반적으로', '대부분의 경우'처럼 근거를 흐리는 표현을 쓰지 않는다.\n"
    # 거절 문장은 모델이 학습으로 바로 쓰고 화면에도 그대로 보인다(ADR-0050 2026-11-02 변경). 규칙은 옛 모양 그대로 두고
    # 따옴표 안 문장만 바꿨다. 학습 데이터 도구는 따옴표 안 문장으로 거절 규칙을 알아보고 목표 답의 거절 문장과 맞는지 본다
    # (tools/corpus trainset prompts.REFUSAL) — 문장을 바꾸면 그쪽도 함께 바꾼다
    "9. 근거가 부족하면 부족한 항목을 지어내지 말고 '학교 홈페이지 안내에서 찾지 못했습니다.'라고 답한다.\n"
    "10. 문서에 없는 일반 조언이나 외부 지식을 덧붙이지 않는다.\n"
    "11. '학교 홈페이지 안내에서 찾지 못했습니다.'라고 답하는 경우에도 일반적인 추천 사항을 이어서 쓰지 않는다."
)


QUERY_TERM_SYNONYMS = {
    "방법": {"방법", "절차", "신청", "신청절차", "제출"},
    "주의사항": {"주의사항", "유의사항", "유의", "주의"},
    "전과": {"전과", "전과제도", "전과시행"},
    "모집": {"모집", "모집인원", "모집정원", "정원"},
    "인원": {"인원", "모집인원", "모집정원", "정원"},
    "정원": {"정원", "모집인원", "모집정원", "인원"},
    "공식": {"공식", "수식"},
    "수식": {"수식", "공식"},
    "상수": {"상수", "계수", "값"},
    "계수": {"계수", "상수", "값"},
    "값": {"값", "수치"},
    "일정": {"일정", "기간", "날짜"},
    "기간": {"기간", "일정", "날짜"},
    "날짜": {"날짜", "일정", "기간"},
}

QUERY_GENERIC_TERMS = {
    "방법", "절차", "신청", "주의사항", "유의사항", "모집", "인원", "정원",
    "모집인원", "모집정원", "정보", "알려줘", "어디", "어떤", "뭐야", "무엇",
}
QUERY_COMPOUND_FUNCTION_TERMS = {"알려줘", "어디", "어떤", "뭐야", "무엇", "무슨", "언제", "어떻게"}

QUERY_WEAK_SUBJECT_TERMS = {
    "학생", "재학생", "학교", "대학", "우리", "인하공업전문대학", "인하공전",
}

QUERY_TABLE_INTENT_TERMS = {
    "값", "수치", "공식", "수식", "상수", "계수", "인원", "정원", "모집", "모집인원", "모집정원",
    "점수", "가산점", "등급", "기간", "날짜", "일정", "서류", "자격", "학과", "과목", "항목",
    "복장", "상의", "하의", "신발",
}
QUERY_LIST_COLLECTION_TERMS = {"학과", "과목", "서류", "시설", "항목", "종류", "전형", "대상"}
QUERY_COLLECTION_WHERE_TERMS = {"학과", "과목", "서류", "항목", "종류", "전형", "대상"}
# "어디"는 "어느 학과"처럼 목록 질문에도 쓰이므로 실제 장소를 뜻하는 anchor에서 제외한다.
QUERY_PHYSICAL_LOCATION_TERMS = {"위치", "장소", "주소", "소재지", "몇층", "층", "호관"}

TABLE_STATISTIC_TERMS = {"결과", "평균", "최저", "최고", "경쟁", "경쟁률", "예비", "순위", "등급"}
BM25_K1 = 1.5
BM25_B = 0.75
KIWI_SEARCH_TAG_PREFIXES = ("NN", "SL", "SN", "XR")
INTENT_PRIORITY = (
    "location", "time", "cost", "attire", "documents",
    "eligibility", "count", "schedule", "method", "formula", "list",
)
INTENT_QUERY_TERMS = {
    "list": {"무엇", "뭐", "무슨", "어떤", "목록", "종류", "있어", "있나요", "있습니까", "포함"},
    "location": {"어디", "위치", "장소", "주소", "소재지", "몇층", "층", "호관", "찾아오"},
    "time": {"시간", "이용시간", "운영시간", "언제", "몇시", "기간", "평일", "주말", "공휴일", "방학"},
    "cost": {"비용", "금액", "얼마", "요금", "가격", "납부", "원", "무료"},
    "attire": {"복장", "옷", "상의", "하의", "신발", "티셔츠", "스타킹", "단화"},
    "documents": {"서류", "제출서류", "증빙", "첨부", "제출", "준비물"},
    "eligibility": {"자격", "지원자격", "대상", "조건", "요건"},
    "count": {"인원", "정원", "모집인원", "모집정원", "몇명", "명"},
    "method": {"방법", "절차", "어떻게", "신청", "진행", "처리"},
    "schedule": {"일정", "날짜", "기간", "접수", "발표", "마감"},
    "formula": {"공식", "수식", "계산", "산식"},
}
INTENT_EVIDENCE_TERMS = {
    "list": {"시설", "목록", "종류", "항목", "포함", "운영", "이용"},
    "location": {"위치", "장소", "주소", "소재지", "호관", "층", "도로", "길", "정문", "후문", "옆", "앞", "뒤", "내", "근처", "캠퍼스"},
    "time": {"시간", "이용", "이용시간", "운영시간", "기간", "평일", "주말", "공휴일", "방학", "중식", "휴무", "운영"},
    "cost": {"비용", "금액", "요금", "가격", "납부", "원", "무료", "환불"},
    "attire": {"복장", "수험생", "상의", "하의", "신발", "티셔츠", "스타킹", "단화", "바지", "스커트"},
    "documents": {"서류", "제출서류", "증빙", "첨부", "제출", "발급", "원본", "사본"},
    "eligibility": {"자격", "대상", "조건", "요건", "해당자", "지원"},
    "count": {"인원", "정원", "모집", "모집인원", "모집정원", "명", "합계", "총"},
    "method": {"방법", "절차", "신청", "제출", "접수", "처리", "승인"},
    "schedule": {"일정", "날짜", "기간", "접수", "발표", "마감", "등록"},
    "formula": {"공식", "수식", "계산", "산식", "계수", "상수", "값"},
}
INTENT_EVIDENCE_PATTERNS = {
    "location": [
        r"\d+\s*호관",
        r"\d+\s*층",
        r"(정문|후문|도로|길|로|동|번지)\s*(앞|옆|뒤|근처|내)?",
    ],
    "time": [
        r"\d{1,2}\s*:\s*\d{2}",
        r"\d{1,2}\s*시",
        r"(평일|주말|공휴일|방학|중식|휴무)",
    ],
    "cost": [
        r"\d[\d,]*\s*원",
        r"(무료|비용|금액|요금)",
    ],
    "attire": [
        r"(상의|하의|신발)\s*[:：]",
        r"(흰색\s*반팔\s*티셔츠|스커트|스타킹|단정한\s*바지|단화)",
    ],
    "count": [
        r"\d[\d,]*\s*명",
        r"(모집\s*정원|모집\s*인원|합계|총)\s*[=:]?\s*\d+",
    ],
    "list": [
        r"^\s*[-*]\s+",
        r".+\s*:\s*.+",
    ],
}
QUERY_NON_SUBJECT_PATTERNS = (
    r"^(몇)?명(이야|인가요|인가|인지|입니까|이에요|예요)?$",
    r"^(몇)?시(야|인가요|인가|인지|입니까|이에요|예요)?$",
    r"^(어디|언제|무엇|뭐|어떤|무슨|어떻게)(.*)?$",
    r"^(있어|있나요|있습니까|돼|되나요|될까|인가요)$",
)
STRICT_LOCAL_EVIDENCE_INTENTS = {"location", "time", "cost", "count", "attire"}
TABLE_BRIDGE_EVIDENCE_INTENTS = {
    "attire", "documents", "eligibility", "count", "method", "schedule", "time", "cost", "location", "formula", "list",
}
TABLE_DIRECT_ROW_ATTRIBUTE_INTENTS = {"count", "formula"}
INTENT_DEFAULT_LABELS = {
    "attire": "복장",
    "documents": "준비물/서류",
    "eligibility": "자격",
    "count": "인원",
    "list": "목록",
    "method": "방법",
    "schedule": "일정",
    "time": "시간",
    "cost": "비용",
    "location": "위치",
    "formula": "공식",
}
TABLE_BRIDGE_CONTEXT_LABEL_TERMS = ("면접", "정시", "수시1차", "수시2차", "수시")
TABLE_FACT_LABEL_KEYS = {"구분", "분류", "유형"}
MONEY_VALUE_PATTERN = re.compile(r"\d[\d,]*(?:\.\d+)?\s*(?:(?:천|만|억|조)\s*)?원")


@dataclass(frozen=True)
class QueryAnalysis:
    """BM25 검색어·표 사실 고르기·근거 발췌에 쓰는 질문 분석 결과다."""
    tokens: list[str]
    subject_terms: set[str]
    intent: str | None
    primary_terms: set[str]
    context_terms: set[str]


@dataclass(frozen=True)
class SparseIndexRecord:
    """BM25 점수 계산에 필요한 raw chunk의 sparse search 정보를 보관한다."""
    chunk_id: str
    document: str
    metadata: dict
    token_frequencies: dict[str, int]
    document_length: int


@dataclass(frozen=True)
class SparseSearchIndex:
    """매 질의마다 Chroma 전체 문서를 다시 가져오지 않기 위한 인메모리 BM25 index다."""
    records: list[SparseIndexRecord]
    document_frequencies: dict[str, int]
    postings: dict[str, set[int]]
    average_length: float


def _format_page_label(meta: dict) -> str:
    """검색 근거 context에 넣을 PDF page label을 만든다."""
    start_page = meta.get("page_start") or meta.get("page")
    end_page = meta.get("page_end")
    if start_page is None:
        return ""
    if end_page is not None and str(end_page) != str(start_page):
        return f"PDF {start_page}-{end_page}페이지"
    return f"PDF {start_page}페이지"


def _format_header_path(meta: dict) -> str:
    """검색 근거 context에 넣을 Markdown header 경로를 만든다."""
    headers = [
        str(meta.get(header_key, "")).strip()
        for header_key in HEADER_METADATA_KEYS
        if str(meta.get(header_key, "")).strip()
    ]
    return " > ".join(headers)


def _source_response_header_metadata(meta: dict) -> dict[str, object]:
    """사용자 source 응답에는 표 값처럼 보이는 header component를 노출하지 않는다."""
    headers: dict[str, object] = {}
    for header_key in HEADER_METADATA_KEYS:
        value = meta.get(header_key)
        if value is None:
            continue

        text = str(value).strip()
        if (
            not text
            or section_path_component_is_suspect(text)
            or SOURCE_RESPONSE_AREA_HEADER_PATTERN.fullmatch(text)
        ):
            continue

        headers[header_key] = value
    return headers


def _format_chunk_label(meta: dict, chunk_id: str) -> str:
    """검색 근거 context에 넣을 문서 내 청크 순번 label을 만든다."""
    chunk_index = meta.get("chunk_index", _parse_chunk_index(chunk_id))
    if chunk_index is None:
        return ""
    try:
        return f"문서 내 {int(chunk_index) + 1}번째 청크"
    except (TypeError, ValueError):
        return f"문서 내 {chunk_index}번째 청크"


def _normalize_query_token(token: str) -> str:
    """조사와 어미가 붙은 질문 token을 검색 발췌용 핵심어로 정리한다."""
    normalized = token.strip().lower()
    for suffix in (
        "인가요", "입니까", "이에요", "예요", "인가", "인지", "이야",
        "에게는", "한테는", "에서는", "으로는", "로는", "에는",
        "으로", "에서", "에게", "한테", "부터", "까지",
        "은", "는", "이", "가", "을", "를", "의", "도", "만", "와", "과", "에", "로",
    ):
        if len(normalized) > len(suffix) and normalized.endswith(suffix):
            return normalized[: -len(suffix)]
    return normalized


def _extract_query_terms(question: str) -> set[str]:
    """질문에서 검색 context 발췌에 사용할 핵심어와 간단한 동의어를 추출한다."""
    terms: set[str] = set()
    for token in re.findall(r"[0-9A-Za-z가-힣]+", question):
        normalized = _normalize_query_token(token)
        if len(normalized) < 2:
            continue
        terms.add(normalized)
        terms.update(QUERY_TERM_SYNONYMS.get(normalized, set()))
    return terms


def _extract_ordered_query_terms(question: str) -> list[str]:
    """질문 원문 순서를 유지한 normalized token 목록을 만든다."""
    ordered_terms: list[str] = []
    for token in re.findall(r"[0-9A-Za-z가-힣]+", question):
        normalized = _normalize_query_token(token)
        if len(normalized) >= 2:
            ordered_terms.append(normalized)
    return ordered_terms


def _is_compound_subject_token(token: str, subject_exclusion_terms: set[str]) -> bool:
    """띄어쓴 복합명사 후보에 포함해도 되는 질문 token인지 판단한다."""
    if len(token) < 2:
        return False
    if token in subject_exclusion_terms or token in QUERY_COMPOUND_FUNCTION_TERMS:
        return False
    if any(re.match(pattern, token) for pattern in QUERY_NON_SUBJECT_PATTERNS):
        return False
    return True


def _derive_compound_primary_terms(question: str, subject_exclusion_terms: set[str]) -> set[str]:
    """띄어쓴 복합명사 질문을 붙여 쓴 문서 표현과 맞추기 위한 후보를 만든다."""
    ordered_terms = [
        term for term in _extract_ordered_query_terms(question)
        if _is_compound_subject_token(term, subject_exclusion_terms)
    ]
    compounds: set[str] = set()
    for start_index in range(len(ordered_terms)):
        for end_index in range(start_index + 2, min(len(ordered_terms), start_index + 4) + 1):
            compound = "".join(ordered_terms[start_index:end_index])
            if len(compound) >= 4:
                compounds.add(compound)
    return compounds


def _compact_search_text(text: str) -> str:
    """띄어쓰기 차이를 줄여 subject label 비교에 사용할 compact text를 만든다."""
    return re.sub(r"[^0-9a-z가-힣]+", "", text.lower())


def _term_in_text(term: str, text: str) -> bool:
    """일반 포함과 공백 제거 포함을 함께 확인한다."""
    normalized_term = term.lower()
    normalized_text = text.lower()
    if normalized_term in normalized_text:
        return True
    return _compact_search_text(normalized_term) in _compact_search_text(normalized_text)


def _extract_lexical_query_terms(question: str) -> tuple[set[str], set[str]]:
    """table_fact lexical 보강 검색에 사용할 주제어와 의도어를 나눈다."""
    subject_terms: set[str] = set()
    intent_terms: set[str] = set()
    normalized_question = _compact_search_text(question)
    raw_tokens = [token.strip().lower() for token in re.findall(r"[0-9A-Za-z가-힣]+", question)]
    normalized_tokens = [_normalize_query_token(token) for token in raw_tokens]
    detected_intent = _detect_query_intent(
        question,
        [token for token in normalized_tokens if len(token) >= 2],
    )
    table_intent_terms = set(QUERY_TABLE_INTENT_TERMS)
    if detected_intent:
        table_intent_terms.update(INTENT_QUERY_TERMS.get(detected_intent, set()))

    for raw_token, normalized in zip(raw_tokens, normalized_tokens):
        if len(normalized) < 2 and normalized not in table_intent_terms:
            continue

        expanded_terms = {raw_token, normalized}
        expanded_terms.update(QUERY_TERM_SYNONYMS.get(normalized, set()))
        if expanded_terms & table_intent_terms:
            intent_terms.update(term for term in expanded_terms if len(term) >= 2)
        else:
            subject_terms.update(term for term in expanded_terms if len(term) >= 3 and term not in QUERY_GENERIC_TERMS)

    if "전공심화" in normalized_question and ("과목" in normalized_question or "학과" in normalized_question):
        subject_terms.update({"전공심화", "전공심화과정"})
        intent_terms.update({"학과", "개설학과", "모집단위"})

    return subject_terms, intent_terms


TABLE_PRIMARY_COUNT_COLUMN_PATTERN = re.compile(r"(모집\s*정원|모집정원|합계|총|전체|total)\s*=")


@dataclass(frozen=True)
class PreparedTableFact:
    """채점에 쓰는 표 사실 하나. 질문과 상관없는 계산(소문자·공백 제거·금액·합계 열·통계어)을 미리 해 둔다."""

    chunk_id: str
    document: str
    metadata: dict
    lower: str
    compact: str
    has_money_value: bool
    has_primary_count_column: bool
    has_statistic_term: bool


def _prepare_table_fact(fact: str, chunk_id: str = "", metadata: dict | None = None) -> PreparedTableFact:
    """표 사실 글에서 질문과 무관한 채점 재료를 한 번만 계산한다."""
    fact_lower = fact.lower()
    return PreparedTableFact(
        chunk_id=chunk_id,
        document=fact,
        metadata=metadata or {},
        lower=fact_lower,
        compact=_compact_search_text(fact_lower),
        has_money_value=bool(MONEY_VALUE_PATTERN.search(fact)),
        has_primary_count_column=bool(TABLE_PRIMARY_COUNT_COLUMN_PATTERN.search(fact_lower)),
        has_statistic_term=any(term in fact_lower for term in TABLE_STATISTIC_TERMS),
    )


def _prepare_query_terms(terms: set[str]) -> list[tuple[str, str]]:
    """질문 단어마다 _term_in_text가 쓰는 소문자형과 공백 제거형을 한 번만 만든다."""
    return [(term.lower(), _compact_search_text(term.lower())) for term in terms]


def _prepared_term_in_fact(term: tuple[str, str], fact: PreparedTableFact) -> bool:
    """_term_in_text와 같은 판정(일반 포함 또는 공백 제거 포함)을 미리 만든 값으로 한다."""
    term_lower, term_compact = term
    return term_lower in fact.lower or term_compact in fact.compact


def _score_prepared_table_fact(
    fact: PreparedTableFact,
    subject_terms: list[tuple[str, str]],
    intent_terms: list[tuple[str, str]],
    raw_intent_terms: set[str],
    allow_cost_subject_fallback: bool = False,
) -> int:
    """질문과 table_fact의 lexical 관련도를 계산한다. 표 사실·질문 단어는 미리 준비한 것을 받는다."""
    asks_cost_value = bool(raw_intent_terms & INTENT_QUERY_TERMS["cost"])
    subject_matches = any(_prepared_term_in_fact(term, fact) for term in subject_terms)
    if subject_terms and not subject_matches:
        if not (allow_cost_subject_fallback and asks_cost_value and fact.has_money_value):
            return 0

    score = 0
    score += sum(12 for term in subject_terms if _prepared_term_in_fact(term, fact))
    score += sum(4 for term in intent_terms if _prepared_term_in_fact(term, fact))
    if asks_cost_value and fact.has_money_value:
        score += 24

    asks_count_value = bool(raw_intent_terms & {"모집", "인원", "정원", "모집인원", "모집정원"})
    if asks_count_value and fact.has_primary_count_column:
        score += 20
    if asks_count_value and fact.has_statistic_term:
        score -= 10

    return max(score, 0)


def _score_table_fact_for_question(fact: str, question: str, allow_cost_subject_fallback: bool = False) -> int:
    """질문과 table_fact의 lexical 관련도를 계산한다."""
    subject_terms, intent_terms = _extract_lexical_query_terms(question)
    return _score_prepared_table_fact(
        _prepare_table_fact(fact),
        _prepare_query_terms(subject_terms),
        _prepare_query_terms(intent_terms),
        intent_terms,
        allow_cost_subject_fallback,
    )


def _get_collection_entries_paged(
    chroma_collection,
    where: dict | None,
    include: list[str],
    max_entries: int | None = None,
) -> dict:
    """where에 맞는 항목(None이면 전부)을 CHROMA_GET_PAGE_SIZE씩 나눠 가져온다. max_entries가 있으면 그 수까지만 가져온다."""
    ids: list = []
    documents: list = []
    metadatas: list = []
    offset = 0
    while max_entries is None or len(ids) < max_entries:
        page_limit = CHROMA_GET_PAGE_SIZE if max_entries is None else min(CHROMA_GET_PAGE_SIZE, max_entries - len(ids))
        page = chroma_collection.get(where=where, include=include, limit=page_limit, offset=offset)
        page_ids = page.get("ids") or []
        ids.extend(page_ids)
        documents.extend(page.get("documents") or [])
        metadatas.extend(page.get("metadatas") or [])
        if len(page_ids) < page_limit:
            break
        offset += len(page_ids)
    return {"ids": ids, "documents": documents, "metadatas": metadatas}


def _invalidate_table_fact_cache() -> None:
    """문서 업로드/삭제 후 다음 표 질의에서 표 사실 캐시를 다시 만들도록 무효화한다."""
    global _table_fact_cache
    with _table_fact_cache_lock:
        _table_fact_cache = None


def _get_table_fact_cache() -> list[PreparedTableFact]:
    """
    table_fact 전체를 처음 쓸 때 한 번 Chroma에서 나눠 가져와 채점 재료와 함께 메모리에 둔다.
    질의마다 표 사실 전체를 Chroma에서 다시 받지 않기 위한 query-time cache다(BM25 index와 같은 방식).
    """
    global _table_fact_cache
    with _table_fact_cache_lock:
        if _table_fact_cache is None:
            started = time.perf_counter()
            results = _get_collection_entries_paged(
                collection,
                where={"chunk_role": "table_fact"},
                include=["documents", "metadatas"],
            )
            _table_fact_cache = [
                _prepare_table_fact(str(document), str(chunk_id), metadata)
                for chunk_id, document, metadata in zip(
                    results["ids"],
                    results["documents"],
                    results["metadatas"],
                )
            ]
            logger.info(
                "[table_fact_cache_built] entries=%s elapsed=%.2fs",
                len(_table_fact_cache),
                time.perf_counter() - started,
            )
        return _table_fact_cache


@dataclass(frozen=True)
class CandidateExclusion:
    """평가·학습 데이터 전용 제외 목록(ADR-0047·0048): 검색 후보에서 뺄 문서(대장 번호)와 원문 청크(청크 id).

    세 검색기(벡터·BM25·표 사실)가 후보를 개수로 자르기 전에 이것으로 거른다. 운영 경로는 만들지 않는다.
    표 사실은 부모 청크(parent_chunk_id), 검색용 청크는 부모 원문 청크로도 본다 — 답이 든 원문 청크를 빼면
    그 청크에서 나온 표 사실·검색용 청크도 함께 빠진다. 표 소개 글은 그 표의 조각 가운데 하나라도 뺀 청크면 빠진다.
    """

    ledger_ids: frozenset[str] = frozenset()
    chunk_ids: frozenset[str] = frozenset()

    @classmethod
    def of(cls, ledger_ids, chunk_ids) -> "CandidateExclusion | None":
        """요청 값으로 만든다. 뺄 것이 없으면 None(운영과 같은 경로)."""
        ledgers = frozenset(str(value).strip() for value in ledger_ids or () if str(value).strip())
        chunks = frozenset(str(value).strip() for value in chunk_ids or () if str(value).strip())
        return cls(ledgers, chunks) if ledgers or chunks else None

    def excludes(self, meta: dict | None, chunk_id) -> bool:
        meta = meta or {}
        if self.ledger_ids and str(meta.get("ledger_id") or "").strip() in self.ledger_ids:
            return True
        if not self.chunk_ids:
            return False
        own = {str(chunk_id), str(meta.get("parent_chunk_id") or "").strip(), _retrieval_parent_chunk_id(meta),
               *(meta.get(TABLE_CARD_CHUNK_IDS_METADATA_KEY) or ())}
        return bool(own & self.chunk_ids)


def _lookup_lexical_table_fact_candidates(
    question: str,
    limit: int = 5,
    exclusion: CandidateExclusion | None = None,
) -> list[dict]:
    """표 질의에서 벡터 검색이 놓치는 table_fact 후보를 score와 함께 찾는다. exclusion은 평가 전용 제외 목록이다."""
    subject_terms, intent_terms = _extract_lexical_query_terms(question)
    if not subject_terms or not intent_terms:
        return []

    try:
        table_facts = _get_table_fact_cache()
    except Exception:
        logger.exception("[query_table_fact_lexical] failed")
        return []

    prepared_subject_terms = _prepare_query_terms(subject_terms)
    prepared_intent_terms = _prepare_query_terms(intent_terms)
    candidates: list[tuple[int, PreparedTableFact]] = []
    for fact in table_facts:
        if exclusion and exclusion.excludes(fact.metadata, fact.chunk_id):
            continue
        score = _score_prepared_table_fact(fact, prepared_subject_terms, prepared_intent_terms, intent_terms)
        if score <= 0:
            continue
        candidates.append((score, fact))

    candidates.sort(key=lambda candidate: candidate[0], reverse=True)
    selected = candidates[:limit]
    logger.info(
        "[query_table_fact_lexical] subject_terms=%s intent_terms=%s candidates=%s selected=%s",
        ",".join(sorted(subject_terms)) or "none",
        ",".join(sorted(intent_terms)) or "none",
        len(candidates),
        len(selected),
    )
    return [
        {
            "rank": index + 1,
            "table_fact_score": score,
            "chunk_id": fact.chunk_id,
            "document": fact.document,
            # 캐시의 metadata를 뒤 단계가 바꾸지 못하게 복사해서 넘긴다.
            "metadata": dict(fact.metadata),
        }
        for index, (score, fact) in enumerate(selected)
    ]


def _candidate_lists(candidates: list[dict]) -> tuple[list[str], list[dict], list[str]]:
    """검색기 후보(dict) 목록을 글·메타데이터·청크 id 목록 셋으로 나눈다. 점수는 호출자가 후보에서 따로 읽는다."""
    return (
        [candidate["document"] for candidate in candidates],
        [candidate["metadata"] for candidate in candidates],
        [candidate["chunk_id"] for candidate in candidates],
    )


def _get_kiwi():
    """Kiwi 형태소 분석기를 lazy initialization으로 준비한다."""
    global _kiwi_analyzer
    if Kiwi is None:
        return None
    if _kiwi_analyzer is None:
        with _kiwi_lock:
            if _kiwi_analyzer is None:
                _kiwi_analyzer = Kiwi()
    return _kiwi_analyzer


def _tokenize_sparse_search_fallback(text: str) -> list[str]:
    """Kiwi를 사용할 수 없을 때 BM25 검색에 쓸 fallback token을 만든다."""
    tokens: list[str] = []
    for raw_token in re.findall(r"[0-9A-Za-z가-힣]+", text.lower()):
        normalized = _normalize_query_token(raw_token)
        for token in {raw_token, normalized}:
            if len(token) < 2:
                continue
            tokens.append(token)
    return tokens


def _tokenize_sparse_search(text: str) -> list[str]:
    """한국어 형태소 분석 기반 BM25 token을 만든다."""
    kiwi = _get_kiwi()
    if kiwi is None:
        return _tokenize_sparse_search_fallback(text)

    tokens: list[str] = []
    try:
        analyzed_tokens = kiwi.tokenize(text, normalize_coda=True)
    except Exception:
        logger.exception("[query_tokenize] kiwi_failed")
        return _tokenize_sparse_search_fallback(text)

    for token in analyzed_tokens:
        form = str(getattr(token, "form", "")).strip().lower()
        tag = str(getattr(token, "tag", ""))
        if len(form) < 2:
            continue
        if tag.startswith(KIWI_SEARCH_TAG_PREFIXES):
            tokens.append(form)

    if tokens:
        return tokens
    return _tokenize_sparse_search_fallback(text)


def _detect_query_intent(question: str, tokens: list[str]) -> str | None:
    """질문이 묻는 속성 intent를 보수적으로 분류한다."""
    normalized_question = question.lower().replace(" ", "")
    token_set = set(tokens)
    if _is_collection_list_question(normalized_question):
        return "list"
    for intent in INTENT_PRIORITY:
        terms = INTENT_QUERY_TERMS.get(intent, set())
        if token_set & terms:
            return intent
        if any(term in normalized_question for term in terms if len(term) >= 2):
            return intent
    return None


def _is_collection_list_question(normalized_question: str) -> bool:
    """'어디'가 장소가 아니라 대상 목록을 묻는 표현인지 판단한다."""
    if any(term in normalized_question for term in QUERY_PHYSICAL_LOCATION_TERMS):
        return False
    if not any(term in normalized_question for term in QUERY_LIST_COLLECTION_TERMS):
        return False
    if not any(term in normalized_question for term in ("어디", "무엇", "뭐", "어떤", "무슨", "목록", "종류")):
        return False
    if _is_physical_where_existence_question(normalized_question):
        return False
    return True


def _is_physical_where_existence_question(normalized_question: str) -> bool:
    """'어디에 있어'처럼 실제 위치를 묻는 패턴인지 확인한다."""
    if not any(pattern in normalized_question for pattern in ("어디에있", "어디있")):
        return False
    return not any(term in normalized_question for term in QUERY_COLLECTION_WHERE_TERMS)


def _is_non_subject_query_token(token: str, intent_terms: set[str]) -> bool:
    """질문 기능어와 intent 표현을 subject 후보에서 제외한다."""
    if token in QUERY_GENERIC_TERMS or token in intent_terms:
        return True
    if any(re.match(pattern, token) for pattern in QUERY_NON_SUBJECT_PATTERNS):
        return True
    if any(term in token for term in intent_terms if len(term) >= 2):
        return True
    return False


def _analyze_query(question: str) -> QueryAnalysis:
    """BM25 검색어·표 사실 고르기·근거 발췌에 쓸 subject와 intent를 분석한다."""
    tokens = _tokenize_sparse_search(question)
    intent = _detect_query_intent(question, tokens)
    intent_terms = set().union(*INTENT_QUERY_TERMS.values())
    subject_exclusion_terms = set(intent_terms)
    if intent and intent != "list":
        subject_exclusion_terms.update(INTENT_EVIDENCE_TERMS.get(intent, set()))
    subject_terms: set[str] = set()
    for token in tokens:
        normalized = _normalize_query_token(token)
        candidate = normalized if len(normalized) >= 2 else token
        if len(candidate) >= 2 and not _is_non_subject_query_token(candidate, subject_exclusion_terms):
            subject_terms.add(candidate)
    raw_terms = _extract_query_terms(question)
    primary_terms = {
        term for term in raw_terms
        if len(term) >= 2 and not _is_non_subject_query_token(term, subject_exclusion_terms)
    }
    primary_terms.update(_derive_compound_primary_terms(question, subject_exclusion_terms))
    context_terms = set(tokens)
    context_terms.update(raw_terms)
    context_terms.update(subject_terms)
    context_terms.update(primary_terms)
    return QueryAnalysis(
        tokens=tokens,
        subject_terms=subject_terms,
        intent=intent,
        primary_terms=primary_terms,
        context_terms={term for term in context_terms if len(term) >= 2},
    )


def _build_sparse_search_text(document: str, metadata: dict) -> str:
    """raw chunk 본문과 header 경로를 BM25 scoring 대상 text로 합친다."""
    header_path = _format_header_path(metadata)
    if not header_path:
        return document
    return f"{header_path}\n{header_path}\n{document}"


def _invalidate_bm25_sparse_index() -> None:
    """문서 업로드/삭제 후 다음 질의에서 BM25 index를 다시 만들도록 무효화한다."""
    global _bm25_sparse_index
    with _bm25_index_lock:
        _bm25_sparse_index = None


def _invalidate_query_caches() -> None:
    """문서 업로드/삭제 후 질의용 메모리 캐시(BM25 index, 표 사실, 표 소개 글, 재순위용 소개 글)를 함께 무효화한다."""
    _invalidate_bm25_sparse_index()
    _invalidate_table_fact_cache()
    _invalidate_table_card_index()
    _invalidate_rerank_card_cache()


def _build_sparse_index_record(chunk_id: str, document: str, metadata: dict) -> SparseIndexRecord:
    """raw chunk 하나를 BM25 index record로 변환한다."""
    tokens = _tokenize_sparse_search(_build_sparse_search_text(document, metadata))
    frequencies: dict[str, int] = {}
    for token in tokens:
        frequencies[token] = frequencies.get(token, 0) + 1
    return SparseIndexRecord(
        chunk_id=chunk_id,
        document=document,
        metadata=metadata,
        token_frequencies=frequencies,
        document_length=len(tokens),
    )


def _build_bm25_sparse_index() -> SparseSearchIndex:
    """
    Chroma raw chunk를 한 번 읽어 인메모리 BM25 inverted index를 만든다.
    매 질의마다 collection 전체를 다시 전송받지 않기 위한 query-time cache다.
    """
    results = _get_collection_entries_paged(
        collection,
        where={"chunk_role": "raw"},
        include=["documents", "metadatas"],
        max_entries=BM25_INDEX_MAX_ENTRIES + 1,
    )
    raw_result_count = len(results.get("ids", []))
    if raw_result_count > BM25_INDEX_MAX_ENTRIES:
        logger.warning(
            "[query_bm25_index_skip] raw_records_exceed_limit=%s max_entries=%s",
            raw_result_count,
            BM25_INDEX_MAX_ENTRIES,
        )
        return SparseSearchIndex(records=[], document_frequencies={}, postings={}, average_length=0.0)

    sparse_index = _build_sparse_search_index(
        (str(chunk_id), str(document), metadata or {})
        for chunk_id, document, metadata in zip(
            results.get("ids", []),
            results.get("documents", []),
            results.get("metadatas", []),
        )
        if (metadata or {}).get("chunk_role") != "table_fact"
    )
    logger.info(
        "[query_bm25_index_built] raw_result_count=%s raw_records=%s terms=%s avg_length=%.2f",
        raw_result_count,
        len(sparse_index.records),
        len(sparse_index.document_frequencies),
        sparse_index.average_length,
    )
    return sparse_index


def _build_sparse_search_index(entries) -> SparseSearchIndex:
    """(id, 글, 메타데이터)들로 BM25 index를 만든다. 토큰이 없는 글은 뺀다. 원문 청크와 표 소개 글이 함께 쓴다."""
    records: list[SparseIndexRecord] = []
    document_frequencies: dict[str, int] = {}
    postings: dict[str, set[int]] = {}
    for entry_id, document, metadata in entries:
        record = _build_sparse_index_record(entry_id, document, metadata)
        if record.document_length <= 0:
            continue

        record_index = len(records)
        records.append(record)
        for token in record.token_frequencies:
            document_frequencies[token] = document_frequencies.get(token, 0) + 1
            postings.setdefault(token, set()).add(record_index)

    average_length = sum(record.document_length for record in records) / len(records) if records else 0.0
    return SparseSearchIndex(records=records, document_frequencies=document_frequencies, postings=postings, average_length=average_length)


def _get_bm25_sparse_index() -> SparseSearchIndex:
    """현재 프로세스의 BM25 sparse index를 lazy build 방식으로 반환한다."""
    global _bm25_sparse_index
    with _bm25_index_lock:
        if _bm25_sparse_index is None:
            _bm25_sparse_index = _build_bm25_sparse_index()
        return _bm25_sparse_index


def _score_bm25_record(query_tokens: list[str], record: SparseIndexRecord, sparse_index: SparseSearchIndex) -> float:
    """query token과 raw chunk record 하나의 BM25 점수를 계산한다."""
    if sparse_index.average_length <= 0:
        return 0.0

    document_count = len(sparse_index.records)
    score = 0.0
    for token in query_tokens:
        term_frequency = record.token_frequencies.get(token, 0)
        if term_frequency <= 0:
            continue

        frequency = sparse_index.document_frequencies.get(token, 0)
        inverse_document_frequency = math.log(1 + (document_count - frequency + 0.5) / (frequency + 0.5))
        denominator = term_frequency + BM25_K1 * (
            1 - BM25_B + BM25_B * record.document_length / sparse_index.average_length
        )
        score += inverse_document_frequency * (term_frequency * (BM25_K1 + 1) / denominator)
    return score


def _rank_sparse_records(
    query_tokens: list[str],
    sparse_index: SparseSearchIndex,
    exclusion: CandidateExclusion | None = None,
) -> list[tuple[float, SparseIndexRecord]]:
    """BM25 점수가 있는 항목을 점수 순으로 모두 돌려준다(점수가 같으면 index 순서). exclusion은 평가 전용 제외 목록이다."""
    candidate_indexes: set[int] = set()
    for token in set(query_tokens):
        candidate_indexes.update(sparse_index.postings.get(token, set()))

    candidates: list[tuple[float, int, SparseIndexRecord]] = []
    for position in candidate_indexes:
        record = sparse_index.records[position]
        if exclusion and exclusion.excludes(record.metadata, record.chunk_id):
            continue
        score = _score_bm25_record(query_tokens, record, sparse_index)
        if score > 0:
            candidates.append((score, position, record))

    candidates.sort(key=lambda candidate: (-candidate[0], candidate[1]))
    return [(score, record) for score, _, record in candidates]


def _lookup_bm25_raw_chunk_candidates(
    analysis: QueryAnalysis,
    limit: int = 5,
    exclusion: CandidateExclusion | None = None,
) -> list[dict]:
    """BM25 sparse retrieval 후보를 score와 함께 반환한다. exclusion은 평가 전용 제외 목록이다."""
    query_tokens = analysis.tokens
    if not query_tokens:
        return []

    try:
        sparse_index = _get_bm25_sparse_index()
    except Exception:
        logger.exception("[query_bm25] failed")
        return []

    candidates = _rank_sparse_records(query_tokens, sparse_index, exclusion)
    selected = candidates[:limit]
    logger.info(
        "[query_bm25] query_tokens=%s intent=%s subject_terms=%s index_records=%s candidates=%s selected=%s top_score=%s",
        ",".join(query_tokens) or "none",
        analysis.intent or "none",
        ",".join(sorted(analysis.subject_terms)) or "none",
        len(sparse_index.records),
        len(candidates),
        len(selected),
        _format_decimal(selected[0][0] if selected else None),
    )
    return [
        {
            "rank": index + 1,
            "bm25_score": float(score),
            "chunk_id": record.chunk_id,
            "document": record.document,
            "metadata": record.metadata,
        }
        for index, (score, record) in enumerate(selected)
    ]


def _is_table_value_question(question: str) -> bool:
    """표 행/열 값을 묻는 질문인지 보수적으로 판단한다."""
    subject_terms, intent_terms = _extract_lexical_query_terms(question)
    return bool(subject_terms and intent_terms)


def _get_matched_table_facts(meta: dict) -> list[str]:
    """runtime metadata에 누적된 table_fact 목록을 정규화해 반환한다."""
    matched_table_facts = meta.get("matched_table_facts", "")
    if isinstance(matched_table_facts, list):
        return [str(fact).strip() for fact in matched_table_facts if str(fact).strip()]
    if matched_table_facts:
        return [str(matched_table_facts).strip()]
    return []


def _append_query_evidence_fact(meta: dict, fact_text: str) -> dict:
    """질문에 직접 답할 수 있도록 재구성한 evidence fact를 runtime metadata에 누적한다."""
    if not fact_text.strip():
        return meta

    next_meta = dict(meta)
    existing = next_meta.get("query_evidence_facts")
    if isinstance(existing, list):
        if fact_text not in existing:
            existing.append(fact_text)
        next_meta["query_evidence_facts"] = existing
    elif existing:
        if fact_text != existing:
            next_meta["query_evidence_facts"] = [str(existing), fact_text]
    else:
        next_meta["query_evidence_facts"] = [fact_text]
    return next_meta


def _get_query_evidence_facts_from_meta(meta: dict) -> list[str]:
    """metadata에 저장된 query evidence fact 목록을 반환한다."""
    evidence_facts = meta.get("query_evidence_facts", "")
    if isinstance(evidence_facts, list):
        return [str(fact).strip() for fact in evidence_facts if str(fact).strip()]
    if evidence_facts:
        return [str(evidence_facts).strip()]
    return []


def _extract_table_fact_row_subject(fact: str) -> str:
    """row summary fact에서 행 주어를 추출한다."""
    match = re.search(r":\s*(.+?)\s*행 정보는", fact)
    if not match:
        return ""
    return match.group(1).strip()


def _extract_table_fact_pairs(fact: str) -> list[tuple[str, str]]:
    """row summary fact의 key=value 쌍을 분리한다."""
    match = re.search(r"행 정보는\s*(.+?)(?:이다\.?$|$)", fact)
    if not match:
        return []

    pairs: list[tuple[str, str]] = []
    for part in match.group(1).split(";"):
        if "=" not in part:
            continue
        key, value = part.split("=", 1)
        key = key.strip()
        value = re.sub(r"\s*이다\.?$", "", value.strip())
        if key and value:
            pairs.append((key, value))
    return pairs


def _looks_like_attire_value(text: str) -> bool:
    """복장 답변으로 쓸 수 있는 실제 착용 항목이 들어 있는지 판단한다."""
    normalized = text.lower()
    return any(term in normalized for term in ("상의", "하의", "신발", "티셔츠", "스커트", "스타킹", "바지", "단화"))


def _table_fact_has_attire_answer(fact: str) -> bool:
    """table_fact가 복장 행 또는 복장 값을 담고 있는지 판단한다."""
    row_subject = _extract_table_fact_row_subject(fact).lower()
    if "복장" in row_subject and _looks_like_attire_value(fact):
        return True
    for key, value in _extract_table_fact_pairs(fact):
        pair_text = f"{key} {value}".lower()
        if "복장" in pair_text and _looks_like_attire_value(pair_text):
            return True
        if _looks_like_attire_value(value):
            return True
    return False


def _extract_attire_value_from_table_fact(fact: str) -> str:
    """복장 table_fact에서 답변에 사용할 착용 항목 값을 추출한다."""
    candidates: list[str] = []
    for key, value in _extract_table_fact_pairs(fact):
        if "구분" in key and "복장" in value and not _looks_like_attire_value(value):
            continue
        if _looks_like_attire_value(value):
            candidates.append(value)

    raw_value = " ".join(candidates) if candidates else fact
    raw_value = raw_value.replace("<br>", " ")
    raw_value = re.sub(r"\s+", " ", raw_value).strip()
    raw_value = re.sub(r"^\s*-\s*", "", raw_value)
    raw_value = re.sub(r"\s+-\s*(상의|하의|신발)\s*[:：]\s*", r"; \1: ", raw_value)
    raw_value = re.sub(r"^(상의|하의|신발)\s*[:：]\s*", r"\1: ", raw_value)
    return raw_value.strip(" ;")


def _table_bridge_attribute_terms(analysis: QueryAnalysis) -> set[str]:
    """표 관계 resolver에서 속성 행/열을 찾을 때 사용할 intent 표현을 만든다."""
    if not analysis.intent:
        return set()

    terms = set(INTENT_QUERY_TERMS.get(analysis.intent, set()))
    terms.update(INTENT_EVIDENCE_TERMS.get(analysis.intent, set()))
    terms.update(term for term in analysis.context_terms if term in QUERY_TABLE_INTENT_TERMS)
    default_label = INTENT_DEFAULT_LABELS.get(analysis.intent)
    if default_label:
        terms.update(part for part in re.findall(r"[0-9A-Za-z가-힣]+", default_label) if len(part) >= 2)
    if analysis.intent == "count":
        terms.discard("모집")
    return {term for term in terms if len(term) >= 2 and term not in QUERY_COMPOUND_FUNCTION_TERMS}


def _table_fact_matches_query_attribute(fact: str, analysis: QueryAnalysis) -> bool:
    """table_fact가 질문이 묻는 속성 행/열/값을 포함하는지 판단한다."""
    if not analysis.intent:
        return False
    if analysis.intent == "attire":
        return _table_fact_has_attire_answer(fact)

    attribute_terms = _table_bridge_attribute_terms(analysis)
    if not attribute_terms:
        return False

    row_subject = _extract_table_fact_row_subject(fact)
    if any(_term_in_text(term, row_subject) for term in attribute_terms):
        return True

    for key, value in _extract_table_fact_pairs(fact):
        pair_text = f"{key} {value}"
        if any(_term_in_text(term, pair_text) for term in attribute_terms):
            return True
        if _line_has_intent_evidence(value, analysis):
            return True
    return False


def _is_table_label_key(key: str) -> bool:
    """표의 구분/분류용 column인지 판단한다."""
    normalized_key = re.sub(r"\s+", "", key.lower())
    if normalized_key in TABLE_FACT_LABEL_KEYS:
        return True
    if normalized_key.endswith("구분"):
        return True
    return False


def _is_table_label_pair(key: str, value: str, analysis: QueryAnalysis) -> bool:
    """표의 구분/분류용 셀처럼 답변값으로 쓰면 안 되는 pair를 제외한다."""
    normalized_value = re.sub(r"\s+", "", value.lower())
    if _is_table_label_key(key):
        return True
    if normalized_value in {"수시", "정시", "수시1차", "수시2차"}:
        return True
    if analysis.intent and normalized_value in INTENT_QUERY_TERMS.get(analysis.intent, set()):
        return True
    return False


def _clean_table_fact_answer_value(value: str) -> str:
    """table_fact의 value를 답변 근거로 읽기 좋게 정리한다."""
    cleaned = value.replace("<br>", " ")
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    cleaned = re.sub(r"^\s*-\s*", "", cleaned)
    cleaned = re.sub(r"\s+-\s*", "; ", cleaned)
    return cleaned.strip(" ;")


def _extract_attribute_value_from_table_fact(fact: str, analysis: QueryAnalysis) -> str:
    """질문 intent에 맞는 table_fact 값을 범용적으로 추출한다."""
    if analysis.intent == "attire":
        return _extract_attire_value_from_table_fact(fact)

    pairs = _extract_table_fact_pairs(fact)
    if not pairs:
        return _clean_table_fact_answer_value(fact)

    attribute_terms = _table_bridge_attribute_terms(analysis)
    row_subject = _extract_table_fact_row_subject(fact)
    row_is_attribute = any(_term_in_text(term, row_subject) for term in attribute_terms)
    candidates: list[str] = []

    for key, value in pairs:
        if not value or _is_table_label_pair(key, value, analysis):
            continue

        key_matches_attribute = any(_term_in_text(term, key) for term in attribute_terms)
        value_has_intent = _line_has_intent_evidence(value, analysis)
        if row_is_attribute or key_matches_attribute or value_has_intent:
            candidates.append(_clean_table_fact_answer_value(value))

    if candidates:
        return "; ".join(candidate for candidate in candidates if candidate)
    return ""


def _by_length_desc(terms) -> list[str]:
    # 긴 단어부터, 길이가 같으면 글자순. 집합(set)의 순회 순서는 해시 씨앗(PYTHONHASHSEED)마다 달라
    # 길이로만 정렬하면 서버를 띄울 때마다 근거 꼬리표가 바뀌었다(알려진 문제, 2026-10-16).
    return sorted(terms, key=lambda term: (-len(term), term))


def _infer_table_bridge_attribute_label(attribute_fact: str, analysis: QueryAnalysis) -> str:
    """질문과 속성 fact에서 evidence label에 넣을 속성명을 고른다."""
    if not analysis.intent:
        return "관련 정보"

    if analysis.intent == "attire":
        return "복장"

    attribute_terms = _table_bridge_attribute_terms(analysis)
    row_subject = _extract_table_fact_row_subject(attribute_fact)
    for term in _by_length_desc(attribute_terms):
        if _term_in_text(term, row_subject):
            return row_subject

    for key, value in _extract_table_fact_pairs(attribute_fact):
        pair_text = f"{key} {value}"
        for term in _by_length_desc(attribute_terms):
            if _term_in_text(term, key):
                return key
            if _term_in_text(term, pair_text):
                return term

    return INTENT_DEFAULT_LABELS.get(analysis.intent, "관련 정보")


def _build_table_bridge_label(subject_label: str, attribute_label: str, analysis: QueryAnalysis) -> str:
    """subject와 속성명을 합쳐 LLM에 줄 직접 근거 label을 만든다."""
    parts = [subject_label.strip()] if subject_label.strip() else []
    for term in TABLE_BRIDGE_CONTEXT_LABEL_TERMS:
        if term in analysis.context_terms and not any(term in part for part in parts + [attribute_label]):
            parts.append(term)
            break
    if attribute_label.strip():
        parts.append(attribute_label.strip())
    return " ".join(parts).strip() or INTENT_DEFAULT_LABELS.get(analysis.intent or "", "관련 정보")


def _extract_subject_label_from_table_facts(facts: list[str], analysis: QueryAnalysis) -> str:
    """질문 subject와 맞는 표 fact에서 답변 label로 쓸 원문 표현을 추출한다."""
    query_terms = {
        term for term in (analysis.primary_terms | analysis.subject_terms)
        if len(term) >= 2 and term not in QUERY_WEAK_SUBJECT_TERMS
    }
    subject_facts = [fact for fact in facts if _subject_strongly_matches_text(fact, analysis)]
    candidates: list[tuple[int, int, str]] = []
    for fact in subject_facts:
        for token in re.findall(r"[0-9A-Za-z가-힣]+", fact):
            normalized = re.sub(r"(이다|입니다)$", "", token.strip())
            if len(normalized) < 2:
                continue
            matched_terms = [term for term in query_terms if _term_in_text(term, normalized)]
            if matched_terms:
                candidates.append((sum(len(term) for term in matched_terms), len(normalized), normalized))

    if candidates:
        candidates.sort(key=lambda item: (item[0], item[1]), reverse=True)
        return candidates[0][2]

    for term in _by_length_desc(query_terms):
        if term not in INTENT_EVIDENCE_TERMS.get(analysis.intent or "", set()):
            return term
    return ""


def _legend_description_matches_query(description: str, analysis: QueryAnalysis) -> bool:
    """범례 설명이 질문의 주제와 직접 맞는지 판단한다."""
    query_terms = {
        term for term in (analysis.primary_terms | analysis.subject_terms | analysis.context_terms)
        if len(term) >= 2 and term not in QUERY_GENERIC_TERMS and term not in QUERY_COMPOUND_FUNCTION_TERMS
    }
    if not query_terms:
        return False
    return any(_term_in_text(term, description) for term in query_terms)


def _derive_table_legend_list_evidence_facts(facts: list[str], analysis: QueryAnalysis) -> list[str]:
    """표 범례 기호가 붙은 행들을 목록형 질문의 직접 근거로 묶는다."""
    if analysis.intent != "list":
        return []

    grouped_subjects: dict[str, list[str]] = {}
    for fact in facts:
        subject = _extract_table_fact_row_subject(fact)
        if not subject:
            continue

        for key, value in _extract_table_fact_pairs(fact):
            if "표시" not in key or not _legend_description_matches_query(value, analysis):
                continue
            grouped_subjects.setdefault(value, [])
            if subject not in grouped_subjects[value]:
                grouped_subjects[value].append(subject)

    evidence_facts: list[str] = []
    for description, subjects in grouped_subjects.items():
        if not subjects:
            continue
        label = _clean_table_fact_answer_value(description)
        evidence_facts.append(f"- {label}: {', '.join(subjects)}")
    return evidence_facts


def _derive_money_table_evidence_facts(facts: list[str]) -> list[str]:
    """금액 값이 들어 있는 표 행을 column label과 함께 직접 근거로 만든다."""
    evidence_facts: list[str] = []
    seen_facts: set[str] = set()
    for fact in facts:
        subject = _extract_table_fact_row_subject(fact)
        cost_pairs: list[str] = []
        for key, value in _extract_table_fact_pairs(fact):
            if not value or _is_table_label_key(key):
                continue
            if MONEY_VALUE_PATTERN.search(value) or "무료" in value:
                cost_pairs.append(f"{key} {value}")

        if not subject or not cost_pairs:
            continue

        evidence_fact = f"- {subject}: {'; '.join(cost_pairs)}"
        if evidence_fact in seen_facts:
            continue
        seen_facts.add(evidence_fact)
        evidence_facts.append(evidence_fact)
    return evidence_facts


def _derive_query_table_evidence_facts(facts: list[str], analysis: QueryAnalysis) -> list[str]:
    """같은 표 안의 subject 행과 속성 행을 조합해 질문에 직접 답하는 fact를 만든다."""
    if analysis.intent not in TABLE_BRIDGE_EVIDENCE_INTENTS or not facts:
        return []

    legend_list_evidence = _derive_table_legend_list_evidence_facts(facts, analysis)
    if legend_list_evidence:
        return legend_list_evidence

    if analysis.intent == "cost":
        return _derive_money_table_evidence_facts(facts)

    subject_related = any(_subject_strongly_matches_text(fact, analysis) for fact in facts)
    if not subject_related:
        return []

    attribute_facts = []
    for fact in facts:
        if not _table_fact_matches_query_attribute(fact, analysis):
            continue
        if (
            analysis.intent in TABLE_DIRECT_ROW_ATTRIBUTE_INTENTS
            and not _subject_strongly_matches_text(fact, analysis)
        ):
            continue
        attribute_facts.append(fact)
    if not attribute_facts:
        return []

    subject_label = _extract_subject_label_from_table_facts(facts, analysis)
    evidence_facts: list[str] = []
    seen_values: set[str] = set()

    for fact in attribute_facts:
        value = _extract_attribute_value_from_table_fact(fact, analysis)
        if not value or value in seen_values:
            continue
        attribute_label = _infer_table_bridge_attribute_label(fact, analysis)
        label = _build_table_bridge_label(subject_label, attribute_label, analysis)
        seen_values.add(value)
        evidence_facts.append(f"- {label}: {value}")
    return evidence_facts


def _attach_runtime_table_facts(question: str, docs: list[str], metadatas: list[dict], analysis: QueryAnalysis | None = None) -> list[dict]:
    """검색된 raw 청크 안의 표에서 질문과 맞는 fact를 런타임 metadata에 붙인다."""
    should_extract_bridge_evidence = analysis is not None and analysis.intent in TABLE_BRIDGE_EVIDENCE_INTENTS
    if not _is_table_value_question(question) and not should_extract_bridge_evidence:
        return metadatas

    updated_metadatas: list[dict] = []
    for doc, meta in zip(docs, metadatas):
        runtime_meta = dict(meta or {})
        if runtime_meta.get("chunk_role") == "table_fact":
            updated_metadatas.append(runtime_meta)
            continue

        extracted_facts = _extract_table_facts(doc, runtime_meta)
        allow_cost_subject_fallback = (
            analysis is not None
            and _allow_cost_table_subject_fallback(doc, runtime_meta, analysis)
        )
        if analysis is not None:
            can_extract_evidence = analysis.intent != "cost" or allow_cost_subject_fallback
            if can_extract_evidence:
                bridge_source_facts = _get_matched_table_facts(runtime_meta) + extracted_facts
                for evidence_fact in _derive_query_table_evidence_facts(bridge_source_facts, analysis):
                    runtime_meta = _append_query_evidence_fact(runtime_meta, evidence_fact)

        scored_facts: list[tuple[int, str]] = []
        for fact in extracted_facts:
            score = _score_table_fact_for_question(
                fact,
                question,
                allow_cost_subject_fallback=allow_cost_subject_fallback,
            )
            if score > 0:
                scored_facts.append((score, fact))

        scored_facts.sort(key=lambda item: item[0], reverse=True)
        for _, fact in scored_facts[:2]:
            runtime_meta = _append_runtime_table_fact(runtime_meta, fact)
        updated_metadatas.append(runtime_meta)

    return updated_metadatas


def _allow_cost_table_subject_fallback(doc: str, meta: dict, analysis: QueryAnalysis) -> bool:
    """비용 표 fallback은 parent raw chunk가 질문 subject를 담고 있을 때만 허용한다."""
    if analysis.intent != "cost":
        return False
    if not analysis.subject_terms and not analysis.primary_terms:
        return True
    return _subject_matches_text(_build_sparse_search_text(doc, meta or {}), analysis)


def _markdown_heading_level(line: str) -> int | None:
    """Markdown heading line이면 heading level을 반환한다."""
    match = re.match(r"^(#{1,6})\s+", line.strip())
    if not match:
        return None
    return len(match.group(1))


def _select_heading_section_excerpt(lines: list[str], query_terms: set[str], max_lines: int) -> list[str]:
    """질문어가 heading에 걸리면 해당 heading 아래 section을 발췌한다."""
    if not query_terms:
        return []

    for index, line in enumerate(lines):
        line_level = _markdown_heading_level(line)
        if line_level is None:
            continue

        normalized_line = line.lower()
        if not any(term in normalized_line for term in query_terms):
            continue

        end = len(lines)
        for next_index in range(index + 1, len(lines)):
            next_level = _markdown_heading_level(lines[next_index])
            if next_level is not None and next_level <= line_level:
                end = next_index
                break
        return lines[index:end][:max_lines]
    return []


def _find_parent_heading_index(lines: list[str], line_index: int) -> int | None:
    """line이 속한 가장 가까운 이전 Markdown heading 위치를 찾는다."""
    for index in range(line_index - 1, -1, -1):
        if _markdown_heading_level(lines[index]) is not None:
            return index
    return None


def _find_next_heading_index(lines: list[str], line_index: int) -> int:
    """line 이후에 나오는 다음 Markdown heading 위치를 찾는다."""
    for index in range(line_index + 1, len(lines)):
        if _markdown_heading_level(lines[index]) is not None:
            return index
    return len(lines)


def _select_item_with_parent_excerpt(lines: list[str], query_terms: set[str], window: int, max_lines: int) -> list[str]:
    """질문어가 항목 line에 걸리면 부모 heading과 해당 항목 주변을 함께 발췌한다."""
    if not query_terms:
        return []

    for index, line in enumerate(lines):
        if _markdown_heading_level(line) is not None:
            continue

        normalized_line = line.lower()
        if not any(term in normalized_line for term in query_terms):
            continue

        selected: list[str] = []
        parent_heading_index = _find_parent_heading_index(lines, index)
        section_start = parent_heading_index + 1 if parent_heading_index is not None else 0
        section_end = _find_next_heading_index(lines, index)
        if parent_heading_index is not None:
            selected.append(lines[parent_heading_index])

        start = max(section_start, index - window)
        end = min(section_end, index + window + 1)
        for candidate_index in range(start, end):
            candidate = lines[candidate_index]
            if _markdown_heading_level(candidate) is not None:
                continue
            selected.append(candidate)
        return selected[:max_lines]
    return []


def _select_relevant_excerpt(text: str, query_terms: set[str], window: int = 2, max_lines: int = 18) -> str:
    """청크 안에서 질문 핵심어와 가까운 실제 line들을 골라 LLM 주의 집중용 발췌를 만든다."""
    if not query_terms:
        return ""

    lines = [line.strip() for line in text.splitlines() if line.strip()]
    heading_excerpt = _select_heading_section_excerpt(lines, query_terms, max_lines)
    if heading_excerpt:
        return "\n".join(heading_excerpt)

    item_excerpt = _select_item_with_parent_excerpt(lines, query_terms, window, max_lines)
    if item_excerpt:
        return "\n".join(item_excerpt)

    selected_indexes: set[int] = set()

    for index, line in enumerate(lines):
        normalized_line = line.lower()
        if not any(term in normalized_line for term in query_terms):
            continue
        start = max(0, index - window)
        end = min(len(lines), index + window + 1)
        selected_indexes.update(range(start, end))

    if not selected_indexes:
        return ""

    selected_lines = [lines[index] for index in sorted(selected_indexes)]
    return "\n".join(selected_lines[:max_lines])


def _line_has_intent_evidence(line: str, analysis: QueryAnalysis) -> bool:
    """line 하나 안에 질문 intent에 답할 값 단서가 있는지 확인한다."""
    if not analysis.intent:
        return False

    normalized_line = line.lower()
    if analysis.intent == "attire":
        return _looks_like_attire_value(normalized_line)

    if any(term in normalized_line for term in INTENT_EVIDENCE_TERMS.get(analysis.intent, set())):
        return True

    for pattern in INTENT_EVIDENCE_PATTERNS.get(analysis.intent, []):
        if re.search(pattern, normalized_line, flags=re.MULTILINE):
            return True

    if analysis.intent == "list":
        return bool(re.match(r"^[-*]\s+", line.strip()) or re.search(r"\S+\s*:\s*\S+", line))
    return False


def _subject_matches_text(text: str, analysis: QueryAnalysis, allow_single_weak: bool = False) -> bool:
    """질문 subject가 특정 label/text에 직접 걸리는지 판단한다."""
    primary_terms = {
        term for term in analysis.primary_terms
        if len(term) >= 2 and term not in QUERY_WEAK_SUBJECT_TERMS
    }
    if any(_term_in_text(term, text) for term in primary_terms):
        return True

    subject_terms = {term for term in analysis.subject_terms if len(term) >= 2}
    if len(subject_terms) >= 2 and all(_term_in_text(term, text) for term in subject_terms):
        return True

    strong_subject_terms = subject_terms - QUERY_WEAK_SUBJECT_TERMS
    if len(strong_subject_terms) == 1 and any(_term_in_text(term, text) for term in strong_subject_terms):
        return True

    if allow_single_weak and len(subject_terms) == 1:
        return any(_term_in_text(term, text) for term in subject_terms)
    return False


def _subject_strongly_matches_text(text: str, analysis: QueryAnalysis) -> bool:
    """복합 subject가 있으면 그 표현을 우선해 비슷한 다른 행을 제외한다."""
    primary_terms = {
        term for term in analysis.primary_terms
        if len(term) >= 2 and term not in QUERY_WEAK_SUBJECT_TERMS
    }
    if primary_terms:
        return any(_term_in_text(term, text) for term in primary_terms)
    return _subject_matches_text(text, analysis)


def _line_matches_query_subject(line: str, analysis: QueryAnalysis) -> bool:
    """line이 질문 subject 항목을 직접 설명하는지 판단한다."""
    has_item_label = ":" in line or "：" in line
    label_text = re.split(r"[:：]", line, maxsplit=1)[0].strip() if has_item_label else line.strip()
    if not _subject_matches_text(label_text, analysis):
        return False

    if analysis.intent not in STRICT_LOCAL_EVIDENCE_INTENTS:
        return True
    return _line_has_intent_evidence(line, analysis)


def _extract_item_label(line: str, analysis: QueryAnalysis) -> str:
    """항목형 line에서 답변에 사용할 label을 추출한다."""
    if ":" in line:
        return line.split(":", 1)[0].strip()
    if "：" in line:
        return line.split("：", 1)[0].strip()
    for term in _by_length_desc(analysis.primary_terms):
        if _term_in_text(term, line):
            return term
    for term in _by_length_desc(analysis.subject_terms):
        if _term_in_text(term, line):
            return term
    return "관련 항목"


def _extract_colon_value(line: str) -> str:
    """항목형 line에서 첫 번째 colon 뒤 값을 추출한다."""
    if ":" in line:
        return line.split(":", 1)[1].strip()
    if "：" in line:
        return line.split("：", 1)[1].strip()
    return line.strip()


def _extract_location_answer_value(line: str) -> str:
    """위치 질문에 답할 수 있는 항목 값을 line에서 추출한다."""
    value = _extract_colon_value(line)
    value = re.split(
        r"\s*/\s*|\s+이용\s*시간|\s+이용시간|\s+운영\s*시간|\s+운영시간|\s+\d{2,3}-\d{3,4}-\d{4}|\s+\d{1,2}\s*시간",
        value,
        maxsplit=1,
    )[0].strip()
    return value or line.strip()


def _extract_time_answer_value(line: str) -> str:
    """시간 질문에 답할 수 있는 항목 값을 line에서 추출한다."""
    time_label_match = re.search(r"(?:이용\s*시간|이용시간|운영\s*시간|운영시간)[^:：]*[:：]\s*(.+)", line)
    if time_label_match:
        return time_label_match.group(1).strip()

    time_range_match = re.search(r"\d{1,2}\s*:\s*\d{2}\s*[~∼-]\s*\d{1,2}\s*:\s*\d{2}(?:\([^)]*\))?", line)
    if time_range_match:
        return time_range_match.group(0).strip()
    return line.strip()


def _format_query_evidence_fact(line: str, analysis: QueryAnalysis) -> str:
    """검색된 항목 line을 질문 intent에 맞는 구조화 근거로 바꾼다."""
    label = _extract_item_label(line, analysis)
    if analysis.intent == "location":
        return f"- {label} 위치: {_extract_location_answer_value(line)}"
    if analysis.intent == "time":
        return f"- {label} 이용/운영시간: {_extract_time_answer_value(line)}"
    if analysis.intent == "list":
        return f"- 관련 항목: {line.strip()}"
    return f"- 관련 근거: {line.strip()}"


def _extract_list_section_evidence_fact_lines(text: str, analysis: QueryAnalysis, max_facts: int) -> list[str]:
    """목록형 질문에서 subject가 걸린 heading 아래 항목들을 구조화 근거로 추출한다."""
    if analysis.intent != "list":
        return []

    lines = [line.strip() for line in text.splitlines() if line.strip()]
    query_terms = analysis.primary_terms or analysis.subject_terms or analysis.context_terms
    for index, line in enumerate(lines):
        if _markdown_heading_level(line) is None:
            continue
        if not any(_term_in_text(term, line) for term in query_terms):
            continue

        facts: list[str] = []
        end_index = _find_next_heading_index(lines, index)
        for candidate in lines[index + 1:end_index]:
            if _markdown_heading_level(candidate) is not None:
                continue
            if not candidate.strip():
                continue
            facts.append(f"- 관련 항목: {candidate.strip()}")
            if len(facts) >= max_facts:
                return facts
        return facts
    return []


def _extract_query_evidence_fact_lines(text: str, analysis: QueryAnalysis, max_facts: int = 5, meta: dict | None = None) -> list[str]:
    """검색된 chunk에서 질문 subject와 intent가 직접 만나는 항목 근거 line들을 추출한다."""
    if not analysis.intent:
        return []

    seen: set[str] = set()
    facts: list[str] = []

    for fact in _get_query_evidence_facts_from_meta(meta or {}):
        if fact in seen:
            continue
        seen.add(fact)
        facts.append(fact)
        if len(facts) >= max_facts:
            return facts

    list_facts = _extract_list_section_evidence_fact_lines(text, analysis, max_facts)
    for fact in list_facts:
        if fact in seen:
            continue
        seen.add(fact)
        facts.append(fact)
        if len(facts) >= max_facts:
            return facts

    for line in (line.strip() for line in text.splitlines() if line.strip()):
        if _markdown_heading_level(line) is not None:
            continue
        if not _line_matches_query_subject(line, analysis):
            continue

        fact = _format_query_evidence_fact(line, analysis)
        if fact in seen:
            continue
        seen.add(fact)
        facts.append(fact)
        if len(facts) >= max_facts:
            break

    return facts


def _extract_query_evidence_facts(text: str, analysis: QueryAnalysis, max_facts: int = 5, meta: dict | None = None) -> str:
    """검색된 chunk에서 질문 subject와 intent가 직접 만나는 항목 근거를 추출한다."""
    return "\n".join(_extract_query_evidence_fact_lines(text, analysis, max_facts, meta))


POSTED_AT_PATTERN = re.compile(r"^(\d{4}-\d{2}-\d{2})")


def _format_posted_label(meta: dict) -> str:
    """근거 머리말 '게시' 줄의 날짜(ADR-0047 결정 4). 날짜 줄이 꺼져 있거나 게시일이 없으면 빈 글.
    게시일은 업로드 때 문서 대장에서 온 색인 메타데이터 posted_at이다(#126)."""
    if not PROMPT_DATE_LINES_ENABLED:
        return ""
    match = POSTED_AT_PATTERN.match(str(meta.get("posted_at") or "").strip())
    return match.group(1) if match else ""


def _format_academic_year_label(meta: dict) -> str:
    """근거 머리말 '학년도' 줄의 값(#273). 날짜 줄이 꺼져 있거나 학년도가 없으면 빈 글.
    학년도는 업로드 때 문서 대장에서 온 색인 메타데이터 academic_year만 쓴다. 제목이나 게시일에서 짐작하지 않는다."""
    if not PROMPT_DATE_LINES_ENABLED:
        return ""
    value = meta.get("academic_year")
    if value is None or isinstance(value, bool):
        return ""
    try:
        return str(int(str(value).strip()))
    except ValueError:
        return ""


def _format_block_metadata(meta: dict, chunk_id: str, include_chunk: bool = True) -> str:
    """근거 블록 머리말(문서, 게시, 위치, 청크, 학년도, 섹션). 표 블록은 여러 청크를 이은 블록이라 청크 줄을 넣지 않는다(#274)."""
    source_name = str(meta.get("source", "")).strip() or "알 수 없는 문서"
    metadata_lines = [f"문서: {source_name}"]
    posted_label = _format_posted_label(meta)
    if posted_label:
        metadata_lines.append(f"게시: {posted_label}")

    page_label = _format_page_label(meta)
    if page_label:
        metadata_lines.append(f"위치: {page_label}")

    chunk_label = _format_chunk_label(meta, chunk_id) if include_chunk else ""
    if chunk_label:
        metadata_lines.append(f"청크: {chunk_label}")

    academic_year_label = _format_academic_year_label(meta)
    if academic_year_label:
        metadata_lines.append(f"학년도: {academic_year_label}")

    header_path = _format_header_path(meta)
    if header_path:
        metadata_lines.append(f"섹션: {header_path}")
    return "\n".join(metadata_lines)


def _format_context_block(index: int, doc: str, meta: dict, chunk_id: str, analysis: QueryAnalysis) -> str:
    """LLM이 검색 근거 단위를 구분할 수 있도록 출처 metadata와 청크 본문을 함께 포맷한다.

    표 블록이 켜져 있으면(#274) 표가 아닌 블록에서도 표 사실 문장('표 검색 정보')과 질문 의도 추출 정보의 표 조합 줄
    (표 사실에서 만든 줄, metadata query_evidence_facts)을 넣지 않는다. 나머지 구성(추출 정보 + 발췌, 발췌 + 전체 내용,
    전체 내용)은 그대로다.
    """
    metadata = _format_block_metadata(meta, chunk_id)
    fact_meta = {key: value for key, value in meta.items() if key != "query_evidence_facts"} if TABLE_BLOCK_ENABLED else meta
    evidence_facts = _extract_query_evidence_facts(doc, analysis, meta=fact_meta)
    relevant_excerpt = _select_relevant_excerpt(doc, analysis.primary_terms)
    if not relevant_excerpt:
        relevant_excerpt = _select_relevant_excerpt(doc, analysis.context_terms)
    matched_table_facts = [] if TABLE_BLOCK_ENABLED else _get_matched_table_facts(meta)
    fact_text = "\n".join(matched_table_facts)

    table_fact_block = f"\n표 검색 정보:\n{fact_text}" if fact_text else ""
    evidence_fact_block = f"\n질문 의도 추출 정보:\n{evidence_facts}" if evidence_facts else ""
    has_structured_evidence = bool(fact_text or evidence_facts)
    if relevant_excerpt and has_structured_evidence and not CONTEXT_FULL_TEXT_ENABLED:
        # [#110 실험1b] 구조화 근거(표 검색 정보 또는 질문 의도 추출 정보)가 하나라도 있으면
        # 중복·노이즈인 원문 전체 덤프(전체 내용)를 빼고 발췌만 남겨 7.8B 모델이 답을 놓치지 않게 한다.
        # 구조화 근거가 답을 실제로 담고 있는지는 확인하지 않으므로, 답이 원문에만 있으면 놓칠 수 있다.
        # 구조화 근거가 없으면 답이 원문에만 있을 수 있어(실험1에서 '53' 회귀) 전체 내용을 유지한다.
        return f"[출처 {index}]\n{metadata}{table_fact_block}{evidence_fact_block}\n질문 관련 발췌:\n{relevant_excerpt}"
    if relevant_excerpt:
        return f"[출처 {index}]\n{metadata}{table_fact_block}{evidence_fact_block}\n질문 관련 발췌:\n{relevant_excerpt}\n전체 내용:\n{doc.strip()}"
    return f"[출처 {index}]\n{metadata}{table_fact_block}{evidence_fact_block}\n전체 내용:\n{doc.strip()}"


def _build_context(docs: list[str], metadatas: list[dict], ids: list[str], analysis: QueryAnalysis) -> str:
    """검색된 청크들을 출처 단위 context로 변환한다."""
    blocks = []
    for index, (doc, meta, chunk_id) in enumerate(zip(docs, metadatas, ids), start=1):
        blocks.append(_format_context_block(index, doc, meta or {}, chunk_id, analysis))
    return "\n\n".join(blocks)


def _table_numbers_from_metadata(meta: dict) -> tuple[int, ...]:
    """메타데이터의 표 번호 목록(#269). 정수 배열이 아니면 빈 tuple."""
    values = meta.get(TABLE_NUMBERS_METADATA_KEY)
    if not isinstance(values, (list, tuple)):
        return ()
    numbers = []
    for value in values:
        number = _metadata_int(value)
        if number is not None:
            numbers.append(number)
    return tuple(sorted(set(numbers)))


def _load_table_sources(document_id: str, numbers) -> dict[int, TableSource]:
    """문서 하나에서 표 번호가 든 조각을 source_blocks 컬렉션에서 모두 꺼낸다(#274).

    source_blocks에는 원문 청크마다 같은 글의 사본(청크 번호 chunk_index)과 OpenDataLoader 표 원문 블록(부모 청크 번호가
    OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET 이상)이 함께 있고, 둘 다 색인 때 붙인 table_numbers를 갖는다.
    조회에 실패하면 빈 dict(표를 잇지 못한 근거는 청크 글 그대로 둔다).
    """
    wanted = sorted({int(number) for number in numbers})
    if not document_id or not wanted:
        return {}
    conditions = [{TABLE_NUMBERS_METADATA_KEY: {"$contains": number}} for number in wanted]
    number_filter = conditions[0] if len(conditions) == 1 else {"$or": conditions}
    try:
        result = source_block_collection.get(
            where={"$and": [{"document_id": str(document_id)}, number_filter]},
            include=["documents", "metadatas"],
        )
    except Exception:
        logger.exception("[table_block] failed_to_load_table_pieces document_id=%s numbers=%s", document_id, wanted)
        return {}
    return _table_sources_from_entries(document_id, wanted, result)


def _table_sources_from_entries(document_id: str, numbers, result: dict) -> dict[int, TableSource]:
    """source_blocks에서 꺼낸 항목을 표 번호별 조각으로 나눈다. numbers에 없는 번호의 조각은 버린다."""
    sources = {number: TableSource(str(document_id), number) for number in numbers}
    for piece_id, text, meta in zip(result.get("ids") or [], result.get("documents") or [], result.get("metadatas") or []):
        meta = meta or {}
        piece_numbers = _table_numbers_from_metadata(meta)
        parent_index = _metadata_int(meta.get("source_parent_chunk_index"))
        if parent_index is not None and parent_index >= OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET:
            page = _metadata_int(meta.get("page_start")) or _metadata_int(meta.get("page")) or 0
            piece = OdlPiece(
                chunk_id=str(meta.get("source_parent_chunk_id") or piece_id),
                order=(page, parent_index),
                text=str(text or ""),
                meta=meta,
            )
            for number in piece_numbers:
                if number in sources:
                    sources[number].odl_pieces.append(piece)
            continue
        chunk_index = _metadata_int(meta.get("chunk_index"))
        if chunk_index is None:
            continue
        raw_piece = RawPiece(chunk_index=chunk_index, text=str(text or ""), numbers=piece_numbers, meta=meta)
        for number in piece_numbers:
            if number in sources:
                sources[number].raw_pieces.append(raw_piece)
    return sources


def _table_start_meta(table: AssembledTable, raw_pieces: list[RawPiece]) -> dict:
    """표가 시작하는 조각의 색인 메타데이터.

    표 원문 블록(odl)의 메타데이터에는 섹션 경로가 없다. 표가 시작하는 원문 청크에서 읽고, 원문 청크가 없을 때만 블록 것을 쓴다.
    """
    return (raw_pieces or table.odl_pieces)[0].meta


SPACED_LETTERS_PATTERN = re.compile(r"(?<!\S)[가-힣](?: [가-힣]){2,}(?!\S)")


def _clean_heading(text: str) -> str:
    """제목 글의 빈칸을 정리한다. 모양을 맞추려 한 글자씩 띄어 쓴 글은 붙이고, 넓은 빈칸은 낱말 사이로 본다."""
    words = [
        SPACED_LETTERS_PATTERN.sub(lambda match: match.group(0).replace(" ", ""), word)
        for word in re.split(r"\s{2,}", re.sub(r"<br\s*/?>", "  ", text, flags=re.IGNORECASE).strip())
    ]
    # '목      차'처럼 낱말이 모두 한 글자면 한 낱말이다
    if len(words) > 1 and all(re.fullmatch(r"[가-힣]", word) for word in words):
        return "".join(words)
    return " ".join(word for word in words if word)


def _table_title(start_meta: dict) -> str:
    """표 제목(섹션 경로). 사용자에게 보이는 값이라 출처 응답과 같은 규칙으로 표 값처럼 보이는 header를 빼고 빈칸을 정리한다."""
    headers = _source_response_header_metadata(start_meta)
    parts = (_clean_heading(str(headers.get(key, ""))) for key in HEADER_METADATA_KEYS)
    return " > ".join(part for part in parts if part)


def _table_pages(table: AssembledTable, raw_pieces: list[RawPiece]) -> list[int]:
    """표 모양을 이룬 조각의 시작 쪽과 끝 쪽. 쪽이 없는 형식이면 빈 목록."""
    shape_pieces = table.odl_pieces if table.shape == "odl" else raw_pieces
    return [
        page for piece in shape_pieces for page in (
            _metadata_int(piece.meta.get("page_start") or piece.meta.get("page")),
            _metadata_int(piece.meta.get("page_end")),
        ) if page is not None
    ]


def _assemble_document_tables(document_id: int | str) -> list[tuple[int, AssembledTable, list[RawPiece], TableSource]]:
    """문서 하나의 표를 모두 조립한다. (표 번호, 표, 행이 든 원문 조각, 꺼낸 조각 전체)를 표 번호 순서로 돌려준다.

    표 조각을 읽지 못하면 예외를 그대로 낸다(빈 목록이면 표가 없는 문서와 구별되지 않는다).
    """
    document_key = str(document_id)
    entries = _get_collection_entries_paged(
        source_block_collection,
        where={"document_id": document_key},
        include=["documents", "metadatas"],
    )
    numbers = sorted({number for meta in entries["metadatas"] for number in _table_numbers_from_metadata(meta or {})})
    sources = _table_sources_from_entries(document_key, numbers, entries)
    known_keys = document_known_keys(sources.values())
    assembled = []
    for number, source in sources.items():
        table = assemble_table(source, known_keys)
        if table is not None:
            assembled.append((number, table, raw_pieces_with_table(source, known_keys), source))
    return assembled


def _list_document_tables(document_id: int) -> dict:
    """문서 하나의 표 목록(#299). 표마다 번호, 제목, 머리글, 시작 쪽, 행 수만 있고 행과 주석은 없다.

    표가 없는 문서는 빈 목록이고, 조각을 읽지 못하면 reason이 load_failed다.
    """
    try:
        assembled = _assemble_document_tables(document_id)
    except Exception:
        logger.exception("[table_list] failed_to_load_table_pieces document_id=%s", document_id)
        return {"document_id": document_id, "tables": [], "reason": "load_failed"}
    return {"document_id": document_id, "tables": [
        {
            "table_number": number,
            "title": _table_title(_table_start_meta(table, raw_pieces)),
            "header": table.header,
            "page_start": min(_table_pages(table, raw_pieces), default=None),
            "row_count": count_body_rows(table),
        }
        for number, table, raw_pieces, _ in assembled
    ], "reason": None}


def _load_tables_with_neighbors(
    document_id: str,
    numbers,
) -> tuple[dict[int, TableSource], dict[int, set[str]]] | None:
    """표 조각과, 조각을 표에 짝 짓는 데 쓰는 행 열쇠. 그 표의 청크에 함께 적힌 다른 표의 조각도 꺼낸다. 읽지 못하면 None."""
    sources = _load_table_sources(document_id, numbers)
    if not sources:
        return None
    neighbors = {
        number for source in sources.values() for piece in source.raw_pieces for number in piece.numbers
    } - set(sources)
    if neighbors:
        neighbor_sources = _load_table_sources(document_id, neighbors)
        if not neighbor_sources:
            return None
        sources.update(neighbor_sources)
    return sources, document_known_keys(sources.values())


def _lookup_table(document_id: int, table_number: int) -> dict:
    """문서 번호와 표 번호로 표 하나의 전체를 만든다(#292). 근거 블록과 같은 조각, 같은 조립 함수를 쓰고 길이로 자르지 않는다.

    표가 둘 이상 든 청크는 다른 표의 행도 보고 조각을 짝 짓는다. 그래서 이 표의 청크에 함께 적힌 표 번호의 조각도 꺼낸다.
    표를 만들 수 없으면 table이 None이고 reason에 이유가 있다: table_not_found(그 번호의 표 조각이 색인에 없음),
    load_failed(조각을 읽지 못함).
    """
    def respond(table: dict | None, reason: str | None = None) -> dict:
        return {"document_id": document_id, "table_number": table_number, "table": table, "reason": reason}

    loaded = _load_tables_with_neighbors(str(document_id), [table_number])
    if loaded is None:
        return respond(None, "load_failed")
    sources, known_keys = loaded
    source = sources[table_number]
    table = assemble_table(source, known_keys)
    if table is None:
        return respond(None, "table_not_found")

    raw_pieces = raw_pieces_with_table(source, known_keys)
    first_meta = _table_start_meta(table, raw_pieces)
    pages = _table_pages(table, raw_pieces)
    return respond({
        "title": _table_title(first_meta),
        "source": first_meta.get("source", ""),
        "academic_year": first_meta.get("academic_year"),
        "posted_at": first_meta.get("posted_at"),
        "page_start": min(pages) if pages else None,
        "page_end": max(pages) if pages else None,
        "shape": table.shape,
        "header": table.header,
        "lines": table.full,
        "notes": table.notes,
    })


def _review_source_blocks(document_ids: list[str], include_odl: bool = False) -> dict[str, list[dict]]:
    """문서마다 source_blocks의 원문 청크 블록(검색 제외 문서 포함). PDF 표 블록(OpenDataLoader)은 include_odl일 때만 넣는다.

    블록: {chunk_index, text, table_numbers, title, source, odl}. PDF 표 블록은 원문 블록 뒤에 둔다. 읽지 못하면 예외를 그대로 낸다.
    """
    if not document_ids:
        return {}
    where = {"document_id": document_ids[0]} if len(document_ids) == 1 else {"document_id": {"$in": document_ids}}
    entries = _get_collection_entries_paged(source_block_collection, where=where, include=["documents", "metadatas"])
    blocks: dict[str, list[dict]] = {document_id: [] for document_id in document_ids}
    for text, meta in zip(entries["documents"], entries["metadatas"]):
        meta = meta or {}
        parent_index = _metadata_int(meta.get("source_parent_chunk_index"))
        chunk_index = _metadata_int(meta.get("chunk_index"))
        odl = parent_index is not None and parent_index >= OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET
        if odl and include_odl:
            chunk_index = parent_index
        elif odl or chunk_index is None:
            continue
        blocks.setdefault(str(meta.get("document_id")), []).append({
            "odl": odl,
            "chunk_index": chunk_index,
            "text": str(text or ""),
            "table_numbers": list(_table_numbers_from_metadata(meta)),
            "title": _table_title(meta),
            "source": str(meta.get("source") or ""),
        })
    for document_blocks in blocks.values():
        document_blocks.sort(key=lambda block: block["chunk_index"])
    return blocks


def _review_group_candidates(request: GroupCandidatesRequest) -> dict:
    """문서 목록에 색인의 원문 블록과 파일 형식을 붙여 묶음 후보를 센다. 대상이 목록에 없으면 KeyError."""
    catalog = {str(entry.document_id): entry.model_dump() for entry in request.catalog}
    target = str(request.document_id)
    if target not in catalog:
        raise KeyError(target)
    # 원문 블록에서 머리를 못 읽은 PDF 표는 PDF 표 블록에서 머리를 읽는다(review_candidates._table_heads)
    blocks = _review_source_blocks(list(catalog), include_odl=True)
    docs = []
    for document_id, entry in catalog.items():
        document_blocks = blocks.get(document_id) or []
        source = document_blocks[0]["source"] if document_blocks else ""
        docs.append({**entry, "document_id": document_id, "blocks": document_blocks,
                     "format": _document_format_from_filename(source) if source else None})
    return group_review(target, docs)


def _document_table_context(document_id: int) -> list[dict]:
    """표 번호마다 표 주석 검토 재료. 짝 표를 찾는 머리글(header)은 표 목록 조회(/tables)와 같은 값이다."""
    document_key = str(document_id)
    items = table_contexts(_review_source_blocks([document_key]).get(document_key, []))
    if items:
        headers = {number: table.header for number, table, _, _ in _assemble_document_tables(document_key)}
        for item in items:
            item["header"] = headers.get(item["table_number"], item["head_rows"][:2])
    return items


def _distinct_with_null(values: list) -> list:
    """서로 다른 값을 정렬해 두고, 값이 없는 항목이 있으면 끝에 None을 하나 둔다."""
    present = sorted({value for value in values if value is not None}, key=lambda value: (str(type(value)), value))
    return present + ([None] if any(value is None for value in values) else [])


def _document_index_summary(document_id: int) -> dict:
    """문서 하나의 색인 요약(관리자 검사용). 네 컬렉션 항목 수, 묶음 값과 학년도의 서로 다른 값, 검색 제외와 대장 표시.

    묶음 값과 학년도는 documents, source_blocks, retrieval_chunks 항목에서 모은다(표 소개 글은 묶음 값을 싣지 않는다).
    검색 제외 문서는 source_blocks에만 있다. 항목이 없으면 0들로 답하고, 읽지 못하면 예외를 그대로 낸다.
    """
    document_key = str(document_id)
    counts: dict[str, int] = {}
    groups: list = []
    years: list = []
    flags = {SEARCH_EXCLUDED_METADATA_KEY: False, NOTES_REVIEWED_METADATA_KEY: False}
    for name, (chroma_collection, _) in _metadata_patch_targets().items():
        metadatas = _get_collection_entries_paged(
            chroma_collection, where={"document_id": document_key}, include=["metadatas"])["metadatas"]
        counts[name] = len(metadatas)
        for meta in metadatas:
            meta = meta or {}
            for key in flags:
                flags[key] = flags[key] or meta.get(key) is True
            if name != TABLE_CARD_COLLECTION_NAME:
                groups.append(meta.get(GROUP_KEY_METADATA_KEY))
                years.append(_metadata_int(meta.get("academic_year")))
    return {
        "document_id": document_id,
        "collections": counts,
        "group_keys": _distinct_with_null(groups),
        "academic_years": _distinct_with_null(years),
        "search_excluded": flags[SEARCH_EXCLUDED_METADATA_KEY],
        "notes_reviewed": flags[NOTES_REVIEWED_METADATA_KEY],
    }


def _table_card_id(document_id: object, table_number: int) -> str:
    """표 소개 글의 Chroma id. 표(문서 번호, 표 번호)마다 하나다."""
    return f"{document_id}_table_{table_number}_card"


def _build_table_cards(document_id: int | str) -> list[Document]:
    """문서 하나의 표마다 소개 글을 만든다. 재료는 source_blocks에 저장된 표 조각이라 이미 색인된 문서에도 쓸 수 있다.

    표 조각을 읽지 못하면 예외를 그대로 낸다(빈 목록으로 돌려주면 있던 소개 글을 지우게 된다).
    검색 제외 문서(#299)는 소개 글을 만들지 않는다.
    """
    document_key = str(document_id)
    cards = []
    for number, table, raw_pieces, source in _assemble_document_tables(document_key):
        start_meta = _table_start_meta(table, raw_pieces)
        if start_meta.get(SEARCH_EXCLUDED_METADATA_KEY):
            continue
        text = card_text(
            table,
            document_title=start_meta.get("source"),
            academic_year=start_meta.get("academic_year"),
            table_title=_table_title(start_meta),
            include_row_names=TABLE_CARD_ROW_NAMES_ENABLED,
        )
        chunk_ids = [f"{document_key}_{piece.chunk_index}" for piece in source.raw_pieces]
        chunk_ids += [piece.chunk_id for piece in source.odl_pieces]
        cards.append(Document(page_content=text, metadata={
            **{key: start_meta[key] for key in DOCUMENT_METADATA_KEYS if key in start_meta},
            "document_id": document_key,
            "source": str(start_meta.get("source") or ""),
            "chunk_role": "table_card",
            "table_number": number,
            "table_card_row_names": TABLE_CARD_ROW_NAMES_ENABLED,
            TABLE_CARD_CHUNK_IDS_METADATA_KEY: sorted(set(chunk_ids)),
        }))
    return cards


def _store_table_cards(document_id: int | str) -> tuple[int, int]:
    """문서 하나의 표 소개 글을 만들어 저장하고, 이제 없는 표의 소개 글을 지운다. (저장한 수, 지운 수).

    임베딩을 모두 만든 뒤에 저장하므로 임베딩이 실패하면 전에 있던 소개 글이 그대로 남는다.
    """
    cards = _build_table_cards(document_id)
    ids = [_table_card_id(card.metadata["document_id"], card.metadata["table_number"]) for card in cards]
    texts = [card.page_content for card in cards]
    vectors: list[list[float]] = []
    for start in range(0, len(texts), EMBEDDING_BATCH_SIZE):
        batch_vectors, _ = _embed_texts(texts[start:start + EMBEDDING_BATCH_SIZE])
        vectors.extend(batch_vectors)
    existing = table_card_collection.get(where={"document_id": str(document_id)}, include=[]).get("ids") or []
    stale = sorted(set(existing) - set(ids))
    try:
        for start in range(0, len(ids), EMBEDDING_BATCH_SIZE):
            end = start + EMBEDDING_BATCH_SIZE
            table_card_collection.upsert(
                ids=ids[start:end],
                embeddings=vectors[start:end],
                documents=texts[start:end],
                metadatas=[card.metadata for card in cards[start:end]],
            )
        if stale:
            table_card_collection.delete(ids=stale)
    finally:
        _invalidate_table_card_index()
    return len(ids), len(stale)


def _delete_table_cards(document_id: int | str) -> tuple[int, str | None]:
    """문서 하나의 표 소개 글을 지운다. 설정이 꺼져 있어도 전에 만든 것이 남지 않게 지운다. (지운 수, 실패 이유).

    실패해도 예외를 내지 않는다. 문서 삭제가 보조 컬렉션 때문에 실패하면 백엔드의 문서 상태와 색인이 어긋난다.
    """
    try:
        deleted = _delete_collection_entries_by_document_id(table_card_collection, document_id)
    except Exception as exc:
        error = f"{type(exc).__name__}: {exc}"
        logger.warning("[table_cards_delete_failed] document_id=%s error=%s", document_id, error, exc_info=True)
        return 0, error
    finally:
        _invalidate_table_card_index()
    return deleted, None


def _rebuild_table_cards(document_ids: list[int] | None = None) -> dict:
    """이미 색인된 문서의 표 소개 글을 다시 만든다. document_ids가 None이면 색인된 모든 문서이고, 색인에 없는 문서의 소개 글도 지운다.

    한 문서가 실패해도 나머지를 계속하고 failed에 이유를 남긴다. 청크와 표 사실의 색인은 건드리지 않는다.
    """
    started = time.perf_counter()
    if document_ids is None:
        targets = _collection_document_ids(source_block_collection)
        orphans = [key for key in _collection_document_ids(table_card_collection) if key not in set(targets)]
    else:
        targets = list(dict.fromkeys(str(document_id) for document_id in document_ids))
        orphans = []
    cards = removed = documents_with_cards = 0
    failed: list[dict] = []
    for document_key in targets:
        try:
            stored, stale = _store_table_cards(document_key)
        except Exception as exc:
            logger.exception("[table_cards_rebuild_failed] document_id=%s", document_key)
            failed.append({"document_id": document_key, "error": f"{type(exc).__name__}: {exc}"})
            continue
        cards += stored
        removed += stale
        documents_with_cards += bool(stored)
    for document_key in orphans:
        deleted, error = _delete_table_cards(document_key)
        removed += deleted
        if error:
            failed.append({"document_id": document_key, "error": error})
    elapsed = time.perf_counter() - started
    logger.info(
        "[table_cards_rebuild] documents=%s documents_with_cards=%s cards=%s removed=%s failed=%s row_names=%s total=%.2fs",
        len(targets), documents_with_cards, cards, removed, len(failed), TABLE_CARD_ROW_NAMES_ENABLED, elapsed,
    )
    return {
        "status": "partial" if failed else "success",
        "documents": len(targets),
        "documents_with_cards": documents_with_cards,
        "cards": cards,
        "removed_cards": removed,
        "row_names": TABLE_CARD_ROW_NAMES_ENABLED,
        "failed": failed,
        "elapsed": _round_float(elapsed, 2),
    }


def _collection_document_ids(chroma_collection) -> list[str]:
    """컬렉션에 든 문서 번호(글). 숫자 순서이고 숫자가 아닌 번호는 뒤에 둔다."""
    metadatas = _get_collection_entries_paged(chroma_collection, where=None, include=["metadatas"])["metadatas"]
    keys = {str((meta or {}).get("document_id") or "").strip() for meta in metadatas} - {""}
    return sorted(keys, key=_document_sort_key)


def _document_sort_key(document_id: str) -> tuple[int, int, str]:
    return (0, int(document_id), "") if document_id.isdigit() else (1, 0, document_id)


@dataclass(frozen=True)
class TableCardIndex:
    """메모리에 둔 표 소개 글 색인. ids, metadatas, vectors(길이 1로 맞춘 벡터)는 같은 순서(문서 번호, 표 번호)다."""

    ids: list[str]
    metadatas: list[dict]
    vectors: np.ndarray
    sparse: SparseSearchIndex
    other_format: int  # 행 이름 설정이 지금과 다를 때 만든 소개 글 수


def _invalidate_table_card_index() -> None:
    """소개 글이 바뀌면 다음 질의에서 색인을 다시 읽도록 무효화한다."""
    global _table_card_index
    with _table_card_index_lock:
        _table_card_index = None


def _build_table_card_index() -> TableCardIndex:
    """소개 글과 벡터를 Chroma에서 나눠 받아 메모리 색인을 만든다.

    벡터를 모두 견주는 것은 순위 융합에 자르지 않은 두 순위를 쓰기 위해서다(표는 청크보다 훨씬 적다).
    """
    total = table_card_collection.count()
    if total > TABLE_CARD_INDEX_MAX_ENTRIES:
        raise RuntimeError(f"표 소개 글 {total}개가 메모리 색인 한도 {TABLE_CARD_INDEX_MAX_ENTRIES}개를 넘는다")
    entries: list[tuple[str, str, dict, list[float]]] = []
    for offset in range(0, total, TABLE_CARD_LOAD_PAGE_SIZE):
        page = table_card_collection.get(
            include=["documents", "metadatas", "embeddings"], limit=TABLE_CARD_LOAD_PAGE_SIZE, offset=offset,
        )
        entries += zip(map(str, page["ids"]), page["documents"], page["metadatas"], page["embeddings"])
    # 저장 순서는 다시 만들면 바뀌므로, 점수가 같을 때의 순서가 흔들리지 않게 문서 번호와 표 번호로 세운다
    entries.sort(key=lambda entry: (_document_sort_key(str(entry[2]["document_id"])), int(entry[2]["table_number"])))
    vectors = np.array([entry[3] for entry in entries], dtype=np.float32) if entries else np.zeros((0, 0), dtype=np.float32)
    if entries:
        norms = np.linalg.norm(vectors, axis=1, keepdims=True)
        vectors = vectors / np.where(norms > 0, norms, 1.0)
    metadatas = [dict(entry[2]) for entry in entries]
    other_format = sum(bool(meta.get("table_card_row_names")) != TABLE_CARD_ROW_NAMES_ENABLED for meta in metadatas)
    if not entries or other_format:
        logger.warning(
            "[table_card_index] entries=%s other_format=%s row_names=%s; POST /table-cards/rebuild로 소개 글을 다시 만들어야 한다",
            len(entries), other_format, TABLE_CARD_ROW_NAMES_ENABLED,
        )
    return TableCardIndex(
        ids=[entry[0] for entry in entries],
        metadatas=metadatas,
        vectors=vectors,
        sparse=_build_sparse_search_index((entry[0], str(entry[1]), dict(entry[2])) for entry in entries),
        other_format=other_format,
    )


def _get_table_card_index() -> TableCardIndex:
    """소개 글 색인을 처음 쓸 때 한 번 만들어 둔다(BM25 index와 같은 방식)."""
    global _table_card_index
    with _table_card_index_lock:
        if _table_card_index is None:
            _table_card_index = _build_table_card_index()
        return _table_card_index


def _search_table_cards(
    index: TableCardIndex,
    question_vector: list[float],
    query_tokens: list[str],
    exclusion: CandidateExclusion | None = None,
) -> list[dict]:
    """소개 글을 BM25와 벡터로 찾아 순위 융합한 표 순위. 두 순위를 자르지 않고, 점수가 같으면 BM25가 앞선다."""
    if not index.ids:
        return []
    bm25 = _rank_sparse_records(query_tokens, index.sparse, exclusion)
    query = np.array(question_vector, dtype=np.float32)
    similarities = index.vectors @ (query / (np.linalg.norm(query) or 1.0))
    order = [int(position) for position in np.argsort(-similarities, kind="stable")
             if not (exclusion and exclusion.excludes(index.metadatas[position], index.ids[position]))]
    position_of = {card_id: position for position, card_id in enumerate(index.ids)}
    bm25_rank = {record.chunk_id: (rank, score) for rank, (score, record) in enumerate(bm25, start=1)}
    vector_rank = {index.ids[position]: rank for rank, position in enumerate(order, start=1)}
    fused_ids = _fuse_reciprocal_rank([
        ([""] * len(bm25), [{}] * len(bm25), [record.chunk_id for _, record in bm25]),
        ([""] * len(order), [{}] * len(order), [index.ids[position] for position in order]),
    ])[2]
    results = []
    for rank, card_id in enumerate(fused_ids, start=1):
        meta = index.metadatas[position_of[card_id]]
        keyword_rank, keyword_score = bm25_rank.get(card_id, (None, None))
        results.append({
            "rank": rank,
            "document_id": str(meta["document_id"]),
            "table_number": int(meta["table_number"]),
            "bm25_rank": keyword_rank,
            "bm25_score": _round_float(keyword_score, 4),
            "vector_rank": vector_rank.get(card_id),
            "vector_similarity": _round_float(similarities[position_of[card_id]], 4),
        })
    return results


def _chunk_table_ranking(metadatas: list[dict], ids: list[str]) -> list[dict]:
    """검색의 최종 근거를 표 단위로 줄 세운다. 같은 표의 조각이 여럿이면 처음 나온 자리 하나만 센다."""
    ranking: dict[tuple[str, int], dict] = {}
    for meta, chunk_id in zip(metadatas, ids):
        document_id = str((meta or {}).get("document_id") or "").strip()
        for number in _table_numbers_from_metadata(meta or {}):
            if document_id and (document_id, number) not in ranking:
                ranking[(document_id, number)] = {"rank": len(ranking) + 1, "document_id": document_id,
                                                  "table_number": number, "chunk_id": str(chunk_id)}
    return list(ranking.values())


def _rank_table_candidates(
    question_vector: list[float],
    analysis: QueryAnalysis,
    metadatas: list[dict],
    ids: list[str],
    exclusion: CandidateExclusion | None = None,
) -> dict:
    """지금 검색의 표 순위와 소개 글 검색의 앞 TABLE_CARD_TOP_K개를 순위 융합(k=RRF_K)한 표 후보 순위와 그 기록.

    metadatas와 ids는 검색의 최종 근거다. 소개 글 검색이 실패하면 error에 이유를 남기고 지금 검색의 표 순위만으로 만든다
    (답은 이 순위를 쓰지 않으므로 질의를 멈추지 않는다).
    """
    started = time.perf_counter()
    card_ranking: list[dict] = []
    index = error = None
    try:
        index = _get_table_card_index()
        card_ranking = _search_table_cards(index, question_vector, analysis.tokens, exclusion)
    except Exception as exc:
        error = f"{type(exc).__name__}: {exc}"
        logger.exception("[table_card_search] failed")
    chunk_ranking = _chunk_table_ranking(metadatas, ids)
    key_of = lambda entry: (entry["document_id"], entry["table_number"])
    lists = [chunk_ranking, card_ranking[:TABLE_CARD_TOP_K]]
    tables = {str(key): key for entries in lists for key in map(key_of, entries)}
    fused = _fuse_reciprocal_rank([
        ([""] * len(entries), [{}] * len(entries), [str(key_of(entry)) for entry in entries]) for entries in lists
    ])[2]
    chunk_rank, card_rank = ({key_of(entry): entry["rank"] for entry in entries} for entries in lists)
    candidates = []
    for rank, name in enumerate(fused, start=1):
        key = tables[name]
        candidates.append({"rank": rank, "document_id": key[0], "table_number": key[1],
                           "chunk_rank": chunk_rank.get(key), "card_rank": card_rank.get(key)})
    return {
        "top_k": TABLE_CARD_TOP_K,
        "row_names": TABLE_CARD_ROW_NAMES_ENABLED,
        "cards": len(index.ids) if index else None,
        "cards_other_format": index.other_format if index else None,
        "error": error,
        "elapsed": _round_float(time.perf_counter() - started, 4),
        "card_ranking": card_ranking[:TABLE_CARD_RECORD_LIMIT],
        "chunk_ranking": chunk_ranking,
        "candidates": candidates,
    }


def _table_candidate_response(table_cards: dict) -> list[dict]:
    """질의 응답에 싣는 표 후보 목록."""
    return [{key: candidate[key] for key in ("document_id", "table_number", "rank")}
            for candidate in table_cards["candidates"]]


def _table_block_evidence(doc: str, meta: dict, chunk_id: str) -> TableBlockEvidence:
    """검색된 근거 하나를 표 블록 조립 입력으로 바꾼다.

    표 원문 블록 근거의 id는 표 원문 블록의 부모 id 모양({document_id}_odl_{순번})이고, 순번은 기준값보다 작다.
    끝 숫자가 기준값 이상인 부모 청크 번호 모양({document_id}_{부모 청크 번호})도 표 원문 블록으로 본다.
    """
    document_id = str(meta.get("document_id") or "").strip()
    chunk_index = _parse_chunk_index(str(chunk_id))
    return TableBlockEvidence(
        chunk_id=str(chunk_id),
        text=str(doc or ""),
        document_id=document_id,
        numbers=_table_numbers_from_metadata(meta),
        is_odl=chunk_index is not None and (
            chunk_index >= OPENDATALOADER_JSON_PARENT_CHUNK_INDEX_OFFSET
            or str(chunk_id) == _opendataloader_parent_chunk_id(document_id, chunk_index)
        ),
        section_line=_format_header_path(meta),
    )


@dataclass
class TableBlockPrompt:
    """표 블록으로 만든 근거 글과 프롬프트(둘 다 NFC), 조립에 쓴 근거 수, 블록마다 실제로 넣은 표 번호, 기록용 요약."""

    context: str
    prompt: str
    considered: int
    block_of: dict[str, int | None]
    table_numbers: dict[int, list[int]]  # 블록 번호(1부터) → 그 블록에 넣은 표 번호(전체든 일부든)
    info: dict


def _build_table_block_prompt(
    system_prompt: str | None,
    question: str,
    today: date | None,
    docs: list[str],
    metadatas: list[dict],
    ids: list[str],
    top_k: int,
    analysis: QueryAnalysis,
) -> TableBlockPrompt:
    """순위대로 받은 후보로 표 블록 근거 글과 프롬프트를 만든다(#274, 명세 7·9절).

    상위 top_k개 후보를 블록으로 만든다. 같은 표의 뒤 순위 블록이 빠지면 블록이 줄어드는데, 빈자리 채움이 켜져 있으면
    블록이 top_k개가 될 때까지 다음 순위 후보를 더 받는다. 프롬프트는 NFC로 정규화한 글을 A.X 토크나이저로 세고,
    상한(PROMPT_TOKEN_LIMIT)을 넘을 때만 표를 줄인다: 높은 순위 표부터 통째로 넣고, 안 들어가는 표는 검색된 조각과 머리글,
    주석만 「표 일부:」로 넣는다. 그래도 넘으면 모든 표를 검색된 조각만으로 줄인다. 그래도 넘으면 높은 순위부터 상한 안에 드는 블록만
    넣고 넘기는 블록은 건너뛰며(남은 블록의 번호는 1부터 잇는다), 첫 블록 하나로도 넘으면 그 블록의 끝 줄부터 자른다.
    결과 프롬프트는 상한 안이다(질문과 지시문만으로 넘는 경우 제외).
    상한 때문에 뺀 블록의 청크는 block_of가 None이라 응답 출처에서도 빠진다. 그 블록에 합쳐져 있던 뒤 순위 청크는
    limit_dropped_merged_chunk_ids에 남는다.
    """
    started = time.perf_counter()
    assembler = TableBlockAssembler(_load_table_sources)
    considered = 0
    block_of: dict[str, int | None] = {}
    plain_inputs: dict[int, tuple[str, dict, str]] = {}
    metas_by_block: dict[int, tuple[dict, str]] = {}
    for doc, meta, chunk_id in zip(docs, metadatas, ids):
        if len(assembler.blocks) >= top_k or (not TABLE_BLOCK_FILL_ENABLED and considered >= top_k):
            break
        considered += 1
        meta = meta or {}
        block = assembler.add(_table_block_evidence(doc, meta, chunk_id))
        if block is None:
            block_of[str(chunk_id)] = None
            continue
        block_of[str(chunk_id)] = len(assembler.blocks)
        metas_by_block[id(block)] = (meta, str(chunk_id))
        if block.plain:
            plain_inputs[id(block)] = (doc, meta, str(chunk_id))

    placed_keys = [key for block in assembler.blocks for key in block.tables]
    # 표마다 줄이는 단계(큰 것부터, 같은 글은 한 번): 통째(full) → 「표 일부」(partial) → 검색된 조각만(retrieved)
    levels: dict = {}
    for key in placed_keys:
        table = assembler.tables[key]
        runs = assembler.retrieved_runs.get(key, [])
        odl_ids = assembler.retrieved_odl.get(key, set())
        distinct: list[tuple[str, list[str]]] = []
        for mode, lines in (("full", table.full), ("partial", table.partial(runs, odl_ids)),
                            ("retrieved", table.retrieved_only(runs, odl_ids))):
            if all(lines != kept for _, kept in distinct):
                distinct.append((mode, lines))
        levels[key] = distinct
    reduced_lines = {key: dict(levels[key]) for key in placed_keys}

    def render(modes: dict, kept: list, keep_lines: int | None = None) -> tuple[str, str]:
        blocks_text = []
        for number, block in enumerate(kept, start=1):
            if block.plain:
                doc, meta, chunk_id = plain_inputs[id(block)]
                blocks_text.append(_format_context_block(number, doc, meta, chunk_id, analysis))
                continue
            meta, chunk_id = metas_by_block[id(block)]
            header = _format_block_metadata(meta, chunk_id, include_chunk=False)
            body = render_table_block_body(block, modes, reduced_lines)
            blocks_text.append(f"[출처 {number}]\n{header}\n{body}" if body else f"[출처 {number}]\n{header}")
        if keep_lines is not None and blocks_text:
            blocks_text[-1] = "\n".join(blocks_text[-1].split("\n")[:keep_lines])
        context = nfc_prompt("\n\n".join(blocks_text))
        return context, nfc_prompt(_build_rag_prompt(system_prompt, context, question, today=today))

    def measure(modes: dict, kept: list, keep_lines: int | None = None) -> tuple[str, str, int]:
        context, prompt = render(modes, kept, keep_lines)
        return context, prompt, PROMPT_TOKEN_COUNTER.count(prompt)

    def upgrade(modes: dict, kept: list, keys: list) -> None:
        # 높은 순위 표부터, 상한 안에 드는 가장 큰 단계로 되돌린다
        for key in keys:
            for mode, _ in levels[key]:
                if mode == modes[key]:
                    break
                trial = {**modes, key: mode}
                if measure(trial, kept)[2] <= PROMPT_TOKEN_LIMIT:
                    modes[key] = mode
                    break

    kept = list(assembler.blocks)
    keep_lines: int | None = None
    modes = {key: "full" for key in placed_keys}
    context, prompt, tokens = measure(modes, kept)
    if tokens > PROMPT_TOKEN_LIMIT:
        # 1단계: 줄일 수 있는 표를 모두 「표 일부」로 줄이고 높은 순위 표부터 통째로 되돌린다
        modes = {key: "partial" if "partial" in reduced_lines[key] else "full" for key in placed_keys}
        upgrade(modes, kept, placed_keys)
        context, prompt, tokens = measure(modes, kept)
    if tokens > PROMPT_TOKEN_LIMIT:
        # 2단계: 모든 표를 가장 작게(검색된 조각과 머리글) 줄인다. 그래도 넘으면 높은 순위부터 넣어 보고 상한을 넘기는 블록만
        # 건너뛴다. 첫 블록 하나로도 넘으면 그 블록만 두고 끝 줄부터 자른다. 블록을 고른 뒤 남은 표는 높은 순위부터
        # 들어가는 가장 큰 단계로 되돌린다
        modes = {key: levels[key][-1][0] for key in placed_keys}
        context, prompt, tokens = measure(modes, kept)
        if tokens > PROMPT_TOKEN_LIMIT:
            kept = assembler.blocks[:1]
            tokens = measure(modes, kept)[2]
            if tokens <= PROMPT_TOKEN_LIMIT:
                for block in assembler.blocks[1:]:
                    if measure(modes, [*kept, block])[2] <= PROMPT_TOKEN_LIMIT:
                        kept = [*kept, block]
        if tokens > PROMPT_TOKEN_LIMIT and len(kept) == 1:
            low, high = 1, len(render(modes, kept)[0].split("\n"))
            while low < high:
                middle = (low + high + 1) // 2
                if measure(modes, kept, middle)[2] <= PROMPT_TOKEN_LIMIT:
                    low = middle
                else:
                    high = middle - 1
            keep_lines = low
        else:
            upgrade(modes, kept, [key for block in kept for key in block.tables])
        context, prompt, tokens = measure(modes, kept, keep_lines)
    # 남은 블록의 새 번호(1부터 잇는다). 빠진 블록은 없다
    number_of = {id(block): number for number, block in enumerate(kept, start=1)}
    limit_dropped = [block.evidence.chunk_id for block in assembler.blocks if id(block) not in number_of]
    # 앞 블록에 합쳐져 빠진 청크 중, 합쳐진 블록이 모두 상한 때문에 빠진 것(#275). 기록만 남기고 프롬프트는 바꾸지 않는다
    limit_dropped_merged = []
    for evidence in assembler.dropped:
        hosts = {id(assembler.placed[key]) for key in ((evidence.document_id, number) for number in evidence.numbers)
                 if key in assembler.placed}
        if hosts and not hosts & number_of.keys():
            limit_dropped_merged.append(evidence.chunk_id)
    for chunk_id, number in block_of.items():
        if number is not None:
            block_of[chunk_id] = number_of.get(id(assembler.blocks[number - 1]))
    active_keys = [key for block in kept for key in block.tables]
    table_numbers = {number: [key[1] for key in block.tables]
                     for number, block in enumerate(kept, start=1)}
    if keep_lines is not None and not kept[0].plain:
        # 끝 줄을 자른 블록: 잘린 뒤에도 남은 표만 센다. 앞의 「[출처 N]」 줄과 머리말 줄을 뺀 나머지가 본문에 남은 줄 수다
        last_block = kept[0]
        header = _format_block_metadata(*metas_by_block[id(last_block)], include_chunk=False)
        table_numbers[1] = table_numbers_within(last_block, modes, reduced_lines,
                                                keep_lines - 1 - len(header.split("\n")))
    over_limit = tokens > PROMPT_TOKEN_LIMIT
    if over_limit:
        logger.warning("[table_block] prompt_over_limit tokens=%s limit=%s blocks=%s", tokens, PROMPT_TOKEN_LIMIT, len(kept))
    info = {
        "blocks": [
            {
                "block": number,
                "chunk_id": block.evidence.chunk_id,
                "table_numbers": list(block.evidence.numbers),
                "table_block": not block.plain,
                "tables": [{"table_number": key[1], "shape": assembler.tables[key].shape, "mode": modes[key]}
                           for key in block.tables],
            }
            for number, block in enumerate(kept, start=1)
        ],
        "dropped_chunk_ids": [evidence.chunk_id for evidence in assembler.dropped],
        "limit_dropped_chunk_ids": limit_dropped,
        "limit_dropped_merged_chunk_ids": limit_dropped_merged,
        "truncated_lines": keep_lines,
        "considered": considered,
        "fill_enabled": TABLE_BLOCK_FILL_ENABLED,
        "prompt_tokens": tokens,
        "prompt_token_limit": PROMPT_TOKEN_LIMIT,
        "partial_tables": [f"{key[0]}:{key[1]}" for key in active_keys if modes[key] != "full"],
        "over_limit": over_limit,
        "elapsed": time.perf_counter() - started,
    }
    return TableBlockPrompt(context=context, prompt=prompt, considered=considered, block_of=block_of,
                            table_numbers=table_numbers, info=info)


def _load_parent_chunk(parent_chunk_id: str) -> tuple[str | None, dict | None]:
    """table_fact 검색 결과가 가리키는 원본 청크를 ChromaDB에서 조회한다."""
    if not parent_chunk_id:
        return None, None

    try:
        result = collection.get(ids=[parent_chunk_id], include=["documents", "metadatas"])
    except Exception:
        logger.exception("[query_context] failed_to_load_parent_chunk parent_id=%s", parent_chunk_id)
        return None, None

    documents = result.get("documents") or []
    metadatas = result.get("metadatas") or []
    if not documents:
        return None, None
    return documents[0], (metadatas[0] if metadatas else {})


def _load_parent_chunks(parent_chunk_ids: list[str]) -> dict[str, tuple[str, dict]]:
    """retrieval_chunks hit가 가리키는 부모 raw chunk를 batch 조회한다."""
    unique_parent_ids: list[str] = []
    seen: set[str] = set()
    for parent_chunk_id in parent_chunk_ids:
        normalized_id = str(parent_chunk_id or "").strip()
        if normalized_id and normalized_id not in seen:
            seen.add(normalized_id)
            unique_parent_ids.append(normalized_id)

    if not unique_parent_ids:
        return {}

    try:
        result = collection.get(ids=unique_parent_ids, include=["documents", "metadatas"])
    except Exception:
        logger.exception("[query_vector] failed_to_load_retrieval_parent_chunks count=%s", len(unique_parent_ids))
        return {}

    result_ids = result.get("ids") or []
    documents = result.get("documents") or []
    metadatas = result.get("metadatas") or []
    if not result_ids and documents:
        result_ids = unique_parent_ids[:len(documents)]

    loaded: dict[str, tuple[str, dict]] = {}
    for index, parent_chunk_id in enumerate(result_ids):
        if index >= len(documents):
            continue
        metadata = metadatas[index] if index < len(metadatas) and metadatas[index] else {}
        loaded[str(parent_chunk_id)] = (str(documents[index] or ""), metadata)
    return loaded


def _load_source_block_text(source_lookup_id: str) -> tuple[str | None, dict | None]:
    """source_blocks collection에서 사용자 출처용 원문 text를 조회한다."""
    if not source_lookup_id:
        return None, None

    loaded = _load_source_block_texts([source_lookup_id])
    return loaded.get(source_lookup_id, (None, None))


def _load_source_block_texts(source_lookup_ids: list[str]) -> dict[str, tuple[str, dict]]:
    """source_blocks collection에서 사용자 출처용 원문 text를 batch 조회한다."""
    unique_lookup_ids: list[str] = []
    seen: set[str] = set()
    for lookup_id in source_lookup_ids:
        normalized_lookup_id = str(lookup_id or "").strip()
        if normalized_lookup_id and normalized_lookup_id not in seen:
            seen.add(normalized_lookup_id)
            unique_lookup_ids.append(normalized_lookup_id)

    if not unique_lookup_ids:
        return {}

    try:
        result = source_block_collection.get(ids=unique_lookup_ids, include=["documents", "metadatas"])
    except Exception:
        logger.exception("[query_source] failed_to_load_source_blocks count=%s", len(unique_lookup_ids))
        return {}

    result_ids = result.get("ids") or []
    documents = result.get("documents") or []
    metadatas = result.get("metadatas") or []
    if not result_ids and documents:
        result_ids = unique_lookup_ids[:len(documents)]

    loaded: dict[str, tuple[str, dict]] = {}
    for index, lookup_id in enumerate(result_ids):
        if index >= len(documents):
            continue
        metadata = metadatas[index] if index < len(metadatas) and metadatas[index] else {}
        loaded[str(lookup_id)] = (str(documents[index] or ""), metadata)
    return loaded


def _source_preview_evidence_texts(meta: dict) -> list[str]:
    """source preview line 선택에 사용할 runtime evidence text를 모은다."""
    evidence_texts: list[str] = []
    evidence_texts.extend(_get_matched_table_facts(meta))
    query_evidence_facts = meta.get("query_evidence_facts")
    if isinstance(query_evidence_facts, list):
        evidence_texts.extend(str(fact) for fact in query_evidence_facts)
    elif query_evidence_facts:
        evidence_texts.append(str(query_evidence_facts))
    return evidence_texts


def _source_preview_value_terms(meta: dict) -> set[str]:
    """금액/수치처럼 사용자가 확인하려는 값을 먼저 찾기 위한 term 후보를 만든다."""
    terms: set[str] = set()
    for text in _source_preview_evidence_texts(meta):
        for token in re.findall(r"[0-9][0-9,]*(?:원|만원|명|점|%)?", text):
            normalized_token = token.strip().lower()
            if len(normalized_token) >= 2:
                terms.add(normalized_token)
    return terms


def _source_preview_candidate_terms(meta: dict, analysis: QueryAnalysis | None) -> set[str]:
    """SourceBlock raw text에서 사용자에게 보여줄 관련 line을 찾기 위한 term 후보를 만든다."""
    terms: set[str] = set()
    if analysis is not None:
        terms.update(analysis.primary_terms)
        terms.update(analysis.context_terms)
        terms.update(analysis.subject_terms)

    for text in _source_preview_evidence_texts(meta):
        for token in re.findall(r"[0-9][0-9,]*(?:원|만원|명|점|%)?|[A-Za-z가-힣]{2,}", text):
            normalized_token = token.strip().lower()
            if len(normalized_token) >= 2:
                terms.add(normalized_token)
    return terms


def _source_relevant_excerpt(text: str, meta: dict, analysis: QueryAnalysis | None, preview_chars: int) -> str:
    """SourceBlock raw text 안에서 질문/근거와 가까운 원문 excerpt를 고른다."""
    value_terms = _source_preview_value_terms(meta)
    value_excerpt = _select_relevant_excerpt(text, value_terms, window=2, max_lines=8)
    if value_excerpt:
        return value_excerpt[:preview_chars]

    terms = _source_preview_candidate_terms(meta, analysis)
    excerpt = _select_relevant_excerpt(text, terms, window=2, max_lines=8)
    if excerpt:
        return excerpt[:preview_chars]
    return str(text)[:preview_chars]


def _fallback_source_preview_text(doc: str, meta: dict, analysis: QueryAnalysis | None = None, preview_chars: int = 200) -> str:
    """source_blocks 조회 실패 시 기존 runtime text로 돌아가되 table_fact는 부모 원문을 우선한다."""
    if meta.get("chunk_role") == "table_fact":
        parent_content = str(meta.get("parent_content") or "").strip()
        if parent_content:
            return _source_relevant_excerpt(parent_content, meta, analysis, preview_chars)

        parent_chunk_id = str(meta.get("parent_chunk_id") or "").strip()
        if parent_chunk_id:
            parent_doc, _ = _load_parent_chunk(parent_chunk_id)
            if parent_doc:
                return _source_relevant_excerpt(str(parent_doc), meta, analysis, preview_chars)

    return _source_relevant_excerpt(str(doc), meta, analysis, preview_chars)


def _source_preview_content(
    doc: str,
    meta: dict,
    preview_chars: int = 200,
    source_block_cache: dict[str, tuple[str, dict]] | None = None,
    analysis: QueryAnalysis | None = None,
) -> str:
    """사용자에게 보여줄 source preview를 검색용 doc이 아니라 SourceBlock 원문 기준으로 만든다."""
    source_lookup_id = str(meta.get("source_lookup_id") or "").strip()
    if source_lookup_id:
        if source_block_cache is None:
            source_text, _ = _load_source_block_text(source_lookup_id)
        else:
            source_text, _ = source_block_cache.get(source_lookup_id, (None, None))
        if source_text:
            return _source_relevant_excerpt(source_text, meta, analysis, preview_chars)

    return _fallback_source_preview_text(doc, meta, analysis, preview_chars)


def _build_parent_metadata_from_fact(fact_meta: dict) -> dict:
    """table_fact metadata에서 사용자에게 노출할 부모 raw 청크 metadata를 복원한다."""
    parent_meta = dict(fact_meta or {})
    parent_meta["chunk_role"] = "raw"
    if "parent_chunk_index" in parent_meta:
        parent_meta["chunk_index"] = parent_meta["parent_chunk_index"]

    for key in ("parent_content", "parent_chunk_id", "parent_chunk_index", "fact_index"):
        parent_meta.pop(key, None)
    return parent_meta


def _append_runtime_table_fact(meta: dict, fact_text: str) -> dict:
    """검색된 table_fact를 원본 청크 runtime metadata에 누적한다."""
    if not fact_text.strip():
        return meta

    next_meta = dict(meta)
    existing = next_meta.get("matched_table_facts")
    if isinstance(existing, list):
        if fact_text not in existing:
            existing.append(fact_text)
        next_meta["matched_table_facts"] = existing
    elif existing:
        if fact_text != existing:
            next_meta["matched_table_facts"] = [str(existing), fact_text]
    else:
        next_meta["matched_table_facts"] = [fact_text]
    return next_meta


def _runtime_typed_table_fact_metadata(fact_meta: dict) -> dict | None:
    """OpenDataLoader typed table_fact 복원에 필요한 metadata만 runtime에 보존한다."""
    if fact_meta.get("table_fact_source") != OPENDATALOADER_JSON_TABLE_FACT_SOURCE:
        return None
    runtime_meta = {
        key: fact_meta[key]
        for key in OPENDATALOADER_JSON_RUNTIME_TABLE_FACT_METADATA_KEYS
        if key in fact_meta
    }
    if not runtime_meta.get("table_fact_row_label") or not runtime_meta.get("table_fact_value"):
        return None
    return runtime_meta


def _append_runtime_typed_table_fact(meta: dict, fact_meta: dict) -> dict:
    """부모 청크로 합쳐진 OpenDataLoader table_fact metadata를 누적한다."""
    typed_meta = _runtime_typed_table_fact_metadata(fact_meta)
    if typed_meta is None:
        return meta

    next_meta = dict(meta)
    existing = next_meta.get("matched_typed_table_fact_metadatas")
    if isinstance(existing, list):
        items = list(existing)
    else:
        items = []
    fact_key = str(typed_meta.get("table_fact_id") or typed_meta.get("table_fact_lookup_id") or typed_meta)
    existing_keys = {
        str(item.get("table_fact_id") or item.get("table_fact_lookup_id") or item)
        for item in items
        if isinstance(item, dict)
    }
    if fact_key not in existing_keys:
        items.append(typed_meta)
    next_meta["matched_typed_table_fact_metadatas"] = items
    return next_meta


def _get_runtime_typed_table_fact_metadatas(meta: dict) -> list[dict]:
    """부모 청크 runtime metadata에 누적된 typed table_fact metadata를 반환한다."""
    matched = meta.get("matched_typed_table_fact_metadatas")
    if not isinstance(matched, list):
        return []
    return [item for item in matched if isinstance(item, dict)]


def _expand_table_fact_results(docs: list[str], metadatas: list[dict], ids: list[str]) -> tuple[list[str], list[dict], list[str]]:
    """검색된 table_fact를 부모 원본 청크와 연결해 답변 context를 구성한다."""
    expanded_docs: list[str] = []
    expanded_metadatas: list[dict] = []
    expanded_ids: list[str] = []
    seen_indexes: dict[str, int] = {}

    for doc, meta, chunk_id in zip(docs, metadatas, ids):
        meta = meta or {}
        if meta.get("chunk_role") != "table_fact":
            result_id = str(chunk_id)
            if result_id in seen_indexes:
                continue
            seen_indexes[result_id] = len(expanded_docs)
            expanded_docs.append(doc)
            expanded_metadatas.append(meta)
            expanded_ids.append(result_id)
            continue

        parent_chunk_id = str(meta.get("parent_chunk_id", "")).strip()
        parent_doc, parent_meta = _load_parent_chunk(parent_chunk_id)
        if not parent_doc and meta.get("parent_content"):
            parent_doc = str(meta.get("parent_content", ""))
            parent_meta = _build_parent_metadata_from_fact(meta)
        if not parent_doc:
            result_id = str(chunk_id)
            seen_indexes[result_id] = len(expanded_docs)
            expanded_docs.append(doc)
            expanded_metadatas.append(meta)
            expanded_ids.append(result_id)
            continue

        result_id = parent_chunk_id
        fact_text = doc.strip()
        if result_id in seen_indexes:
            existing_index = seen_indexes[result_id]
            runtime_meta = _append_runtime_table_fact(expanded_metadatas[existing_index], fact_text)
            runtime_meta = _append_runtime_typed_table_fact(runtime_meta, meta)
            expanded_metadatas[existing_index] = runtime_meta
            continue

        runtime_meta = dict(parent_meta or {})
        runtime_meta["matched_chunk_role"] = "table_fact"
        runtime_meta = _append_runtime_table_fact(runtime_meta, fact_text)
        runtime_meta = _append_runtime_typed_table_fact(runtime_meta, meta)
        seen_indexes[result_id] = len(expanded_docs)
        expanded_docs.append(parent_doc)
        expanded_metadatas.append(runtime_meta)
        expanded_ids.append(result_id)

    return expanded_docs, expanded_metadatas, expanded_ids


def _prompt_today(as_of: date | None = None) -> date | None:
    """프롬프트 날짜 줄의 기준 날짜(ADR-0047 결정 4). 날짜 줄이 꺼져 있으면 None. 평가 요청의 as_of가 있으면 그 날짜, 없으면 한국 시간 오늘."""
    if not PROMPT_DATE_LINES_ENABLED:
        return None
    return as_of or datetime.now(SERVICE_TIMEZONE).date()


def _build_rag_prompt(
    system_prompt: str | None,
    context: str,
    question: str,
    today: date | None = None,
) -> str:
    """검색 근거와 사용자 질문을 LLM 입력 프롬프트로 조합한다. today가 있으면 맨 위에 날짜 줄 세 줄을 둔다(날짜 줄 켜짐일 때만).
    표 블록이 켜져 있으면 표 사실 문장을 가리키는 규칙 4번 줄과 [답변 직전 확인]의 한 줄을 뺀다(#274)."""
    prompt_policy = system_prompt.strip() if system_prompt and system_prompt.strip() else DEFAULT_SYSTEM_PROMPT
    date_block = ""
    if today:
        lines = academic_date_lines(today, ACADEMIC_YEAR_START_MONTH, SECOND_SEMESTER_START_MONTH)
        date_block = "\n".join(lines) + "\n"
    rules = MANDATORY_RAG_PROMPT
    table_fact_check = f"{TABLE_FACT_CHECK}\n"
    if TABLE_BLOCK_ENABLED:
        # 표 블록에는 표 사실 문장이 없으므로 그것을 가리키는 두 줄을 뺀다(#274)
        rules = rules.replace(f"{TABLE_FACT_RULE}\n", "")
        table_fact_check = ""
    # MANDATORY_RAG_PROMPT 뒤의 빈 줄 둘은 규칙 경로(#169에서 삭제)의 흔적이다. [답변 직전 확인]에서 그 경로가 만들던
    # 절([우선 표 근거], [우선 질의 근거])을 가리키던 두 줄은 #273에서 뺐다. 빈 줄 둘은 바꾸지 않고 그대로 둔다.
    return f"""{date_block}{prompt_policy}

{rules}


[검색 근거]
{context}

[사용자 질문]
{question}

[답변 직전 확인]
- 답변은 [검색 근거]에 직접 적힌 내용만 사용한다.
{table_fact_check}- [검색 근거]의 '질문 의도 추출 정보'가 있으면 답변에 우선 사용한다.
- [검색 근거]의 '질문 관련 발췌'가 있으면 그 발췌에 직접 적힌 항목만 우선 사용한다.
- 질문 단어와 일치하는 섹션 제목이 있으면 해당 섹션 아래 내용만 답변한다.
- 같은 청크 안에 다른 섹션이 있어도 질문과 맞지 않으면 답변에 섞지 않는다.
- 근거에 없는 일반적인 대학 행정 절차나 조언은 쓰지 않는다.

[답변 작성]
"""


def _candidate_parent_key(chunk_id: str, metadata: dict) -> str:
    """table_fact 후보는 부모 raw chunk 기준으로 trace key를 통일한다."""
    parent_chunk_id = str(metadata.get("parent_chunk_id", "")).strip()
    if metadata.get("chunk_role") == "table_fact" and parent_chunk_id:
        return parent_chunk_id
    return str(chunk_id)


def _ensure_trace_entry(trace_by_id: dict[str, dict], key: str) -> dict:
    """후보별 retrieval trace 누적 공간을 만든다."""
    if key not in trace_by_id:
        trace_by_id[key] = {"retrieval_methods": []}
    return trace_by_id[key]


def _append_trace_method(entry: dict, method: str) -> None:
    """후보가 어떤 검색 단계에서 들어왔는지 중복 없이 기록한다."""
    methods = entry.setdefault("retrieval_methods", [])
    if method not in methods:
        methods.append(method)


def _document_format_from_source(source: object) -> str:
    """trace 후보의 source 파일명에서 문서 형식을 보수적으로 추정한다."""
    filename = str(source or "").strip()
    if "." not in filename:
        return "unknown"
    document_format = filename.rsplit(".", 1)[-1].lower()
    return document_format or "unknown"


def _metadata_int(value: object) -> int | None:
    """metadata 값이 정수로 해석될 때만 int로 반환한다."""
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _metadata_float(value: object) -> float | None:
    """metadata 값이 실수로 해석될 때만 float로 반환한다."""
    if value is None or isinstance(value, bool):
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _metadata_json_tuple(meta: dict, key: str) -> tuple[str, ...]:
    """JSON 문자열 metadata를 tuple[str]로 복원한다."""
    value = meta.get(key)
    if isinstance(value, list):
        return tuple(str(item).strip() for item in value if str(item).strip())
    if not isinstance(value, str) or not value.strip():
        return ()
    try:
        decoded = json.loads(value)
    except json.JSONDecodeError:
        return tuple(part.strip() for part in value.split(">") if part.strip())
    if not isinstance(decoded, list):
        return ()
    return tuple(str(item).strip() for item in decoded if str(item).strip())


def _typed_table_fact_from_metadata(meta: dict, source_block_id: str) -> TableFact | None:
    """OpenDataLoader JSON 기반 typed table_fact metadata를 TableFact로 복원한다."""
    if meta.get("table_fact_source") != OPENDATALOADER_JSON_TABLE_FACT_SOURCE:
        return None

    row_label = str(meta.get("table_fact_row_label") or "").strip()
    column_label = str(meta.get("table_fact_column_label") or "").strip()
    value = str(meta.get("table_fact_value") or "").strip()
    if not row_label or not column_label or not value:
        return None

    resolved_source_block_id = str(meta.get("source_block_id") or source_block_id or "").strip()
    if not resolved_source_block_id:
        return None

    return TableFact(
        fact_id=str(meta.get("table_fact_id") or meta.get("table_fact_lookup_id") or ""),
        fact_type=str(meta.get("table_fact_type") or "cell"),
        table_id=str(meta.get("table_fact_table_id") or ""),
        row_label=row_label,
        column_label=column_label,
        value=value,
        source_block_id=resolved_source_block_id,
        value_type=str(meta.get("table_fact_value_type") or "text"),
        unit=str(meta.get("table_fact_unit")).strip() if meta.get("table_fact_unit") else None,
        row_index=_metadata_int(meta.get("table_fact_row_index")),
        column_index=_metadata_int(meta.get("table_fact_column_index")),
        row_header_path=_metadata_json_tuple(meta, "table_fact_row_header_path"),
        column_path=_metadata_json_tuple(meta, "table_fact_column_path"),
        header_path=_metadata_json_tuple(meta, "table_fact_header_path"),
        caption=str(meta.get("table_fact_caption")).strip() if meta.get("table_fact_caption") else None,
        legend=str(meta.get("table_fact_legend")).strip() if meta.get("table_fact_legend") else None,
        note=str(meta.get("table_fact_note")).strip() if meta.get("table_fact_note") else None,
        confidence=_metadata_float(meta.get("table_fact_confidence")),
    )


def _table_fact_table_index_from_metadata(meta: dict) -> int | None:
    """typed table_fact metadata의 table_id에서 contract table index를 복원한다."""
    table_id = str(meta.get("table_fact_table_id") or meta.get("table_fact_id") or "")
    match = re.search(r":table-(\d+)", table_id)
    if not match:
        return None
    return int(match.group(1))


def _contract_block_index(chunk_id: str, meta: dict) -> int:
    """contract preview용 block index를 기존 chunk metadata에서 복원한다."""
    chunk_index = _metadata_int(meta.get("chunk_index"))
    parent_chunk_index = _metadata_int(meta.get("parent_chunk_index"))
    fact_index = _metadata_int(meta.get("fact_index"))
    base_index = chunk_index
    if base_index is None:
        base_index = parent_chunk_index
    if base_index is None:
        base_index = _parse_chunk_index(chunk_id)
    if base_index is None:
        base_index = 0
    if meta.get("chunk_role") == "table_fact" and fact_index is not None:
        return base_index * 1000 + fact_index
    return base_index


def _retrieval_source_chunk_index(chunk_id: str, meta: dict) -> int:
    """retrieval_chunks collection id가 가리키는 부모 raw chunk index를 복원한다."""
    if meta.get("chunk_role") == "table_fact":
        parent_chunk_index = _metadata_int(meta.get("parent_chunk_index"))
        if parent_chunk_index is not None:
            return parent_chunk_index
        parent_chunk_id = str(meta.get("parent_chunk_id") or "").strip()
        parsed_parent_index = _parse_chunk_index(parent_chunk_id)
        if parsed_parent_index is not None:
            return parsed_parent_index

    chunk_index = _metadata_int(meta.get("chunk_index"))
    if chunk_index is not None:
        return chunk_index

    parsed_index = _parse_chunk_index(str(chunk_id))
    return parsed_index if parsed_index is not None else 0


def _trace_block_type(doc: str, meta: dict) -> str:
    """trace 후보를 ParsedBlock preview에서 볼 block type으로 분류한다."""
    metadata_block_type = str(meta.get("block_type") or "").strip()
    if metadata_block_type:
        return metadata_block_type
    if meta.get("chunk_role") == "table_fact":
        return "table_fact"
    if _contains_table_block_near_start(doc, max_lines=20):
        return "table"
    return "text"


def _text_role_trace_preview(
    *,
    stored_document_text: str,
    source_raw_text: str,
    retrieval_text: str,
    preview_chars: int,
) -> dict:
    """현재 runtime에서 하나의 text가 맡는 역할과 contract 목표 역할을 보여준다."""
    retrieval_differs_from_source = retrieval_text != source_raw_text
    stored_matches_source = stored_document_text == source_raw_text
    return {
        "runtime_connection": "trace_only",
        "current_shared_text_roles": [
            "embedding_input",
            "chroma_document",
            "prompt_context",
            "query_source_preview",
        ],
        "stored_document_text_preview": _preview_text(stored_document_text, preview_chars),
        "source_raw_text_preview": _preview_text(source_raw_text, preview_chars),
        "retrieval_text_preview": _preview_text(retrieval_text, preview_chars),
        "stored_document_text_matches_source_raw": stored_matches_source,
        "retrieval_text_differs_from_source_raw": retrieval_differs_from_source,
        "requires_separate_source_storage_before_indexing": retrieval_differs_from_source,
        "target_contract_roles": {
            "retrieval_text": "embedding_and_search",
            "source_raw_text": "source_citation_and_audit",
            "source_citation": "user_visible_excerpt",
            "selected_context": "llm_prompt",
        },
    }


def _expected_source_raw_text_for_lookup(meta: dict, source_block) -> tuple[str | None, str, str | None]:
    """SourceReference lookup 결과와 비교할 원문 text 기준을 정한다."""
    chunk_role = str(meta.get("chunk_role") or "raw")
    if chunk_role != "table_fact":
        return source_block.raw_text, "candidate_source_block.raw_text", None

    parent_content = str(meta.get("parent_content") or "").strip()
    if parent_content:
        return parent_content, "metadata.parent_content", None

    parent_chunk_id = str(meta.get("parent_chunk_id") or "").strip()
    if parent_chunk_id:
        parent_doc, _ = _load_parent_chunk(parent_chunk_id)
        if parent_doc:
            return str(parent_doc), "metadata.parent_chunk_id", None

    return None, "table_fact_parent_raw_text", "table_fact_parent_raw_text_unavailable"


def _source_reference_trace_preview(chunk_id: str, meta: dict, source_block, retrieval_chunk) -> dict:
    """Show how a retrieval candidate can look up raw source text later."""
    chunk_role = str(meta.get("chunk_role") or "raw")
    source_lookup_id = str(meta.get("source_lookup_id") or "").strip()
    parent_chunk_id = str(meta.get("parent_chunk_id") or "").strip()
    if source_lookup_id:
        lookup_id = source_lookup_id
        source_collection = SOURCE_BLOCK_COLLECTION_NAME
        lookup_strategy = "metadata.source_lookup_id"
        lookup_id_origin = "metadata.source_lookup_id"
        metadata_keys = ("source_block_id", "source_lookup_id")
        future_metadata_keys = ()
    elif chunk_role == "table_fact" and parent_chunk_id:
        lookup_id = parent_chunk_id
        source_collection = DOCUMENT_COLLECTION_NAME
        lookup_strategy = "table_fact_parent_chunk_id"
        lookup_id_origin = "metadata.parent_chunk_id"
        metadata_keys = ("parent_chunk_id",)
        future_metadata_keys = ("source_block_id", "source_lookup_id")
    else:
        lookup_id = str(chunk_id)
        source_collection = DOCUMENT_COLLECTION_NAME
        lookup_strategy = "current_chunk_id"
        lookup_id_origin = "result_chunk_id"
        metadata_keys = ()
        future_metadata_keys = ("source_block_id", "source_lookup_id")

    source_reference = build_source_reference(
        source_block,
        lookup_id=lookup_id,
        source_collection=source_collection,
        lookup_strategy=lookup_strategy,
        metadata_keys=metadata_keys,
        future_metadata_keys=future_metadata_keys,
        notes=(
            "source_blocks collection stores raw source text for citation lookup",
            "documents collection still stores current retrieval runtime text",
        ),
    )
    lookup_check = _source_reference_lookup_check(
        source_reference.lookup_id,
        source_reference.source_collection,
        *_expected_source_raw_text_for_lookup(meta, source_block),
    )

    return {
        "runtime_connection": source_reference.runtime_connection,
        "source_block_id": source_reference.source_block_id,
        "source_collection": source_reference.source_collection,
        "lookup_id": source_reference.lookup_id,
        "lookup_strategy": source_reference.lookup_strategy,
        "lookup_id_origin": lookup_id_origin,
        "available_in_current_runtime": source_reference.available_in_current_runtime,
        "metadata_keys": list(source_reference.metadata_keys),
        "future_metadata_keys": list(source_reference.future_metadata_keys),
        "lookup_check": lookup_check,
        "retrieval_chunk_source_block_ids": list(retrieval_chunk.source_block_ids),
        "requires_lookup_before_retrieval_text_indexing": True,
        "target_flow": [
            "candidate_retrieval_chunk",
            "source_reference",
            "source_block_raw_text",
            "source_citation",
        ],
    }


def _source_reference_lookup_check(
    lookup_id: str,
    source_collection: str,
    expected_source_raw_text: str | None,
    comparison_basis: str = "candidate_source_block.raw_text",
    comparison_skip_reason: str | None = None,
) -> dict:
    """Read-only trace check for whether a source reference resolves today."""
    result = {
        "runtime_connection": "trace_only",
        "source_collection": source_collection,
        "lookup_id": lookup_id,
        "comparison_basis": comparison_basis,
        "checked": False,
        "found": False,
    }
    if comparison_skip_reason:
        result["comparison_skip_reason"] = comparison_skip_reason
    lookup_collection = _source_reference_collection(source_collection)
    if lookup_collection is None:
        result["skip_reason"] = "unsupported_source_collection"
        return result

    result["checked"] = True
    try:
        lookup_result = lookup_collection.get(ids=[lookup_id], include=["documents", "metadatas"])
    except Exception as exc:
        logger.exception("[rag_trace] source_reference_lookup_failed lookup_id=%s", lookup_id)
        result["error"] = type(exc).__name__
        return result

    documents = lookup_result.get("documents") or []
    metadatas = lookup_result.get("metadatas") or []
    if not documents:
        return result

    loaded_text = str(documents[0] or "")
    loaded_meta = metadatas[0] if metadatas else {}
    result.update({
        "found": True,
        "loaded_chunk_role": loaded_meta.get("chunk_role"),
        "loaded_document_id": loaded_meta.get("document_id"),
        "loaded_chunk_index": loaded_meta.get("chunk_index"),
        "loaded_text_matches_source_raw": (
            loaded_text.strip() == expected_source_raw_text.strip()
            if expected_source_raw_text is not None
            else None
        ),
        "loaded_text_preview": _preview_text(loaded_text, 160),
    })
    return result


def _source_reference_collection(source_collection: str):
    """SourceReference가 가리키는 Chroma collection 객체를 반환한다."""
    if source_collection == DOCUMENT_COLLECTION_NAME:
        return collection
    if source_collection == SOURCE_BLOCK_COLLECTION_NAME:
        return source_block_collection
    return None


def _query_intent_contract_preview(question: str, analysis: QueryAnalysis) -> dict:
    """현재 rule 기반 질문 분석 결과를 QueryIntent contract preview로 노출한다."""
    _, intent_terms = _extract_lexical_query_terms(question)
    query_intent = build_query_intent(
        query=question,
        intent=analysis.intent,
        subject_terms=analysis.subject_terms,
        primary_terms=analysis.primary_terms,
        context_terms=analysis.context_terms,
        intent_terms=intent_terms,
        extraction_method="rule_based",
        vocabulary_source="INTENT_QUERY_TERMS",
        runtime_connection="trace_only",
        notes=("current runtime still uses QueryAnalysis",),
    )
    return contract_to_dict(query_intent)


def _typed_table_fact_contract_candidates(
    chunk_id: str,
    doc: str,
    meta: dict,
    source_block_id: str,
) -> list[tuple[TableFact, str]]:
    """runtime table_fact 문자열을 typed TableFact 후보로 변환한다."""
    typed_table_fact = _typed_table_fact_from_metadata(meta, source_block_id)
    candidates: list[tuple[TableFact, str]] = []
    seen_typed_fact_ids: set[str] = set()
    if typed_table_fact is not None:
        candidates.append((typed_table_fact, "typed_table_fact_metadata"))
        seen_typed_fact_ids.add(typed_table_fact.fact_id)

    for typed_meta in _get_runtime_typed_table_fact_metadatas(meta):
        runtime_typed_fact = _typed_table_fact_from_metadata(typed_meta, source_block_id)
        if runtime_typed_fact is None or runtime_typed_fact.fact_id in seen_typed_fact_ids:
            continue
        candidates.append((runtime_typed_fact, "matched_typed_table_fact_metadata"))
        seen_typed_fact_ids.add(runtime_typed_fact.fact_id)

    fact_entries: list[tuple[str, str]] = []
    seen_facts: set[str] = set()
    for table_fact, _ in candidates:
        seen_facts.add(_format_table_fact_index_text(table_fact))

    def append_facts(facts: list[str], fact_source: str) -> None:
        for fact in facts:
            normalized_fact = fact.strip()
            if not normalized_fact or normalized_fact in seen_facts:
                continue
            seen_facts.add(normalized_fact)
            fact_entries.append((normalized_fact, fact_source))

    if typed_table_fact is None:
        extracted_facts = (
            _extract_table_facts(doc, meta)
            if "|" in doc and meta.get("chunk_role") != "table_fact"
            else []
        )
        append_facts(extracted_facts, "extracted_from_candidate_doc")

    if not fact_entries:
        append_facts(_get_matched_table_facts(meta), "matched_table_facts")

    if not fact_entries and typed_table_fact is None and meta.get("chunk_role") == "table_fact":
        append_facts([doc.strip()] if doc.strip() else [], "candidate_table_fact_document")

    header_path = tuple(
        str(meta.get(header_key) or "").strip()
        for header_key in HEADER_METADATA_KEYS
        if str(meta.get(header_key) or "").strip()
    )
    table_index = _table_fact_table_index_from_metadata(meta)
    if table_index is None:
        table_index = _contract_block_index(chunk_id, meta)
    resolved_source_block_id = str(meta.get("source_block_id") or source_block_id)
    for row_index, (fact, fact_source) in enumerate(fact_entries):
        row_label = _extract_table_fact_row_subject(fact)
        if not row_label:
            continue
        caption = fact.split(":", 1)[0].strip() if ":" in fact else None
        for column_index, (column_label, value) in enumerate(
            _extract_table_fact_pairs(fact)
        ):
            if not value or _is_table_label_key(column_label):
                continue
            table_fact = build_table_cell_fact(
                document_id=meta.get("document_id", ""),
                table_index=table_index,
                row_index=row_index,
                column_index=column_index,
                row_label=row_label,
                column_label=column_label,
                value=value,
                source_block_id=resolved_source_block_id,
                caption=caption,
                header_path=header_path,
            )
            candidates.append((table_fact, fact_source))
    return candidates


def _typed_table_fact_preview(table_fact: TableFact, fact_source: str) -> dict:
    preview = contract_to_dict(table_fact)
    preview["preview_source"] = fact_source
    return preview


def _selected_table_fact_previews(
    question: str,
    table_fact_candidates: list[tuple[TableFact, str]],
) -> dict:
    typed_facts = [table_fact for table_fact, _ in table_fact_candidates]
    selection_result = select_table_facts_for_question(question, typed_facts)
    fact_source_by_id = {
        table_fact.fact_id: fact_source
        for table_fact, fact_source in table_fact_candidates
    }
    selected_previews = []
    for selection in selection_result.selections:
        preview = contract_to_dict(selection.fact)
        preview["preview_source"] = fact_source_by_id.get(selection.fact.fact_id, "")
        preview["selection_score"] = selection.score
        preview["selection_reasons"] = list(selection.reasons)
        preview["matched_row_terms"] = list(selection.matched_row_terms)
        preview["matched_column_terms"] = list(selection.matched_column_terms)
        selected_previews.append(preview)
    evidence_preview = build_table_fact_evidence_preview(selection_result)
    return {
        "comparison_mode": selection_result.comparison_mode,
        "target_row_labels": list(selection_result.target_row_labels),
        "selected_facts": selected_previews,
        "evidence_preview": {
            "runtime_connection": "trace_only",
            "prompt_candidate_ready": evidence_preview.prompt_candidate_ready,
            "evidence_text": evidence_preview.evidence_text,
            "reasons": list(evidence_preview.reasons),
            "truncated": evidence_preview.truncated,
            "diagnostics": [
                {
                    "code": diagnostic.code,
                    "message": diagnostic.message,
                    "details": diagnostic.details or {},
                }
                for diagnostic in evidence_preview.diagnostics
            ],
        },
        "diagnostics": [
            {
                "code": diagnostic.code,
                "message": diagnostic.message,
                "details": diagnostic.details or {},
            }
            for diagnostic in selection_result.diagnostics
        ],
    }


def _contract_trace_preview(
    chunk_id: str,
    doc: str,
    meta: dict,
    preview_chars: int = 240,
    question: str | None = None,
) -> dict:
    """현재 trace 후보를 ParsedBlock/SourceBlock 진단 preview로 변환한다."""
    meta = meta or {}
    try:
        parsed_block = build_parsed_block(
            document_id=meta.get("document_id", ""),
            document_format=_document_format_from_source(meta.get("source")),
            text=doc,
            block_index=_contract_block_index(str(chunk_id), meta),
            metadata=meta,
            block_type=_trace_block_type(doc, meta),
        )
        section_node = build_section_node(parsed_block)
        source_block = build_source_block(
            parsed_block,
            section_id=section_node.section_id if section_node else None,
        )
        source_citation = build_source_citation(
            source_block,
            source=str(meta.get("source") or ""),
            excerpt_chars=preview_chars,
        )
        retrieval_chunk = build_retrieval_chunk(
            parsed_block,
            source_block,
            section_node,
        )
        page_span = source_block.page_span
        section_path = list(section_node.path) if section_node else []
        typed_table_fact_candidates = _typed_table_fact_contract_candidates(
            str(chunk_id),
            doc,
            meta,
            source_block.source_block_id,
        )
        typed_table_fact_preview_limit = 8
        typed_table_facts = [
            _typed_table_fact_preview(table_fact, fact_source)
            for table_fact, fact_source in typed_table_fact_candidates[
                :typed_table_fact_preview_limit
            ]
        ]
        selected_table_facts = (
            _selected_table_fact_previews(question, typed_table_fact_candidates)
            if question and typed_table_fact_candidates
            else None
        )
        return {
            "parsed_block_id": parsed_block.block_id,
            "source_block_id": source_block.source_block_id,
            "section_id": section_node.section_id if section_node else None,
            "section_title": section_node.title if section_node else None,
            "section_level": section_node.level if section_node else None,
            "section_path": section_path,
            "section_path_quality": section_path_quality(section_path),
            "section_path_warnings": list(section_path_warnings(section_path)),
            "page_start": page_span.start if page_span else None,
            "page_end": page_span.end if page_span else None,
            "block_type": parsed_block.block_type,
            "raw_text_preview": _preview_text(source_block.raw_text, preview_chars),
            "retrieval_chunk": {
                "retrieval_chunk_id": retrieval_chunk.retrieval_chunk_id,
                "retrieval_collection": RETRIEVAL_CHUNK_COLLECTION_NAME,
                "retrieval_lookup_id": _retrieval_chunk_lookup_id(
                    parsed_block.document_id,
                    _retrieval_source_chunk_index(str(chunk_id), meta),
                ),
                "strategy": retrieval_chunk.strategy,
                "chunk_role": retrieval_chunk.chunk_role,
                "source_block_ids": list(retrieval_chunk.source_block_ids),
                "section_ids": list(retrieval_chunk.section_ids),
                "retrieval_text_preview": _preview_text(
                    retrieval_chunk.retrieval_text,
                    preview_chars,
                ),
                "retrieval_text_differs_from_raw": (
                    retrieval_chunk.retrieval_text != source_block.raw_text
                ),
            },
            "source_citation": {
                "citation_id": source_citation.citation_id,
                "source_block_id": source_citation.source_block_id,
                "source": source_citation.source,
                "page_label": source_citation.page_label,
                "excerpt_preview": _preview_text(source_citation.excerpt, preview_chars),
                "excerpt_source": "source_block_raw_text",
                "uses_retrieval_text": False,
            },
            "source_reference": _source_reference_trace_preview(
                str(chunk_id),
                meta,
                source_block,
                retrieval_chunk,
            ),
            "text_roles": _text_role_trace_preview(
                stored_document_text=doc,
                source_raw_text=source_block.raw_text,
                retrieval_text=retrieval_chunk.retrieval_text,
                preview_chars=preview_chars,
            ),
            "typed_table_facts": typed_table_facts,
            "typed_table_fact_count": len(typed_table_fact_candidates),
            "typed_table_fact_preview_limit": typed_table_fact_preview_limit,
            "typed_table_fact_preview_truncated": (
                len(typed_table_fact_candidates) > typed_table_fact_preview_limit
            ),
            "selected_table_facts": selected_table_facts,
        }
    except Exception:
        logger.exception("[rag_contract_preview] failed chunk_id=%s", chunk_id)
        return {"error": "contract_preview_failed"}


def _candidate_location_summary(
    chunk_id: str,
    doc: str,
    meta: dict,
    preview_chars: int = 360,
    question: str | None = None,
) -> dict:
    """trace 후보의 문서 위치와 본문 미리보기를 만든다."""
    meta = meta or {}
    return {
        "chunk_id": str(chunk_id),
        "document_id": meta.get("document_id", ""),
        "source": meta.get("source", ""),
        "chunk_role": meta.get("chunk_role", "raw"),
        "matched_chunk_role": meta.get("matched_chunk_role"),
        "page": meta.get("page"),
        "page_start": meta.get("page_start"),
        "page_end": meta.get("page_end"),
        "chunk_index": meta.get("chunk_index", _parse_chunk_index(str(chunk_id))),
        "header_path": _format_header_path(meta),
        "content_preview": _preview_text(doc, preview_chars),
        "contract_preview": _contract_trace_preview(
            str(chunk_id),
            doc,
            meta,
            question=question,
        ),
    }


def _record_vector_trace(
    trace_by_id: dict[str, dict],
    chunk_id: str,
    doc: str,
    meta: dict,
    rank: int,
    distance: float | None,
    metric: str,
) -> None:
    """벡터 검색 후보의 distance와 원본 hit 정보를 trace에 기록한다."""
    key = _candidate_parent_key(chunk_id, meta)
    entry = _ensure_trace_entry(trace_by_id, key)
    vector_method = "retrieval_chunk_vector" if meta.get("matched_chunk_role") == "retrieval_chunk" else "vector"
    _append_trace_method(entry, vector_method)
    entry.setdefault("vector_rank", rank)
    entry.setdefault("vector_distance", _round_float(distance))
    entry.setdefault("vector_similarity_if_cosine", _similarity_if_cosine(distance, metric))
    entry.setdefault("vector_hit_chunk_id", str(chunk_id))
    entry.setdefault("vector_hit_chunk_role", meta.get("chunk_role", "raw"))
    entry.setdefault("vector_source_collection", meta.get("vector_source_collection", DOCUMENT_COLLECTION_NAME))
    if meta.get("retrieval_lookup_id"):
        entry.setdefault("retrieval_lookup_id", meta.get("retrieval_lookup_id"))
    if meta.get("retrieval_strategy"):
        entry.setdefault("retrieval_strategy", meta.get("retrieval_strategy"))
    if meta.get("chunk_role") == "table_fact":
        entry.setdefault("vector_hit_fact_preview", _preview_text(doc, 240))


def _record_bm25_trace(trace_by_id: dict[str, dict], candidate: dict) -> None:
    """BM25 후보의 score를 trace에 기록한다."""
    chunk_id = str(candidate["chunk_id"])
    entry = _ensure_trace_entry(trace_by_id, chunk_id)
    _append_trace_method(entry, "bm25")
    entry.setdefault("bm25_rank", candidate["rank"])
    entry.setdefault("bm25_score", _round_float(candidate["bm25_score"], 4))


def _record_table_fact_trace(trace_by_id: dict[str, dict], candidate: dict) -> None:
    """table_fact lexical 후보의 score와 부모 chunk 정보를 trace에 기록한다."""
    chunk_id = str(candidate["chunk_id"])
    meta = candidate["metadata"] or {}
    key = _candidate_parent_key(chunk_id, meta)
    entry = _ensure_trace_entry(trace_by_id, key)
    _append_trace_method(entry, "table_fact_lexical")
    entry.setdefault("table_fact_rank", candidate["rank"])
    entry.setdefault("table_fact_score", candidate["table_fact_score"])
    entry.setdefault("table_fact_hit_chunk_id", chunk_id)
    entry.setdefault("table_fact_preview", _preview_text(candidate["document"], 240))


def _record_retrieval_traces(
    trace_by_id: dict[str, dict],
    vector: tuple[list[str], list[dict], list[str]],
    distances: list[float],
    bm25_candidates: list[dict],
    table_fact_candidates: list[dict],
    metric: str,
) -> None:
    """검색기 셋의 후보마다 어느 검색기가 몇 위·몇 점으로 찾았는지 trace_by_id에 모은다.

    /debug/rag-trace와 운영 질의의 처리 기록(ADR-0052)이 같은 기록을 쓴다. 표 사실은 부모 청크 id로 모은다.
    """
    for index, (doc, meta, chunk_id) in enumerate(zip(*vector)):
        distance = distances[index] if index < len(distances) else None
        _record_vector_trace(trace_by_id, str(chunk_id), doc, meta or {}, index + 1, distance, metric)
    for candidate in bm25_candidates:
        _record_bm25_trace(trace_by_id, candidate)
    for candidate in table_fact_candidates:
        _record_table_fact_trace(trace_by_id, candidate)


def _candidate_retrieval(trace_by_id: dict[str, dict], chunk_id: str, meta: dict) -> dict:
    """후보 하나의 검색기 기록. 표 사실에서 펼친 부모 청크는 부모 id로 찾는다."""
    return (
        trace_by_id.get(str(chunk_id))
        or trace_by_id.get(_candidate_parent_key(str(chunk_id), meta or {}))
        or {"retrieval_methods": []}
    )


def _format_vector_candidate(
    rank: int,
    chunk_id: str,
    doc: str,
    meta: dict,
    distance: float | None,
    metric: str,
    embedding: list[float] | None,
    vector_preview_size: int,
) -> dict:
    """초기 Chroma vector search 후보를 trace 응답 형태로 만든다."""
    candidate = _candidate_location_summary(chunk_id, doc, meta)
    candidate.update({
        "rank": rank,
        "distance": _round_float(distance),
        "similarity_if_cosine": _similarity_if_cosine(distance, metric),
        "vector_source_collection": meta.get("vector_source_collection", DOCUMENT_COLLECTION_NAME),
    })
    if meta.get("matched_chunk_role") == "retrieval_chunk":
        candidate["retrieval_lookup_id"] = meta.get("retrieval_lookup_id")
        candidate["retrieval_strategy"] = meta.get("retrieval_strategy")
        candidate["retrieval_text_preview"] = meta.get("retrieval_text_preview")
    if embedding is not None:
        candidate["embedding_dimension"] = len(embedding)
        candidate["embedding_preview"] = _vector_preview(embedding, vector_preview_size)
    return candidate


def _format_bm25_candidate(candidate: dict) -> dict:
    """BM25 후보를 trace 응답 형태로 만든다."""
    formatted = _candidate_location_summary(
        str(candidate["chunk_id"]),
        candidate["document"],
        candidate["metadata"] or {},
    )
    formatted.update({
        "rank": candidate["rank"],
        "bm25_score": _round_float(candidate["bm25_score"], 4),
    })
    return formatted


def _format_table_fact_candidate(candidate: dict) -> dict:
    """table_fact lexical 후보를 trace 응답 형태로 만든다."""
    formatted = _candidate_location_summary(
        str(candidate["chunk_id"]),
        candidate["document"],
        candidate["metadata"] or {},
    )
    formatted.update({
        "rank": candidate["rank"],
        "table_fact_score": candidate["table_fact_score"],
        "parent_chunk_id": (candidate["metadata"] or {}).get("parent_chunk_id"),
    })
    return formatted


def _format_trace_candidate(
    rank: int,
    doc: str,
    meta: dict,
    chunk_id: str,
    trace_by_id: dict[str, dict],
    question: str,
    analysis: QueryAnalysis,
    selected: bool,
) -> dict:
    """순위 융합 뒤 후보 하나를 trace 응답 형태로 만든다: 어느 검색기가 몇 위로 찾았는지와 프롬프트에 들어갔는지."""
    meta = meta or {}
    query_evidence_facts = _extract_query_evidence_fact_lines(doc, analysis, max_facts=5, meta=meta)
    matched_table_facts = _get_matched_table_facts(meta)

    retrieval = _candidate_retrieval(trace_by_id, chunk_id, meta)
    formatted = _candidate_location_summary(chunk_id, doc, meta, question=question)
    formatted.update({
        "rank": rank,
        "selected_for_prompt": selected,
        "retrieval": retrieval,
        "query_evidence_facts": query_evidence_facts,
        "matched_table_facts": matched_table_facts,
    })
    return formatted


def _first_query_result_list(result: dict, key: str) -> list:
    """Chroma query 결과의 첫 번째 query result list를 안전하게 꺼낸다."""
    values = result.get(key) or []
    if not values:
        return []
    first = values[0]
    return first if isinstance(first, list) else []


def _empty_vector_query_result(include_vectors: bool = False) -> dict:
    """vector query 결과 shape을 Chroma query 응답과 맞춘 빈 결과로 만든다."""
    result = {
        "documents": [[]],
        "metadatas": [[]],
        "ids": [[]],
        "distances": [[]],
    }
    if include_vectors:
        result["embeddings"] = [[]]
    return result


def _query_chroma_vectors(chroma_collection, question_vector: list[float], retrieval_limit: int, include_vectors: bool) -> dict:
    """지정한 Chroma collection에서 vector query를 실행한다."""
    include_fields = ["documents", "metadatas", "distances"]
    if include_vectors:
        include_fields.append("embeddings")
    return chroma_collection.query(
        query_embeddings=[question_vector],
        n_results=retrieval_limit,
        include=include_fields,
    )


def _query_chroma_vectors_excluding(
    chroma_collection,
    question_vector: list[float],
    retrieval_limit: int,
    include_vectors: bool,
    exclusion: CandidateExclusion,
) -> dict:
    """제외 목록을 뺀 벡터 검색 결과 retrieval_limit개. Chroma는 개수를 정해 돌려주므로 늘려 받아 거른 뒤 자른다.

    남은 후보가 모자라고 더 받을 수 있으면 두 배씩 늘린다(VECTOR_EXCLUSION_MAX_RESULTS까지). 순서는 거르기 전과 같다.
    """
    fields = ("documents", "metadatas", "ids", "distances", *(("embeddings",) if include_vectors else ()))
    n_results = retrieval_limit
    while True:
        n_results = min(max(n_results * 2, retrieval_limit), VECTOR_EXCLUSION_MAX_RESULTS)
        result = _query_chroma_vectors(chroma_collection, question_vector, n_results, include_vectors)
        columns = {field: _first_query_result_list(result, field) for field in fields}
        keep = [index for index, (meta, chunk_id) in enumerate(zip(columns["metadatas"], columns["ids"]))
                if not exclusion.excludes(meta, chunk_id)]
        exhausted = len(columns["ids"]) < n_results or n_results >= VECTOR_EXCLUSION_MAX_RESULTS
        if len(keep) >= retrieval_limit or exhausted:
            break
    keep = keep[:retrieval_limit]
    return {field: [[values[index] for index in keep if index < len(values)]] for field, values in columns.items()}


def _retrieval_parent_chunk_id(meta: dict) -> str:
    """retrieval_chunks metadata에서 부모 raw chunk id를 복원한다."""
    parent_chunk_id = str(meta.get("source_parent_chunk_id") or "").strip()
    if parent_chunk_id:
        return parent_chunk_id

    document_id = str(meta.get("document_id") or "").strip()
    chunk_index = _metadata_int(meta.get("chunk_index"))
    if document_id and chunk_index is not None:
        return f"{document_id}_{chunk_index}"
    return ""


def _tag_vector_result_source(result: dict, source_collection: str, include_vectors: bool) -> dict:
    """vector result metadata에 어느 collection에서 온 hit인지 표시한다."""
    docs = _first_query_result_list(result, "documents")
    metadatas = _first_query_result_list(result, "metadatas")
    ids = _first_query_result_list(result, "ids")
    distances = _first_query_result_list(result, "distances")
    embeddings = _first_query_result_list(result, "embeddings") if include_vectors else []

    tagged_metadatas: list[dict] = []
    for metadata in metadatas:
        tagged_metadata = dict(metadata or {})
        tagged_metadata.setdefault("vector_source_collection", source_collection)
        tagged_metadatas.append(tagged_metadata)

    tagged = {
        "documents": [docs],
        "metadatas": [tagged_metadatas],
        "ids": [ids],
        "distances": [distances],
    }
    if include_vectors:
        tagged["embeddings"] = [embeddings]
    return tagged


def _expand_retrieval_chunk_vector_result(result: dict, include_vectors: bool) -> dict:
    """retrieval_chunks vector hit를 prompt/source용 부모 raw chunk 후보로 변환한다."""
    retrieval_docs = _first_query_result_list(result, "documents")
    retrieval_metadatas = _first_query_result_list(result, "metadatas")
    retrieval_ids = _first_query_result_list(result, "ids")
    retrieval_distances = _first_query_result_list(result, "distances")
    retrieval_embeddings = _first_query_result_list(result, "embeddings") if include_vectors else []

    parent_chunk_ids = [_retrieval_parent_chunk_id(meta or {}) for meta in retrieval_metadatas]
    parent_cache = _load_parent_chunks(parent_chunk_ids)

    docs: list[str] = []
    metadatas: list[dict] = []
    ids: list[str] = []
    distances: list[float] = []
    embeddings: list[list[float]] = []
    missing_parent_count = 0

    for index, (retrieval_doc, retrieval_meta, retrieval_id) in enumerate(zip(retrieval_docs, retrieval_metadatas, retrieval_ids)):
        retrieval_meta = retrieval_meta or {}
        parent_chunk_id = parent_chunk_ids[index] if index < len(parent_chunk_ids) else ""
        parent_doc, parent_meta = parent_cache.get(parent_chunk_id, (None, None))
        if not parent_doc:
            missing_parent_count += 1
            continue

        runtime_meta = dict(parent_meta or {})
        runtime_meta["matched_chunk_role"] = "retrieval_chunk"
        runtime_meta["vector_source_collection"] = RETRIEVAL_CHUNK_COLLECTION_NAME
        runtime_meta["retrieval_hit_chunk_id"] = str(retrieval_id)
        runtime_meta["retrieval_lookup_id"] = retrieval_meta.get("retrieval_lookup_id")
        runtime_meta["retrieval_chunk_id"] = retrieval_meta.get("retrieval_chunk_id")
        runtime_meta["retrieval_strategy"] = retrieval_meta.get("retrieval_strategy")
        runtime_meta["retrieval_text_preview"] = _preview_text(str(retrieval_doc or ""), 240)
        runtime_meta.setdefault("source_lookup_id", retrieval_meta.get("source_lookup_id"))
        runtime_meta.setdefault("source_block_id", retrieval_meta.get("source_block_id"))

        docs.append(str(parent_doc))
        metadatas.append(runtime_meta)
        ids.append(parent_chunk_id)
        if index < len(retrieval_distances):
            distances.append(float(retrieval_distances[index]))
        if include_vectors and index < len(retrieval_embeddings):
            embeddings.append(retrieval_embeddings[index])

    if missing_parent_count:
        logger.warning(
            "[query_vector] retrieval_chunk_parent_missing missing=%s total_hits=%s",
            missing_parent_count,
            len(retrieval_ids),
        )

    expanded = {
        "documents": [docs],
        "metadatas": [metadatas],
        "ids": [ids],
        "distances": [distances],
    }
    if include_vectors:
        expanded["embeddings"] = [embeddings]
    return expanded


def _merge_vector_query_results(results: list[dict], include_vectors: bool) -> dict:
    """여러 vector result를 순서대로 합치되 같은 parent chunk는 한 번만 남긴다."""
    merged_docs: list[str] = []
    merged_metadatas: list[dict] = []
    merged_ids: list[str] = []
    merged_distances: list[float] = []
    merged_embeddings: list[list[float]] = []
    seen_ids: set[str] = set()

    for result in results:
        docs = _first_query_result_list(result, "documents")
        metadatas = _first_query_result_list(result, "metadatas")
        ids = _first_query_result_list(result, "ids")
        distances = _first_query_result_list(result, "distances")
        embeddings = _first_query_result_list(result, "embeddings") if include_vectors else []

        for index, (doc, meta, chunk_id) in enumerate(zip(docs, metadatas, ids)):
            normalized_id = str(chunk_id)
            if normalized_id in seen_ids:
                continue
            seen_ids.add(normalized_id)
            merged_docs.append(str(doc or ""))
            merged_metadatas.append(dict(meta or {}))
            merged_ids.append(normalized_id)
            if index < len(distances):
                merged_distances.append(float(distances[index]))
            if include_vectors and index < len(embeddings):
                merged_embeddings.append(embeddings[index])

    merged = {
        "documents": [merged_docs],
        "metadatas": [merged_metadatas],
        "ids": [merged_ids],
        "distances": [merged_distances],
    }
    if include_vectors:
        merged["embeddings"] = [merged_embeddings]
    return merged


def _query_vector_results(
    question_vector: list[float],
    retrieval_limit: int,
    include_vectors: bool,
    exclusion: CandidateExclusion | None = None,
) -> dict:
    """retrieval_chunks와 legacy documents vector search를 raw chunk 후보로 합친다. exclusion은 평가 전용 제외 목록이다."""

    def search(chroma_collection) -> dict:
        if exclusion:
            return _query_chroma_vectors_excluding(chroma_collection, question_vector, retrieval_limit, include_vectors,
                                                   exclusion)
        return _query_chroma_vectors(chroma_collection, question_vector, retrieval_limit, include_vectors)

    retrieval_result = _empty_vector_query_result(include_vectors)
    retrieval_error: str | None = None
    if QUERY_RETRIEVAL_CHUNKS_ENABLED:
        try:
            raw_retrieval_result = search(retrieval_chunk_collection)
            retrieval_result = _expand_retrieval_chunk_vector_result(raw_retrieval_result, include_vectors)
        except Exception as exc:
            retrieval_error = f"{type(exc).__name__}: {exc}"
            logger.warning(
                "[query_vector] retrieval_chunks_query_failed error=%s",
                retrieval_error,
                exc_info=True,
            )

    legacy_result = _tag_vector_result_source(search(collection), DOCUMENT_COLLECTION_NAME, include_vectors)
    merged = _merge_vector_query_results([retrieval_result, legacy_result], include_vectors)
    merged["retrieval_chunk_hits"] = len(_first_query_result_list(retrieval_result, "ids"))
    merged["legacy_vector_hits"] = len(_first_query_result_list(legacy_result, "ids"))
    merged["retrieval_chunks_enabled"] = QUERY_RETRIEVAL_CHUNKS_ENABLED
    if retrieval_error:
        merged["retrieval_chunk_query_error"] = retrieval_error
    return merged


def _query_embeddings_for_trace(
    question_vector: list[float],
    retrieval_limit: int,
    include_vectors: bool,
) -> dict:
    """trace용 vector search를 실행한다."""
    return _query_vector_results(question_vector, retrieval_limit, include_vectors)


def _trace_query_retrieval(
    question: str,
    top_k: int,
    system_prompt: str | None,
    include_vectors: bool,
    vector_preview_size: int,
) -> dict:
    """답변 생성 직전까지의 RAG 검색 파이프라인을 단계별 JSON으로 만든다."""
    trace_start = time.perf_counter()
    analysis = _analyze_query(question)

    embedding_start = time.perf_counter()
    question_vectors, embed_metadata = _embed_query(question)
    question_vector = question_vectors[0]
    embedding_elapsed = time.perf_counter() - embedding_start
    ollama_total = _seconds_from_nanos(embed_metadata.get("total_duration"))
    ollama_load = _seconds_from_nanos(embed_metadata.get("load_duration"))
    ollama_prompt_eval = _seconds_from_nanos(embed_metadata.get("prompt_eval_duration"))

    chroma_start = time.perf_counter()
    retrieval_limit = min(20, max(top_k, top_k * 3))
    metric = _collection_distance_metric()
    results = _query_embeddings_for_trace(question_vector, retrieval_limit, include_vectors)
    chroma_elapsed = time.perf_counter() - chroma_start

    vector_docs = results["documents"][0] if results.get("documents") else []
    vector_metadatas = results["metadatas"][0] if results.get("metadatas") else []
    vector_ids = results["ids"][0] if results.get("ids") else []
    vector_distances = [float(distance) for distance in results["distances"][0]] if results.get("distances") else []
    vector_embeddings = results.get("embeddings", [[]])
    vector_embeddings = vector_embeddings[0] if include_vectors and vector_embeddings else []
    retrieval_chunk_hits = int(results.get("retrieval_chunk_hits") or 0)
    legacy_vector_hits = int(results.get("legacy_vector_hits") or 0)

    trace_by_id: dict[str, dict] = {}
    vector_candidates = []
    for index, (doc, meta, chunk_id) in enumerate(zip(vector_docs, vector_metadatas, vector_ids)):
        meta = meta or {}
        distance = vector_distances[index] if index < len(vector_distances) else None
        embedding = vector_embeddings[index] if include_vectors and index < len(vector_embeddings) else None
        vector_candidates.append(
            _format_vector_candidate(
                index + 1,
                str(chunk_id),
                doc,
                meta,
                distance,
                metric,
                embedding,
                vector_preview_size,
            )
        )

    bm25_candidates = _lookup_bm25_raw_chunk_candidates(analysis, limit=top_k)
    table_fact_candidates = _lookup_lexical_table_fact_candidates(question) if TABLE_FACT_RETRIEVAL_ENABLED else []
    _record_retrieval_traces(trace_by_id, (vector_docs, vector_metadatas, vector_ids), vector_distances,
                             bm25_candidates, table_fact_candidates, metric)

    # 운영 질의와 같은 함수로 순서를 정한다. 추적 결과가 실제 답의 후보와 어긋나지 않게 한다.
    ordered = _order_retrieval_results(
        question,
        analysis,
        (vector_docs, vector_metadatas, vector_ids),
        _candidate_lists(bm25_candidates),
        _candidate_lists(table_fact_candidates),
    )
    expanded_candidates = [
        _format_trace_candidate(index + 1, doc, meta, chunk_id, trace_by_id, question, analysis, False)
        for index, (doc, meta, chunk_id) in enumerate(zip(*ordered.fused))
    ]
    docs, metadatas, ids = ordered.final
    table_block = (
        _build_table_block_prompt(system_prompt, question, _prompt_today(), docs, metadatas, ids, top_k, analysis)
        if TABLE_BLOCK_ENABLED and docs else None
    )
    used = table_block.considered if table_block else top_k
    final_docs = docs[:used]
    final_metadatas = metadatas[:used]
    final_ids = ids[:used]
    if table_block:
        context, prompt = table_block.context, table_block.prompt
    else:
        context = _build_context(final_docs, final_metadatas, final_ids, analysis) if final_docs else ""
        prompt = _build_rag_prompt(system_prompt, context, question, today=_prompt_today()) if final_docs else ""
    final_candidates = [
        _format_trace_candidate(index + 1, doc, meta, chunk_id, trace_by_id, question, analysis, index < used)
        for index, (doc, meta, chunk_id) in enumerate(zip(docs, metadatas, ids))
    ]
    for candidate in final_candidates:
        candidate["rerank_score"] = ordered.rerank["scores"].get(candidate["chunk_id"])
    table_cards = (
        _rank_table_candidates(question_vector, analysis, final_metadatas, final_ids) if TABLE_CARD_SEARCH_ENABLED else None
    )

    logger.info(
        "[rag_trace] top_k=%s retrieval_limit=%s vector=%s retrieval_chunk_vector=%s legacy_vector=%s bm25=%s table_fact=%s final=%s context_chars=%s embed=%.2fs chroma=%.2fs total=%.2fs",
        top_k,
        retrieval_limit,
        len(vector_candidates),
        retrieval_chunk_hits,
        legacy_vector_hits,
        len(bm25_candidates),
        len(table_fact_candidates),
        len(final_docs),
        len(context),
        embedding_elapsed,
        chroma_elapsed,
        time.perf_counter() - trace_start,
    )
    return {
        "question": question,
        "top_k": top_k,
        "retrieval_limit": retrieval_limit,
        "answer_generated": False,
        "distance_metric": metric,
        "distance_note": "similarity_if_cosine은 collection metric이 cosine으로 명시된 경우에만 계산한다.",
        "vector_retrieval": {
            "retrieval_chunks_enabled": bool(results.get("retrieval_chunks_enabled")),
            "retrieval_chunk_hits": retrieval_chunk_hits,
            "legacy_vector_hits": legacy_vector_hits,
            "merged_vector_hits": len(vector_docs),
            "retrieval_chunk_query_error": results.get("retrieval_chunk_query_error"),
        },
        "query_analysis": {
            "tokens": analysis.tokens,
            "intent": analysis.intent,
            "subject_terms": sorted(analysis.subject_terms),
            "primary_terms": sorted(analysis.primary_terms),
            "context_terms": sorted(analysis.context_terms),
        },
        "contract_preview": {
            "query_intent": _query_intent_contract_preview(question, analysis),
        },
        "query_vector": {
            "dimension": len(question_vector),
            "norm": _round_float(_vector_norm(question_vector)),
            "preview_size": vector_preview_size,
            "preview": _vector_preview(question_vector, vector_preview_size),
        },
        "stages": {
            "vector_candidates": vector_candidates,
            "bm25_candidates": [_format_bm25_candidate(candidate) for candidate in bm25_candidates],
            "table_fact_candidates": [_format_table_fact_candidate(candidate) for candidate in table_fact_candidates],
            "expanded_candidates": expanded_candidates,
            "final_candidates": final_candidates,
            **({"table_cards": table_cards} if table_cards else {}),
        },
        "rerank": {key: value for key, value in ordered.rerank.items() if key != "scores"},
        **({"edition_dedup": ordered.edition} if ordered.edition is not None else {}),
        "final_context": context,
        "final_prompt_preview": _preview_text(prompt, 3000),
        **({"table_block": table_block.info} if table_block else {}),
        "timing": {
            "embedding_elapsed": _round_float(embedding_elapsed, 4),
            "chroma_elapsed": _round_float(chroma_elapsed, 4),
            "total_elapsed": _round_float(time.perf_counter() - trace_start, 4),
            "ollama_total": _round_float(ollama_total, 4),
            "ollama_load": _round_float(ollama_load, 4),
            "ollama_prompt_eval": _round_float(ollama_prompt_eval, 4),
        },
    }


RRF_K = 60  # Cormack 외(2009) 순위 융합 상수


def _fuse_reciprocal_rank(
    result_lists: list[tuple[list[str], list[dict], list[str]]],
    k: int = RRF_K,
) -> tuple[list[str], list[dict], list[str]]:
    """여러 검색 결과를 순위 융합(Reciprocal Rank Fusion)으로 한 줄로 세운다. 같은 청크 id는 점수를 더한다.

    점수 = Σ 1 / (k + 순위). 점수가 같으면 먼저 넣은 결과 목록·순위가 앞선다.
    """
    scores: dict[str, float] = {}
    first_seen: dict[str, tuple[int, str, dict]] = {}
    for docs, metadatas, ids in result_lists:
        seen_in_list: set[str] = set()
        for rank, (doc, meta, chunk_id) in enumerate(zip(docs, metadatas, ids)):
            key = str(chunk_id)
            if key in seen_in_list:
                continue
            seen_in_list.add(key)
            scores[key] = scores.get(key, 0.0) + 1.0 / (k + rank + 1)
            if key not in first_seen:
                first_seen[key] = (len(first_seen), doc, meta)
    order = sorted(scores, key=lambda key: (-scores[key], first_seen[key][0]))
    return (
        [first_seen[key][1] for key in order],
        [first_seen[key][2] for key in order],
        order,
    )


@dataclass
class OrderedCandidates:
    """검색 순서 함수의 결과. fused는 순위 융합·펼친 뒤, final은 재순위 뒤 순서다(재순위가 꺼졌거나 실패하면 fused와 같다)."""

    fused: tuple[list[str], list[dict], list[str]]
    final: tuple[list[str], list[dict], list[str]]
    rerank: dict
    # 여러 해 판 줄이기(#339) 기록. 설정이 꺼져 있으면 None
    edition: dict | None = None


def _order_retrieval_results(
    question: str,
    analysis: QueryAnalysis,
    vector: tuple[list[str], list[dict], list[str]],
    bm25: tuple[list[str], list[dict], list[str]],
    table_fact: tuple[list[str], list[dict], list[str]],
) -> OrderedCandidates:
    """검색기 셋의 결과를 프롬프트 후보 순서로 세운다(ADR-0032). 운영 질의(_prepare_query)와 /debug/rag-trace가 함께 쓴다.

    표 사실 → BM25 → 벡터 순으로 넣어 순위 융합하고(점수가 같으면 앞 목록이 앞선다), 표 사실을 부모 청크로 펼친 뒤
    질문에 맞는 표 사실을 메타데이터에 붙인다. 재순위가 켜져 있으면 앞 후보를 다시 매긴다. 호출자가 상위 top_k를 자른다.
    """
    if not TABLE_FACT_RETRIEVAL_ENABLED:
        # 표 사실 청크 검색을 끄면 어휘 표 사실 후보와 벡터 검색의 표 사실 결과를 모두 뺀다(#274, 단계 B 견줌용)
        table_fact = ([], [], [])
        vector = tuple(map(list, zip(*[
            item for item in zip(*vector) if (item[1] or {}).get("chunk_role") != "table_fact"
        ]))) or ([], [], [])
    docs, metadatas, ids = _fuse_reciprocal_rank([table_fact, bm25, vector])
    docs, metadatas, ids = _expand_table_fact_results(docs, metadatas, ids)
    metadatas = _attach_runtime_table_facts(question, docs, metadatas, analysis)
    edition = None
    if EDITION_DEDUP_ENABLED:
        docs, metadatas, ids, edition = _dedup_editions(question, docs, metadatas, ids)
    final, rerank = _rerank_candidates(question, docs, metadatas, ids)
    return OrderedCandidates(fused=(docs, metadatas, ids), final=final, rerank=rerank, edition=edition)


_QUESTION_YEAR = re.compile(r"(20\d{2})\s*(?:학년도|년)")
# 두 자리 학년도(「22학년도」, 「22년도」 → 2022, #341). 앞이 숫자면 네 자리의 끝이라 읽지 않는다. 「22학번」(입학 연도)과
# 「22년」만 있는 것은 읽지 않는다
_QUESTION_SHORT_YEAR = re.compile(r"(?<!\d)(\d{2})\s*(?:학년도|년도)")


def _question_years(question: str) -> set[int]:
    """질문에 글자로 적힌 해. 네 자리 해가 있으면 그것만, 없을 때만 두 자리 학년도를 20NN으로 읽는다."""
    years = {int(year) for year in _QUESTION_YEAR.findall(question or "")}
    if years:
        return years
    return {2000 + int(year) for year in _QUESTION_SHORT_YEAR.findall(question or "")}


def _edition_of(meta: dict | None) -> tuple[str, int] | None:
    """청크 메타데이터의 (묶음 값, 학년도). 둘 중 하나라도 없거나 학년도가 정수가 아니면 None(줄이기 대상이 아니다)."""
    meta = meta or {}
    group = str(meta.get(GROUP_KEY_METADATA_KEY) or "").strip()
    try:
        year = int(str(meta.get("academic_year") or "").strip())
    except ValueError:
        return None
    return (group, year) if group else None


def _dedup_editions(
    question: str,
    docs: list[str],
    metadatas: list[dict],
    ids: list[str],
) -> tuple[list[str], list[dict], list[str], dict]:
    """같은 묶음(group_key)의 여러 학년도 판이 후보에 둘 이상이면 한 판의 청크만 남긴다(#339).

    남길 판: 질문에 「20NN학년도」나 「20NN년」(없으면 「NN학년도」나 「NN년도」)이 있고 그 해의 판이 후보에 있으면 그 해(여럿이면 가장 큰 해), 없으면 후보 안
    가장 큰 학년도. 묶음 값이나 학년도가 없는 청크, 후보 안 학년도가 하나뿐인 묶음은 그대로 둔다. 남은 후보의 순서는 바꾸지
    않으므로 뺀 자리는 뒤 순위 후보가 채운다. 넷째 값은 기록용이다: 뺀 청크 수와 묶음마다 후보 학년도, 남긴 학년도.
    """
    years_by_group: dict[str, set[int]] = {}
    for meta in metadatas:
        edition = _edition_of(meta)
        if edition:
            years_by_group.setdefault(edition[0], set()).add(edition[1])
    asked = _question_years(question)
    kept: dict[str, int] = {}
    for group, years in years_by_group.items():
        if len(years) < 2:
            continue
        hit = asked & years
        kept[group] = max(hit) if hit else max(years)
    keep = [
        index for index, meta in enumerate(metadatas)
        if not ((edition := _edition_of(meta)) and edition[0] in kept and edition[1] != kept[edition[0]])
    ]
    info = {
        "removed": len(ids) - len(keep),
        "groups": [
            {"group_key": group, "years": sorted(years_by_group[group]), "kept_year": year}
            for group, year in sorted(kept.items())
        ],
    }
    if len(keep) == len(ids):
        return docs, metadatas, ids, info
    return [docs[i] for i in keep], [metadatas[i] for i in keep], [ids[i] for i in keep], info


def _invalidate_rerank_card_cache() -> None:
    """문서가 바뀌면 재순위용 소개 글을 다음 질의에서 다시 만들게 한다."""
    global _rerank_card_cache
    with _rerank_card_cache_lock:
        _rerank_card_cache = {}


def _build_rerank_cards(document_id: str, numbers: set[int]) -> dict[int, str] | None:
    """문서 하나에서 표 번호별 재순위용 소개 글(행 이름 포함, 학년도 줄 없음). 표를 만들 수 없으면 빈 글, 읽지 못하면 None.

    후보에 든 표만 만든다. 표 조회와 같은 조각을 써서, 소개 글 색인이 없거나 다른 설정으로 만들어졌어도 글이 같다.
    학년도 줄을 빼는 것은 어느 해 판인지로 순위를 올리지 않기 위해서다(해는 화면에서 고른다).
    """
    loaded = _load_tables_with_neighbors(document_id, numbers)
    if loaded is None:
        return None
    sources, known_keys = loaded
    cards: dict[int, str] = {}
    for number in numbers:
        table = assemble_table(sources[number], known_keys)
        if table is None:
            cards[number] = ""
            continue
        start_meta = _table_start_meta(table, raw_pieces_with_table(sources[number], known_keys))
        cards[number] = card_text(
            table,
            document_title=start_meta.get("source"),
            academic_year=None,
            table_title=_table_title(start_meta),
            include_row_names=True,
        )
    return cards


def _rerank_table_cards(metadatas: list[dict]) -> dict[tuple[str, int], str]:
    """후보에 든 표의 재순위용 소개 글. 한 번 만든 글은 문서가 바뀔 때까지 기억한다. 없거나 읽지 못한 표는 넣지 않는다."""
    wanted: dict[str, set[int]] = {}
    for meta in metadatas:
        document_id = str((meta or {}).get("document_id") or "").strip()
        numbers = _table_numbers_from_metadata(meta or {})
        if document_id and numbers:
            wanted.setdefault(document_id, set()).update(numbers)
    cache = _rerank_card_cache  # 만드는 동안 무효화되면 버려진 dict에 쓰게 해, 옛 글이 새 캐시에 남지 않게 한다
    cards: dict[tuple[str, int], str] = {}
    for document_id, numbers in wanted.items():
        missing = {number for number in numbers if (document_id, number) not in cache}
        built = _build_rerank_cards(document_id, missing) if missing else {}
        for number, text in (built or {}).items():
            cache[(document_id, number)] = text
        for number in numbers:
            text = cache.get((document_id, number), "")
            if text:
                cards[(document_id, number)] = text
    return cards


def _rerank_text(text: object) -> str:
    return str(text or "").replace("\x00", "")[:RERANK_DOC_CHARS]


def _rerank_inputs(docs: list[str], metadatas: list[dict]) -> list[list[tuple[int | None, str]]]:
    """후보마다 재순위에 넣을 글들: (None, 문서 제목 한 줄 + 청크 글), 그리고 청크에 든 표마다 (표 번호, 소개 글)."""
    cards = _rerank_table_cards(metadatas)
    inputs = []
    for doc, meta in zip(docs, metadatas):
        meta = meta or {}
        title = str(meta.get("source") or "")
        texts: list[tuple[int | None, str]] = [(None, _rerank_text(f"문서: {title}\n{doc or ''}" if title else doc))]
        document_id = str(meta.get("document_id") or "").strip()
        for number in _table_numbers_from_metadata(meta):
            if (document_id, number) in cards:
                texts.append((number, _rerank_text(cards[(document_id, number)])))
        inputs.append(texts)
    return inputs


def _request_rerank_scores(question: str, texts: list[str]) -> list[float]:
    """재순위 서버가 글마다 매긴 점수(글 순서). 응답이 글 수와 맞지 않으면 예외를 낸다."""
    response = httpx.post(
        f"{RERANKER_URL}/rerank",
        json={"query": question, "texts": texts, "truncate": True},
        timeout=RERANK_TIMEOUT_SECONDS,
    )
    response.raise_for_status()
    scores = {int(item["index"]): float(item["score"]) for item in response.json()}
    if sorted(scores) != list(range(len(texts))):
        raise ValueError(f"재순위 응답의 index가 후보 {len(texts)}개와 맞지 않음")
    return [scores[index] for index in range(len(texts))]


def _score_rerank_inputs(
    question: str,
    inputs: list[list[tuple[int | None, str]]],
) -> list[tuple[float, int | None, list[tuple[int | None, float]]]]:
    """후보마다 (가장 높은 점수, 그 글의 표 번호(제목과 글이면 None), 글별 점수). 같은 글은 한 번만 매긴다."""
    unique = list(dict.fromkeys(text for texts in inputs for _, text in texts))
    score_of: dict[str, float] = {}
    for start in range(0, len(unique), RERANK_BATCH_SIZE):
        batch = unique[start:start + RERANK_BATCH_SIZE]
        score_of.update(zip(batch, _request_rerank_scores(question, batch)))
    results = []
    for texts in inputs:
        scored = [(number, score_of[text]) for number, text in texts]
        # 점수가 같으면 앞의 글(제목과 글)로 매긴 것으로 적는다
        number, best = max(scored, key=lambda item: item[1])
        results.append((best, number, scored))
    return results


def _rerank_candidates(
    question: str,
    docs: list[str],
    metadatas: list[dict],
    ids: list[str],
) -> tuple[tuple[list[str], list[dict], list[str]], dict]:
    """순위 융합 후보 앞 RERANK_CANDIDATES개를 재순위 서버 점수가 높은 순으로 다시 세운다(M2 3단계, #174).

    재순위 서버는 Hugging Face TEI의 POST /rerank다(질문 하나와 글 목록 → 글마다 점수). 나머지 후보는 순위 융합 순서
    그대로 뒤에 둔다. 꺼져 있거나(AI_RERANKER_URL 비어 있음) 서버가 실패하면 받은 순서를 그대로 돌려준다.
    RERANK_TITLE_CARD_INPUT_ENABLED가 켜져 있으면 청크 글 대신 _rerank_inputs의 글들로 매기고 후보마다 가장 높은 점수를 쓴다.
    두 번째 값은 기록용 요약이다: 켜짐·사용 여부, 다시 매긴 후보 수, 걸린 초, 실패 이유, 청크 id별 점수. 글 모양이 켜졌으면
    어느 모양으로 매겼는지(input)와 후보마다 글별 점수와 쓰인 글(inputs)도 담는다.
    """
    info = {"enabled": bool(RERANKER_URL), "used": False, "candidates": 0, "elapsed": 0.0, "error": None, "scores": {}}
    head = min(RERANK_CANDIDATES, len(docs))
    if not RERANKER_URL or head < 2:
        return (docs, metadatas, ids), info
    started = time.perf_counter()
    try:
        if RERANK_TITLE_CARD_INPUT_ENABLED:
            info["input"] = "title_card"
            scored = _score_rerank_inputs(question, _rerank_inputs(docs[:head], metadatas[:head]))
            scores = [best for best, _, _ in scored]
            info["inputs"] = [
                {
                    "chunk_id": str(ids[index]),
                    "used": "title_text" if number is None else "table_card",
                    "table_number": number,
                    "title_text_score": texts[0][1],
                    "table_card_scores": [{"table_number": card, "score": score} for card, score in texts[1:]],
                }
                for index, (_, number, texts) in enumerate(scored)
            ]
        else:
            scores = _request_rerank_scores(question, [_rerank_text(doc) for doc in docs[:head]])
    except Exception as exc:  # 재순위는 순서를 다듬는 단계라, 실패해도 순위 융합 순서로 답한다
        info.update(elapsed=time.perf_counter() - started, error=f"{type(exc).__name__}: {exc}")
        logger.warning("[rerank] failed, keep fused order: %s", info["error"])
        return (docs, metadatas, ids), info
    order = sorted(range(head), key=lambda index: (-scores[index], index)) + list(range(head, len(docs)))
    info.update(used=True, candidates=head, elapsed=time.perf_counter() - started,
                scores={str(ids[index]): scores[index] for index in range(head)})
    logger.info("[rerank] candidates=%s elapsed=%.3fs", head, info["elapsed"])
    return ([docs[i] for i in order], [metadatas[i] for i in order], [ids[i] for i in order]), info


def _record_eval_stage(
    stages: dict | None,
    name: str,
    docs: list,
    metadatas: list,
    ids: list,
    scores: dict[str, list] | None = None,
) -> None:
    """평가용 기록: 한 단계의 후보를 글 전체와 함께 남긴다. stages가 None(운영 경로)이면 아무것도 하지 않는다.

    scores는 후보와 같은 순서의 검색기 점수 목록이다(예: {"distance": [...]}). 표 사실은 부모 청크 id를,
    벡터 후보는 출처 컬렉션을 함께 남긴다. 점수 결합·재순위를 같은 후보로 오프라인 비교하려고 남긴다(M2 3단계).
    """
    if stages is None:
        return
    entries = []
    for index, (doc, meta, chunk_id) in enumerate(zip(docs, metadatas, ids)):
        meta = meta or {}
        entry = {
            "chunk_id": str(chunk_id),
            "document_id": str(meta.get("document_id", "")),
            "ledger_id": meta.get("ledger_id"),
            "chunk_index": meta.get("chunk_index"),
            "chunk_role": meta.get("chunk_role", "raw"),
            "text": doc,
        }
        if entry["chunk_role"] == "table_fact":
            entry["parent_chunk_id"] = str(meta.get("parent_chunk_id", "")).strip() or None
        if meta.get("vector_source_collection"):
            entry["vector_source_collection"] = meta["vector_source_collection"]
        for key, values in (scores or {}).items():
            if index < len(values):
                entry[key] = values[index]
        entries.append(entry)
    stages[name] = entries


def _answer_candidates(
    metadatas: list[dict],
    ids: list[str],
    fused_ids: list[str],
    retrieval_by_id: dict[str, dict],
    rerank_scores: dict[str, float],
) -> list[dict]:
    """처리 기록(ADR-0052)의 근거 후보: N번째가 프롬프트의 [출처 N]이다.

    후보마다 어느 검색기가 몇 위·몇 점으로 찾았는지, 순위 융합 순위, 재순위 점수를 남긴다. 글은 프롬프트에 있어 다시 담지 않는다.
    """
    fused_rank = {str(chunk_id): rank for rank, chunk_id in enumerate(fused_ids, start=1)}
    candidates = []
    for rank, (meta, chunk_id) in enumerate(zip(metadatas, ids), start=1):
        meta = meta or {}
        candidates.append({
            "rank": rank,
            "chunk_id": str(chunk_id),
            "document_id": str(meta.get("document_id", "")),
            "ledger_id": meta.get("ledger_id"),
            "chunk_index": meta.get("chunk_index"),
            "retrieval": _candidate_retrieval(retrieval_by_id, chunk_id, meta),
            "fused_rank": fused_rank.get(str(chunk_id)),
            "rerank_score": rerank_scores.get(str(chunk_id)),
        })
    return candidates


# 평가용 후보 기록(#275)에 남기는 검색기 칸: 순위와 점수만(미리보기 글은 남기지 않는다)
RETRIEVAL_RANK_KEYS = (
    "retrieval_methods", "vector_rank", "vector_distance", "vector_hit_chunk_id", "bm25_rank", "bm25_score",
    "table_fact_rank", "table_fact_score", "table_fact_hit_chunk_id",
)


def _place_pinned_chunks(
    question: str,
    analysis: QueryAnalysis,
    ranked: tuple[list[str], list[dict], list[str]],
    pins: list[PinnedChunk],
    exclusion: CandidateExclusion | None = None,
) -> tuple[tuple[list[str], list[dict], list[str]], list[dict]]:
    """지정한 원문 청크를 검색 순서의 정한 자리에 넣는다(평가·학습 데이터 전용, #275).

    검색 후보에 있던 청크는 그 자리에서 꺼내 옮기고, 없던 청크는 색인에서 꺼내 검색된 청크와 같은 런타임 처리(질문에 맞는
    표 사실 붙이기)를 거친다. 나머지 후보는 검색 순서 그대로 밀린다. 자리가 낮은 것부터 넣어 각 청크가 정한 자리에 선다.
    두 번째 값은 기록용: 청크마다 정한 자리, 검색 후보였을 때의 순위(아니면 None), 어디서 가져왔는지.
    """
    docs, metadatas, ids = (list(values) for values in ranked)
    placed = []
    for pin in sorted(pins, key=lambda pin: pin.rank):
        chunk_id = pin.chunk_id.strip()
        position = next((index for index, candidate in enumerate(ids) if str(candidate) == chunk_id), None)
        if position is not None:
            doc, meta = docs.pop(position), metadatas.pop(position)
            ids.pop(position)
            origin = "candidates"
        else:
            doc, meta = _load_parent_chunk(chunk_id)
            if not doc:
                raise HTTPException(status_code=400, detail=f"지정한 청크가 색인에 없다: {chunk_id}")
            meta = _attach_runtime_table_facts(question, [doc], [dict(meta or {})], analysis)[0]
            origin = "index"
        if exclusion and exclusion.excludes(meta, chunk_id):
            raise HTTPException(status_code=400, detail=f"지정한 청크가 제외 목록에 걸린다: {chunk_id}")
        index = min(pin.rank, len(ids) + 1) - 1
        docs.insert(index, doc)
        metadatas.insert(index, meta)
        ids.insert(index, chunk_id)
        placed.append({"chunk_id": chunk_id, "rank": pin.rank,
                       "candidate_rank": position + 1 if position is not None else None, "from": origin})
    return (docs, metadatas, ids), placed


def _retrieval_ranks(
    retrieval_by_id: dict[str, dict],
    fused_ids: list[str],
    reranked_ids: list[str] | None,
    final_ids: list[str],
    block_of: dict[str, int | None],
) -> list[dict]:
    """평가용 후보 기록(#275): 검색기 셋이 찾았거나 근거 순서에 든 청크마다 단계별 순위.

    검색기별 순위와 점수(_record_retrieval_traces), 순위 융합 뒤 순위, 재순위 뒤 순위(재순위를 쓰지 않았으면 None),
    지정 청크를 넣은 뒤의 순위, 프롬프트의 몇 번째 근거 블록이 됐는지(안 들었으면 None). 정답 청크가 근거에 못 든
    예시가 어느 단계에서 밀렸는지 세는 데 쓴다. 청크 id는 원문 청크 id다(표 사실과 검색용 청크는 부모 청크로 모인다).
    """
    fused_rank = {str(chunk_id): rank for rank, chunk_id in enumerate(fused_ids, start=1)}
    reranked_rank = ({str(chunk_id): rank for rank, chunk_id in enumerate(reranked_ids, start=1)}
                     if reranked_ids is not None else {})
    final_rank = {str(chunk_id): rank for rank, chunk_id in enumerate(final_ids, start=1)}
    keys = list(dict.fromkeys([str(chunk_id) for chunk_id in fused_ids] + list(retrieval_by_id)
                              + [str(chunk_id) for chunk_id in final_ids]))
    records = []
    for key in keys:
        retrieval = retrieval_by_id.get(key) or {"retrieval_methods": []}
        records.append({
            "chunk_id": key,
            **{name: retrieval.get(name) for name in RETRIEVAL_RANK_KEYS},
            "fused_rank": fused_rank.get(key),
            "rerank_rank": reranked_rank.get(key),
            "final_rank": final_rank.get(key),
            "block": block_of.get(key),
        })
    return records


def _prepare_query(
    question: str,
    top_k: int,
    system_prompt: str | None = None,
    eval_stages: dict | None = None,
    exclusion: CandidateExclusion | None = None,
    as_of: date | None = None,
    pins: list[PinnedChunk] | None = None,
) -> tuple[str | None, list, dict]:
    """
    질문 임베딩 → ChromaDB 검색 → 순위 융합 → 프롬프트 + 출처 조합.
    문서가 없으면 prompt를 None으로 반환한다. 호출자가 빈 응답 처리를 담당한다.
    eval_stages(평가용 dict)를 주면 단계별 후보·문맥·프롬프트를 그 안에 기록한다. 검색·답은 주지 않을 때와 같다.
    검색 순서는 _order_retrieval_results(순위 융합, ADR-0032) 하나로 정한다. /debug/rag-trace도 같은 함수를 쓴다.
    exclusion·as_of는 평가·학습 데이터 전용이다(ADR-0047·0048). 운영 경로는 주지 않으며, 주지 않으면 검색기 호출이 그대로다.
    pins(지정 청크, #275)도 평가·학습 데이터 전용이다: 재순위까지 마친 순서에 지정한 청크를 정한 자리로 넣고 조립한다.
    """
    # 제외 목록이 없으면 검색기를 운영과 똑같이 부른다(인자도 더하지 않음)
    exclude_kwargs = {"exclusion": exclusion} if exclusion else {}
    prepare_start = time.perf_counter()
    analysis = _analyze_query(question)
    embedding_start = time.perf_counter()
    question_vectors, embed_metadata = _embed_query(question)
    question_vector = question_vectors[0]
    embedding_elapsed = time.perf_counter() - embedding_start
    ollama_total = _seconds_from_nanos(embed_metadata.get("total_duration"))
    ollama_load = _seconds_from_nanos(embed_metadata.get("load_duration"))
    ollama_prompt_eval = _seconds_from_nanos(embed_metadata.get("prompt_eval_duration"))

    chroma_start = time.perf_counter()
    retrieval_limit = min(20, max(top_k, top_k * 3))
    results = _query_vector_results(question_vector, retrieval_limit, include_vectors=False, **exclude_kwargs)
    chroma_elapsed = time.perf_counter() - chroma_start

    docs = results["documents"][0] if results["documents"] else []
    metadatas = results["metadatas"][0] if results["metadatas"] else []
    ids = results["ids"][0] if results["ids"] else []
    distance_values = [float(distance) for distance in results["distances"][0]] if results.get("distances") else []
    raw_result_count = len(docs)
    retrieval_chunk_hits = int(results.get("retrieval_chunk_hits") or 0)
    legacy_vector_hits = int(results.get("legacy_vector_hits") or 0)
    lexical_start = time.perf_counter()
    bm25_candidates = _lookup_bm25_raw_chunk_candidates(analysis, limit=top_k, **exclude_kwargs)
    table_fact_candidates = (
        _lookup_lexical_table_fact_candidates(question, **exclude_kwargs) if TABLE_FACT_RETRIEVAL_ENABLED else []
    )
    lexical_elapsed = time.perf_counter() - lexical_start
    # 처리 기록(ADR-0052): 후보마다 어느 검색기가 몇 위·몇 점으로 찾았는지. /debug/rag-trace와 같은 기록 함수를 쓴다
    retrieval_by_id: dict[str, dict] = {}
    _record_retrieval_traces(retrieval_by_id, (docs, metadatas, ids), distance_values, bm25_candidates,
                             table_fact_candidates, _collection_distance_metric())
    bm25_docs, bm25_metadatas, bm25_ids = _candidate_lists(bm25_candidates)
    lexical_docs, lexical_metadatas, lexical_ids = _candidate_lists(table_fact_candidates)
    # 벡터는 거리(작을수록 가까움), BM25·표 사실은 각자의 점수(클수록 가까움). 순위 융합은 점수를 쓰지 않는다.
    _record_eval_stage(eval_stages, "vector", docs, metadatas, ids, {"distance": distance_values})
    _record_eval_stage(eval_stages, "bm25", bm25_docs, bm25_metadatas, bm25_ids,
                       {"bm25_score": [candidate["bm25_score"] for candidate in bm25_candidates]})
    _record_eval_stage(eval_stages, "table_fact", lexical_docs, lexical_metadatas, lexical_ids,
                       {"table_fact_score": [candidate["table_fact_score"] for candidate in table_fact_candidates]})
    ordered = _order_retrieval_results(
        question,
        analysis,
        (docs, metadatas, ids),
        (bm25_docs, bm25_metadatas, bm25_ids),
        (lexical_docs, lexical_metadatas, lexical_ids),
    )
    _record_eval_stage(eval_stages, "expanded", *ordered.fused)
    docs, metadatas, ids = ordered.final
    rerank_info = ordered.rerank
    if rerank_info["used"]:
        _record_eval_stage(eval_stages, "reranked", docs, metadatas, ids,
                           {"rerank_score": [rerank_info["scores"].get(str(chunk_id)) for chunk_id in ids]})
    if eval_stages is not None:
        eval_stages["rerank"] = {key: value for key, value in rerank_info.items() if key != "scores"}
        if ordered.edition is not None:
            eval_stages["edition_dedup"] = ordered.edition
    pinned: list[dict] = []
    if pins:
        (docs, metadatas, ids), pinned = _place_pinned_chunks(question, analysis, (docs, metadatas, ids), pins, exclusion)
    # 표 블록(#274): 같은 표의 뒤 순위 블록이 빠지고 빈자리 채움이 켜져 있으면 top_k보다 많은 후보를 쓴다.
    # final 단계와 근거 후보 기록은 블록 조립에 넣은 후보 전부이고, 후보마다 몇 번째 블록이 됐는지(빠졌으면 None)를 함께 남긴다
    table_block = (
        _build_table_block_prompt(system_prompt, question, _prompt_today(as_of), docs, metadatas, ids, top_k, analysis)
        if TABLE_BLOCK_ENABLED and docs else None
    )
    used = table_block.considered if table_block else top_k
    if eval_stages is not None:
        # 후보별 단계 순위(#275). 표 블록이 아니면 근거 블록 번호는 상위 top_k개의 순위와 같다
        block_of = table_block.block_of if table_block else {str(chunk_id): rank
                                                             for rank, chunk_id in enumerate(ids[:used], start=1)}
        eval_stages["retrieval"] = _retrieval_ranks(retrieval_by_id, ordered.fused[2],
                                                    ordered.final[2] if rerank_info["used"] else None, ids, block_of)
        if pinned:
            eval_stages["pinned"] = [{**entry, "block": block_of.get(entry["chunk_id"])} for entry in pinned]
    docs = docs[:used]
    metadatas = metadatas[:used]
    ids = ids[:used]
    _record_eval_stage(eval_stages, "final", docs, metadatas, ids)
    # 처리 기록(ADR-0052)에 담는 값: 근거 후보별 점수, 재순위 사용 여부. 로그용 metrics와 함께 돌려준다
    trace_values = {
        "candidates": _answer_candidates(metadatas, ids, ordered.fused[2], retrieval_by_id, rerank_info["scores"]),
        "rerank": {key: value for key, value in rerank_info.items() if key not in ("scores", "elapsed")},
        **({"edition_dedup": ordered.edition} if ordered.edition is not None else {}),
        "lexical_elapsed": lexical_elapsed,
        "rerank_elapsed": rerank_info["elapsed"],
    }
    if table_block:
        for candidate in trace_values["candidates"]:
            candidate["block"] = table_block.block_of.get(candidate["chunk_id"])
        trace_values["prompt_tokens"] = table_block.info["prompt_tokens"]
    if TABLE_CARD_SEARCH_ENABLED:
        # 표 후보 순위: 기록과 응답에만 쓴다. 근거와 프롬프트는 위에서 이미 정해졌다
        table_cards = _rank_table_candidates(question_vector, analysis, metadatas, ids, exclusion)
        if eval_stages is not None:
            eval_stages["table_cards"] = table_cards
        trace_values["table_candidates"] = _table_candidate_response(table_cards)
        trace_values["table_card_elapsed"] = table_cards["elapsed"]

    if not docs:
        prepare_elapsed = time.perf_counter() - prepare_start
        metrics = {
            **trace_values,
            "prepare_elapsed": prepare_elapsed,
            "embedding_elapsed": embedding_elapsed,
            "chroma_elapsed": chroma_elapsed,
            "context_build_elapsed": 0.0,
            "context_chars": 0,
            "prompt_chars": 0,
            "source_chars": [],
            "distances": distance_values,
            "bm25_raw_chunks": len(bm25_docs),
            "lexical_table_facts": len(lexical_docs),
            "retrieval_chunk_vector_hits": retrieval_chunk_hits,
            "legacy_vector_hits": legacy_vector_hits,
            "retrieval_chunks_enabled": bool(results.get("retrieval_chunks_enabled")),
            "retrieval_chunk_query_error": results.get("retrieval_chunk_query_error"),
            "query_intent": analysis.intent,
            "query_subject_terms": sorted(analysis.subject_terms),
        }
        logger.info(
            "[query_prepare] top_k=%s retrieval_limit=%s docs=0 retrieval_chunk_vector=%s legacy_vector=%s embed=%.2fs ollama_total=%s ollama_load=%s prompt_eval=%s chroma=%.2fs context_build=%.2fs total=%.2fs",
            top_k,
            retrieval_limit,
            retrieval_chunk_hits,
            legacy_vector_hits,
            embedding_elapsed,
            _format_seconds(ollama_total),
            _format_seconds(ollama_load),
            _format_seconds(ollama_prompt_eval),
            chroma_elapsed,
            metrics["context_build_elapsed"],
            prepare_elapsed
        )
        return None, [], metrics

    context_build_start = time.perf_counter()
    if table_block:
        # 표 블록 프롬프트는 NFC로 정규화한 글이고, 토큰을 센 그 글을 그대로 생성 모델에 보낸다
        context, prompt = table_block.context, table_block.prompt
    else:
        context = _build_context(docs, metadatas, ids, analysis)
        # 프롬프트 조합: 관리자 설정을 반영하되 문서 외 내용 답변 방지 제약은 서버에서 항상 덧붙인다.
        prompt = _build_rag_prompt(system_prompt, context, question, today=_prompt_today(as_of))
    if eval_stages is not None:
        eval_stages["context"] = context
        eval_stages["prompt"] = prompt
        if table_block:
            eval_stages["table_block"] = table_block.info
        if exclusion or as_of:
            eval_stages["exclusion"] = {"ledger_ids": len(exclusion.ledger_ids) if exclusion else 0,
                                        "chunk_ids": len(exclusion.chunk_ids) if exclusion else 0,
                                        "as_of": as_of.isoformat() if as_of else None}

    # 출처 목록 구성: document_id, source(파일명), 페이지, 청크 미리보기, 사용자 표시용 헤더 포함
    sources = []
    source_chars = [len(doc) for doc in docs]
    source_lookup_ids = [
        str((meta or {}).get("source_lookup_id") or "").strip()
        for meta in metadatas
    ]
    source_block_cache = _load_source_block_texts(source_lookup_ids)
    source_items = zip(docs, metadatas, ids)
    if table_block:
        # 표 블록(#274): 출처는 프롬프트의 근거 블록과 1:1, 같은 순서다. N번째 출처가 [출처 N] 블록을 만든 청크(그 블록의 가장
        # 높은 순위 청크)이고, 같은 표로 합쳐져 빠진 청크는 넣지 않는다. 백엔드는 답의 [출처 N]을 N번째 출처로 찾는다(ADR-0050)
        source_items = [item for item in source_items if table_block.block_of.get(str(item[2])) is not None]
    for doc, meta, chunk_id in source_items:
        meta = meta or {}
        source: dict = {
            "document_id": meta.get("document_id", ""),
            "source": meta.get("source", ""),
            "page": meta.get("page"),
            "page_start": meta.get("page_start"),
            "page_end": meta.get("page_end"),
            "chunk_index": meta.get("chunk_index", _parse_chunk_index(chunk_id)),
            # 청크 전체를 반환하면 응답이 너무 커지므로 200자 미리보기만 포함
            "content": _source_preview_content(doc, meta, source_block_cache=source_block_cache, analysis=analysis),
            # 이 근거가 담은 표의 문서 안 번호(#292). 표 블록이 켜지면 그 블록에 실제로 넣은 표, 꺼지면 청크에 든 표
            "table_numbers": (
                table_block.table_numbers[table_block.block_of[str(chunk_id)]] if table_block
                else list(_table_numbers_from_metadata(meta))
            ),
        }
        source.update(_source_response_header_metadata(meta))
        sources.append(source)

    context_build_elapsed = time.perf_counter() - context_build_start
    prepare_elapsed = time.perf_counter() - prepare_start
    distance_min = min(distance_values) if distance_values else None
    distance_max = max(distance_values) if distance_values else None
    distance_avg = sum(distance_values) / len(distance_values) if distance_values else None
    metrics = {
        **trace_values,
        "prepare_elapsed": prepare_elapsed,
        "embedding_elapsed": embedding_elapsed,
        "chroma_elapsed": chroma_elapsed,
        "context_build_elapsed": context_build_elapsed,
        "context_chars": len(context),
        "prompt_chars": len(prompt),
        "source_chars": source_chars,
        "distances": distance_values,
        "distance_min": distance_min,
        "distance_max": distance_max,
        "distance_avg": distance_avg,
        "bm25_raw_chunks": len(bm25_docs),
        "lexical_table_facts": len(lexical_docs),
        "retrieval_chunk_vector_hits": retrieval_chunk_hits,
        "legacy_vector_hits": legacy_vector_hits,
        "retrieval_chunks_enabled": bool(results.get("retrieval_chunks_enabled")),
        "retrieval_chunk_query_error": results.get("retrieval_chunk_query_error"),
        "query_intent": analysis.intent,
        "query_subject_terms": sorted(analysis.subject_terms),
        "rerank_used": rerank_info["used"],
        "rerank_error": rerank_info["error"],
    }
    logger.info(
        "[query_context] top_k=%s retrieval_limit=%s raw_docs=%s retrieval_chunk_vector=%s legacy_vector=%s bm25_raw_chunks=%s lexical_table_facts=%s docs=%s intent=%s subject_terms=%s context_chars=%s source_chars=%s distances=%s distance_min=%s distance_max=%s distance_avg=%s",
        top_k,
        retrieval_limit,
        raw_result_count,
        retrieval_chunk_hits,
        legacy_vector_hits,
        len(bm25_docs),
        len(lexical_docs),
        len(docs),
        analysis.intent or "none",
        ",".join(sorted(analysis.subject_terms)) or "none",
        metrics["context_chars"],
        _format_int_list(source_chars),
        _format_distance_list(distance_values),
        _format_decimal(distance_min),
        _format_decimal(distance_max),
        _format_decimal(distance_avg),
    )
    logger.info(
        "[query_prepare] top_k=%s retrieval_limit=%s raw_docs=%s retrieval_chunk_vector=%s legacy_vector=%s bm25_raw_chunks=%s lexical_table_facts=%s docs=%s intent=%s subject_terms=%s context_chars=%s prompt_chars=%s embed=%.2fs ollama_total=%s ollama_load=%s prompt_eval=%s chroma=%.2fs context_build=%.2fs total=%.2fs",
        top_k,
        retrieval_limit,
        raw_result_count,
        retrieval_chunk_hits,
        legacy_vector_hits,
        len(bm25_docs),
        len(lexical_docs),
        len(docs),
        analysis.intent or "none",
        ",".join(sorted(analysis.subject_terms)) or "none",
        metrics["context_chars"],
        metrics["prompt_chars"],
        embedding_elapsed,
        _format_seconds(ollama_total),
        _format_seconds(ollama_load),
        _format_seconds(ollama_prompt_eval),
        chroma_elapsed,
        context_build_elapsed,
        prepare_elapsed
    )
    return prompt, sources, metrics


def _parse_chunk_index(chunk_id: str) -> int | None:
    """
    ChromaDB id({document_id}_{chunk_index})에서 청크 순번을 복원한다.
    기존 업로드 문서처럼 chunk_index metadata가 없는 경우 출처 UI에 최소 위치 정보를 제공한다.
    """
    suffix = str(chunk_id).rsplit("_", 1)[-1]
    return int(suffix) if suffix.isdigit() else None


@app.delete("/documents/{document_id}")
async def delete_document(document_id: int):
    """
    ChromaDB에서 document_id에 해당하는 청크를 모두 삭제한다.
    Spring Boot 논리 삭제와 쌍으로 호출되어, RAG 검색에서 해당 문서가 제외되도록 한다.
    """
    # collection.get()/delete()는 동기 블로킹 호출이다.
    # async 핸들러에서 직접 호출하면 이벤트 루프가 점유되어 다른 요청이 대기하므로
    # /query 핸들러와 동일하게 asyncio.to_thread()로 별도 스레드에서 실행한다.
    deleted_chunks, deleted_source_blocks, deleted_retrieval_chunks, source_blocks_delete_error, retrieval_chunks_delete_error = await asyncio.to_thread(
        _delete_document_chroma_entries,
        document_id,
        tolerate_source_block_errors=True,
        tolerate_retrieval_chunk_errors=True,
    )
    deleted_table_cards, table_cards_delete_error = await asyncio.to_thread(_delete_table_cards, document_id)
    response = {
        "status": "success",
        "deleted_chunks": deleted_chunks,
        "deleted_source_blocks": deleted_source_blocks,
        "deleted_retrieval_chunks": deleted_retrieval_chunks,
    }
    warnings = []
    if source_blocks_delete_error:
        warnings.append("source_blocks_delete_failed")
        response["source_blocks_delete_error"] = source_blocks_delete_error
    if retrieval_chunks_delete_error:
        warnings.append("retrieval_chunks_delete_failed")
        response["retrieval_chunks_delete_error"] = retrieval_chunks_delete_error
    if TABLE_CARD_SEARCH_ENABLED or deleted_table_cards:
        response["deleted_table_cards"] = deleted_table_cards
    if table_cards_delete_error:
        warnings.append("table_cards_delete_failed")
        response["table_cards_delete_error"] = table_cards_delete_error
    if warnings:
        response["warning"] = ",".join(warnings)
    return response


@app.patch("/documents/{document_id}/metadata")
async def patch_document_metadata(document_id: int, request: DocumentMetadataPatch):
    """
    색인 메타데이터만 고친다(#343): 문서의 색인 항목에서 group_key, academic_year만 바꾸고 글과 임베딩은 그대로 둔다.
    null이나 빈 글은 칸을 지운다. 학년도를 바꾸면 표 소개 글의 글(「학년도:」 줄)은 부른 쪽이 /table-cards/rebuild로 다시 만든다.
    고친 항목 수를 돌려준다.
    """
    fields = request.model_fields_set
    if not fields & set(METADATA_PATCH_FIELDS):
        raise HTTPException(status_code=422, detail=f"고칠 칸이 없습니다. 고칠 수 있는 칸: {', '.join(METADATA_PATCH_FIELDS)}")
    values = {}
    for field in METADATA_PATCH_FIELDS:
        if field in fields:
            value = getattr(request, field)
            if isinstance(value, str):
                value = value.strip() or None
            values[field] = value
    try:
        return await asyncio.to_thread(_patch_document_metadata, document_id, values)
    except KeyError as error:
        raise HTTPException(status_code=404, detail=f"색인에 없는 문서입니다: {document_id}") from error


@app.get("/documents/{document_id}/index-summary")
async def get_document_index_summary(document_id: int):
    """관리자 검사의 색인 어긋남용 문서 색인 요약. 검색 제외 문서도 source_blocks로 센다. 색인에 없으면 0들로 답한다."""
    try:
        return await asyncio.to_thread(_document_index_summary, document_id)
    except Exception as error:
        logger.exception("[index_summary] document_id=%s failed", document_id)
        raise HTTPException(status_code=503, detail="색인을 읽지 못했습니다.") from error


@app.get("/documents/{document_id}/chunks")
async def list_document_chunks(document_id: int):
    """
    ChromaDB에서 document_id에 해당하는 청크 원문과 메타데이터를 조회한다.
    관리자 문서 점검 화면에서 청킹 결과를 확인하기 위한 읽기 전용 엔드포인트다.
    """
    def _get_from_chroma() -> list[dict]:
        results = collection.get(
            where={"document_id": str(document_id)},
            include=["documents", "metadatas"]
        )
        ids = results.get("ids", [])
        documents = results.get("documents", [])
        metadatas = results.get("metadatas", [])

        chunks_by_index: dict[int, dict] = {}
        for fallback_index, (chunk_id, content, metadata) in enumerate(zip(ids, documents, metadatas)):
            metadata = metadata or {}
            if metadata.get("chunk_role") == "table_fact":
                parent_content = str(metadata.get("parent_content", "")).strip()
                if not parent_content:
                    continue
                parent_index = metadata.get("parent_chunk_index", fallback_index)
                chunk_index = int(parent_index) if str(parent_index).isdigit() else fallback_index
                if chunk_index in chunks_by_index:
                    continue
                chunks_by_index[chunk_index] = {
                    "id": metadata.get("parent_chunk_id", chunk_id),
                    "chunk_index": chunk_index,
                    "content": parent_content,
                    "metadata": _build_parent_metadata_from_fact(metadata)
                }
                continue
            suffix = str(chunk_id).rsplit("_", 1)[-1]
            chunk_index = int(suffix) if suffix.isdigit() else fallback_index
            chunks_by_index[chunk_index] = {
                "id": chunk_id,
                "chunk_index": chunk_index,
                "content": content,
                "metadata": metadata
            }

        return [chunks_by_index[index] for index in sorted(chunks_by_index)]

    chunks = await asyncio.to_thread(_get_from_chroma)
    return {"document_id": document_id, "chunks": chunks}


@app.get("/documents/{document_id}/tables")
async def list_document_tables(document_id: int):
    """
    문서 하나의 표 목록(번호, 제목, 머리글, 시작 쪽, 행 수)을 조회한다. 같은 종류 문서의 다른 해 판에서 같은 표를 찾는 데 쓴다.
    조각을 읽지 못하면 오류 대신 빈 목록과 reason을 준다.
    """
    return await asyncio.to_thread(_list_document_tables, document_id)


@app.get("/documents/{document_id}/tables/{table_number}")
async def get_document_table(document_id: int, table_number: int):
    """
    표 하나의 전체(머리글, 모든 행, 표 아래 주석, 제목, 문서 정보)를 조회한다.
    표가 없거나 조각을 읽지 못하면 오류 대신 table이 null이고 reason에 이유를 담는다.
    """
    return await asyncio.to_thread(_lookup_table, document_id, table_number)


@app.post("/review/group-candidates")
async def review_group_candidates(request: GroupCandidatesRequest):
    """
    관리자 문서 검토(#343): 대상 문서의 묶음 후보(문서마다 신호와 근거 줄), 학년도 후보(해, 근거 종류, 근거 줄), 약한 구성원.
    제목과 게시판은 요청의 문서 목록에서, 표 머리와 본문 줄은 색인의 원문 블록에서 읽는다. 규칙만 쓴다(모델을 부르지 않는다).
    """
    try:
        return await asyncio.to_thread(_review_group_candidates, request)
    except KeyError as error:
        raise HTTPException(status_code=404, detail=f"문서 목록에 대상 문서가 없습니다: {error.args[0]}") from error
    except Exception as error:
        logger.exception("[review_group_candidates] document_id=%s", request.document_id)
        raise HTTPException(status_code=503, detail="색인의 원문 블록을 읽지 못했습니다.") from error


@app.get("/documents/{document_id}/table-context")
async def get_document_table_context(document_id: int):
    """
    관리자 표 주석 검토(#343): 표 번호마다 표 머리와 앞쪽 행, 표 앞 줄과 뒤 줄(줄 번호, 글자, 공백 지운 글자, 주석 후보와 출처),
    같은 문서 다른 표에 되풀이되는 줄 수. 검색 제외 문서도 된다. 표가 없으면 빈 목록, 조각을 읽지 못하면 503이다.
    """
    try:
        return await asyncio.to_thread(_document_table_context, document_id)
    except Exception as error:
        logger.exception("[table_context] document_id=%s", document_id)
        raise HTTPException(status_code=503, detail="표 조각을 읽지 못했습니다.") from error


@app.post("/table-cards/rebuild")
async def rebuild_table_cards(request: TableCardRebuildRequest | None = None):
    """
    이미 색인된 문서의 표 소개 글을 다시 만든다(문서를 다시 올리지 않는다). 본문이 없으면 색인된 모든 문서다.
    설정이 꺼져 있어도 부를 수 있어, 소개 글을 채운 뒤 AI_TABLE_CARD_SEARCH_ENABLED를 켤 수 있다.
    """
    return await asyncio.to_thread(_rebuild_table_cards, request.document_ids if request else None)


@app.post("/debug/rag-trace")
async def debug_rag_trace(request: RagTraceRequest):
    """
    답변 생성 없이 RAG 검색 파이프라인을 단계별로 추적한다.
    벡터·BM25·표 사실 후보와 순위 융합 뒤 후보를 JSON으로 반환해 검색 품질 디버깅에 사용한다.
    서버 실행 설정(runtime)도 함께 준다(#275): 학습 데이터 도구가 생성 없이 근거 수와 입력 틀 판 번호를 읽는다.
    """
    trace = await asyncio.to_thread(
        _trace_query_retrieval,
        request.question,
        request.top_k,
        request.system_prompt,
        request.include_vectors,
        request.vector_preview_size,
    )
    return {**trace, "runtime": _eval_runtime_settings()}


def _eval_response(response: dict, eval_stages: dict | None, answer_path: str, generation: dict | None = None) -> dict:
    """평가용 옵션을 켠 요청이면 응답에 eval_trace를 붙인다. 끈 요청(운영)은 응답을 그대로 돌려준다."""
    if eval_stages is None:
        return response
    trace = {key: value for key, value in eval_stages.items()
             if key not in ("context", "prompt", "rerank", "exclusion", "retrieval", "pinned", "edition_dedup")}
    return {
        **response,
        "eval_trace": {
            "answer_path": answer_path,
            "stages": trace,
            "context": eval_stages.get("context", ""),
            "prompt": eval_stages.get("prompt", ""),
            "generation": generation,
            "rerank": eval_stages.get("rerank"),
            "exclusion": eval_stages.get("exclusion"),
            # 후보별 단계 순위와 지정 청크의 자리(#275)
            "retrieval": eval_stages.get("retrieval", []),
            "pinned": eval_stages.get("pinned"),
            **({"edition_dedup": eval_stages["edition_dedup"]} if "edition_dedup" in eval_stages else {}),
            "runtime": _eval_runtime_settings(),
        },
    }


_reranker_info_cache: dict | None = None


def _reranker_model_info() -> dict | None:
    """재순위 서버가 알려 주는 모델 id·리비전(TEI GET /info). 실행 기록용이라 한 번 받으면 기억한다. 꺼져 있으면 None."""
    global _reranker_info_cache
    if not RERANKER_URL:
        return None
    if _reranker_info_cache is None:
        try:
            data = httpx.get(f"{RERANKER_URL}/info", timeout=RERANK_TIMEOUT_SECONDS).json()
            _reranker_info_cache = {"model_id": data.get("model_id"), "model_sha": data.get("model_sha")}
        except Exception as exc:  # 기록용이라 실패해도 질의는 계속한다. 다음 기록 때 다시 시도한다
            return {"error": f"{type(exc).__name__}: {exc}"}
    return _reranker_info_cache


def _model_settings() -> dict:
    """답을 만든 모델·생성·검색 설정. 처리 기록(ADR-0052)과 평가 실행 기록이 함께 쓴다. 다른 서버를 부르지 않는다."""
    return {
        "prompt_template_version": PROMPT_TEMPLATE_VERSION,
        "llm_model": OLLAMA_LLM_MODEL,
        "llm_temperature": OLLAMA_TEMPERATURE,
        "embedding_model": OLLAMA_EMBEDDING_MODEL,
        "num_ctx": OLLAMA_NUM_CTX,
        "embedding_num_ctx": OLLAMA_EMBEDDING_NUM_CTX,
        "num_predict": OLLAMA_NUM_PREDICT,
        "default_top_k": DEFAULT_TOP_K,
        "query_retrieval_chunks_enabled": QUERY_RETRIEVAL_CHUNKS_ENABLED,
        "prompt_date_lines": PROMPT_DATE_LINES_ENABLED,
        "academic_year_start_month": ACADEMIC_YEAR_START_MONTH,
        "second_semester_start_month": SECOND_SEMESTER_START_MONTH,
        "context_full_text": CONTEXT_FULL_TEXT_ENABLED,
        "table_block": TABLE_BLOCK_ENABLED,
        "table_block_fill": TABLE_BLOCK_FILL_ENABLED,
        "table_fact_retrieval": TABLE_FACT_RETRIEVAL_ENABLED,
        "prompt_token_limit": PROMPT_TOKEN_LIMIT,
        # 꺼져 있으면 기록이 그 전과 같도록 켜졌을 때만 남긴다
        **({
            "table_card_search": True,
            "table_card_row_names": TABLE_CARD_ROW_NAMES_ENABLED,
            "table_card_top_k": TABLE_CARD_TOP_K,
        } if TABLE_CARD_SEARCH_ENABLED else {}),
        **({"edition_dedup": True} if EDITION_DEDUP_ENABLED else {}),
    }


def _eval_runtime_settings() -> dict:
    """평가 실행 기록(manifest)에 남길 서버 설정. 같은 설정·같은 평가셋이면 점수를 다시 만들 수 있게 한다."""
    return {
        **_model_settings(),
        "reranker": {
            "model": _reranker_model_info(),
            "candidates": RERANK_CANDIDATES,
            "doc_chars": RERANK_DOC_CHARS,
            # 꺼져 있으면 기록이 그 전과 같도록 켜졌을 때만 남긴다
            **({"title_card_input": True} if RERANK_TITLE_CARD_INPUT_ENABLED else {}),
        } if RERANKER_URL else None,
    }


def _answer_trace(prompt: str | None, metrics: dict, generation_info: dict | None = None,
                  **generation_seconds: float | None) -> dict:
    """처리 기록(ADR-0052): 백엔드가 답마다 저장해 관리자 개발자 모드에서 보고 30일 뒤 지운다.

    프롬프트(근거 블록 포함), 단계별 걸린 초, 근거 후보별 검색 점수, 재순위 사용 여부, 모델 설정을 담는다.
    generation_seconds는 생성 쪽 초다: first_token(요청부터 첫 글자까지), generation(생성 시작부터 끝까지), total.
    generation_info는 Ollama 마지막 응답의 종료 이유와 토큰 수다(#404). done_reason이 length면 출력 상한(num_predict)에 걸려
    답이 끊긴 것이고, 백엔드가 이 값으로 끊긴 답을 표시한다. 답을 만들지 않았으면 없다.
    """
    seconds = {
        "embedding": metrics.get("embedding_elapsed"),
        "vector_search": metrics.get("chroma_elapsed"),
        "lexical_search": metrics.get("lexical_elapsed"),
        "rerank": metrics.get("rerank_elapsed"),
        "context_build": metrics.get("context_build_elapsed"),
        "prepare": metrics.get("prepare_elapsed"),
        **({"table_card_search": metrics["table_card_elapsed"]} if "table_card_elapsed" in metrics else {}),
        **generation_seconds,
    }
    return {
        "prompt": prompt,
        "seconds": {name: _round_float(value, 3) for name, value in seconds.items()},
        "candidates": metrics.get("candidates", []),
        "rerank": metrics.get("rerank"),
        **({"edition_dedup": metrics["edition_dedup"]} if "edition_dedup" in metrics else {}),
        "model": _model_settings(),
        **({"generation": generation_info} if generation_info else {}),
        # 표 블록이 켜졌을 때만: A.X 토크나이저로 센 프롬프트 토큰 수(#274)
        **({"prompt_tokens": metrics["prompt_tokens"]} if "prompt_tokens" in metrics else {}),
    }


def _table_candidate_fields(metrics: dict) -> dict:
    """표 소개 글 검색이 켜졌을 때만 질의 응답에 더하는 칸. 꺼져 있으면 빈 dict라 응답이 그대로다."""
    return {"table_candidates": metrics["table_candidates"]} if "table_candidates" in metrics else {}


async def _generate_answer(prompt: str, with_generation_info: bool) -> tuple[str, dict | None]:
    """LLM 답을 만든다. 평가용이면 agenerate로 Ollama 마지막 응답(done_reason 등)도 받는다(ainvoke도 내부에서 같은 호출)."""
    if not with_generation_info:
        return await llm.ainvoke(prompt), None
    result = await llm.agenerate([prompt])
    generation = result.generations[0][0]
    info = generation.generation_info or {}
    return generation.text, _generation_info(info)


def _generation_info(info: dict | None) -> dict:
    """Ollama 마지막 응답에서 종료 이유와 토큰 수만 고른다. 평가 기록과 처리 기록이 같은 칸을 쓴다."""
    info = info or {}
    return {key: info.get(key) for key in ("done_reason", "eval_count", "prompt_eval_count")}


class _GenerationInfoCapture(AsyncCallbackHandler):
    """스트리밍이 끝날 때 Ollama 마지막 응답을 받아 둔다(#404). astream은 글만 흘리므로 종료 이유는 콜백으로 받는다."""

    def __init__(self) -> None:
        self.info: dict | None = None

    async def on_llm_end(self, response, **kwargs) -> None:
        generations = response.generations
        if generations and generations[0]:
            self.info = _generation_info(generations[0][0].generation_info)


def _check_pinned_chunks(request: QueryRequest) -> None:
    """지정 청크(#275) 요청 검사: 자리는 근거 수(top_k) 안이고, 청크와 자리가 겹치지 않으며, 평가용 기록을 함께 받아야 한다
    (어느 블록이 됐는지 기록 없이 쓰면 학습 예시의 정답 순위를 알 수 없다)."""
    pins = request.pinned_chunks
    if not pins:
        return
    if not request.include_eval_trace:
        raise HTTPException(status_code=400, detail="pinned_chunks는 include_eval_trace와 함께 보낸다")
    if any(pin.rank > request.top_k for pin in pins):
        raise HTTPException(status_code=400, detail=f"지정 청크의 자리는 1~{request.top_k}(top_k)여야 한다")
    if len({pin.rank for pin in pins}) != len(pins) or len({pin.chunk_id.strip() for pin in pins}) != len(pins):
        raise HTTPException(status_code=400, detail="지정 청크의 청크 id와 자리는 겹치지 않아야 한다")


@app.post("/query")
async def query_document(request: QueryRequest):
    """
    RAG 질의응답 파이프라인 (동기):
    1. 임베딩 → 검색 → 프롬프트 조합 (_prepare_query)
    2. LLM 비동기 호출 → 답변 반환
    include_eval_trace가 참이면(평가용) 같은 실행의 단계별 후보·프롬프트·생성 종료 이유를 eval_trace로 함께 돌려준다.
    """
    query_start = time.perf_counter()
    eval_stages: dict | None = {} if request.include_eval_trace else None
    # _prepare_query는 embed_query·Chroma 조회가 모두 동기 블로킹이다.
    # async 핸들러에서 직접 호출하면 이벤트 루프가 묶여 다른 요청이 대기하므로
    # asyncio.to_thread()로 별도 스레드에서 실행한다.
    exclusion = CandidateExclusion.of(request.exclude_ledger_ids, request.exclude_chunk_ids)
    _check_pinned_chunks(request)
    # 평가 전용 칸이 비면 운영과 똑같이 부른다(인자도 더하지 않음)
    eval_only = {key: value for key, value in (("exclusion", exclusion), ("as_of", request.as_of),
                                               ("pins", request.pinned_chunks)) if value}
    prompt, sources, query_metrics = await asyncio.to_thread(
        _prepare_query,
        request.question,
        request.top_k,
        request.system_prompt,
        eval_stages,
        **eval_only,
    )

    if prompt is None:
        response = {"answer": "관련 내용을 문서에서 찾을 수 없습니다.", "sources": [],
                    **_table_candidate_fields(query_metrics)}
        if request.include_trace:
            response["trace"] = _answer_trace(None, query_metrics, total=time.perf_counter() - query_start)
        return _eval_response(response, eval_stages, "no_documents")

    # async 핸들러에서 ainvoke()로 이벤트 루프 블로킹 방지
    llm_start = time.perf_counter()
    # 처리 기록에도 종료 이유를 남긴다(#404). 둘 다 안 켠 요청은 그 전처럼 ainvoke로 부른다
    answer, generation = await _generate_answer(prompt, eval_stages is not None or request.include_trace)
    llm_elapsed = time.perf_counter() - llm_start
    logger.info(
        "[query] top_k=%s sources=%s context_chars=%s prompt_chars=%s prepare=%.2fs llm=%.2fs total=%.2fs",
        request.top_k,
        len(sources),
        query_metrics["context_chars"],
        query_metrics["prompt_chars"],
        query_metrics["prepare_elapsed"],
        llm_elapsed,
        time.perf_counter() - query_start
    )

    response = {"answer": answer, "sources": sources, **_table_candidate_fields(query_metrics)}
    if request.include_trace:
        response["trace"] = _answer_trace(prompt, query_metrics, generation, generation=llm_elapsed,
                                          total=time.perf_counter() - query_start)
    return _eval_response(response, eval_stages, "llm", generation if eval_stages is not None else None)


@app.post("/query/stream")
async def query_stream(request: QueryRequest):
    """
    SSE 스트리밍 RAG 파이프라인:
    1. 임베딩 → 검색 → 프롬프트 조합 (_prepare_query)
    2. 생성 모델 토큰 스트리밍 → SSE data 이벤트 전송
    3. 완료 시 sources 포함 done 이벤트 전송(include_trace면 처리 기록 trace도)
    클라이언트 연결 종료 시 asyncio.CancelledError로 자동 중단된다.
    """
    stream_start = time.perf_counter()
    prompt, sources, query_metrics = await asyncio.to_thread(
        _prepare_query,
        request.question,
        request.top_k,
        request.system_prompt,
        None,
    )

    if prompt is None:
        async def empty_stream():
            done = {"done": True, "answer": "관련 내용을 문서에서 찾을 수 없습니다.", "sources": [],
                    **_table_candidate_fields(query_metrics)}
            if request.include_trace:
                done["trace"] = _answer_trace(None, query_metrics, total=time.perf_counter() - stream_start)
            yield f"data: {json.dumps(done, ensure_ascii=False)}\n\n"

        return StreamingResponse(
            empty_stream(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}
        )

    async def token_stream():
        first_token_elapsed = None
        llm_first_token_elapsed = None
        chunk_count = 0
        llm_start = time.perf_counter()
        capture = _GenerationInfoCapture()
        try:
            # 처리 기록을 안 받는 요청은 그 전과 똑같이 부른다
            stream_options = {"config": {"callbacks": [capture]}} if request.include_trace else {}
            async for chunk in llm.astream(prompt, **stream_options):
                if chunk:
                    if first_token_elapsed is None:
                        first_token_elapsed = time.perf_counter() - stream_start
                        llm_first_token_elapsed = time.perf_counter() - llm_start
                        logger.info(
                            "[query_stream] first_token top_k=%s sources=%s context_chars=%s prompt_chars=%s prepare=%.2fs llm_first_token=%.2fs first_token=%.2fs",
                            request.top_k,
                            len(sources),
                            query_metrics["context_chars"],
                            query_metrics["prompt_chars"],
                            query_metrics["prepare_elapsed"],
                            llm_first_token_elapsed,
                            first_token_elapsed
                        )
                    chunk_count += 1
                    yield f"data: {json.dumps({'token': chunk}, ensure_ascii=False)}\n\n"
            logger.info(
                "[query_stream] done top_k=%s sources=%s chunks=%s context_chars=%s prompt_chars=%s prepare=%.2fs llm_first_token=%s first_token=%s total=%.2fs",
                request.top_k,
                len(sources),
                chunk_count,
                query_metrics["context_chars"],
                query_metrics["prompt_chars"],
                query_metrics["prepare_elapsed"],
                f"{llm_first_token_elapsed:.2f}s" if llm_first_token_elapsed is not None else "none",
                f"{first_token_elapsed:.2f}s" if first_token_elapsed is not None else "none",
                time.perf_counter() - stream_start
            )
            # 정상 완료 시 출처 포함 done 이벤트 전송
            done = {"done": True, "sources": sources, **_table_candidate_fields(query_metrics)}
            if request.include_trace:
                done["trace"] = _answer_trace(prompt, query_metrics, capture.info, first_token=first_token_elapsed,
                                              generation=time.perf_counter() - llm_start,
                                              total=time.perf_counter() - stream_start)
            yield f"data: {json.dumps(done, ensure_ascii=False)}\n\n"
        except asyncio.CancelledError:
            # 클라이언트가 연결을 끊은 정상적인 중단. 재전파해 FastAPI가 정리하도록 한다
            raise
        except Exception:
            # str(e)를 그대로 내보내면 Ollama/Chroma 내부 오류가 브라우저에 노출된다.
            # 상세 원인은 서버 로그에만 기록하고 클라이언트에는 고정 메시지만 전달한다.
            logger.exception("SSE 스트리밍 중 오류 발생")
            yield f"data: {json.dumps({'error': '응답 생성 중 오류가 발생했습니다.'}, ensure_ascii=False)}\n\n"

    return StreamingResponse(
        token_stream(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}
    )

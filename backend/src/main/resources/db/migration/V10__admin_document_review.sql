-- #345 관리자 문서 검토: 문서의 검토 상태와 원본 위치, 한 해의 대표 문서, 검토 한 판, 반영된 주석 대장, 변경 기록, 검사 기록

-- 검토 상태(NULL: 검토를 거치지 않은 문서, PENDING, APPROVED, REJECTED), 원본 보관 위치(보관 폴더 기준 상대 경로),
-- 한 묶음 한 학년도의 대표 문서, 마지막 색인에서 원문에서 못 찾은 주석 대장 줄 수(대장 없이 색인했으면 NULL)
ALTER TABLE documents
  ADD COLUMN review_status VARCHAR(20) DEFAULT NULL,
  ADD COLUMN stored_file_path VARCHAR(500) DEFAULT NULL,
  ADD COLUMN year_primary BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN notes_ledger_missing INT DEFAULT NULL,
  ADD KEY idx_documents_review_status (review_status);

-- 한 묶음 한 학년도에 대표 문서는 하나다. 대표가 아니거나 지운 문서, 묶음이나 학년도가 없는 문서는 NULL이라 겹쳐도 된다.
-- 엔티티에는 매핑하지 않는다(V4의 active_content_sha256과 같음). 같은 규칙을 엔티티 행위 메서드도 지킨다
ALTER TABLE documents
  ADD COLUMN year_primary_slot VARCHAR(220) AS (
    CASE
      WHEN year_primary = 1 AND is_active = 1 AND group_key IS NOT NULL AND academic_year IS NOT NULL
        THEN CONCAT(group_key, '#', academic_year)
    END
  ) STORED,
  ADD UNIQUE KEY uk_documents_year_primary_slot (year_primary_slot);

-- 반영 하나(검토 승인, 묶음 작업, 되돌리기 등)와 그 상태
CREATE TABLE IF NOT EXISTS document_changes (
  id BIGINT NOT NULL AUTO_INCREMENT,
  kind VARCHAR(30) NOT NULL,
  status VARCHAR(20) NOT NULL,
  method VARCHAR(20) NOT NULL,
  request_json JSON NOT NULL,
  preview_json JSON DEFAULT NULL,
  error VARCHAR(500) DEFAULT NULL,
  reverts_change_id BIGINT DEFAULT NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  finished_at DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_document_changes_status (status),
  KEY idx_document_changes_created_at (created_at),
  CONSTRAINT fk_document_changes_reverts FOREIGN KEY (reverts_change_id) REFERENCES document_changes (id),
  CONSTRAINT fk_document_changes_created_by FOREIGN KEY (created_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 반영 하나의 문서별 전후 값. 되돌리기의 재료
CREATE TABLE IF NOT EXISTS document_change_items (
  id BIGINT NOT NULL AUTO_INCREMENT,
  change_id BIGINT NOT NULL,
  document_id BIGINT NOT NULL,
  field VARCHAR(30) NOT NULL,
  before_value TEXT,
  after_value TEXT,
  index_status VARCHAR(20) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_change_items_change (change_id),
  KEY idx_change_items_document (document_id, change_id),
  CONSTRAINT fk_change_items_change FOREIGN KEY (change_id) REFERENCES document_changes (id),
  CONSTRAINT fk_change_items_document FOREIGN KEY (document_id) REFERENCES documents (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 검토 한 판. 문서마다 열린(OPEN) 검토는 하나다(생성 칸 유일 색인)
CREATE TABLE IF NOT EXISTS document_reviews (
  id BIGINT NOT NULL AUTO_INCREMENT,
  document_id BIGINT NOT NULL,
  state VARCHAR(20) NOT NULL,
  decision VARCHAR(20) DEFAULT NULL,
  method VARCHAR(20) NOT NULL,
  candidates_status VARCHAR(20) NOT NULL,
  candidates_error VARCHAR(500) DEFAULT NULL,
  candidates_json JSON DEFAULT NULL,
  draft_json JSON DEFAULT NULL,
  draft_version INT NOT NULL DEFAULT 0,
  change_id BIGINT DEFAULT NULL,
  decided_by BIGINT DEFAULT NULL,
  decided_at DATETIME(6) DEFAULT NULL,
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  open_review_document_id BIGINT AS (CASE WHEN state = 'OPEN' THEN document_id END) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_document_reviews_open (open_review_document_id),
  KEY idx_document_reviews_document_id (document_id),
  CONSTRAINT fk_document_reviews_document FOREIGN KEY (document_id) REFERENCES documents (id),
  CONSTRAINT fk_document_reviews_change FOREIGN KEY (change_id) REFERENCES document_changes (id),
  CONSTRAINT fk_document_reviews_decided_by FOREIGN KEY (decided_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 문서마다 색인에 반영된 주석 대장 한 장. 행이 있으면 그 문서의 주석은 대장으로 정해져 있다
CREATE TABLE IF NOT EXISTS notes_ledgers (
  document_id BIGINT NOT NULL,
  after_reviewed BOOLEAN NOT NULL,
  before_reviewed BOOLEAN NOT NULL,
  origin VARCHAR(20) NOT NULL,
  change_id BIGINT DEFAULT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (document_id),
  CONSTRAINT fk_notes_ledgers_document FOREIGN KEY (document_id) REFERENCES documents (id),
  CONSTRAINT fk_notes_ledgers_change FOREIGN KEY (change_id) REFERENCES document_changes (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 반영된 대장의 줄(AFTER: 주석, BEFORE: 범례). 원문 줄 글자 그대로
CREATE TABLE IF NOT EXISTS table_notes (
  id BIGINT NOT NULL AUTO_INCREMENT,
  document_id BIGINT NOT NULL,
  table_number INT NOT NULL,
  side VARCHAR(10) NOT NULL,
  line_order INT NOT NULL,
  line_text TEXT NOT NULL,
  source VARCHAR(20) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_table_notes_line (document_id, table_number, side, line_order),
  KEY idx_table_notes_document (document_id),
  CONSTRAINT fk_table_notes_ledger FOREIGN KEY (document_id) REFERENCES notes_ledgers (document_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 검사 한 번(범위: 문서, 묶음, 전체)
CREATE TABLE IF NOT EXISTS check_runs (
  id BIGINT NOT NULL AUTO_INCREMENT,
  scope VARCHAR(20) NOT NULL,
  target VARCHAR(200) DEFAULT NULL,
  items_json JSON NOT NULL,
  status VARCHAR(20) NOT NULL,
  result_json JSON DEFAULT NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  finished_at DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (id),
  CONSTRAINT fk_check_runs_created_by FOREIGN KEY (created_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

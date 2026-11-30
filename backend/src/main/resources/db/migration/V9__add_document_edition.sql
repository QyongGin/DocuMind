-- #299 표의 다른 해 판: 같은 종류 문서를 묶는 값(문서 대장의 묶음 이름에서 연도 마디를 뺀 것)과 검색 제외 문서 표시
ALTER TABLE documents
  ADD COLUMN group_key VARCHAR(200) DEFAULT NULL,
  ADD COLUMN search_excluded BOOLEAN NOT NULL DEFAULT FALSE,
  ADD KEY idx_documents_group_key (group_key, academic_year);

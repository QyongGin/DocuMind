-- #404 끊긴 답: 모델 출력 상한에 걸려 문장 중간에서 끝난 답을 표시하고 '확인할 질문'에서 최근 것부터 찾는다.
-- 이 칸이 생기기 전 답은 FALSE로 둔다(그때는 생성 종료 이유를 받지 않았다).
ALTER TABLE chat_messages
  ADD COLUMN truncated BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_chat_messages_truncated_created_at ON chat_messages (truncated, created_at);

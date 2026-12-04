-- 알림 보관 기간 정리 후보 조회용 인덱스 (SCRUM-49, 2026-12-04 요청자 결정 · 15 D15).
-- 정리 작업은 생성 시각이 기준보다 이른 알림을 오래된 순으로 작은 묶음씩 지운다: SELECT id ... WHERE created_at < ? ORDER BY created_at, id LIMIT ?.
-- 기존 인덱스는 모두 recipient_id·post_id 등이 앞이라 이 조건에 쓸 수 없어 전체 스캔이 된다. (created_at, id)는 커버링이고 정렬도 인덱스 순서다.
--
-- 이 마이그레이션은 인덱스만 추가하며 데이터를 지우거나 바꾸지 않는다. 90일은 개발 기준이고, 정리 작업은 app.notification.retention.enabled=true를
-- local·test 프로필에서만 켤 수 있다(운영 기본 꺼짐, prod에서 켜면 기동 거부). 운영 보관 기간·적용은 D25와 함께 별도로 확인한다(docs/db/notification.md §9).
CREATE INDEX idx_notification_created_at_id ON notification (created_at, id);

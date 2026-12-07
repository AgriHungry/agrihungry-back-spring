-- 서비스 가격 지역 9곳 추가 (SCRUM-41). 기존 5곳(101~105, V202612051000)은 건드리지 않는다. 상세·ID 규칙: docs/db/price.md §3.3.
-- 근거: KAMIS 공식 API 문서 "소매가격 선택가능 지역" + 2026-12-07 KAMIS 조회(양파 200/245/00/04 1kg · 사과 400/411/05/04 10개,
-- 2026-11-07 ~ 2026-12-06, 요청 22건)에서 9곳 모두 두 품목의 시장 가격 행이 평일 19일씩 확인됨(의정부 3113·김해 3818은 값 없음 → 제외).
-- 제공 조합은 이 파일이 아니라 src/main/resources/price/service-actual-list.json(service-actual-v2)이 정한다.
--
-- ID는 환경마다 같아야 하므로 명시한다(106부터 아래 순서대로 114까지). 충돌 처리는 기존 규칙과 같다: INSERT IGNORE·
-- ON DUPLICATE KEY UPDATE를 쓰지 않으며, 같은 ID나 같은 지역코드의 행이 이미 있으면 마이그레이션이 실패하고 아무 행도 남지 않는다
-- (ALTER TABLE 같은 암묵 커밋 문장이 없어 한 INSERT가 통째로 되돌려진다).
-- AUTO_INCREMENT는 다시 올리지 않는다: V202612051000이 이미 1000으로 올렸고, 명시 ID(106~114)의 INSERT는 그 값을 바꾸지 않는다.
-- 시각은 KST 벽시계(UTC + 9시간).

INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)
VALUES
    (106, '3111', '수원', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (107, '3112', '성남', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (108, '3138', '고양', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (109, '3145', '용인', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (110, '3411', '천안', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (111, '3613', '순천', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (112, '3714', '안동', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (113, '3814', '창원', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (114, '3911', '제주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

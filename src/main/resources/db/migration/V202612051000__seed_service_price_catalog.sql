-- 1단계 서비스 가격 카탈로그 초기 데이터 (SCRUM-41). 지역 5행 + 품목 2행. 상세·ID 규칙: docs/db/price.md §3.3.
-- 원천 값 근거: agrihungry-ml docs/scrum69-actual-catalog-handoff.md 2장(ML 권고, BE 승인 대기). 제공 조합은 이 파일이 아니라
-- src/main/resources/price/service-actual-list.json이 정한다. 가격 API는 이 행이 들어가도 기본 꺼짐이다.
--
-- ID는 환경마다 같아야 하므로 명시한다(자동 증가에 맡기지 않는다). 품목 101·102, 지역 101~105. 103·104는 2단계 품목(배추·무) 예약이며 넣지 않는다.
-- 충돌 처리: INSERT IGNORE·ON DUPLICATE KEY UPDATE를 쓰지 않는다. 같은 ID, 같은 지역코드, 같은 품목 코드·단위의 행이 이미 있으면
-- 마이그레이션이 실패하고 기존 행은 바뀌지 않는다. 다른 ID의 행을 조용히 덮거나 건너뛰면 환경마다 itemId가 달라지기 때문이다.
-- 시각은 KST 벽시계이며 쓰는 쪽이 채운다. 세션 시간대와 무관하게 UTC + 9시간으로 계산한다.

INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)
VALUES
    (101, '3211', '춘천', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (102, '3214', '강릉', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (103, '3311', '청주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (104, '3511', '전주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (105, '3711', '포항', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name, variety_name,
                        grade_name, active, created_at, updated_at)
VALUES
    (101, '200', '245', '00', '04', '1kg', '양파', '양파', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (102, '400', '411', '05', '04', '10개', '사과', '후지', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

-- 예약 ID(품목 103·104, 지역 106~) 보호: ID 없이 넣는 행은 1000부터 받는다. MySQL의 ALTER는 암묵 커밋을 일으키므로
-- 반드시 위 두 INSERT 뒤, 파일 맨 끝에 둔다(INSERT가 충돌하면 여기까지 오지 않아 초기 행이 남지 않는다).
ALTER TABLE price_region AUTO_INCREMENT = 1000;
ALTER TABLE price_item AUTO_INCREMENT = 1000;

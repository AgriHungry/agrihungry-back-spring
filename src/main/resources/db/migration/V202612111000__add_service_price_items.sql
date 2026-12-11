-- 서비스 가격 품목 10종 추가 (SCRUM-124). 기존 101·102(V202612051000)와 지역 14곳은 건드리지 않는다. 상세·ID 규칙: docs/db/price.md §3.3.
-- 원천 코드·단위 근거: agrihungry-ml docs/scrum121-item-expansion.md 9장·config/kamis_service_catalog.json(scrum121-service-items-v1).
-- product_name·variety_name은 화면 표시용 이름이며 원천 응답의 품목명·품종명과 다를 수 있다(적재는 코드·단위로만 대조한다).
-- KAMIS 품종 명칭(밤, 적, 수입, 국산, 무세척)은 흔한 낱말이라 품종 이름으로 쓰지 않는다: 이름 해석이 품종 이름도 받아 "밤"이 고구마로 이어진다.
-- 제공 조합은 이 파일이 아니라 src/main/resources/price/service-actual-list.json(service-actual-v3)이 정한다. 가격 행은 넣지 않는다.
--
-- ID는 환경마다 같아야 하므로 명시한다(105~114). 103·104는 2단계(배추·무) 예약으로 남긴다. 충돌 처리는 기존 규칙과 같다:
-- INSERT IGNORE·ON DUPLICATE KEY UPDATE를 쓰지 않으며, 같은 ID나 같은 품목 코드·단위의 행이 이미 있으면 마이그레이션이 실패하고
-- 아무 행도 남지 않는다(ALTER TABLE 같은 암묵 커밋 문장이 없어 한 INSERT가 통째로 되돌려진다).
-- AUTO_INCREMENT는 다시 올리지 않는다: V202612051000이 이미 1000으로 올렸고, 명시 ID(105~114)의 INSERT는 그 값을 바꾸지 않는다.
-- 시각은 KST 벽시계(UTC + 9시간).

INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name, variety_name,
                        grade_name, active, created_at, updated_at)
VALUES
    (105, '400', '418', '02', '04', '100g', '바나나', '바나나', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (106, '200', '258', '01', '04', '1kg', '깐마늘', '깐마늘', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (107, '200', '232', '01', '04', '1kg', '당근', '당근', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (108, '200', '225', '00', '04', '1kg', '토마토', '토마토', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (109, '100', '151', '00', '04', '1kg', '고구마', '밤고구마', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (110, '200', '246', '00', '04', '1kg', '대파', '대파', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (111, '200', '213', '00', '04', '100g', '시금치', '시금치', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (112, '200', '242', '03', '04', '100g', '청양고추', '청양고추', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (113, '200', '214', '01', '04', '100g', '상추', '적상추', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (114, '300', '316', '00', '04', '150g', '팽이버섯', '팽이버섯', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

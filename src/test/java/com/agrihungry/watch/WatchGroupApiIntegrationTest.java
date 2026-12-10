package com.agrihungry.watch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.watch.mapper.WatchGroupMapper;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 출하 관찰 WG-1~WG-8(SCRUM-118, 계약 docs/watch/shipment-watch-contract.md)을 실제 MySQL·Redis·보안 체인으로 검증한다. 가격 조회 API는 합성 자료(synthetic)로 켜고 설정 주입
 * 허용 목록(3211 → 1·3, 9102 → 1)을 쓴다. I-4 간격 라벨 {@code TEST_DAY}도 지정해 예측 상태를 본다. 가격 기능이 꺼진 서버는 {@link WatchGroupPriceOffIntegrationTest}.
 *
 * <p>WG-2의 부분 실패 롤백은 실제 매퍼를 감싼 대역({@link FailureConfig})이 두 번째 항목 저장에서 실패하게 해서 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class, WatchGroupApiIntegrationTest.FailureConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY",
            "app.price.read-api.availability.regions.3211=1,3",
            "app.price.read-api.availability.regions.9102=1"
        })
class WatchGroupApiIntegrationTest extends AbstractWatchIntegrationTest {

    private static final String INTERVAL = "TEST_DAY";

    /** 0이 되는 호출에서 {@code insertItem}이 실패한다. 0 이하면 실패하지 않는다. */
    static final AtomicInteger INSERT_ITEM_FAILURE = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    static class FailureConfig {
        @Bean
        @Primary
        WatchGroupMapper failingWatchGroupMapper(@Qualifier("watchGroupMapper") WatchGroupMapper real) {
            return (WatchGroupMapper) Proxy.newProxyInstance(
                    WatchGroupMapper.class.getClassLoader(),
                    new Class<?>[] {WatchGroupMapper.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("insertItem") && INSERT_ITEM_FAILURE.decrementAndGet() == 0) {
                            throw new IllegalStateException("injected insertItem failure");
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    @BeforeEach
    void resetFailure() {
        INSERT_ITEM_FAILURE.set(0);
    }

    // ------------------------------------------------------------------ 인증

    @Test
    @DisplayName("비로그인: WG-1~WG-8 모두 401 AUTH_UNAUTHORIZED")
    void unauthenticated() throws Exception {
        long groupId = group(aliceToken, "12월 출하 예정");
        String item = itemJson("3211", CABBAGE, TODAY.plusDays(14), null);
        expectError(listGroups(null), 401, "AUTH_UNAUTHORIZED");
        expectError(createGroup(null, "{\"name\":\"x\"}"), 401, "AUTH_UNAUTHORIZED");
        expectError(detail(null, groupId), 401, "AUTH_UNAUTHORIZED");
        expectError(rename(null, groupId, "{\"name\":\"y\"}"), 401, "AUTH_UNAUTHORIZED");
        expectError(deleteGroup(null, groupId), 401, "AUTH_UNAUTHORIZED");
        expectError(addItem(null, groupId, item), 401, "AUTH_UNAUTHORIZED");
        expectError(patchItem(null, groupId, 1, "{\"label\":null}"), 401, "AUTH_UNAUTHORIZED");
        expectError(removeItem(null, groupId, 1), 401, "AUTH_UNAUTHORIZED");
        assertThat(count("watch_group")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ CRUD

    @Test
    @DisplayName("WG-2 빈 그룹: 201 + Location + no-store, 이름 앞뒤 공백 제거. WG-1에 항목 0개·가까운 출하일 null·요약 0으로 나온다")
    void createEmptyGroup() throws Exception {
        ResultActions created = createGroup(aliceToken, "{\"name\":\"  12월 출하 예정  \"}")
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.name").value("12월 출하 예정"))
                .andExpect(jsonPath("$.priceType").value("RETAIL"))
                .andExpect(jsonPath("$.currency").value("KRW"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-10T12:00:00+09:00"))
                .andExpect(jsonPath("$.updatedAt").value("2026-12-10T12:00:00+09:00"))
                .andExpect(jsonPath("$.items", hasSize(0)));
        long groupId = id(created, "$.groupId");
        assertThat(created.andReturn().getResponse().getHeader("Location")).isEqualTo(API + "/" + groupId);

        listGroups(aliceToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.groups", hasSize(1)))
                .andExpect(jsonPath("$.groups[0].groupId").value(groupId))
                .andExpect(jsonPath("$.groups[0].itemCount").value(0))
                .andExpect(jsonPath("$.groups[0].nextShipDate").value(nullValue()))
                .andExpect(jsonPath("$.groups[0].summary.up").value(0))
                .andExpect(jsonPath("$.groups[0].summary.noPrice").value(0));
        // 다른 회원의 목록에는 나오지 않는다.
        listGroups(bobToken).andExpect(status().isOk()).andExpect(jsonPath("$.groups", hasSize(0)));
    }

    @Test
    @DisplayName("WG-2 항목 포함: 한 번에 저장, 기준가는 오늘 이전 최신 TRADED(MISSING·미래 행 무시), 상세는 출하일 오름차순")
    void createWithItemsChoosesBaseline() throws Exception {
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 5), "2000");
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 8), "2100.4");
        missing(REGION, CABBAGE, LocalDate.of(2026, 12, 9));
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 11), "9999"); // 미래 날짜 행은 기준·최신 어디에도 쓰지 않는다

        ResultActions created = createGroup(
                        aliceToken,
                        "{\"name\":\"12월 출하 예정\",\"items\":["
                                + itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 31), "2차") + ","
                                + itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 24), "  1차  ") + ","
                                + itemJson("3211", ONION, LocalDate.of(2026, 12, 24), "   ") + "]}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[*].shipDate", contains("2026-12-24", "2026-12-24", "2026-12-31")))
                .andExpect(jsonPath("$.items[0].item.itemId").value(CABBAGE))
                .andExpect(jsonPath("$.items[0].item.name").value("배추"))
                .andExpect(jsonPath("$.items[0].item.kind").value("가을"))
                .andExpect(jsonPath("$.items[0].item.grade").value("상품"))
                .andExpect(jsonPath("$.items[0].item.unit").value("1포기"))
                .andExpect(jsonPath("$.items[0].region.regionCode").value("3211"))
                .andExpect(jsonPath("$.items[0].region.name").value("춘천"))
                .andExpect(jsonPath("$.items[0].label").value("1차"))
                .andExpect(jsonPath("$.items[0].offered").value(true))
                .andExpect(jsonPath("$.items[0].shipDatePassed").value(false))
                .andExpect(jsonPath("$.items[0].actual.status").value("NO_NEW_OBSERVATION"))
                .andExpect(jsonPath("$.items[0].actual.base.date").value("2026-12-08"))
                .andExpect(jsonPath("$.items[0].actual.base.price").value(2100))
                .andExpect(jsonPath("$.items[0].actual.latest.date").value("2026-12-08"))
                .andExpect(jsonPath("$.items[0].actual.latest.price").value(2100))
                .andExpect(jsonPath("$.items[0].actual.changeAmount").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.changeRate").value(nullValue()))
                // 공백만인 메모는 null, 실측이 없는 계열은 NO_PRICE
                .andExpect(jsonPath("$.items[1].item.itemId").value(ONION))
                .andExpect(jsonPath("$.items[1].label").value(nullValue()))
                .andExpect(jsonPath("$.items[1].actual.status").value("NO_PRICE"))
                .andExpect(jsonPath("$.items[1].actual.base").value(nullValue()))
                .andExpect(jsonPath("$.items[1].actual.latest").value(nullValue()))
                .andExpect(jsonPath("$.items[2].label").value("2차"));
        long groupId = id(created, "$.groupId");

        Map<String, Object> stored = jdbc.queryForMap(
                "SELECT base_price, base_price_date, label FROM watch_item WHERE group_id = ? AND item_id = ?"
                        + " AND ship_date = '2026-12-24'",
                groupId,
                CABBAGE);
        assertThat((BigDecimal) stored.get("base_price")).isEqualByComparingTo("2100.4");
        assertThat(stored.get("base_price_date").toString()).isEqualTo("2026-12-08");
        assertThat(stored.get("label")).isEqualTo("1차");
        assertThat(jdbc.queryForObject(
                        "SELECT base_price IS NULL AND base_price_date IS NULL FROM watch_item WHERE item_id = ?",
                        Boolean.class,
                        ONION))
                .isTrue();

        listGroups(aliceToken)
                .andExpect(jsonPath("$.groups[0].itemCount").value(3))
                .andExpect(jsonPath("$.groups[0].nextShipDate").value("2026-12-24"))
                .andExpect(jsonPath("$.groups[0].summary.noNewObservation").value(2))
                .andExpect(jsonPath("$.groups[0].summary.noPrice").value(1));
    }

    @Test
    @DisplayName("CRUD 전 경로: 추가(WG-6) → 수정(WG-7, 기준가 유지) → 이름 변경(WG-4) → 제거(WG-8) → 삭제(WG-5)")
    void fullLifecycle() throws Exception {
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 9), "2100");
        long groupId = group(aliceToken, "12월 출하 예정");

        clock.advance(Duration.ofMinutes(5));
        ResultActions added = addItem(aliceToken, groupId, itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 24), "1차"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.shipDate").value("2026-12-24"))
                .andExpect(jsonPath("$.label").value("1차"))
                .andExpect(jsonPath("$.actual.base.price").value(2100))
                .andExpect(jsonPath("$.prediction.status").value("NOT_SUPPORTED"));
        long itemId = id(added, "$.watchItemId");
        assertThat(added.andReturn().getResponse().getHeader("Location"))
                .isEqualTo(API + "/" + groupId + "/items/" + itemId);
        // 항목 추가는 그룹의 updatedAt도 갱신한다.
        detail(aliceToken, groupId).andExpect(jsonPath("$.updatedAt").value("2026-12-10T12:05:00+09:00"));

        // 새 관측 뒤 출하일·메모를 바꿔도 기준가는 그대로다.
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 10), "2310");
        patchItem(aliceToken, groupId, itemId, "{\"shipDate\":\"2026-12-31\",\"label\":\"늦게\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipDate").value("2026-12-31"))
                .andExpect(jsonPath("$.label").value("늦게"))
                .andExpect(jsonPath("$.actual.status").value("UP"))
                .andExpect(jsonPath("$.actual.base.date").value("2026-12-09"))
                .andExpect(jsonPath("$.actual.base.price").value(2100))
                .andExpect(jsonPath("$.actual.latest.price").value(2310));
        assertThat(jdbc.queryForObject("SELECT base_price_date FROM watch_item WHERE id = ?", LocalDate.class, itemId))
                .isEqualTo(LocalDate.of(2026, 12, 9));
        // label만 보내면 출하일은 그대로, null은 메모 지우기
        patchItem(aliceToken, groupId, itemId, "{\"label\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipDate").value("2026-12-31"))
                .andExpect(jsonPath("$.label").value(nullValue()));

        rename(aliceToken, groupId, "{\"name\":\"1월 출하 예정\"}")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.name").value("1월 출하 예정"))
                .andExpect(jsonPath("$.items", hasSize(1)));

        removeItem(aliceToken, groupId, itemId)
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        detail(aliceToken, groupId).andExpect(jsonPath("$.items", hasSize(0)));
        expectError(removeItem(aliceToken, groupId, itemId), 404, "WATCH_ITEM_NOT_FOUND");

        deleteGroup(aliceToken, groupId).andExpect(status().isNoContent());
        expectError(detail(aliceToken, groupId), 404, "WATCH_GROUP_NOT_FOUND");
        assertThat(count("watch_group")).isZero();
    }

    @Test
    @DisplayName("소유권: 다른 회원의 그룹·항목은 조회·수정·삭제·항목 추가 모두 404이며 아무것도 바뀌지 않는다. 다른 그룹 경로의 항목도 404")
    void otherMembersResourcesAreHidden() throws Exception {
        long groupId = group(aliceToken, "앨리스 그룹");
        long otherGroup = group(aliceToken, "앨리스 두 번째");
        long itemId =
                id(addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY.plusDays(3), "메모")), "$.watchItemId");
        String item = itemJson("3211", ONION, TODAY.plusDays(3), null);

        expectError(detail(bobToken, groupId), 404, "WATCH_GROUP_NOT_FOUND");
        expectError(rename(bobToken, groupId, "{\"name\":\"뺏기\"}"), 404, "WATCH_GROUP_NOT_FOUND");
        expectError(deleteGroup(bobToken, groupId), 404, "WATCH_GROUP_NOT_FOUND");
        expectError(addItem(bobToken, groupId, item), 404, "WATCH_GROUP_NOT_FOUND");
        expectError(patchItem(bobToken, groupId, itemId, "{\"label\":\"x\"}"), 404, "WATCH_GROUP_NOT_FOUND");
        expectError(removeItem(bobToken, groupId, itemId), 404, "WATCH_GROUP_NOT_FOUND");
        // 내 다른 그룹 경로로 접근해도 항목은 없는 것과 같다.
        expectError(patchItem(aliceToken, otherGroup, itemId, "{\"label\":\"x\"}"), 404, "WATCH_ITEM_NOT_FOUND");
        expectError(removeItem(aliceToken, otherGroup, itemId), 404, "WATCH_ITEM_NOT_FOUND");
        expectError(patchItem(aliceToken, groupId, itemId + 999, "{\"label\":\"x\"}"), 404, "WATCH_ITEM_NOT_FOUND");
        expectError(detail(aliceToken, groupId + 999), 404, "WATCH_GROUP_NOT_FOUND");

        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.name").value("앨리스 그룹"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].label").value("메모"));
        assertThat(count("watch_group")).isEqualTo(2);
    }

    @Test
    @DisplayName("WG-5: 그룹과 그 항목만 지우고 내 다른 그룹·다른 회원 그룹은 그대로다")
    void deleteDoesNotTouchOtherGroups() throws Exception {
        long target = group(aliceToken, "지울 그룹");
        long keep = group(aliceToken, "남길 그룹");
        long bobs = group(bobToken, "지울 그룹");
        addItem(aliceToken, target, itemJson("3211", CABBAGE, TODAY.plusDays(1), null))
                .andExpect(status().isCreated());
        addItem(aliceToken, target, itemJson("3211", ONION, TODAY.plusDays(1), null))
                .andExpect(status().isCreated());
        addItem(aliceToken, keep, itemJson("3211", CABBAGE, TODAY.plusDays(1), null))
                .andExpect(status().isCreated());
        addItem(bobToken, bobs, itemJson("3211", CABBAGE, TODAY.plusDays(1), null))
                .andExpect(status().isCreated());

        deleteGroup(aliceToken, target).andExpect(status().isNoContent());

        assertThat(jdbc.queryForList("SELECT id FROM watch_group ORDER BY id", Long.class))
                .containsExactly(keep, bobs);
        assertThat(jdbc.queryForList("SELECT group_id FROM watch_item ORDER BY group_id", Long.class))
                .containsExactly(keep, bobs);
        detail(aliceToken, keep).andExpect(jsonPath("$.items", hasSize(1)));
        detail(bobToken, bobs).andExpect(jsonPath("$.items", hasSize(1)));
    }

    // ------------------------------------------------------------------ WG-2 트랜잭션

    @Test
    @DisplayName("WG-2 부분 실패: 두 번째 항목 저장이 실패하면 그룹과 첫 항목도 남지 않는다")
    void createRollsBackOnItemFailure() throws Exception {
        INSERT_ITEM_FAILURE.set(2);
        createGroup(
                        aliceToken,
                        "{\"name\":\"실패할 그룹\",\"items\":[" + itemJson("3211", CABBAGE, TODAY.plusDays(1), null) + ","
                                + itemJson("3211", ONION, TODAY.plusDays(1), null) + "]}")
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));

        assertThat(count("watch_group")).isZero();
        assertThat(count("watch_item")).isZero();
        listGroups(aliceToken).andExpect(jsonPath("$.groups", hasSize(0)));
    }

    @Test
    @DisplayName("WG-2 검증 실패: 항목 하나라도 카탈로그·중복 검사에 걸리면 그룹을 만들지 않는다")
    void createRejectsWholeRequest() throws Exception {
        String ok = itemJson("3211", CABBAGE, TODAY.plusDays(1), null);
        expectError(
                createGroup(
                        aliceToken,
                        "{\"name\":\"a\",\"items\":[" + ok + "," + itemJson("3211", UNOFFERED, TODAY, null) + "]}"),
                404,
                "ITEM_NOT_AVAILABLE_IN_REGION");
        expectError(
                createGroup(
                        aliceToken,
                        "{\"name\":\"a\",\"items\":[" + ok + "," + itemJson("0000", CABBAGE, TODAY, null) + "]}"),
                404,
                "REGION_NOT_FOUND");
        expectError(
                createGroup(aliceToken, "{\"name\":\"a\",\"items\":[" + itemJson("9103", CABBAGE, TODAY, null) + "]}"),
                404,
                "REGION_NOT_FOUND");
        expectError(
                createGroup(
                        aliceToken,
                        "{\"name\":\"a\",\"items\":[" + ok + "," + itemJson("3211", INACTIVE_ITEM, TODAY, null) + "]}"),
                404,
                "ITEM_NOT_FOUND");
        expectError(
                createGroup(aliceToken, "{\"name\":\"a\",\"items\":[" + ok + "," + ok + "]}"),
                409,
                "WATCH_ITEM_DUPLICATED");
        expectError(
                createGroup(
                        aliceToken, "{\"name\":\"a\",\"items\":[" + ok + ",{\"regionCode\":\"3211\",\"itemId\":1}]}"),
                400,
                "INVALID_INPUT");

        assertThat(count("watch_group")).isZero();
        assertThat(count("watch_item")).isZero();
    }

    // ------------------------------------------------------------------ 실측 상태

    @Test
    @DisplayName("NO_BASELINE: 등록 때 실측이 없으면 기준 없이 저장하고, 이후 실측이 생겨도 기준은 비운 채 최신가만 보인다")
    void noBaseline() throws Exception {
        long groupId = group(aliceToken, "그룹");
        long itemId = id(
                addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY.plusDays(7), null))
                        .andExpect(jsonPath("$.actual.status").value("NO_PRICE")),
                "$.watchItemId");
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 10), "2000.5");

        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[0].watchItemId").value(itemId))
                .andExpect(jsonPath("$.items[0].actual.status").value("NO_BASELINE"))
                .andExpect(jsonPath("$.items[0].actual.base").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.latest.date").value("2026-12-10"))
                .andExpect(jsonPath("$.items[0].actual.latest.price").value(2001))
                .andExpect(jsonPath("$.items[0].actual.changeAmount").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.changeRate").value(nullValue()));
        listGroups(aliceToken)
                .andExpect(jsonPath("$.groups[0].summary.noBaseline").value(1));
    }

    @Test
    @DisplayName("UP·DOWN·UNCHANGED: 새 관측일에 표시가(정수 원)로 비교, 변화율 소수 첫째 자리. 같은 표시가는 0과 0.0. 그 뒤 MISSING 행은 무시한다")
    void comparisons() throws Exception {
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 8), "2100");
        traded(REGION, ONION, LocalDate.of(2026, 12, 8), "2000");
        traded(OTHER_REGION, CABBAGE, LocalDate.of(2026, 12, 8), "2100.4");
        long groupId = group(aliceToken, "그룹");
        addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY.plusDays(1), null))
                .andExpect(status().isCreated());
        addItem(aliceToken, groupId, itemJson("3211", ONION, TODAY.plusDays(2), null))
                .andExpect(status().isCreated());
        addItem(aliceToken, groupId, itemJson("9102", CABBAGE, TODAY.plusDays(3), null))
                .andExpect(status().isCreated());

        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 9), "2310");
        missing(REGION, CABBAGE, LocalDate.of(2026, 12, 10)); // 비교에 쓰지 않는다
        traded(REGION, ONION, LocalDate.of(2026, 12, 10), "1900");
        traded(OTHER_REGION, CABBAGE, LocalDate.of(2026, 12, 10), "2099.6"); // 표시가 2100으로 같다

        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[0].actual.status").value("UP"))
                .andExpect(jsonPath("$.items[0].actual.base.price").value(2100))
                .andExpect(jsonPath("$.items[0].actual.latest.date").value("2026-12-09"))
                .andExpect(jsonPath("$.items[0].actual.latest.price").value(2310))
                .andExpect(jsonPath("$.items[0].actual.changeAmount").value(210))
                .andExpect(jsonPath("$.items[0].actual.changeRate").value(10.0))
                .andExpect(jsonPath("$.items[1].actual.status").value("DOWN"))
                .andExpect(jsonPath("$.items[1].actual.changeAmount").value(-100))
                .andExpect(jsonPath("$.items[1].actual.changeRate").value(-5.0))
                .andExpect(jsonPath("$.items[2].actual.status").value("UNCHANGED"))
                .andExpect(jsonPath("$.items[2].actual.base.price").value(2100))
                .andExpect(jsonPath("$.items[2].actual.latest.date").value("2026-12-10"))
                .andExpect(jsonPath("$.items[2].actual.latest.price").value(2100))
                .andExpect(jsonPath("$.items[2].actual.changeAmount").value(0))
                .andExpect(jsonPath("$.items[2].actual.changeRate").value(0.0));
        listGroups(aliceToken)
                .andExpect(jsonPath("$.groups[0].summary.up").value(1))
                .andExpect(jsonPath("$.groups[0].summary.down").value(1))
                .andExpect(jsonPath("$.groups[0].summary.unchanged").value(1))
                .andExpect(jsonPath("$.groups[0].summary.noNewObservation").value(0));
    }

    @Test
    @DisplayName("NO_NEW_OBSERVATION: 기준 관측일 뒤에 MISSING 행만 있으면 새 관측이 없다. 출하일이 지나면 shipDatePassed=true이고 가까운 출하일에서 빠진다")
    void noNewObservationAndPassedShipDate() throws Exception {
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 9), "2100");
        long groupId = group(aliceToken, "그룹");
        addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY, null)).andExpect(status().isCreated());
        missing(REGION, CABBAGE, LocalDate.of(2026, 12, 10));

        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[0].actual.status").value("NO_NEW_OBSERVATION"))
                .andExpect(jsonPath("$.items[0].actual.latest.date").value("2026-12-09"))
                .andExpect(jsonPath("$.items[0].shipDatePassed").value(false));
        listGroups(aliceToken).andExpect(jsonPath("$.groups[0].nextShipDate").value("2026-12-10"));

        clock.advance(Duration.ofDays(1));
        aliceToken = login("alice@example.com"); // access token(30분)이 만료됐다
        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[0].shipDatePassed").value(true));
        listGroups(aliceToken).andExpect(jsonPath("$.groups[0].nextShipDate").value(nullValue()));
    }

    @Test
    @DisplayName("offered: 카탈로그에서 비활성이 되어도 항목은 남고 offered=false다(조회·수정·삭제 가능)")
    void notOfferedAnymore() throws Exception {
        long groupId = group(aliceToken, "그룹");
        long itemId =
                id(addItem(aliceToken, groupId, itemJson("3211", ONION, TODAY.plusDays(1), null)), "$.watchItemId");
        jdbc.update("UPDATE price_item SET active = FALSE WHERE id = ?", ONION);

        detail(aliceToken, groupId).andExpect(jsonPath("$.items[0].offered").value(false));
        patchItem(aliceToken, groupId, itemId, "{\"label\":\"보관\"}").andExpect(status().isOk());
        removeItem(aliceToken, groupId, itemId).andExpect(status().isNoContent());
    }

    // ------------------------------------------------------------------ 예측

    @Test
    @DisplayName(
            "예측: 최신 SUCCEEDED 배치의 출하일 당일 점(AVAILABLE), 범위 안 빈 날(NO_DATA), 범위 밖(OUT_OF_RANGE), 배치 없음(NOT_SUPPORTED)")
    void predictionStates() throws Exception {
        long older = batch("b0", "2026-12-05", "SUCCEEDED", "2026-12-05T09:00:00");
        point(older, CABBAGE, REGION, "2026-12-22", INTERVAL, "1111");
        long batch = batch("b1", "2026-12-09", "SUCCEEDED", "2026-12-09T09:00:00");
        point(batch, CABBAGE, REGION, "2026-12-20", INTERVAL, "3000.5");
        point(batch, CABBAGE, REGION, "2026-12-24", INTERVAL, "3100.4");
        point(batch, CABBAGE, REGION, "2026-12-28", INTERVAL, "3200");
        // 다른 간격 라벨의 더 새 배치는 고르지 않는다.
        long weekly = batch("w1", "2026-12-10", "SUCCEEDED", "2026-12-10T09:00:00");
        point(weekly, CABBAGE, REGION, "2026-12-22", "TEST_WEEK", "9999");

        long groupId = group(aliceToken, "그룹");
        for (String body : List.of(
                itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 24), "당일"),
                itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 22), "빈 날"),
                itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 31), "범위 밖"),
                itemJson("3211", ONION, LocalDate.of(2026, 12, 24), "배치 없음"))) {
            addItem(aliceToken, groupId, body).andExpect(status().isCreated());
        }

        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[*].label", contains("빈 날", "당일", "배치 없음", "범위 밖")))
                .andExpect(jsonPath("$.items[0].prediction.status").value("NO_DATA"))
                .andExpect(jsonPath("$.items[0].prediction.baseDate").value("2026-12-09"))
                .andExpect(jsonPath("$.items[0].prediction.targetDate").value(nullValue()))
                .andExpect(jsonPath("$.items[0].prediction.price").value(nullValue()))
                .andExpect(jsonPath("$.items[0].prediction.modelVersion").value(nullValue()))
                .andExpect(jsonPath("$.items[1].prediction.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[1].prediction.baseDate").value("2026-12-09"))
                .andExpect(jsonPath("$.items[1].prediction.targetDate").value("2026-12-24"))
                .andExpect(jsonPath("$.items[1].prediction.price").value(3100))
                .andExpect(jsonPath("$.items[1].prediction.modelVersion").value("model-b1"))
                .andExpect(jsonPath("$.items[2].prediction.status").value("NOT_SUPPORTED"))
                .andExpect(jsonPath("$.items[2].prediction.baseDate").value(nullValue()))
                .andExpect(jsonPath("$.items[3].prediction.status").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.items[3].prediction.baseDate").value("2026-12-09"))
                .andExpect(jsonPath("$.items[3].prediction.price").value(nullValue()));
    }

    @Test
    @DisplayName("예측 표시 기한: 기준일이 오늘보다 7일 넘게 지난 최신 배치는 NOT_SUPPORTED(앞선 배치로 내려가지 않음), 7일째는 그대로 쓴다")
    void stalePrediction() throws Exception {
        long stale = batch("s1", "2026-12-02", "SUCCEEDED", "2026-12-02T09:00:00");
        point(stale, CABBAGE, REGION, "2026-12-24", INTERVAL, "3000");
        long groupId = group(aliceToken, "그룹");
        addItem(aliceToken, groupId, itemJson("3211", CABBAGE, LocalDate.of(2026, 12, 24), null))
                .andExpect(jsonPath("$.prediction.status").value("NOT_SUPPORTED"));

        long fresh = batch("s2", "2026-12-03", "SUCCEEDED", "2026-12-03T09:00:00");
        point(fresh, CABBAGE, REGION, "2026-12-24", INTERVAL, "3050");
        detail(aliceToken, groupId)
                .andExpect(jsonPath("$.items[0].prediction.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[0].prediction.price").value(3050));
    }

    // ------------------------------------------------------------------ 검증·제한

    @Test
    @DisplayName("400 INVALID_INPUT: 이름 길이·형식, 출하일 범위·형식, 메모 길이, itemId 형식, items 31개, WG-7 빈 본문")
    void validation() throws Exception {
        long groupId = group(aliceToken, "그룹");
        String thirty = "가".repeat(30);
        createGroup(aliceToken, "{\"name\":\"  " + thirty + "  \"}").andExpect(status().isCreated());
        for (String body : List.of(
                "{}",
                "{\"name\":\"   \"}",
                "{\"name\":\"" + thirty + "가\"}",
                "{\"name\":12}",
                "{\"name\":\"x\",\"items\":{}}",
                "{\"name\":\"x\",\"items\":[1]}")) {
            expectError(createGroup(aliceToken, body), 400, "INVALID_INPUT");
        }
        StringBuilder many = new StringBuilder("{\"name\":\"많음\",\"items\":[");
        for (int i = 0; i < 31; i++) {
            many.append(i == 0 ? "" : ",").append(itemJson("3211", CABBAGE, TODAY.plusDays(i), null));
        }
        createGroup(aliceToken, many.append("]}").toString())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("items"));
        expectError(rename(aliceToken, groupId, "{\"name\":\"\"}"), 400, "INVALID_INPUT");

        for (String body : List.of(
                itemJson("3211", CABBAGE, TODAY.minusDays(1), null),
                itemJson("3211", CABBAGE, TODAY.plusDays(366), null),
                itemJson("3211", CABBAGE, TODAY, "가".repeat(21)),
                "{\"regionCode\":\"3211\",\"itemId\":1,\"shipDate\":\"2026-02-30\"}",
                "{\"regionCode\":\"3211\",\"itemId\":1,\"shipDate\":\"20261224\"}",
                "{\"regionCode\":\"3211\",\"itemId\":\"1\",\"shipDate\":\"2026-12-24\"}",
                "{\"regionCode\":\"3211\",\"itemId\":1.0,\"shipDate\":\"2026-12-24\"}",
                "{\"regionCode\":\"3211\",\"itemId\":0,\"shipDate\":\"2026-12-24\"}",
                "{\"regionCode\":\" \",\"itemId\":1,\"shipDate\":\"2026-12-24\"}",
                "{\"itemId\":1,\"shipDate\":\"2026-12-24\"}")) {
            expectError(addItem(aliceToken, groupId, body), 400, "INVALID_INPUT");
        }
        addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY.plusDays(365), "가".repeat(20)))
                .andExpect(status().isCreated());
        addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY, null)).andExpect(status().isCreated());
        long itemId = jdbc.queryForObject("SELECT id FROM watch_item WHERE ship_date = ?", Long.class, TODAY);

        expectError(patchItem(aliceToken, groupId, itemId, "{}"), 400, "INVALID_INPUT");
        expectError(patchItem(aliceToken, groupId, itemId, "{\"shipDate\":null}"), 400, "INVALID_INPUT");
        expectError(
                patchItem(aliceToken, groupId, itemId, "{\"shipDate\":\"" + TODAY.minusDays(1) + "\"}"),
                400,
                "INVALID_INPUT");
        expectError(patchItem(aliceToken, groupId, itemId, "{\"label\":5}"), 400, "INVALID_INPUT");
        assertThat(count("watch_item")).isEqualTo(2);
    }

    @Test
    @DisplayName("409: 같은 이름(대소문자 구분)·같은 항목·개수 제한(그룹 20, 항목 30)")
    void conflicts() throws Exception {
        long groupId = group(aliceToken, "Dec");
        group(aliceToken, "dec"); // 대소문자가 다르면 다른 이름
        expectError(createGroup(aliceToken, "{\"name\":\" Dec \"}"), 409, "WATCH_GROUP_NAME_DUPLICATED");
        expectError(rename(aliceToken, groupId, "{\"name\":\"dec\"}"), 409, "WATCH_GROUP_NAME_DUPLICATED");
        rename(aliceToken, groupId, "{\"name\":\"Dec\"}").andExpect(status().isOk()); // 자기 이름 그대로는 성공
        group(bobToken, "Dec"); // 다른 회원은 같은 이름을 쓸 수 있다

        String item = itemJson("3211", CABBAGE, TODAY.plusDays(1), null);
        addItem(aliceToken, groupId, item).andExpect(status().isCreated());
        long second =
                id(addItem(aliceToken, groupId, itemJson("3211", CABBAGE, TODAY.plusDays(2), "2차")), "$.watchItemId");
        expectError(addItem(aliceToken, groupId, item), 409, "WATCH_ITEM_DUPLICATED");
        expectError(
                patchItem(aliceToken, groupId, second, "{\"shipDate\":\"" + TODAY.plusDays(1) + "\"}"),
                409,
                "WATCH_ITEM_DUPLICATED");

        // 항목 30개 제한
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 12, 0);
        for (int i = 3; i <= 30; i++) {
            jdbc.update(
                    "INSERT INTO watch_item (group_id, region_id, item_id, ship_date, label, base_price, base_price_date,"
                            + " created_at, updated_at) VALUES (?, ?, ?, ?, NULL, NULL, NULL, ?, ?)",
                    groupId,
                    REGION,
                    CABBAGE,
                    TODAY.plusDays(i),
                    now,
                    now);
        }
        expectError(
                addItem(aliceToken, groupId, itemJson("3211", ONION, TODAY, null)), 409, "WATCH_ITEM_LIMIT_EXCEEDED");

        // 그룹 20개 제한(지금 2개)
        for (int i = 0; i < 18; i++) {
            jdbc.update(
                    "INSERT INTO watch_group (member_id, name, created_at, updated_at) VALUES (?, ?, ?, ?)",
                    alice,
                    "채움" + i,
                    now,
                    now);
        }
        expectError(createGroup(aliceToken, "{\"name\":\"스물한째\"}"), 409, "WATCH_GROUP_LIMIT_EXCEEDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM watch_group WHERE member_id = ?", Integer.class, alice))
                .isEqualTo(20);
    }

    @Test
    @DisplayName("동시 이름 변경: 두 그룹을 같은 이름으로 동시에 바꾸면 하나만 성공하고 나머지는 409(유일 키 위반도 같은 코드)")
    void concurrentRename() throws Exception {
        long first = group(aliceToken, "첫째");
        long second = group(aliceToken, "둘째");
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<ResultActions>> futures = new ArrayList<>();
            for (long target : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return rename(aliceToken, target, "{\"name\":\"같은 이름\"}");
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            List<String> bodies = new ArrayList<>();
            for (Future<ResultActions> future : futures) {
                var response = future.get(60, TimeUnit.SECONDS).andReturn().getResponse();
                statuses.add(response.getStatus());
                bodies.add(response.getContentAsString());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(bodies).anyMatch(body -> body.contains("WATCH_GROUP_NAME_DUPLICATED"));
        } finally {
            pool.shutdownNow();
        }
        List<String> names = jdbc.queryForList("SELECT name FROM watch_group WHERE member_id = ?", String.class, alice);
        assertThat(names).hasSize(2).contains("같은 이름");
        assertThat(names).containsAnyOf("첫째", "둘째");
    }

    @Test
    @DisplayName("WG-1 정렬: updatedAt 내림차순, 같으면 groupId 내림차순")
    void listOrder() throws Exception {
        long a = group(aliceToken, "A");
        long b = group(aliceToken, "B");
        clock.advance(Duration.ofMinutes(1));
        long c = group(aliceToken, "C");
        clock.advance(Duration.ofMinutes(1));
        rename(aliceToken, a, "{\"name\":\"A2\"}").andExpect(status().isOk());

        listGroups(aliceToken)
                .andExpect(jsonPath("$.groups[*].groupId", contains((int) a, (int) c, (int) b)))
                .andExpect(jsonPath("$.groups[*].name", containsInAnyOrder("A2", "B", "C")));
    }

    @Test
    @DisplayName("경로 형식 오류는 400이고, 지원하지 않는 메서드는 405다")
    void pathAndMethod() throws Exception {
        expectError(call(get(API + "/abc"), aliceToken), 400, "INVALID_INPUT");
        expectError(call(delete(API), aliceToken), 405, "METHOD_NOT_ALLOWED");
        expectError(json(patch(API), aliceToken, "{}"), 405, "METHOD_NOT_ALLOWED");
        expectError(call(post(API).contentType("text/plain").content("x"), aliceToken), 415, "UNSUPPORTED_MEDIA_TYPE");
    }

    private long batch(String key, String baseDate, String state, String generatedAt) {
        jdbc.update(
                "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, generated_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, NOW(6), NOW(6))",
                key,
                LocalDate.parse(baseDate),
                "model-" + key,
                state,
                generatedAt == null ? null : LocalDateTime.parse(generatedAt));
        return jdbc.queryForObject("SELECT id FROM price_prediction_batch WHERE batch_key = ?", Long.class, key);
    }

    private void point(long batch, long item, long region, String date, String interval, String price) {
        jdbc.update(
                "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date, prediction_interval,"
                        + " predicted_price, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW(6))",
                batch,
                item,
                region,
                LocalDate.parse(date),
                interval,
                new BigDecimal(price));
    }
}

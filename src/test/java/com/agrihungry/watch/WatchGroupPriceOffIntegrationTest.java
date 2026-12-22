package com.agrihungry.watch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClockConfig;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 가격 조회 기능을 켜지 않은 서버(기본값, 운영 I-4와 같은 꺼짐)에서 출하 관찰이 어떻게 동작하는지 본다(계약 6·7·8장): 그룹 CRUD·출하일 수정·삭제는 동작하고, 항목 추가(WG-6과
 * 항목이 있는 WG-2)만 503 {@code PRICE_API_UNAVAILABLE}이며 아무것도 저장하지 않는다. 시세는 {@code UNAVAILABLE}, 요약은 {@code null}, 예측은 {@code DISABLED}다.
 * DB에 실측이 있어도 시세를 내보내지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
// 이 클래스는 시드 가격 카탈로그 행을 지우므로, 같은 설정의 다른 테스트와 캐시된 컨텍스트(DB)를 나누지 않게 고유 속성을 둔다.
@SpringBootTest(properties = "agrihungry.test.isolated-context=watch-price-off")
class WatchGroupPriceOffIntegrationTest extends AbstractWatchIntegrationTest {

    @Test
    @DisplayName("그룹 CRUD는 동작하고 요약은 null이다")
    void groupCrudWorks() throws Exception {
        long groupId = group(aliceToken, "12월 출하 예정");
        listGroups(aliceToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[0].itemCount").value(0))
                .andExpect(jsonPath("$.groups[0].summary").value(nullValue()));
        rename(aliceToken, groupId, "{\"name\":\"1월 출하 예정\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("1월 출하 예정"))
                .andExpect(jsonPath("$.priceType").value("RETAIL"));
        deleteGroup(aliceToken, groupId).andExpect(status().isNoContent());
        assertThat(count("watch_group")).isZero();
    }

    @Test
    @DisplayName("항목 추가만 503 PRICE_API_UNAVAILABLE: WG-6, 항목이 있는 WG-2(그룹도 만들지 않음). 소유하지 않은 그룹은 404가 먼저다")
    void addingItemsIsUnavailable() throws Exception {
        long groupId = group(aliceToken, "그룹");
        String item = itemJson("3211", CABBAGE, TODAY.plusDays(3), null);
        expectError(addItem(aliceToken, groupId, item), 503, "PRICE_API_UNAVAILABLE");
        expectError(
                createGroup(aliceToken, "{\"name\":\"항목 포함\",\"items\":[" + item + "]}"), 503, "PRICE_API_UNAVAILABLE");
        expectError(addItem(bobToken, groupId, item), 404, "WATCH_GROUP_NOT_FOUND");
        assertThat(count("watch_item")).isZero();
        assertThat(count("watch_group")).isEqualTo(1);
        // 항목 없는 그룹 생성은 그대로 된다.
        createGroup(aliceToken, "{\"name\":\"빈 그룹\",\"items\":[]}").andExpect(status().isCreated());
    }

    @Test
    @DisplayName("저장된 항목: 시세 UNAVAILABLE(DB 실측이 있어도), 예측 DISABLED, offered=null(판단 불가). 출하일 수정·제거는 동작하고 기준가는 그대로다")
    void storedItemsWithoutPrices() throws Exception {
        long groupId = group(aliceToken, "그룹");
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 9), "2100");
        traded(REGION, CABBAGE, LocalDate.of(2026, 12, 10), "2310");
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 12, 0);
        jdbc.update(
                "INSERT INTO watch_item (group_id, region_id, item_id, ship_date, label, base_price, base_price_date,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, '1차', ?, ?, ?, ?)",
                groupId,
                REGION,
                CABBAGE,
                LocalDate.of(2026, 12, 24),
                new BigDecimal("2100"),
                LocalDate.of(2026, 12, 9),
                now,
                now);
        long itemId = jdbc.queryForObject("SELECT id FROM watch_item", Long.class);

        detail(aliceToken, groupId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].item.name").value("배추"))
                .andExpect(jsonPath("$.items[0].region.regionCode").value("3211"))
                // 계약 v1.1: 가격 기능이 꺼져 판단할 수 없으면 키는 있고 값은 null이다(생략·false가 아니다).
                .andExpect(jsonPath("$.items[0]", hasKey("offered")))
                .andExpect(jsonPath("$.items[0].offered").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.items[0].actual.base").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.latest").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.changeAmount").value(nullValue()))
                .andExpect(jsonPath("$.items[0].actual.changeRate").value(nullValue()))
                .andExpect(jsonPath("$.items[0].prediction.status").value("DISABLED"))
                .andExpect(jsonPath("$.items[0].prediction.baseDate").value(nullValue()));
        listGroups(aliceToken)
                .andExpect(jsonPath("$.groups[0].itemCount").value(1))
                .andExpect(jsonPath("$.groups[0].nextShipDate").value("2026-12-24"))
                .andExpect(jsonPath("$.groups[0].summary").value(nullValue()));

        patchItem(aliceToken, groupId, itemId, "{\"shipDate\":\"2026-12-31\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipDate").value("2026-12-31"))
                .andExpect(jsonPath("$.label").value("1차"))
                .andExpect(jsonPath("$.actual.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$", hasKey("offered")))
                .andExpect(jsonPath("$.offered").value(nullValue()));
        assertThat(jdbc.queryForObject("SELECT base_price_date FROM watch_item WHERE id = ?", LocalDate.class, itemId))
                .isEqualTo(LocalDate.of(2026, 12, 9));

        removeItem(aliceToken, groupId, itemId).andExpect(status().isNoContent());
        assertThat(count("watch_item")).isZero();
    }
}

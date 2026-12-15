package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** DB 없이 매퍼 XML을 읽는다: 결과 매핑이 record 생성자와 맞고, 모든 메서드에 문장이 있고, 동적 SQL이 평가되는지. SQL 실행은 통합 테스트가 본다. */
class SubscriptionMapperXmlTest {

    private static final String RESOURCE = "mapper/subscription/SubscriptionMapper.xml";

    private static Configuration load() throws IOException {
        Configuration configuration = new Configuration();
        try (InputStream xml = Resources.getResourceAsStream(RESOURCE)) {
            new XMLMapperBuilder(xml, configuration, RESOURCE, configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    @Test
    @DisplayName("매퍼의 모든 메서드에 문장이 있다")
    void everyMethodHasStatement() throws IOException {
        Configuration configuration = load();

        assertThat(Arrays.stream(SubscriptionMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isDefault() && !method.isSynthetic()))
                .allSatisfy(method -> assertThat(
                                configuration.hasStatement(SubscriptionMapper.class.getName() + "." + method.getName()))
                        .as(method.getName())
                        .isTrue());
    }

    @Test
    @DisplayName("fail은 카드 거절이면 failure_kind를 비우고 아니면 갈래를 적는다")
    void failWritesKind() throws IOException {
        var statement = load().getMappedStatement(SubscriptionMapper.class.getName() + ".fail");

        assertThat(statement.getBoundSql(Map.of("kind", FailureKind.CARD)).getSql())
                .satisfies(sql -> assertThat(sql.replaceAll("\\s+", " ")).contains("failure_kind = NULL"));
        assertThat(statement.getBoundSql(Map.of("kind", FailureKind.MERCHANT)).getSql())
                .satisfies(sql -> assertThat(sql.replaceAll("\\s+", " ")).contains("failure_kind = ?"));
    }
}

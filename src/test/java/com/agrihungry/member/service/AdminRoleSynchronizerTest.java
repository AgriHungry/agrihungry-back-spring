package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.member.config.AdminProperties;
import com.agrihungry.member.mapper.AdminRoleMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 관리자 맞추기(SCRUM-112)의 판단: 빈 설정은 무변경, 승격·강등, 미가입 이메일. DB 없는 단위 테스트(DB 동작은 통합 테스트가 본다). */
class AdminRoleSynchronizerTest {

    /** 호출을 기록하는 가짜 매퍼. 가입한 활성 이메일 집합을 들고 있다. */
    private static final class FakeMapper implements AdminRoleMapper {
        final Set<String> signedUp;
        final List<String> calls = new ArrayList<>();
        int promoted;
        int demoted;
        Collection<String> lastEmails;

        FakeMapper(Set<String> signedUp) {
            this.signedUp = signedUp;
        }

        @Override
        public long selectCountActiveByEmails(Collection<String> emails) {
            calls.add("count");
            return emails.stream().filter(signedUp::contains).count();
        }

        @Override
        public int updatePromote(Collection<String> emails, LocalDateTime now) {
            calls.add("promote");
            lastEmails = emails;
            return promoted;
        }

        @Override
        public int demoteAdminsNotIn(Collection<String> emails, LocalDateTime now) {
            calls.add("demote");
            return demoted;
        }
    }

    private static AdminRoleSynchronizer synchronizer(String emails, FakeMapper mapper) {
        TransactionTemplate tx =
                new TransactionTemplate(new org.springframework.transaction.PlatformTransactionManager() {
                    @Override
                    public TransactionStatus getTransaction(TransactionDefinition definition) {
                        return new SimpleTransactionStatus();
                    }

                    @Override
                    public void commit(TransactionStatus status) {}

                    @Override
                    public void rollback(TransactionStatus status) {}
                });
        return new AdminRoleSynchronizer(
                new AdminProperties(emails),
                mapper,
                tx,
                Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ClockConfig.KST));
    }

    @Test
    @DisplayName("설정이 비어 있으면(기본·공백·쉼표뿐) 아무것도 바꾸지 않고 DB도 읽지 않는다")
    void emptyConfigChangesNothing() {
        for (String value : new String[] {"", "   ", " , ,", null}) {
            FakeMapper mapper = new FakeMapper(Set.of("a@example.com"));

            var result = synchronizer(value, mapper).synchronize();

            assertThat(result.applied()).as("값 [%s]", value).isFalse();
            assertThat(mapper.calls).isEmpty();
        }
    }

    @Test
    @DisplayName("이메일은 가입·로그인과 같게 정규화한다(앞뒤 공백 제거·소문자), 빈 항목·중복은 버린다")
    void normalizesEmails() {
        Set<String> normalized =
                new AdminProperties(" Admin@Example.COM , admin@example.com,,boss@example.com ").normalizedEmails();

        assertThat(normalized).containsExactly("admin@example.com", "boss@example.com");
    }

    @Test
    @DisplayName("값이 있으면 목록의 활성 회원을 승격하고 목록에 없는 ADMIN을 강등하며 건수를 돌려준다")
    void promotesAndDemotes() {
        FakeMapper mapper = new FakeMapper(Set.of("admin@example.com"));
        mapper.promoted = 1;
        mapper.demoted = 2;

        var result = synchronizer("Admin@example.com", mapper).synchronize();

        assertThat(result.applied()).isTrue();
        assertThat(mapper.calls).containsExactly("count", "promote", "demote");
        assertThat(new LinkedHashSet<>(mapper.lastEmails)).containsExactly("admin@example.com");
        assertThat(result.promoted()).isEqualTo(1);
        assertThat(result.demoted()).isEqualTo(2);
        assertThat(result.missing()).isZero();
    }

    @Test
    @DisplayName("아직 가입하지 않은 이메일은 건너뛰고 건수만 센다")
    void countsNotSignedUp() {
        FakeMapper mapper = new FakeMapper(Set.of("admin@example.com"));

        var result = synchronizer("admin@example.com, nobody@example.com, other@example.com", mapper)
                .synchronize();

        assertThat(result.listed()).isEqualTo(3);
        assertThat(result.found()).isEqualTo(1);
        assertThat(result.missing()).isEqualTo(2);
    }

    @Test
    @DisplayName("미가입 이메일이 있으면 INFO가 아니라 WARN으로 건수만 남기고(이메일 원문 없음), 모두 가입했으면 WARN이 없다")
    void warnsAboutNotSignedUpWithoutLeakingEmails() {
        Logger logger = (Logger) LoggerFactory.getLogger(AdminRoleSynchronizer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            synchronizer("admin@example.com", new FakeMapper(Set.of("admin@example.com")))
                    .synchronize();
            assertThat(appender.list).extracting(ILoggingEvent::getLevel).doesNotContain(Level.WARN);

            appender.list.clear();
            synchronizer(
                            "admin@example.com, secret-nobody@example.com, other@example.com",
                            new FakeMapper(Set.of("admin@example.com")))
                    .synchronize();

            List<ILoggingEvent> warns = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .toList();
            assertThat(warns).hasSize(1);
            String message = warns.get(0).getFormattedMessage();
            assertThat(message)
                    .contains("2 email(s)")
                    .contains("signs up first")
                    .contains("becomes ADMIN");
            assertThat(message).doesNotContain("secret-nobody").doesNotContain("@");
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage))
                    .noneMatch(text -> text.contains("secret-nobody") || text.contains("other@example.com"));
        } finally {
            logger.detachAppender(appender);
        }
    }
}

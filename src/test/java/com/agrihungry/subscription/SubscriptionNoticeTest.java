package com.agrihungry.subscription;

import static com.agrihungry.subscription.support.SubscriptionFixture.MEMBER;
import static com.agrihungry.subscription.support.SubscriptionFixture.TERMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.mail.PasswordResetMailer;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper.Notice;
import com.agrihungry.subscription.support.NoticeMailer.Sent;
import com.agrihungry.subscription.support.SubscriptionFixture;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 결제 실패 안내 메일(계약 4.1.2). 메모리 매퍼 + 가짜 결제사 + 메일 대역. 안내 행의 SQL은 {@code SubscriptionIntegrationTest}가 본다. */
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionNoticeTest {

    /** 구독 시작 2026-12-11 10:00(KST). */
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 10, 0);

    private static final LocalDateTime FIRST_END = LocalDateTime.of(2027, 1, 11, 10, 0);

    private final SubscriptionFixture fx = new SubscriptionFixture();

    private void subscribe(String authKey) {
        fx.service.start(MEMBER, authKey, TERMS);
    }

    /** 첫 기간이 끝난 직후로 옮긴다. */
    private void toFirstPeriodEnd() {
        fx.clock.advance(Duration.between(START, FIRST_END));
    }

    private List<Notice> notices() {
        return List.copyOf(fx.mapper.notices.values());
    }

    @Test
    @DisplayName("갱신이 처음 거절되면 PAST_DUE 안내 한 통: 금액·카드 끝자리·재시도 시각·이용 기간·관리 링크, 비밀 값 없음")
    void firstDeclineSendsOneMail(CapturedOutput output) {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        assertThat(fx.mail.sent).singleElement().satisfies(mail -> {
            assertThat(mail.email()).isEqualTo(InMemorySubscriptionMapper.emailOf(MEMBER));
            assertThat(mail.subject()).isEqualTo("[agrimate] agrimate 플러스 정기 결제에 실패했습니다");
            assertThat(mail.text())
                    .contains("agrimate 플러스 정기 결제(990원)가 카드사에서 승인되지 않았습니다.")
                    .contains("결제 카드: 끝자리 789*")
                    .contains("다시 결제하는 때: 2027년 1월 12일 10:00")
                    .contains("플러스를 이용할 수 있는 기간: 2027년 1월 14일 10:00까지")
                    .contains("구독 관리: https://agrimate.example/subscription/manage")
                    .contains("지금은 테스트 결제로 운영하며 실제로 청구되지 않습니다.")
                    .contains("카드 번호나 비밀번호를 묻지 않습니다")
                    .doesNotContain("sub-", "fake-", "agm_", "billing");
        });
        assertThat(notices()).singleElement().satisfies(n -> {
            assertThat(n.kind).isEqualTo("PAYMENT_FAILED");
            assertThat(n.sequenceNo).isEqualTo(2);
            assertThat(n.status).isEqualTo("SENT");
            assertThat(n.resultCode).isEqualTo("ACCEPTED");
        });
        assertThat(output).doesNotContain(InMemorySubscriptionMapper.emailOf(MEMBER));

        fx.clock.advance(Duration.ofMinutes(30));
        fx.cycle.runOnce();
        assertThat(fx.mail.sent).hasSize(1);
    }

    @Test
    @DisplayName("첫 재시도 거절은 메일이 없고, 마지막 재시도까지 거절돼 끝나면 종료 안내 한 통")
    void retryDeclinesThenEndedMail() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();
        assertThat(fx.mail.sent).hasSize(1);

        fx.clock.advance(Duration.ofDays(2));
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("PAYMENT_FAILED");
        assertThat(fx.mail.sent)
                .extracting(Sent::subject)
                .containsExactly("[agrimate] agrimate 플러스 정기 결제에 실패했습니다", "[agrimate] agrimate 플러스 구독이 끝났습니다");
        assertThat(fx.mail.sent.get(1).text())
                .contains(
                        "다시 시도한 뒤에도 승인되지 않아 구독이 끝났습니다",
                        "무료 이용 한도",
                        "구독 관리: https://",
                        "지금은 테스트 결제로 운영하며 실제로 청구되지 않습니다.");
        assertThat(notices())
                .extracting(n -> n.kind + "/" + n.status + "/" + n.sequenceNo)
                .containsExactly("PAYMENT_FAILED/SENT/2", "ENDED_PAYMENT_FAILED/SENT/2");
    }

    @Test
    @DisplayName("회원 탓이 아닌 실패(가맹점·원인 모름)와 첫 결제 거절은 안내를 만들지 않는다")
    void noNoticeForMerchantOrFirstPayment() {
        subscribe("fake-renew-merchant");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");

        SubscriptionFixture first = new SubscriptionFixture();
        assertThatThrownBy(() -> first.service.start(MEMBER, "fake-pay-decline", TERMS))
                .isInstanceOf(BusinessException.class);
        first.cycle.runOnce();

        assertThat(fx.mapper.notices).isEmpty();
        assertThat(first.mapper.notices).isEmpty();
        assertThat(fx.mail.sent).isEmpty();
        assertThat(first.mail.sent).isEmpty();
    }

    @Test
    @DisplayName("메일 발송이 꺼져 있으면 안내 행만 SKIPPED(MAIL_OFF)로 남고 다시 보지 않는다")
    void mailOff() {
        fx.mail.available = false;
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        fx.mail.available = true;
        fx.clock.advance(Duration.ofMinutes(30));
        fx.cycle.runOnce();

        assertThat(fx.mail.sent).isEmpty();
        assertThat(notices()).singleElement().satisfies(n -> {
            assertThat(n.status).isEqualTo("SKIPPED");
            assertThat(n.resultCode).isEqualTo("MAIL_OFF");
        });
    }

    @Test
    @DisplayName("전달되지 않은 것이 확실하면 10분 뒤 다시 보내고, 상한(3번)에 이르면 ERROR와 함께 그만둔다")
    void notDeliveredRetriesThenGivesUp(CapturedOutput output) {
        fx.mail.failure = new PasswordResetMailer.NotDeliveredException();
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        assertThat(notices()).singleElement().satisfies(n -> {
            assertThat(n.status).isEqualTo("PENDING");
            assertThat(n.attempts).isEqualTo(1);
        });

        fx.clock.advance(Duration.ofMinutes(9));
        fx.cycle.runOnce();
        assertThat(notices().getFirst().attempts).isEqualTo(1);

        fx.clock.advance(Duration.ofMinutes(1));
        fx.cycle.runOnce();
        fx.clock.advance(Duration.ofMinutes(10));
        fx.cycle.runOnce();

        assertThat(notices()).singleElement().satisfies(n -> {
            assertThat(n.status).isEqualTo("FAILED");
            assertThat(n.resultCode).isEqualTo("NOT_DELIVERED");
        });
        assertThat(output).contains("subscription notice gave up; not delivered.");

        fx.mail.failure = null;
        fx.clock.advance(Duration.ofMinutes(10));
        fx.cycle.runOnce();
        assertThat(fx.mail.sent).isEmpty();
    }

    @Test
    @DisplayName("전달 실패 뒤 다시 보내기 전에 카드를 바꿔 결제됐으면 보내지 않는다(STATE_CHANGED)")
    void recoveredBeforeRetrySkips() {
        fx.mail.failure = new PasswordResetMailer.NotDeliveredException();
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        fx.mapper.onlySubscription().status = "ACTIVE";
        fx.mail.failure = null;
        fx.clock.advance(Duration.ofMinutes(10));
        fx.cycle.runOnce();

        assertThat(fx.mail.sent).isEmpty();
        assertThat(notices().getFirst().resultCode).isEqualTo("STATE_CHANGED");
    }

    @Test
    @DisplayName("받았는지 모르는 발송은 다시 보내지 않는다(SENT·OUTCOME_UNKNOWN)")
    void unknownOutcomeIsNotResent() {
        fx.mail.failure = new IllegalStateException("socket closed after DATA");
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        fx.mail.failure = null;
        fx.clock.advance(Duration.ofMinutes(30));
        fx.cycle.runOnce();

        assertThat(fx.mail.sent).isEmpty();
        assertThat(notices()).singleElement().satisfies(n -> {
            assertThat(n.status).isEqualTo("SENT");
            assertThat(n.resultCode).isEqualTo("OUTCOME_UNKNOWN");
        });
    }

    @Test
    @DisplayName("탈퇴한 회원에게는 보내지 않는다(MEMBER_INACTIVE), 하루 넘게 못 보낸 안내도 보내지 않는다(STALE)")
    void inactiveMemberAndStale() {
        fx.mapper.memberStatus.put(MEMBER, "WITHDRAWN");
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        assertThat(notices().getFirst().resultCode).isEqualTo("MEMBER_INACTIVE");

        SubscriptionFixture late = new SubscriptionFixture();
        late.mail.failure = new PasswordResetMailer.NotDeliveredException();
        late.service.start(MEMBER, "fake-renew-decline", TERMS);
        late.clock.advance(Duration.between(START, FIRST_END));
        late.cycle.runOnce();
        late.mail.failure = null;
        late.clock.advance(Duration.ofDays(1));
        late.cycle.runOnce();

        assertThat(late.mail.sent).isEmpty();
        assertThat(late.mapper.notices.values())
                .singleElement()
                .satisfies(n -> assertThat(n.resultCode).isEqualTo("STALE"));
        assertThat(fx.mail.sent).isEmpty();
    }

    @Test
    @DisplayName("설정 가격을 올려도 결제 실패 안내의 금액은 청구한 금액이다")
    void mailShowsChargedAmount() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();

        fx.cycleWithAmount(1_990).runOnce();

        assertThat(fx.mail.sent)
                .singleElement()
                .satisfies(
                        mail -> assertThat(mail.text()).contains("정기 결제(990원)").doesNotContain("1,990"));
    }

    @Test
    @DisplayName("링크 주소를 비우면 계정 메뉴의 구독 관리로 안내한다. 카드 끝자리를 모르면 '등록한 카드'")
    void composeWithoutLinkOrCard() {
        SubscriptionFixture plain = new SubscriptionFixture("");
        plain.service.start(MEMBER, "fake-renew-decline", TERMS);
        plain.mapper.methods.values().forEach(m -> m.last4 = null);
        plain.clock.advance(Duration.between(START, FIRST_END));
        plain.cycle.runOnce();

        assertThat(plain.mail.sent)
                .singleElement()
                .satisfies(mail -> assertThat(mail.text())
                        .contains("결제 카드: 등록한 카드")
                        .contains("계정 메뉴의 ‘구독 관리’에서 확인할 수 있습니다.")
                        .doesNotContain("구독 관리: "));
    }
}

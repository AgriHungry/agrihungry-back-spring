package com.agrihungry.subscription.service;

import com.agrihungry.auth.mail.PasswordResetMailer;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.domain.NoticeKind;
import com.agrihungry.subscription.domain.NoticeResult;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.NoticeRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.NoticeTarget;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제 실패 안내 메일(계약 4.1.2). 결제 결과를 적는 트랜잭션이 안내 행을 남기고({@link SubscriptionLedger}), 주기 처리가 가져간 행을 {@link #deliver}로 보낸다.
 *
 * <p>보내기 직전에 지금 값을 읽어 보낼지 정하고 문구를 만든다. 안내를 만든 뒤 카드를 바꿔 결제됐거나 해지·탈퇴했으면 보내지 않는다. 메일은 트랜잭션 밖에서 보내고 결과만 짧은 트랜잭션으로
 * 적는다. 받았는지 모르는 발송은 두 번 보내지 않으려고 다시 보내지 않는다. 보낸 뒤 결과를 적기 전에 멈추면 임대가 끝난 뒤 한 번 더 갈 수 있다.
 *
 * <p>로그에는 안내 ID와 결과만 남긴다. 메일 주소·카드 값은 남기지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionNotices {

    static final String SUBJECT_PREFIX = "[agrimate] ";

    private static final String FOOTER =
            "지금은 테스트 결제로 운영하며 실제로 청구되지 않습니다.\n" + "이 메일은 카드 번호나 비밀번호를 묻지 않습니다. 그런 요청을 받으면 응답하지 마세요.\n";

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm", Locale.KOREAN);

    private final SubscriptionProperties properties;
    private final SubscriptionMapper mapper;
    private final PasswordResetMailer mailer;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** 메일 한 통의 제목과 본문(평문). */
    record Mail(String subject, String text) {}

    /**
     * 가져간 안내 하나를 보내거나 건너뛴다. 트랜잭션 밖에서 부른다.
     *
     * @return 메일 서버에 넘기지 못했거나 받았는지 모른다(이 실행에서는 더 보내지 않는다)
     */
    boolean deliver(NoticeRow notice) {
        Optional<NoticeTarget> found = tx.execute(status -> mapper.noticeTarget(notice.subscriptionId()));
        NoticeTarget target = found == null ? null : found.orElse(null);
        NoticeResult skip = skipReason(notice, target, SubscriptionTimes.now(clock));
        if (skip != null) {
            finish(notice, skip);
            return false;
        }
        int amount = tx.execute(status ->
                mapper.renewalAmount(notice.subscriptionId(), properties.plan().amount()));
        Mail mail = compose(notice.type(), target, amount);
        try {
            mailer.sendNotice(target.email(), mail.subject(), mail.text());
        } catch (PasswordResetMailer.NotDeliveredException e) {
            notDelivered(notice);
            return true;
        } catch (RuntimeException e) {
            finish(notice, NoticeResult.OUTCOME_UNKNOWN);
            log.warn(
                    "subscription notice outcome unknown; not resending. noticeId={} cause={}",
                    notice.id(),
                    e.getClass().getSimpleName());
            return true;
        }
        finish(notice, NoticeResult.ACCEPTED);
        return false;
    }

    /** 보내지 않을 이유. 보내야 하면 {@code null}. */
    private NoticeResult skipReason(NoticeRow notice, NoticeTarget target, LocalDateTime now) {
        if (!mailer.isAvailable()) {
            return NoticeResult.MAIL_OFF;
        }
        if (!notice.createdAt().plus(properties.notice().maxAge()).isAfter(now)) {
            return NoticeResult.STALE;
        }
        if (target == null) {
            return NoticeResult.STATE_CHANGED;
        }
        if (!"ACTIVE".equals(target.memberStatus())
                || target.email() == null
                || target.email().isBlank()) {
            return NoticeResult.MEMBER_INACTIVE;
        }
        boolean stillTrue = switch (notice.type()) {
            case PAYMENT_FAILED -> "PAST_DUE".equals(target.subscriptionStatus()) && !target.cancelScheduled();
            case ENDED_PAYMENT_FAILED ->
                "EXPIRED".equals(target.subscriptionStatus())
                        && "PAYMENT_FAILED".equals(target.endReason())
                        && !target.otherLive();
        };
        return stillTrue ? null : NoticeResult.STATE_CHANGED;
    }

    private void notDelivered(NoticeRow notice) {
        int attempts = notice.attempts() + 1;
        if (attempts >= properties.notice().maxAttempts()) {
            finish(notice, NoticeResult.NOT_DELIVERED);
            log.error("subscription notice gave up; not delivered. noticeId={} attempts={}", notice.id(), attempts);
            return;
        }
        tx.executeWithoutResult(status -> {
            LocalDateTime now = SubscriptionTimes.now(clock);
            mapper.retryNotice(notice.id(), now.plus(properties.notice().retryDelay()), now);
        });
        log.warn("subscription notice not delivered; will retry. noticeId={} attempts={}", notice.id(), attempts);
    }

    private void finish(NoticeRow notice, NoticeResult result) {
        tx.executeWithoutResult(status ->
                mapper.finishNotice(notice.id(), result.status(), result.name(), SubscriptionTimes.now(clock)));
    }

    // ---------------------------------------------------------------- 문구

    /**
     * 지금 값으로 메일을 만든다. 카드는 결제사가 가려 보낸 끝자리만 쓴다.
     *
     * @param amount 이 구독의 갱신 금액({@link SubscriptionMapper#renewalAmount})
     */
    Mail compose(NoticeKind kind, NoticeTarget target, int amount) {
        String plan = properties.plan().name();
        return switch (kind) {
            case PAYMENT_FAILED ->
                new Mail(SUBJECT_PREFIX + plan + " 정기 결제에 실패했습니다", """
                    %s 정기 결제(%,d원)가 카드사에서 승인되지 않았습니다.

                    결제 카드: %s
                    %s플러스를 이용할 수 있는 기간: %s까지

                    카드의 한도와 유효기간을 확인하거나, 구독 관리에서 결제 카드를 바꿔 주세요.
                    카드를 바꾸면 다시 결제할 때 새 카드로 결제합니다. 이용할 수 있는 기간이 끝날 때까지 결제되지 않으면 구독이 끝납니다.

                    %s

                    %s""".formatted(
                                plan,
                                amount,
                                card(target.cardLast4()),
                                target.nextBillingAt() == null
                                        ? ""
                                        : "다시 결제하는 때: " + WHEN.format(target.nextBillingAt()) + "\n",
                                target.benefitUntil() == null ? "-" : WHEN.format(target.benefitUntil()),
                                manage(),
                                FOOTER));
            case ENDED_PAYMENT_FAILED ->
                new Mail(SUBJECT_PREFIX + plan + " 구독이 끝났습니다", """
                    %s 정기 결제가 다시 시도한 뒤에도 승인되지 않아 구독이 끝났습니다.

                    지금부터는 무료 이용 한도가 적용됩니다. 등록했던 카드의 자동 결제 정보는 결제사에서 지웁니다.
                    다시 이용하려면 카드를 등록하고 새로 시작해 주세요.

                    %s

                    %s""".formatted(plan, manage(), FOOTER));
        };
    }

    private static String card(String last4) {
        return last4 == null || last4.isBlank() ? "등록한 카드" : "끝자리 " + last4;
    }

    private String manage() {
        String url = properties.notice().manageUrl();
        return url.isEmpty() ? "agrimate에 로그인한 뒤 계정 메뉴의 ‘구독 관리’에서 확인할 수 있습니다." : "구독 관리: " + url;
    }
}

package com.agrihungry.subscription.service;

import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.BillingMethodRow;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 삭제 필요 표시가 있는 빌링키를 결제사에서 지운다. 한 번만 시도하고 실패하면 표시를 남긴다(재시도는 BE-2). 트랜잭션 밖에서 부르며, 탈퇴처럼 동기화만 켜진 범위에서도 불리므로
 * 매퍼 호출은 짧은 트랜잭션으로 감싼다(docs/db/mybatis.md 9.1).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class BillingKeyDeletion {

    private final SubscriptionMapper mapper;
    private final BillingKeyCipher cipher;
    private final PaymentGateway gateway;
    private final TransactionTemplate tx;
    private final Clock clock;

    public void deleteNow(long memberId) {
        try {
            List<BillingMethodRow> pending = tx.execute(status -> mapper.pendingDeletions(memberId));
            pending.forEach(this::delete);
        } catch (RuntimeException e) {
            log.warn(
                    "billing key deletion failed. memberId={} cause={}",
                    memberId,
                    e.getClass().getSimpleName());
        }
    }

    private void delete(BillingMethodRow row) {
        GatewayResult<Void> result = gateway.deleteBillingKey(cipher.decrypt(row.memberId(), row.billingKeyCipher()));
        if (result instanceof GatewayResult.Success<Void>) {
            tx.executeWithoutResult(status -> mapper.markDeleted(row.id(), SubscriptionTimes.now(clock)));
        } else {
            log.warn("billing key not deleted yet. billingMethodId={}", row.id());
        }
    }
}

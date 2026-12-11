package com.agrihungry.subscription.service;

import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 회원 탈퇴가 부르는 구독 정리. 스위치와 무관하게 DB는 정리한다(켰을 때 만든 구독이 끈 뒤에 남지 않게). 결제사 호출은 켜져 있을 때만 하며 자동 환불은 하지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SubscriptionWithdrawal {

    private final SubscriptionMapper mapper;
    private final ObjectProvider<BillingKeyDeletion> deletion;

    /** 탈퇴 트랜잭션 안(회원 행 잠금 뒤)에서 부른다. DB 쓰기만 한다(교착이면 다시 실행된다). */
    public void record(long memberId, LocalDateTime now) {
        mapper.findLive(memberId).ifPresent(live -> mapper.end(live.id(), EndReason.WITHDRAWN.name(), now));
        mapper.billingMethodsInUse(memberId).forEach(id -> mapper.requestDeletion(id, now));
    }

    /** 커밋 뒤에 부른다. 한 번 시도하고 실패하면 삭제 필요 표시가 남는다. 던지지 않는다. */
    public void deleteBillingKeysNow(long memberId) {
        deletion.ifAvailable(keys -> keys.deleteNow(memberId));
    }
}

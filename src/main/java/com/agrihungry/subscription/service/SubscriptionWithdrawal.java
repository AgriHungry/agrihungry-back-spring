package com.agrihungry.subscription.service;

import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 회원 탈퇴가 부르는 구독 정리. 스위치와 무관하게 DB는 정리한다(켰을 때 만든 구독이 끈 뒤에 남지 않게). 결제사는 부르지 않는다: 빌링키는 삭제 필요 표시만 남기고 주기 처리가
 * 지운다({@code SubscriptionCycle}, 켜져 있을 때만). 이미 승인된 결제는 환불하지 않으며, 결과를 모르던 결제가 승인으로 확인되면 주기 처리가 환불한다.
 */
@Component
@RequiredArgsConstructor
public class SubscriptionWithdrawal {

    private final SubscriptionMapper mapper;

    /** 탈퇴 트랜잭션 안(회원 행 잠금 뒤)에서 부른다. DB 쓰기만 한다(교착이면 다시 실행된다). */
    public void record(long memberId, LocalDateTime now) {
        mapper.findLive(memberId).ifPresent(live -> mapper.end(live.id(), EndReason.WITHDRAWN.name(), now));
        mapper.billingMethodsInUse(memberId).forEach(id -> mapper.requestDeletion(id, now));
    }
}

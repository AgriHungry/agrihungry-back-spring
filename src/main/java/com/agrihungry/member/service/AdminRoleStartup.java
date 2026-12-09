package com.agrihungry.member.service;

import com.agrihungry.global.config.ConditionalOnServiceInstance;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 서비스 인스턴스가 기동할 때 한 번 관리자 역할을 맞춘다(SCRUM-112). 가격 적재 전용 실행({@link ConditionalOnServiceInstance})에서는 만들지 않는다. 실패해도 기동은 막지 않고
 * 오류만 남긴다: 다음 기동에서 다시 맞춘다.
 */
@Slf4j
@Component
@ConditionalOnServiceInstance
@RequiredArgsConstructor
public class AdminRoleStartup implements ApplicationRunner {

    private final AdminRoleSynchronizer synchronizer;

    @Override
    public void run(ApplicationArguments args) {
        try {
            synchronizer.synchronize();
        } catch (RuntimeException e) {
            log.error("admin role synchronization failed; roles unchanged until next start", e);
        }
    }
}

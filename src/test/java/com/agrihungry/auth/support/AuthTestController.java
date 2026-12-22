package com.agrihungry.auth.support;

import com.agrihungry.auth.security.AuthenticatedMember;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 이후 작업이 쓸 ‘보호’·‘선택 인증’·‘권한’ 메커니즘을 검증하기 위한 테스트 전용 컨트롤러(메서드 보안 프록시를 위해 public). */
@RestController
@RequestMapping("/api/v1/test-auth")
public class AuthTestController {

    @GetMapping("/protected")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> protectedEndpoint(@AuthenticationPrincipal AuthenticatedMember member) {
        return Map.of("memberId", member.memberId(), "sessionId", member.sessionId());
    }

    @GetMapping("/optional")
    public Map<String, Object> optional(@AuthenticationPrincipal AuthenticatedMember member) {
        return Map.of("authenticated", member != null, "memberId", member == null ? 0L : member.memberId());
    }

    @GetMapping("/admin")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> admin() {
        return Map.of("ok", true);
    }
}

package com.agrihungry.member.config;

import com.agrihungry.member.domain.MemberInputPolicy;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 관리자 지정 설정(SCRUM-112). 환경 변수 {@code ADMIN_EMAILS}(쉼표 구분)로 넣는다. 기본값은 빈 값이며, 비어 있으면 기동 때 아무것도 바꾸지 않는다. 값이 있으면
 * {@code AdminRoleSynchronizer}가 기동할 때 한 번 회원의 역할을 이 목록에 맞춘다.
 *
 * @param emails 쉼표로 구분한 관리자 이메일. 비교는 가입·로그인과 같은 정규화({@link MemberInputPolicy#normalizeEmail})를 따른다
 */
@ConfigurationProperties(prefix = "app.admin")
public record AdminProperties(@DefaultValue("") String emails) {

    public AdminProperties {
        emails = emails == null ? "" : emails;
    }

    /** 정규화한 이메일(앞뒤 공백 제거·소문자). 빈 항목과 중복은 버린다. 비어 있으면 관리자 맞추기를 하지 않는다. */
    public Set<String> normalizedEmails() {
        Set<String> result = new LinkedHashSet<>();
        Arrays.stream(emails.split(","))
                .map(MemberInputPolicy::normalizeEmail)
                .filter(email -> !email.isEmpty())
                .forEach(result::add);
        return result;
    }
}

package com.agrihungry.member.service;

import com.agrihungry.member.config.AdminProperties;
import com.agrihungry.member.mapper.AdminRoleMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 설정({@code app.admin.emails}, 환경 변수 {@code ADMIN_EMAILS})의 이메일 목록에 회원 역할을 맞춘다(SCRUM-112). 서비스 인스턴스가 기동할 때 한 번
 * {@link AdminRoleStartup}이 부른다.
 *
 * <ul>
 *   <li>목록이 비어 있으면 아무것도 바꾸지 않는다(기본). 이때 DB도 읽지 않는다.
 *   <li>목록에 있는 이메일을 가진 <b>활성</b> 회원은 ADMIN, 목록에 없는 ADMIN은 USER로 바꾼다. 한 트랜잭션이다.
 *   <li>아직 가입하지 않은 이메일은 건너뛴다. 로그에는 이메일 원문 없이 건수만 WARN으로 남긴다. 가입 때 이메일 소유를 확인하지 않으므로 그 이메일로 먼저 가입한 사람이 다음 기동 때 관리자가 된다.
 *       운영 규칙: 이미 가입돼 있고 팀이 소유한 계정의 이메일만 넣고, 그 계정이 탈퇴하면 목록에서 먼저 뺀다.
 * </ul>
 *
 * 역할은 요청마다 DB에서 읽으므로(AccessAuthenticator) 바뀐 역할은 기존 access token으로 다음 요청부터 적용된다. 재로그인은 필요 없다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminRoleSynchronizer {

    /** @param applied 목록이 비어 있어 건너뛰었으면 {@code false} */
    public record Result(boolean applied, int listed, int found, int promoted, int demoted) {

        public int missing() {
            return listed - found;
        }

        static Result skipped() {
            return new Result(false, 0, 0, 0, 0);
        }
    }

    private final AdminProperties properties;
    private final AdminRoleMapper roles;
    private final TransactionTemplate tx;
    private final Clock clock;

    public Result synchronize() {
        Set<String> emails = properties.normalizedEmails();
        if (emails.isEmpty()) {
            return Result.skipped();
        }
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        Result result = tx.execute(status -> {
            int found = (int) roles.countActiveByEmails(emails);
            int promoted = roles.promote(emails, now);
            int demoted = roles.demoteAdminsNotIn(emails, now);
            return new Result(true, emails.size(), found, promoted, demoted);
        });
        log.info(
                "admin roles synchronized. listed={} found={} notSignedUp={} promoted={} demoted={}",
                result.listed(),
                result.found(),
                result.missing(),
                result.promoted(),
                result.demoted());
        if (result.missing() > 0) {
            // 가입 때 이메일 소유를 확인하지 않는다. 가입하지 않은 이메일은 그 이메일로 먼저 가입한 사람이 다음 기동 때 관리자가 된다. 이메일 원문은 남기지 않는다.
            log.warn(
                    "admin email list has {} email(s) not signed up yet: whoever signs up first with them becomes ADMIN"
                            + " at the next startup. Keep only emails of existing team-owned accounts in ADMIN_EMAILS.",
                    result.missing());
        }
        return result;
    }
}

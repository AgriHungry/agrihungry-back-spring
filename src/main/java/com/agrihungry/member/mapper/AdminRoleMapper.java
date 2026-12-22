package com.agrihungry.member.mapper;

import java.time.LocalDateTime;
import java.util.Collection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 기동 시 관리자 역할 맞추기 SQL(SCRUM-112). 이메일은 호출자가 정규화해서 넘긴다. 비교는 UNIQUE 인덱스가 걸린 {@code active_email}(활성 회원만 값)로 한다. SQL은
 * {@code mapper/member/AdminRoleMapper.xml}.
 */
@Mapper
public interface AdminRoleMapper {

    /** 목록의 이메일을 가진 활성 회원 수. 빈 목록이면 조회하지 않고 0이다. */
    default long countActiveByEmails(Collection<String> emails) {
        return emails.isEmpty() ? 0 : selectCountActiveByEmails(emails);
    }

    /** {@link #countActiveByEmails} 전용. 직접 부르지 않는다. */
    long selectCountActiveByEmails(@Param("emails") Collection<String> emails);

    /** 목록의 이메일을 가진 활성 회원 중 ADMIN이 아닌 회원을 ADMIN으로 바꾼다. 빈 목록이면 바꾸지 않는다. @return 바뀐 행 수 */
    default int promote(Collection<String> emails, LocalDateTime now) {
        return emails.isEmpty() ? 0 : updatePromote(emails, now);
    }

    /** {@link #promote} 전용. 직접 부르지 않는다. */
    int updatePromote(@Param("emails") Collection<String> emails, @Param("now") LocalDateTime now);

    /** 목록에 없는(또는 활성 이메일이 없는 탈퇴) ADMIN을 USER로 바꾼다. 빈 목록이면 호출하지 않는다. @return 바뀐 행 수 */
    int demoteAdminsNotIn(@Param("emails") Collection<String> emails, @Param("now") LocalDateTime now);
}

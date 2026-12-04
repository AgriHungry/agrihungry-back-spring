package com.agrihungry.member.service;

import java.sql.SQLException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/** 가입 쓰기의 MySQL 중복 오류에서 위반한 UNIQUE 인덱스 이름을 꺼낸다. 이메일 가입(A-3)과 소셜 가입(A-9)이 함께 쓴다. */
final class DuplicateKeys {

    static final String ACTIVE_EMAIL = "uk_member_active_email";
    static final String ACTIVE_NICKNAME = "uk_member_active_nickname";
    static final String ACTIVE_SOCIAL_IDENTITY = "uk_social_account_provider_active_subject";

    private static final int MYSQL_DUPLICATE_ENTRY = 1062;
    /** MySQL 중복 오류의 {@code for key 'table.index'}에서 인덱스 이름만 꺼낸다. */
    private static final Pattern DUPLICATE_KEY = Pattern.compile("for key '(?:[^'.]*\\.)?([^']+)'");

    private DuplicateKeys() {}

    /** @return 중복 오류(1062)일 때의 인덱스 이름. 다른 무결성 오류이거나 이름을 알 수 없으면 빈 값 */
    static Optional<String> violatedKey(DataIntegrityViolationException e) {
        boolean duplicateEntry = false;
        String constraint = null;
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ConstraintViolationException cve && cve.getConstraintName() != null) {
                constraint = keyName(cve.getConstraintName());
            }
            if (t instanceof SQLException sql && sql.getErrorCode() == MYSQL_DUPLICATE_ENTRY) {
                duplicateEntry = true;
                if (constraint == null && sql.getMessage() != null) {
                    Matcher m = DUPLICATE_KEY.matcher(sql.getMessage());
                    constraint = m.find() ? m.group(1) : null;
                }
            }
        }
        return duplicateEntry ? Optional.ofNullable(constraint) : Optional.empty();
    }

    private static String keyName(String constraintName) {
        return constraintName.substring(constraintName.lastIndexOf('.') + 1);
    }
}

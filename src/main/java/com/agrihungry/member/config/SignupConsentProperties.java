package com.agrihungry.member.config;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 가입 동의 문서 버전 설정(SCRUM-21, Notion D02). 시크릿은 없다.
 *
 * <p>코드와 기본 설정은 어떤 버전도 승인된 것으로 두지 않는다. 문서 묶음의 원문 승인·게시·시행이 확인된 뒤에 운영 설정으로 값을 넣는다.
 *
 * @param documentVersion 현재 승인·게시된 가입 문서 묶음 버전. 비어 있으면 승인 버전이 없다.
 * @param documentVersionRequired {@code true}면 버전 없는 가입을 거부한다. 승인 버전 없이 켜면 기동을 거부한다.
 */
@ConfigurationProperties(prefix = "app.signup-consent")
public record SignupConsentProperties(String documentVersion, boolean documentVersionRequired) {

    /** {@code member_signup_consent.document_version}(ascii, 32자)에 그대로 담을 수 있는 형식. */
    private static final Pattern VERSION_FORMAT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    public SignupConsentProperties {
        if (documentVersion == null || documentVersion.isBlank()) {
            documentVersion = null;
        } else if (!VERSION_FORMAT.matcher(documentVersion).matches()) {
            throw new IllegalArgumentException(
                    "app.signup-consent.document-version은 영문·숫자로 시작하는 32자 이하의 영문·숫자·'.'·'_'·'-'여야 합니다.");
        }
        if (documentVersionRequired && documentVersion == null) {
            throw new IllegalArgumentException(
                    "app.signup-consent.document-version-required=true에는 app.signup-consent.document-version이 필요합니다.");
        }
    }

    /**
     * 가입 요청의 문서 버전을 확인해 저장할 값을 돌려준다.
     *
     * @param submitted 가입 화면이 보여 줬다고 보낸 버전. 필드가 없거나 JSON {@code null}이면 {@code null}.
     * @return 승인 버전과 정확히 같으면 그 값, 보내지 않았고 필수가 아니면 {@code null}(확인 불가). 서버가 대신 채우지 않는다.
     * @throws BusinessException {@code TERMS_VERSION_MISMATCH}: 필수인데 없거나, 보낸 값이 승인 버전과 다르거나, 승인 버전이 없는데 값을 보냈다.
     */
    public String verify(String submitted) {
        if (submitted == null) {
            if (documentVersionRequired) {
                throw new BusinessException(ErrorCode.TERMS_VERSION_MISMATCH);
            }
            return null;
        }
        if (!submitted.equals(documentVersion)) {
            throw new BusinessException(ErrorCode.TERMS_VERSION_MISMATCH);
        }
        return documentVersion;
    }
}

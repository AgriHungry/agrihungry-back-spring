package com.agrihungry.global.exception;

import java.net.URI;
import java.util.List;
import org.springframework.http.ProblemDetail;

/**
 * RFC 9457 ProblemDetail 생성 규칙을 한곳에 둔다. 컨트롤러 예외 처리와 Security 필터 오류 응답이 같은 형식을 쓴다.
 *
 * <pre>{"type","title","status","detail","instance","code","errors"?}</pre>
 */
public final class ProblemDetails {

    public static final String CODE = "code";
    public static final String ERRORS = "errors";
    private static final URI ABOUT_BLANK = URI.create("about:blank");

    private ProblemDetails() {}

    public static ProblemDetail of(ErrorCode errorCode, String detail, String instance) {
        return of(errorCode, detail, instance, List.of());
    }

    public static ProblemDetail of(ErrorCode errorCode, String detail, String instance, List<FieldErrorDetail> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                errorCode.getStatus(), detail != null ? detail : errorCode.getMessage());
        // Spring 7은 type 기본값을 생략하므로 명세(35 v2) 예시대로 about:blank를 명시한다.
        problem.setType(ABOUT_BLANK);
        problem.setTitle(errorCode.getStatus().getReasonPhrase());
        if (instance != null) {
            problem.setInstance(URI.create(instance));
        }
        problem.setProperty(CODE, errorCode.name());
        if (!errors.isEmpty()) {
            problem.setProperty(ERRORS, errors);
        }
        return problem;
    }
}

package com.agrihungry.auth.security;

import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.ProblemDetails;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 메서드 보안({@code @PreAuthorize})의 거부는 컨트롤러 안에서 던져지므로 GlobalExceptionHandler의 500으로 새지 않도록 먼저 가로챈다. 비로그인이면 401(기록된 사유),
 * 로그인했는데 권한이 없으면 403 {@code AUTH_FORBIDDEN}이다.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuthExceptionAdvice {

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException e, HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        ErrorCode code = authenticated ? ErrorCode.AUTH_FORBIDDEN : AuthFailures.from(request);
        ProblemDetail problem = ProblemDetails.of(code, null, request.getRequestURI());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(problem.getStatus());
        if (code.getStatus() == HttpStatus.UNAUTHORIZED) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return response.body(problem);
    }
}

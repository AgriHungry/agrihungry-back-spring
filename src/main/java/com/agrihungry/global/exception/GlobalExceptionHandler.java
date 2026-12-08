package com.agrihungry.global.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 모든 API 오류를 ProblemDetail + {@code code} 형식으로 응답한다. (41-5 에러 응답, 35 API 명세 v2 §0·§7)
 *
 * <p>Spring MVC 기본 예외는 {@link ResponseEntityExceptionHandler}가 잡고, {@link #handleExceptionInternal}에서 같은 형식으로
 * 바꾼다. 도메인 예외는 {@link BusinessException}, 처리하지 못한 예외는 500 {@code INTERNAL_ERROR}로 응답하며 내부 정보는 노출하지 않는다.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final String TYPE_MISMATCH_MESSAGE = "값의 형식이 올바르지 않습니다.";

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ProblemDetail> handleBusiness(BusinessException e, HttpServletRequest request) {
        ErrorCode code = e.getErrorCode();
        if (code.getStatus().is5xxServerError()) {
            log.error("business error. code={}", code, e);
        }
        ProblemDetail problem = e instanceof InvalidRequestException invalid
                ? ProblemDetails.of(code, e.getMessage(), request.getRequestURI(), invalid.getErrors())
                : ProblemDetails.of(code, e.getMessage(), request.getRequestURI());
        if (e instanceof RateLimitExceededException limited) {
            return ResponseEntity.status(problem.getStatus())
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(limited.getRetryAfterSeconds()))
                    .body(problem);
        }
        return respond(problem);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException e, HttpServletRequest request) {
        List<FieldErrorDetail> errors = e.getConstraintViolations().stream()
                .map(v -> new FieldErrorDetail(lastNode(v.getPropertyPath().toString()), v.getMessage()))
                .toList();
        return respond(ProblemDetails.of(ErrorCode.INVALID_INPUT, null, request.getRequestURI(), errors));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception e, HttpServletRequest request) {
        log.error("unhandled exception. path={}", request.getRequestURI(), e);
        return respond(ProblemDetails.of(ErrorCode.INTERNAL_ERROR, null, request.getRequestURI()));
    }

    /** {@code @Valid} 요청 본문·{@code @ModelAttribute}(페이지 파라미터 등) 검증 실패. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return problemResponse(
                ProblemDetails.of(ErrorCode.INVALID_INPUT, null, path(request), fieldErrors(ex.getBindingResult())),
                headers);
    }

    /** {@code @RequestParam}·{@code @PathVariable}에 붙인 제약 조건의 메서드 검증 실패. */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldErrorDetail> errors = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> new FieldErrorDetail(
                                result.getMethodParameter().getParameterName(), error.getDefaultMessage())))
                .toList();
        return problemResponse(ProblemDetails.of(ErrorCode.INVALID_INPUT, null, path(request), errors), headers);
    }

    /*
     * multipart 파싱 오류. multipart를 받는 API(프로필·게시글 이미지 업로드, AI 사진 코칭)는 모두 이미지를 받으므로 이미지 오류 코드로 응답한다. 새 multipart API가 생기면 경로별로 나눈다.
     */

    /** 컨테이너 multipart 한도({@code spring.servlet.multipart.*}) 초과. 애플리케이션 검증({@code app.image.max-bytes})과 같은 413. */
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(
            MaxUploadSizeExceededException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return problemResponse(ProblemDetails.of(ErrorCode.IMAGE_TOO_LARGE, null, path(request)), headers);
    }

    /** 깨진 multipart 요청(경계 누락 등). 크기 초과({@link MaxUploadSizeExceededException})는 위에서 더 구체적으로 처리된다. */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ProblemDetail> handleMultipart(MultipartException e, HttpServletRequest request) {
        return respond(ProblemDetails.of(ErrorCode.INVALID_IMAGE, null, request.getRequestURI()));
    }

    /** 나머지 Spring MVC 기본 예외(405, 415, 타입 불일치, 필수 파라미터 누락, 본문 파싱 실패 등)를 공통 형식으로 맞춘다. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ErrorCode code = toErrorCode(statusCode);
        if (code == ErrorCode.INTERNAL_ERROR) {
            log.error("spring mvc error. status={}", statusCode.value(), ex);
        }
        return problemResponse(ProblemDetails.of(code, null, path(request)), headers);
    }

    private static ErrorCode toErrorCode(HttpStatusCode status) {
        return switch (HttpStatus.resolve(status.value())) {
            case BAD_REQUEST -> ErrorCode.INVALID_INPUT;
            case NOT_FOUND -> ErrorCode.RESOURCE_NOT_FOUND;
            case METHOD_NOT_ALLOWED -> ErrorCode.METHOD_NOT_ALLOWED;
            case NOT_ACCEPTABLE -> ErrorCode.NOT_ACCEPTABLE;
            case UNSUPPORTED_MEDIA_TYPE -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            case null, default -> status.is4xxClientError() ? ErrorCode.INVALID_INPUT : ErrorCode.INTERNAL_ERROR;
        };
    }

    private static List<FieldErrorDetail> fieldErrors(BindingResult bindingResult) {
        Stream<FieldErrorDetail> fields =
                bindingResult.getFieldErrors().stream().map(GlobalExceptionHandler::toDetail);
        Stream<FieldErrorDetail> globals = bindingResult.getGlobalErrors().stream()
                .map(error -> new FieldErrorDetail(error.getObjectName(), error.getDefaultMessage()));
        return Stream.concat(fields, globals).toList();
    }

    private static FieldErrorDetail toDetail(FieldError error) {
        // 타입 변환 실패(page=abc 등)는 내부 변환 메시지 대신 고정 문구로 응답한다.
        String message = error.isBindingFailure() ? TYPE_MISMATCH_MESSAGE : error.getDefaultMessage();
        return new FieldErrorDetail(error.getField(), message);
    }

    private static String lastNode(String propertyPath) {
        int index = propertyPath.lastIndexOf('.');
        return index < 0 ? propertyPath : propertyPath.substring(index + 1);
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet
                ? servlet.getRequest().getRequestURI()
                : null;
    }

    private static ResponseEntity<ProblemDetail> respond(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus()).body(problem);
    }

    private static ResponseEntity<Object> problemResponse(ProblemDetail problem, HttpHeaders headers) {
        return ResponseEntity.status(problem.getStatus()).headers(headers).body(problem);
    }
}

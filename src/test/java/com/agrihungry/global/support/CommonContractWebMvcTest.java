package com.agrihungry.global.support;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

// 공통 응답·오류 계약만 검증하는 슬라이스 테스트다. Spring Security 기본 체인(W08 도입)은 끄고, 인증 동작은 auth 통합 테스트가 검증한다.
@WebMvcTest(controllers = CommonContractTestController.class)
@AutoConfigureMockMvc(addFilters = false)
class CommonContractWebMvcTest {

    private static final String BASE = "/api/v1/test-contract";

    @Autowired
    private MockMvc mockMvc;

    @Nested
    @DisplayName("페이지 번호 목록")
    class Pages {

        @Test
        @DisplayName("page·size를 생략하면 page=1, size=20으로 응답한다")
        void pages_defaults_returnsFirstPage() throws Exception {
            mockMvc.perform(get(BASE + "/pages"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page").value(1))
                    .andExpect(jsonPath("$.size").value(20))
                    .andExpect(jsonPath("$.totalElements").value(45))
                    .andExpect(jsonPath("$.totalPages").value(3))
                    .andExpect(jsonPath("$.content", hasSize(20)))
                    .andExpect(jsonPath("$.content[0].id").value(45));
        }

        @Test
        @DisplayName("page=3은 1부터 센 세 번째 페이지를 돌려준다")
        void pages_thirdPage_returnsRemaining() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("page", "3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page").value(3))
                    .andExpect(jsonPath("$.content", hasSize(5)))
                    .andExpect(jsonPath("$.content[0].id").value(5));
        }

        @Test
        @DisplayName("범위를 벗어난 유효한 페이지는 200과 빈 content를 돌려준다")
        void pages_outOfRange_returnsEmptyContent() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("page", "99"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page").value(99))
                    .andExpect(jsonPath("$.content", hasSize(0)))
                    .andExpect(jsonPath("$.totalElements").value(45));
        }

        @Test
        @DisplayName("page=0은 400 INVALID_INPUT으로 거부한다")
        void pages_zero_rejected() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("page", "0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("page"))
                    .andExpect(jsonPath("$.errors[0].message").value("page는 1 이상이어야 합니다."));
        }

        @Test
        @DisplayName("음수 page는 400 INVALID_INPUT으로 거부한다")
        void pages_negative_rejected() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("page", "-1"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }

        @Test
        @DisplayName("size는 100까지 허용하고 101부터 거부한다")
        void pages_sizeLimit() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("size", "100"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.size").value(100));
            mockMvc.perform(get(BASE + "/pages").param("size", "101"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("size"));
        }

        @Test
        @DisplayName("숫자가 아닌 page는 내부 변환 메시지 없이 400으로 거부한다")
        void pages_notNumber_rejected() throws Exception {
            mockMvc.perform(get(BASE + "/pages").param("page", "abc"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("page"))
                    .andExpect(jsonPath("$.errors[0].message").value("값의 형식이 올바르지 않습니다."));
        }
    }

    @Nested
    @DisplayName("커서 목록")
    class Cursors {

        @Test
        @DisplayName("첫 요청은 cursor 없이 size만큼 돌려주고 nextCursor를 준다")
        void cursors_first_returnsNextCursor() throws Exception {
            mockMvc.perform(get(BASE + "/cursors").param("size", "20"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(20)))
                    .andExpect(jsonPath("$.content[0].id").value(45))
                    .andExpect(jsonPath("$.nextCursor").isString());
        }

        @Test
        @DisplayName("nextCursor를 따라가면 마지막 페이지에서 nextCursor가 null이다")
        void cursors_follow_untilLast() throws Exception {
            String next = CursorCodec.encode("test-items", null, new Cursor(Instant.ofEpochSecond(6), 6));
            mockMvc.perform(get(BASE + "/cursors").param("cursor", next).param("size", "20"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(5)))
                    .andExpect(jsonPath("$.content[0].id").value(5))
                    .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        }

        @Test
        @DisplayName("남은 항목이 size와 같으면 nextCursor는 null이다")
        void cursors_exactSize_noNext() throws Exception {
            mockMvc.perform(get(BASE + "/cursors").param("size", "45"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(45)))
                    .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        }

        @Test
        @DisplayName("형식이 잘못된 커서는 400 INVALID_CURSOR로 거부한다")
        void cursors_malformed_rejected() throws Exception {
            mockMvc.perform(get(BASE + "/cursors").param("cursor", "not-a-cursor!!"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }

        @Test
        @DisplayName("시각 덧셈이 넘치는 커서는 400 INVALID_CURSOR로 거부한다")
        void cursors_instantOverflow_rejected() throws Exception {
            String raw = "v1|test-items||" + Long.MAX_VALUE + "|1000000000|1";
            String token = Base64.getUrlEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
            mockMvc.perform(get(BASE + "/cursors").param("cursor", token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }

        @Test
        @DisplayName("빈 문자열·공백뿐인 cursor는 생략과 같이 첫 페이지를 돌려준다")
        void cursors_emptyOrBlank_returnsFirstPage() throws Exception {
            for (String blank : new String[] {"", " ", "   "}) {
                mockMvc.perform(get(BASE + "/cursors").param("cursor", blank).param("size", "20"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.content", hasSize(20)))
                        .andExpect(jsonPath("$.content[0].id").value(45))
                        .andExpect(jsonPath("$.nextCursor").isString());
            }
        }

        @Test
        @DisplayName("다른 목록의 커서는 400 INVALID_CURSOR로 거부한다")
        void cursors_otherList_rejected() throws Exception {
            String other = CursorCodec.encode("notifications", null, new Cursor(Instant.ofEpochSecond(6), 6));
            mockMvc.perform(get(BASE + "/cursors").param("cursor", other))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }

        @Test
        @DisplayName("커서 목록도 size 상한 100을 적용한다")
        void cursors_sizeLimit() throws Exception {
            mockMvc.perform(get(BASE + "/cursors").param("size", "101"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Nested
    @DisplayName("ProblemDetail 오류 응답")
    class Errors {

        @Test
        @DisplayName("요청 본문 검증 실패는 RFC 9457 필드와 code·errors를 포함한다")
        void body_invalid_problemDetail() throws Exception {
            mockMvc.perform(post(BASE + "/items")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\" \"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("about:blank"))
                    .andExpect(jsonPath("$.title").value("Bad Request"))
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.detail").value("요청 값이 올바르지 않습니다."))
                    .andExpect(jsonPath("$.instance").value(BASE + "/items"))
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("title"))
                    .andExpect(jsonPath("$.errors[0].message").value("제목은 필수입니다."));
        }

        @Test
        @DisplayName("읽을 수 없는 JSON 본문은 400 INVALID_INPUT이다")
        void body_malformed_invalidInput() throws Exception {
            mockMvc.perform(post(BASE + "/items")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }

        @Test
        @DisplayName("요청 파라미터 타입 불일치·누락·제약 위반은 400 INVALID_INPUT이다")
        void params_invalid_invalidInput() throws Exception {
            mockMvc.perform(get(BASE + "/typed").param("id", "abc"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
            mockMvc.perform(get(BASE + "/typed"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
            mockMvc.perform(get(BASE + "/typed").param("id", "1").param("limit", "11"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("limit"));
        }

        @Test
        @DisplayName("BusinessException은 ErrorCode의 상태와 code로 응답한다")
        void business_mapsErrorCode() throws Exception {
            mockMvc.perform(get(BASE + "/business"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"))
                    .andExpect(jsonPath("$.title").value("Forbidden"))
                    .andExpect(jsonPath("$.detail").value("권한이 없습니다."))
                    .andExpect(jsonPath("$.errors").doesNotExist());
        }

        @Test
        @DisplayName("처리하지 못한 예외는 500 INTERNAL_ERROR이며 내부 정보를 노출하지 않는다")
        void unexpected_hidesInternals() throws Exception {
            mockMvc.perform(get(BASE + "/unexpected"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                    .andExpect(jsonPath("$.detail").value("서버 오류가 발생했습니다."))
                    .andExpect(content().string(not(containsString("SELECT"))));
        }

        @Test
        @DisplayName("지원하지 않는 메서드는 405 METHOD_NOT_ALLOWED이다")
        void method_notAllowed() throws Exception {
            mockMvc.perform(put(BASE + "/items"))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
        }

        @Test
        @DisplayName("지원하지 않는 Content-Type은 415 UNSUPPORTED_MEDIA_TYPE이다")
        void mediaType_unsupported() throws Exception {
            mockMvc.perform(post(BASE + "/items")
                            .contentType(MediaType.TEXT_PLAIN)
                            .content("title"))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        }

        @Test
        @DisplayName("지원하지 않는 Accept는 406 NOT_ACCEPTABLE이다")
        void accept_unsupported() throws Exception {
            mockMvc.perform(get(BASE + "/pages").accept("application/x-agrihungry-unsupported"))
                    .andExpect(status().isNotAcceptable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
        }

        @Test
        @DisplayName("컨테이너 multipart 한도 초과는 413 IMAGE_TOO_LARGE이다(이미지 업로드 오류 계약)")
        void multipart_tooLarge() throws Exception {
            mockMvc.perform(post(BASE + "/multipart-too-large"))
                    .andExpect(status().is(413))
                    .andExpect(jsonPath("$.code").value("IMAGE_TOO_LARGE"));
        }

        @Test
        @DisplayName("깨진 multipart 요청은 400 INVALID_IMAGE이다")
        void multipart_malformed() throws Exception {
            mockMvc.perform(post(BASE + "/multipart-malformed"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
        }
    }
}

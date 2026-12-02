package com.agrihungry.global.support;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import com.agrihungry.global.response.CursorParams;
import com.agrihungry.global.response.CursorResponse;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/** 공통 응답·오류 계약을 검증하기 위한 테스트 전용 컨트롤러. */
@RestController
@RequestMapping("/api/v1/test-contract")
class CommonContractTestController {

    static final int TOTAL = 45;
    static final String LIST_TYPE = "test-items";

    record Item(long id, String name) {}

    record CreateRequest(
            @NotBlank(message = "제목은 필수입니다.") @Size(max = 100, message = "제목은 1~100자입니다.")
            String title) {}

    @GetMapping("/pages")
    PageResponse<Item> pages(@Valid PageParams params) {
        var pageable = params.toPageable(Sort.by(Sort.Direction.DESC, "id"));
        List<Item> all = LongStream.rangeClosed(1, TOTAL)
                .map(i -> TOTAL - i + 1)
                .mapToObj(id -> new Item(id, "item-" + id))
                .toList();
        int from = (int) Math.min(pageable.getOffset(), all.size());
        int to = Math.min(from + pageable.getPageSize(), all.size());
        return PageResponse.from(new PageImpl<>(all.subList(from, to), pageable, all.size()));
    }

    @GetMapping("/cursors")
    CursorResponse<Item> cursors(@Valid CursorParams params) {
        Cursor cursor = CursorCodec.decode(params.cursor(), LIST_TYPE, null);
        long startId = cursor == null ? TOTAL : cursor.id() - 1;
        List<Item> fetched = LongStream.iterate(startId, id -> id >= 1, id -> id - 1)
                .limit(params.size() + 1L)
                .mapToObj(id -> new Item(id, "item-" + id))
                .toList();
        return CursorResponse.of(
                fetched,
                params.size(),
                LIST_TYPE,
                null,
                item -> new Cursor(Instant.ofEpochSecond(item.id()), item.id()));
    }

    @PostMapping("/items")
    Item create(@Valid @RequestBody CreateRequest request) {
        return new Item(1, request.title());
    }

    @GetMapping("/typed")
    Item typed(@RequestParam long id, @RequestParam(defaultValue = "1") @Max(10) int limit) {
        return new Item(id, "limit-" + limit);
    }

    @GetMapping("/business")
    Item business() {
        throw new BusinessException(ErrorCode.AUTH_FORBIDDEN);
    }

    /** 컨테이너 multipart 한도 초과를 흉내 낸다(MockMvc는 multipart 한도를 적용하지 않는다). */
    @PostMapping("/multipart-too-large")
    Item multipartTooLarge() {
        throw new MaxUploadSizeExceededException(20_000_000L);
    }

    @PostMapping("/multipart-malformed")
    Item multipartMalformed() {
        throw new MultipartException("Failed to parse multipart servlet request");
    }

    @GetMapping("/unexpected")
    Item unexpected() {
        throw new IllegalStateException("SELECT * FROM member WHERE password = 'secret'");
    }
}

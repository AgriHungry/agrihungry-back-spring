package com.agrihungry.price.load;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 적재 시도의 DB 밖 기록. 가격 스키마에는 실패 사유·수집 실행 기록을 둘 곳이 없어 파일로 남긴다. 시도마다 {@code *.started.json}을 DB에 손대기 전에 만들고 끝나면
 * {@code *.result.json}을 만든다(둘 다 새 파일만, 덮어쓰지 않음). {@code result}가 없는 {@code started}는 결과를 확인해야 하는 시도다.
 *
 * <p>기록과 로그에는 고정 코드·위치·실행 선언값·해시·건수만 남기고 가격 원값, 예외 메시지, 접속 정보는 남기지 않는다.
 */
class PriceLoadJournal {

    private static final Logger log = LoggerFactory.getLogger(PriceLoadJournal.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");

    private final Path directory;
    private final String dataOrigin;
    /** 운영 적재의 승인 날짜·식별자. 운영이 아니면 {@code null}이고 기록하지 않는다. */
    private final String productionApproval;

    private final Clock clock;

    PriceLoadJournal(Path directory, String dataOrigin, String productionApproval, Clock clock) {
        this.directory = directory;
        this.dataOrigin = dataOrigin;
        this.productionApproval = productionApproval;
        this.clock = clock;
    }

    /**
     * 시도 하나를 기록하며 실행한다. {@code details}에 넣은 항목은 성공·실패와 무관하게 결과 파일에 남는다. 던지는 예외는 항상 원인 없는 {@link PriceLoadException}이다.
     */
    <T> T record(String kind, Map<String, Object> declared, Function<Map<String, Object>, T> work) {
        LocalDateTime startedAt = LocalDateTime.now(clock);
        String loadId = STAMP.format(startedAt) + "-" + kind + "-" + UUID.randomUUID();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("loadId", loadId);
        entry.put("kind", kind);
        entry.put("dataOrigin", dataOrigin);
        if (productionApproval != null) {
            entry.put("productionApproval", productionApproval);
        }
        entry.put("startedAt", startedAt.toString());
        entry.put("declared", declared);
        if (!write(loadId + ".started.json", entry)) {
            throw new PriceLoadException("REPORT_UNWRITABLE");
        }

        Map<String, Object> details = new LinkedHashMap<>();
        T result;
        try {
            result = work.apply(details);
        } catch (RuntimeException e) {
            PriceLoadException failure = sanitize(e);
            String outcome = e instanceof PriceLoadException ? "REJECTED" : "FAILED";
            entry.put("outcome", outcome);
            entry.put("errorCode", failure.code());
            entry.put("errorLocation", failure.location());
            finish(loadId, entry, details);
            log.error(
                    "price load {} {} errorCode={} location={} details={}",
                    loadId,
                    outcome,
                    failure.code(),
                    failure.location(),
                    details);
            throw failure;
        }
        entry.put("outcome", "SUCCEEDED");
        finish(loadId, entry, details);
        log.info("price load {} SUCCEEDED details={}", loadId, details);
        return result;
    }

    /** 원인 예외는 버린다. 드라이버 메시지에는 저장하려던 값이 들어갈 수 있다. */
    private static PriceLoadException sanitize(RuntimeException e) {
        if (e instanceof PriceLoadException rejected) {
            return rejected;
        }
        String type = e.getClass().getSimpleName();
        if (e instanceof DataAccessException || e instanceof TransactionException) {
            return PriceLoadException.failure("DB_ERROR", type);
        }
        return PriceLoadException.failure("UNEXPECTED_ERROR", type);
    }

    private void finish(String loadId, Map<String, Object> entry, Map<String, Object> details) {
        entry.put("finishedAt", LocalDateTime.now(clock).toString());
        entry.put("details", details);
        // DB 결과는 이미 정해졌으므로 기록 실패가 그 결과를 바꾸지 않는다. started 파일만 남아 확인 대상이 된다.
        if (!write(loadId + ".result.json", entry)) {
            log.error("price load {} result report could not be written", loadId);
        }
    }

    private boolean write(String fileName, Map<String, Object> content) {
        try {
            Files.createDirectories(directory);
            Files.writeString(
                    directory.resolve(fileName),
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsString(content),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}

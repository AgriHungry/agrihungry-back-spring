package com.agrihungry.challenge.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CH-1·CH-9·CH-10 입력 검증: 기간·목표 횟수 경계, 제목·설명·메모 길이. */
class ChallengeInputPolicyTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);

    private static ChallengeCreateCommand create(String start, String end, String goal) {
        return ChallengeInputPolicy.create(null, "제목", "설명", start, end, goal, TODAY);
    }

    private static List<String> fields(Runnable action) {
        try {
            action.run();
            return List.of();
        } catch (InvalidRequestException e) {
            return e.getErrors().stream().map(FieldErrorDetail::field).toList();
        }
    }

    private static void assertRejected(Runnable action, String... expectedFields) {
        assertThat(fields(action)).containsExactlyInAnyOrder(expectedFields);
    }

    @Test
    @DisplayName("정상: type 생략은 CHECKIN, 시작일 = 종료일 = 오늘, 목표 1")
    void minimal() {
        ChallengeCreateCommand command = create("2026-12-09", "2026-12-09", "1");

        assertThat(command.startDate()).isEqualTo(TODAY);
        assertThat(command.endDate()).isEqualTo(TODAY);
        assertThat(command.goalCount()).isEqualTo(1);
        assertThat(ChallengeInputPolicy.create("CHECKIN", "제목", "설명", "2026-12-09", "2026-12-09", "1", TODAY))
                .isNotNull();
    }

    @Test
    @DisplayName("type은 CHECKIN만 받는다(PRICE_GUESS·소문자·임의 값 거부)")
    void typeOnlyCheckin() {
        for (String type : List.of("PRICE_GUESS", "checkin", "OTHER", "")) {
            assertRejected(
                    () -> ChallengeInputPolicy.create(type, "제목", "설명", "2026-12-09", "2026-12-10", "1", TODAY),
                    "type");
        }
    }

    @Test
    @DisplayName("기간: 시작일은 오늘 이후(오늘 포함), 시작일 ≤ 종료일, 양끝 포함 최대 366일")
    void periodBounds() {
        assertThat(create("2026-12-09", "2026-12-11", "3").startDate()).isEqualTo(TODAY); // 시작일 = 오늘은 된다
        assertRejected(() -> create("2026-12-08", "2026-12-12", "1"), "startDate"); // 시작일이 어제(종료일은 미래여도)
        assertRejected(() -> create("2026-12-01", "2026-12-09", "3"), "startDate"); // 과거 시작·오늘 종료
        assertRejected(() -> create("2026-12-01", "2026-12-08", "1"), "startDate"); // 둘 다 과거: 메시지가 겹치지 않는다
        assertRejected(() -> create("2026-12-10", "2026-12-09", "1"), "endDate"); // 시작 > 종료

        // 366일(2026-12-09 ~ 2027-12-09)은 허용, 367일은 거부.
        assertThat(create("2026-12-09", "2027-12-09", "366").goalCount()).isEqualTo(366);
        assertRejected(() -> create("2026-12-09", "2027-12-10", "1"), "endDate");
    }

    @Test
    @DisplayName("날짜는 엄격한 yyyy-MM-dd(4자리 연도)만 받는다: +10000-01-01·5자리 연도·월/일 한 자리·없는 날짜는 400")
    void strictDates() {
        for (String bad : List.of(
                "+10000-01-01",
                "10000-01-01",
                "+2026-12-10",
                "2026-1-10",
                "2026-12-1",
                "2026-02-30",
                "2026-13-01",
                "20261210",
                "2026-12-10T00:00",
                " 2026-12-10",
                "２０２６-12-10")) {
            assertRejected(() -> create(bad, "2027-01-10", "1"), "startDate");
            assertRejected(() -> create("2026-12-10", bad, "1"), "endDate");
        }
        assertThat(create("2026-12-10", "2026-12-10", "1").startDate()).isEqualTo(LocalDate.of(2026, 12, 10));
    }

    @Test
    @DisplayName("목표 횟수: 1 이상이고 기간의 날 수 이하")
    void goalBounds() {
        // 12/9 ~ 12/15는 7일
        assertThat(create("2026-12-09", "2026-12-15", "7").goalCount()).isEqualTo(7);
        assertRejected(() -> create("2026-12-09", "2026-12-15", "8"), "goalCount");
        assertRejected(() -> create("2026-12-09", "2026-12-15", "0"), "goalCount");
        assertRejected(() -> create("2026-12-09", "2026-12-15", "-1"), "goalCount");
        assertRejected(() -> create("2026-12-09", "2026-12-15", "1.5"), "goalCount");
        assertRejected(() -> create("2026-12-09", "2026-12-15", "abc"), "goalCount");
        assertRejected(() -> create("2026-12-09", "2026-12-15", "99999999999"), "goalCount");
    }

    @Test
    @DisplayName("필수 값 누락과 날짜 형식 오류")
    void required() {
        assertRejected(
                () -> ChallengeInputPolicy.create(null, null, null, null, null, null, TODAY),
                "title",
                "description",
                "startDate",
                "endDate",
                "goalCount");
        assertRejected(() -> create("2026/12/09", "2026-12-10", "1"), "startDate");
        assertRejected(() -> create("2026-12-09", "2026-13-01", "1"), "endDate");
    }

    @Test
    @DisplayName("제목 50자·설명 1,000자는 코드포인트 기준이고 공백만 있는 값은 거부한다")
    void textLimits() {
        String emoji = "😀"; // 코드포인트 1개, UTF-16 2개
        assertThat(ChallengeInputPolicy.create(null, emoji.repeat(50), "설명", "2026-12-09", "2026-12-10", "1", TODAY)
                        .title())
                .hasSize(100);
        assertRejected(
                () -> ChallengeInputPolicy.create(null, emoji.repeat(51), "설명", "2026-12-09", "2026-12-10", "1", TODAY),
                "title");
        assertThat(ChallengeInputPolicy.create(null, "제목", "가".repeat(1000), "2026-12-09", "2026-12-10", "1", TODAY)
                        .description())
                .hasSize(1000);
        assertRejected(
                () -> ChallengeInputPolicy.create(null, "제목", "가".repeat(1001), "2026-12-09", "2026-12-10", "1", TODAY),
                "description");
        assertRejected(
                () -> ChallengeInputPolicy.create(null, " \t\n", "설명", "2026-12-09", "2026-12-10", "1", TODAY),
                "title");
        assertRejected(
                () -> ChallengeInputPolicy.create(null, "제목", "a\0b", "2026-12-09", "2026-12-10", "1", TODAY),
                "description");
    }

    @Test
    @DisplayName("설명의 CR·CRLF는 LF로 정규화하고 앞뒤 공백은 그대로 둔다")
    void newlines() {
        ChallengeCreateCommand command =
                ChallengeInputPolicy.create(null, "제목", " 첫 줄\r\n둘째 줄\r셋째 줄 ", "2026-12-09", "2026-12-10", "1", TODAY);

        assertThat(command.description()).isEqualTo(" 첫 줄\n둘째 줄\n셋째 줄 ");
    }

    @Test
    @DisplayName("인증 메모: 200자 이하, 공백만이면 없음(null)으로 저장")
    void checkinMemo() {
        assertThat(ChallengeInputPolicy.checkinMemo(null)).isNull();
        assertThat(ChallengeInputPolicy.checkinMemo("   \n ")).isNull();
        assertThat(ChallengeInputPolicy.checkinMemo("환기창 점검")).isEqualTo("환기창 점검");
        assertThat(ChallengeInputPolicy.checkinMemo("가".repeat(200))).hasSize(200);
        assertRejected(() -> ChallengeInputPolicy.checkinMemo("가".repeat(201)), "memo");
        assertRejected(() -> ChallengeInputPolicy.checkinMemo("a\0"), "memo");
    }

    @Test
    @DisplayName("인증 수정: memo 생략은 유지, 빈 값은 삭제, removeImage는 true/false만, 새 사진과 함께 true는 거부")
    void checkinPatch() {
        CheckinPatchCommand keep = ChallengeInputPolicy.checkinPatch(null, null, false);
        assertThat(keep.memoPresent()).isFalse();
        assertThat(keep.removeImage()).isFalse();

        CheckinPatchCommand clear = ChallengeInputPolicy.checkinPatch("  ", null, false);
        assertThat(clear.memoPresent()).isTrue();
        assertThat(clear.memo()).isNull();

        assertThat(ChallengeInputPolicy.checkinPatch("새", "TRUE", false).removeImage())
                .isTrue();
        assertThat(ChallengeInputPolicy.checkinPatch(null, "false", true).removeImage())
                .isFalse();
        assertRejected(() -> ChallengeInputPolicy.checkinPatch(null, "yes", false), "removeImage");
        assertRejected(() -> ChallengeInputPolicy.checkinPatch(null, "true", true), "removeImage");
        assertRejected(() -> ChallengeInputPolicy.checkinPatch("가".repeat(201), null, false), "memo");
    }
}

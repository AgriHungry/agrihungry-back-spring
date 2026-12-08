package com.agrihungry.coaching.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.chat.tool.PriceItemLookup;
import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.coaching.dto.CropCoachingResponse;
import com.agrihungry.coaching.image.CoachingImageProcessor;
import com.agrihungry.coaching.token.CropConfirmTokens;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CropCoachingServiceTest {

    @Mock
    private AiProperties ai;

    @Mock
    private CropCoachingProperties properties;

    @Mock
    private AiConversationRunner runner;

    @Mock
    private AiQuota quota;

    @Mock
    private CoachingImageProcessor images;

    @Mock
    private CropConfirmTokens tokens;

    @Mock
    private PriceItemLookup items;

    @Mock
    private CropMarketNotes marketNotes;

    @InjectMocks
    private CropCoachingService service;

    private final MockMultipartFile photo = new MockMultipartFile("image", new byte[] {1});

    @BeforeEach
    void setUp() {
        when(ai.available(CropCoachingService.PROFILE)).thenReturn(true);
        when(quota.remaining(CropCoachingService.PROFILE, 1L)).thenReturn(1);
        when(images.prepare(photo)).thenReturn(new byte[] {1});
    }

    @Test
    @DisplayName("가격 조회가 실패하면 미지원이 아니라 '지금은 시세를 보여 드릴 수 없음'으로 안내한다")
    void priceLookupFailureIsNotUnsupported() {
        when(items.available()).thenReturn(true);
        when(items.findByName("양파")).thenThrow(new DataAccessResourceFailureException("db"));
        when(runner.run(any()))
                .thenReturn(new AiConversationResult(
                        "{\"isCrop\":true,\"candidates\":[{\"name\":\"양파\",\"confidence\":\"HIGH\"}],\"checklist\":["
                                + "{\"category\":\"STORAGE\",\"text\":\"a\"},{\"category\":\"SORTING\",\"text\":\"b\"},"
                                + "{\"category\":\"PACKING\",\"text\":\"c\"}]}",
                        AiFinishReason.STOP,
                        List.of(),
                        AiUsage.NONE,
                        "m",
                        null));

        CropCoachingResponse response = service.coachPhoto(1L, photo, null);

        assertThat(response.notice()).isEqualTo(CropCoachingService.NOTICE_PRICE_OFF);
        assertThat(response.priceSupported()).isFalse();
        assertThat(response.supportedItemId()).isNull();
        assertThat(response.candidates().getFirst().supportedItemId()).isNull();
        assertThat(response.marketNote()).isNull();
        verifyNoInteractions(marketNotes);
    }

    @Test
    @DisplayName("HIGH 둘 중 하나의 이름이 잘못되면 남은 후보로 확인을 요청하고 체크리스트를 주지 않는다")
    void droppedHighCandidateNeedsConfirmation() {
        when(tokens.issue(1L)).thenReturn("token");
        when(runner.run(any()))
                .thenReturn(new AiConversationResult(
                        "{\"isCrop\":true,\"candidates\":[{\"name\":\"양파\",\"confidence\":\"HIGH\"},"
                                + "{\"name\":\"마늘!\",\"confidence\":\"HIGH\"}],\"checklist\":["
                                + "{\"category\":\"STORAGE\",\"text\":\"a\"},{\"category\":\"SORTING\",\"text\":\"b\"},"
                                + "{\"category\":\"PACKING\",\"text\":\"c\"}]}",
                        AiFinishReason.STOP,
                        List.of(),
                        AiUsage.NONE,
                        "m",
                        null));
        when(items.findByName("양파")).thenReturn(Optional.empty());

        CropCoachingResponse response = service.coachPhoto(1L, photo, null);

        assertThat(response.status()).isEqualTo(CropCoachingResponse.Status.NEEDS_CONFIRMATION);
        assertThat(response.candidates())
                .extracting(CropCoachingResponse.Candidate::name)
                .containsExactly("양파");
        assertThat(response.confirmToken()).isEqualTo("token");
        assertThat(response.checklist()).isEmpty();
        verifyNoInteractions(marketNotes);
    }

    @Test
    @DisplayName("남은 횟수가 0이면 사진을 처리하지 않고 429다")
    void exhaustedQuotaSkipsImageProcessing() {
        when(quota.remaining(CropCoachingService.PROFILE, 1L)).thenReturn(0);

        assertThatThrownBy(() -> service.coachPhoto(1L, photo, null))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AI_QUOTA_EXCEEDED));
        verifyNoInteractions(images, runner);
    }
}

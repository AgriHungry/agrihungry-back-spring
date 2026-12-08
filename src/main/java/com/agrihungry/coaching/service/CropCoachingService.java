package com.agrihungry.coaching.service;

import com.agrihungry.ai.AiImage;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiTransientException;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.conversation.AiConversationRequest;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.chat.tool.PriceItemLookup;
import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.coaching.dto.CropCoachingResponse;
import com.agrihungry.coaching.dto.CropCoachingResponse.Candidate;
import com.agrihungry.coaching.dto.CropCoachingResponse.ChecklistItem;
import com.agrihungry.coaching.dto.CropCoachingResponse.Status;
import com.agrihungry.coaching.image.CoachingImageProcessor;
import com.agrihungry.coaching.token.CropConfirmTokens;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.price.dto.PriceResponses.Item;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * AI-2 사진 출하 준비 코칭. 두 단계다: 사진({@link #coachPhoto}) → 확신이 낮으면 회원이 작물을 확인({@link #coachConfirmed}). 하루 횟수는 사진 단계에서만 쓰고, 확인 단계는
 * 그때 발급한 일회용 토큰이 있어야 한다. 모델에는 가격 도구를 주지 않으며 시세 메모는 서버가 붙인다. 트랜잭션을 두지 않는다(외부 호출).
 */
@Slf4j
@Service
public class CropCoachingService {

    static final String PROFILE = "crop-coaching";

    static final String NO_QUALITY = "사진만으로 품질(상처·숙도 등)은 판정하지 않아요.";
    static final String NOTICE_SUPPORTED = "AI가 만든 일반 정보예요. " + NO_QUALITY;
    static final String NOTICE_UNSUPPORTED = "AI가 만든 일반 정보이며 이 작물의 시세는 아직 제공하지 않아요. " + NO_QUALITY;
    static final String NOTICE_PRICE_OFF = "AI가 만든 일반 정보이며 지금은 시세를 보여 드릴 수 없어요. " + NO_QUALITY;
    static final String NOTICE_CONFIRM = "어떤 작물인지 확신이 낮아요. 맞는 작물을 골라 주세요. " + NO_QUALITY;
    static final String NOTICE_NOT_A_CROP = "작물을 찾지 못했어요. 작물이 잘 보이는 사진으로 다시 올려 주세요.";

    private static final String PHOTO_QUESTION = "이 사진의 작물을 확인해 주세요.";
    private static final String CONFIRMED_QUESTION = "확인한 작물 이름: ";
    private static final Pattern REGION_CODE = Pattern.compile("[0-9]{1,10}");

    private final AiProperties ai;
    private final CropCoachingProperties properties;
    private final AiConversationRunner runner;
    private final AiQuota quota;
    private final CoachingImageProcessor images;
    private final CropConfirmTokens tokens;
    private final PriceItemLookup items;
    private final CropMarketNotes marketNotes;

    CropCoachingService(
            AiProperties ai,
            CropCoachingProperties properties,
            AiConversationRunner runner,
            AiQuota quota,
            CoachingImageProcessor images,
            CropConfirmTokens tokens,
            PriceItemLookup items,
            CropMarketNotes marketNotes) {
        this.ai = ai;
        this.properties = properties;
        this.runner = runner;
        this.quota = quota;
        this.images = images;
        this.tokens = tokens;
        this.items = items;
        this.marketNotes = marketNotes;
    }

    /** 사진 단계. */
    public CropCoachingResponse coachPhoto(long memberId, MultipartFile image, String regionCode) {
        // 꺼져 있으면 사진을 읽지 않는다.
        requireAvailable();
        String region = region(regionCode);
        // 한도를 다 쓴 회원의 사진은 처리하지 않는다. 차감은 실행기가 하며, 여기를 함께 통과한 초과 요청도 거기서 막힌다.
        if (quota.remaining(PROFILE, memberId) <= 0) {
            throw new BusinessException(ErrorCode.AI_QUOTA_EXCEEDED);
        }
        AiImage photo = new AiImage(images.prepare(image), "image/jpeg", properties.imageDetail());

        AiConversationResult result = runner.run(new AiConversationRequest(
                        PROFILE, memberId, List.of(new AiMessage.User(PHOTO_QUESTION, photo)), CropAnswers.PHOTO_FORMAT)
                .validatedBy(CropAnswers::photoRejection));
        CropAnswers.Answer answer = CropAnswers.photo(result);

        if (!answer.crop()) {
            return notACrop();
        }
        List<Candidate> candidates = answer.candidates().stream()
                .map(guess -> new Candidate(
                        guess.name(),
                        guess.confidence(),
                        find(guess.name()).item().map(Item::itemId).orElse(null)))
                .toList();
        if (!answer.confident()) {
            return new CropCoachingResponse(
                    Status.NEEDS_CONFIRMATION,
                    candidates,
                    tokens.issue(memberId),
                    null,
                    null,
                    false,
                    List.of(),
                    null,
                    NOTICE_CONFIRM,
                    true);
        }
        return coached(memberId, candidates.getFirst().name(), region, candidates, answer.checklist());
    }

    /** 확인 단계. 사진 없이 토큰과 작물 이름으로 코칭만 만든다. 하루 횟수를 쓰지 않는다. */
    public CropCoachingResponse coachConfirmed(long memberId, String confirmToken, String crop, String regionCode) {
        requireAvailable();
        // 입력이 틀리면 토큰을 쓰지 않는다.
        String name = CropAnswers.cropName(crop)
                .orElseThrow(() -> new InvalidRequestException(
                        "crop", "작물 이름은 " + CropAnswers.MAX_CROP_LENGTH + "자 이내의 글자·숫자여야 합니다."));
        String region = region(regionCode);
        CropConfirmTokens.Claim claim = tokens.claim(memberId, confirmToken);

        AiConversationResult result;
        try {
            result = runner.run(new AiConversationRequest(
                            PROFILE,
                            memberId,
                            List.of(new AiMessage.User(CONFIRMED_QUESTION + name)),
                            CropAnswers.CONFIRMED_FORMAT)
                    .validatedBy(CropAnswers::confirmedRejection)
                    .withoutQuota());
        } catch (AiTransientException e) {
            // 일시 장애만 다시 시도할 수 있게 한다. 그 밖의 실패는 토큰을 쓴 것으로 둔다.
            tokens.restore(claim);
            throw e;
        }
        CropAnswers.Answer answer = CropAnswers.confirmed(result);
        return answer.crop() ? coached(memberId, name, region, List.of(), answer.checklist()) : notACrop();
    }

    private CropCoachingResponse coached(
            long memberId, String crop, String region, List<Candidate> candidates, List<ChecklistItem> checklist) {
        // 지원 품목은 모델이 아니라 서버의 가격 카탈로그가 정한다.
        PriceMatch match = find(crop);
        Optional<Item> item = match.item();
        // 조회에 실패했으면 지원 여부를 모른다. 미지원이라고 말하지 않는다.
        String notice = item.isPresent()
                ? NOTICE_SUPPORTED
                : !match.failed() && items.available() ? NOTICE_UNSUPPORTED : NOTICE_PRICE_OFF;
        return new CropCoachingResponse(
                Status.COACHED,
                candidates,
                null,
                crop,
                item.map(Item::itemId).orElse(null),
                item.isPresent(),
                checklist,
                item.flatMap(found -> marketNotes.of(memberId, found, region)).orElse(null),
                notice,
                true);
    }

    private record PriceMatch(Optional<Item> item, boolean failed) {}

    /** 가격 조회의 실패가 이미 횟수를 쓰고 만든 답을 버리지 않게 한다. */
    private PriceMatch find(String name) {
        try {
            return new PriceMatch(items.findByName(name), false);
        } catch (RuntimeException e) {
            log.warn("crop price lookup failed. cause={}", e.getClass().getName());
            return new PriceMatch(Optional.empty(), true);
        }
    }

    private static CropCoachingResponse notACrop() {
        return new CropCoachingResponse(
                Status.NOT_A_CROP, List.of(), null, null, null, false, List.of(), null, NOTICE_NOT_A_CROP, true);
    }

    private void requireAvailable() {
        if (!ai.available(PROFILE)) {
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
        }
    }

    private static String region(String regionCode) {
        if (regionCode == null || regionCode.isBlank()) {
            return null;
        }
        if (!REGION_CODE.matcher(regionCode).matches()) {
            throw new InvalidRequestException("regionCode", "regionCode는 숫자 지역코드여야 합니다.");
        }
        return regionCode;
    }
}

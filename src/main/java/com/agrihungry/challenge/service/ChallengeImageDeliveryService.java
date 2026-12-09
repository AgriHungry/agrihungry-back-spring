package com.agrihungry.challenge.service;

import com.agrihungry.challenge.config.ChallengeImageUrls;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.PublicImageReader;
import com.agrihungry.image.PublicImageReader.Opened;
import java.time.Clock;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 챌린지 대표 이미지 공개 전달 판정(SCRUM-112). 앱 전달({@code app.image-delivery.base-url})이 켜져 있고, 요청한 파일이 <b>삭제되지 않은 그 챌린지의 현재 대표 이미지</b>일 때만 연다.
 * 키를 안다는 것만으로는 아무것도 읽지 못한다: 삭제된 챌린지, 다른 챌린지의 파일명, 인증 사진 키는 모두 404 {@code IMAGE_NOT_FOUND}다.
 */
@Service
@RequiredArgsConstructor
public class ChallengeImageDeliveryService {

    private final ChallengeMapper challenges;
    private final ChallengeImageUrls urls;
    private final PublicImageReader reader;
    private final Clock clock;

    /** @return 공개 대상으로 확인된 객체 키. 아니면 404 {@code IMAGE_NOT_FOUND} */
    public String publicKey(long challengeId, String fileName) {
        return urls.deliverableCoverKey(fileName)
                .filter(key -> challenges
                        .selectOne(challengeId, null, LocalDate.now(clock))
                        .filter(row -> row.deletedAt() == null)
                        .filter(row -> key.equals(row.imageKey()))
                        .isPresent())
                .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND));
    }

    /** @param publicKey {@link #publicKey}가 돌려준 키 */
    public Opened open(String publicKey) {
        return reader.open(publicKey);
    }
}

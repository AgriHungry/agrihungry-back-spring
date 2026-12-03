package com.agrihungry.member.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.PublicImageReader;
import com.agrihungry.image.PublicImageReader.Opened;
import com.agrihungry.member.repository.ProfileJdbcRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 프로필 이미지 공개 전달 판정(SCRUM-32). 앱 전달이 켜져 있고, 요청한 파일이 <b>지금 활성 회원의 현재 프로필 이미지</b>일 때만 연다. 키를 안다는 것만으로는 아무것도 읽지 못한다:
 * 교체·해제된 이전 객체, 커밋되지 않은 업로드, 탈퇴·없는 회원, 다른 회원의 파일명, 게시글 이미지 키는 모두 404다.
 */
@Service
@RequiredArgsConstructor
public class ProfileImageDeliveryService {

    private final ProfileJdbcRepository profiles;
    private final ProfileImageUrls urls;
    private final PublicImageReader reader;

    /** @return 공개 대상으로 확인된 객체 키. 아니면 404 {@code IMAGE_NOT_FOUND} */
    public String publicKey(long memberId, String fileName) {
        return urls.deliverableKey(memberId, fileName)
                .filter(key -> profiles.activeProfileImageKey(memberId)
                        .filter(key::equals)
                        .isPresent())
                .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND));
    }

    /** @param publicKey {@link #publicKey}가 돌려준 키 */
    public Opened open(String publicKey) {
        return reader.open(publicKey);
    }
}

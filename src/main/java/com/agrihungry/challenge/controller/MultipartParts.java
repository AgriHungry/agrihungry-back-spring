package com.agrihungry.challenge.controller;

import org.springframework.web.multipart.MultipartFile;

/** multipart 요청의 선택 파일. */
final class MultipartParts {

    private MultipartParts() {}

    /**
     * 선택 이미지 파트. 파트가 없거나, 브라우저가 파일을 고르지 않은 입력으로 보내는 빈 파트(파일명도 내용도 없음)는 "이미지 없음"이다. 내용이 없는데 파일명이 있으면 빈 파일이므로 그대로 넘겨 검증(400
     * {@code INVALID_IMAGE})이 거절한다.
     */
    static MultipartFile optionalImage(MultipartFile file) {
        if (file == null) {
            return null;
        }
        boolean noName =
                file.getOriginalFilename() == null || file.getOriginalFilename().isEmpty();
        return file.isEmpty() && noName ? null : file;
    }
}

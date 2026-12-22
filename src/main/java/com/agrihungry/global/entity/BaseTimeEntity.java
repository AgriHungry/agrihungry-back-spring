package com.agrihungry.global.entity;

import java.time.LocalDateTime;
import lombok.Getter;

/** 생성·수정 시각이 있는 도메인 객체. KST로 저장한다(41-6). 값은 INSERT 매퍼가 호출자에게서 받아 {@link #markCreated}로 채운다. */
@Getter
public abstract class BaseTimeEntity {

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** 새로 저장하는 객체의 생성·수정 시각을 같은 값으로 채운다. 저장하는 매퍼만 부른다. */
    public void markCreated(LocalDateTime now) {
        this.createdAt = now;
        this.updatedAt = now;
    }
}

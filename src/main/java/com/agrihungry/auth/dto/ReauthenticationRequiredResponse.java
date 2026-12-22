package com.agrihungry.auth.dto;

/** M-5: 비밀번호는 변경됐지만 현재 세션을 이어 갈 수 없다. 토큰은 없으며 새 비밀번호로 다시 로그인한다. */
public record ReauthenticationRequiredResponse(boolean passwordChanged, boolean reauthenticationRequired) {

    public static ReauthenticationRequiredResponse afterPasswordChange() {
        return new ReauthenticationRequiredResponse(true, true);
    }
}

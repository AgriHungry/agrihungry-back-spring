package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.PasswordResetCodeRequest;
import com.agrihungry.auth.dto.PasswordResetCodeResponse;
import com.agrihungry.auth.dto.PasswordResetRequest;
import com.agrihungry.auth.dto.PasswordResetTokenResponse;
import com.agrihungry.auth.dto.PasswordResetVerificationRequest;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.service.PasswordResetService;
import com.agrihungry.auth.session.PasswordResetStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A-10~A-12 비밀번호 재설정(공개). 쿠키·자격 증명을 읽거나 바꾸지 않으며 재설정 뒤에는 새 비밀번호로 로그인해야 한다. */
@RestController
@RequestMapping("/api/v1/auth/password-reset")
@RequiredArgsConstructor
public class PasswordResetController {

    private final PasswordResetService passwordResets;
    private final ClientIpResolver ipResolver;

    @PostMapping(value = "/codes", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PasswordResetCodeResponse> requestCode(
            @Valid @RequestBody PasswordResetCodeRequest request, HttpServletRequest http) {
        passwordResets.requestCode(request.email(), ipResolver.resolve(http));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .cacheControl(CacheControl.noStore())
                .body(new PasswordResetCodeResponse(PasswordResetStore.CODE_TTL.toSeconds()));
    }

    @PostMapping(value = "/verifications", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PasswordResetTokenResponse> verify(
            @Valid @RequestBody PasswordResetVerificationRequest request) {
        String token = passwordResets.verifyCode(request.email(), request.code());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new PasswordResetTokenResponse(token, PasswordResetStore.PROOF_TTL.toSeconds()));
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> reset(@Valid @RequestBody PasswordResetRequest request) {
        passwordResets.reset(request.resetToken(), request.newPassword());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}

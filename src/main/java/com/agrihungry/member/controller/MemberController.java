package com.agrihungry.member.controller;

import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.dto.AvailabilityResponse;
import com.agrihungry.member.dto.SignupRequest;
import com.agrihungry.member.dto.SignupResponse;
import com.agrihungry.member.dto.ValidEmail;
import com.agrihungry.member.service.MemberService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 이메일 가입(W07). 조회 API는 공개이며 항상 200으로 {@code available}을 알려 준다. */
@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class MemberController {

    private final MemberService memberService;

    @GetMapping("/email-availability")
    public AvailabilityResponse emailAvailability(@RequestParam @ValidEmail String email) {
        return AvailabilityResponse.of(memberService.isEmailAvailable(email));
    }

    @GetMapping("/nickname-availability")
    public AvailabilityResponse nicknameAvailability(
            @RequestParam
                    @Pattern(regexp = MemberInputPolicy.NICKNAME_REGEX, message = MemberInputPolicy.NICKNAME_MESSAGE)
                    String nickname) {
        return AvailabilityResponse.of(memberService.isNicknameAvailable(nickname));
    }

    @PostMapping
    public ResponseEntity<SignupResponse> signUp(@Valid @RequestBody SignupRequest request) {
        Member member = memberService.signUp(request);
        return ResponseEntity.created(URI.create("/api/v1/members/" + member.getId()))
                .body(SignupResponse.from(member));
    }
}

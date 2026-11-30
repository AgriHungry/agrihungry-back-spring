package com.agrihungry;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

// 로그인은 AuthService가 처리하므로 Boot가 만드는 기본 사용자(generated security password)는 쓰지 않는다. (W08)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AgrihungryApplication {

    public static void main(String[] args) {
        // 국내 전용 서비스이며 가격·ML 데이터가 KST 날짜 기준이므로 JVM 시간대를 고정한다. (41-6)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        SpringApplication.run(AgrihungryApplication.class, args);
    }
}

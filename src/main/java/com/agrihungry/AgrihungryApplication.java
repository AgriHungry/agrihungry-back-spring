package com.agrihungry;

import com.agrihungry.price.load.PriceLoadRunOnce;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;

// 로그인은 AuthService가 처리하므로 Boot가 만드는 기본 사용자(generated security password)는 쓰지 않는다. (W08)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AgrihungryApplication {

    public static void main(String[] args) {
        // 국내 전용 서비스이며 가격·ML 데이터가 KST 날짜 기준이므로 JVM 시간대를 고정한다. (41-6)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        ConfigurableApplicationContext context = SpringApplication.run(AgrihungryApplication.class, args);
        // 적재만 하고 종료하는 실행(SCRUM-80, app.price.load.exit-after-load=true): 적재가 끝났으니 스스로 끝낸다. 적재 거부·실패는 run이 예외를 던져 여기까지
        // 오지 않는다
        // (그때의 종료 코드는 PriceLoadRunOnce 표). 꺼져 있으면 아무 일도 하지 않고 서비스로 계속 뜬다.
        if (PriceLoadRunOnce.requested(context.getEnvironment())) {
            System.exit(SpringApplication.exit(context));
        }
    }
}

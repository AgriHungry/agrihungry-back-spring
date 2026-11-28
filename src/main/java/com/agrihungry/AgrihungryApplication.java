package com.agrihungry;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AgrihungryApplication {

    public static void main(String[] args) {
        // 국내 전용 서비스이며 가격·ML 데이터가 KST 날짜 기준이므로 JVM 시간대를 고정한다. (41-6)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        SpringApplication.run(AgrihungryApplication.class, args);
    }
}

# MyBatis 관례 (SCRUM-41)

JdbcTemplate으로 직접 SQL을 쓰던 저장소를 도메인별로 MyBatis 매퍼로 옮길 때 따르는 규칙이다. 1단계(가격 조회 3개)에서 정했고 이후 단계도 이 문서를 따른다.
회원·소셜 계정·가입 동의의 Spring Data JPA 저장소도 매퍼로 옮겼고 JPA 의존성은 없다(SCRUM-93, 2026-12-07). BE의 DB 접근은 모두 MyBatis 매퍼다.

## 1. 버전

| 구성 | 버전 | 비고 |
| --- | --- | --- |
| `org.mybatis.spring.boot:mybatis-spring-boot-starter` | 4.1.0 | `pom.xml`의 `mybatis-spring-boot.version` |
| `org.mybatis:mybatis-spring` | 4.1.0 | 스타터가 가져온다 |
| `org.mybatis:mybatis` | 3.5.19 | 스타터가 가져온다 |

근거(2026-12-05 확인): [공식 스타터 문서의 Requirements 표](https://github.com/mybatis/spring-boot-starter/blob/master/mybatis-spring-boot-autoconfigure/src/site/markdown/index.md)는
4.0 계열을 Spring Boot `4.0+`, Java `17 or higher`로 적는다. 4.1.0은 Maven Central의 최신 릴리스이며 그 POM은 Spring Boot 4.1.0으로 빌드됐다.
**Spring Boot 4.2.0·Java 25를 이름으로 적은 공식 문구는 없다.** 이 조합에서의 동작은 이 저장소의 통합 테스트로 확인한다. Spring Boot를 올릴 때는 이 표를 다시 본다.

## 2. 위치와 이름

| 대상 | 규칙 | 예 |
| --- | --- | --- |
| 매퍼 인터페이스 | `com.agrihungry.<도메인>.mapper.<대상>Mapper`, `@Mapper` 필수 | `price.mapper.PriceActualMapper` |
| XML | `src/main/resources/mapper/<도메인>/<인터페이스 이름>.xml`, `namespace` = 인터페이스 FQN | `mapper/price/PriceActualMapper.xml` |
| 문장 id | 인터페이스 메서드 이름과 같게 | `series` |
| 행 record | 매퍼 인터페이스의 중첩 record, 이름은 `…Row`(좌표 한 쌍은 `…Point`) | `PriceActualMapper.ActualRow` |
| 타입 핸들러 | 그 도메인의 `mapper` 패키지 | `price.mapper.PriceStatusTypeHandler` |

- 매퍼 인터페이스가 저장소다. 매퍼를 감싸기만 하는 `…Repository` 클래스는 두지 않는다. 옮기는 저장소의 `…JdbcRepository` 이름은 `…Mapper`로 바꾸고,
  **호출자가 보는 메서드 이름·인자·반환 타입·null/Optional 규칙·정렬은 그대로 둔다.** 호출자에서 바뀌는 것은 import와 타입 이름뿐이어야 한다(2.1의 예외는
  의존성 하나가 늘어난다).
- 스캔은 `global/config/MyBatisConfig`의 `@MapperScan(basePackages = "com.agrihungry.**.mapper", annotationClass = Mapper.class)` 하나다. 새 도메인 패키지를 더해도
  설정은 바꾸지 않는다. `mapper` 패키지 밖의 인터페이스는 등록되지 않는다.
- SQL 앞뒤에 Java 로직이 필요하면(빈 목록이면 조회하지 않기 등) 계약 이름의 `default` 메서드를 두고, 실제 문장은 `select…`·`insert…`처럼 동사를 앞에 둔
  추상 메서드로 만든다. 인터페이스라 이 메서드도 공개되므로 Javadoc에 "직접 부르지 않는다"를 적는다. `default` 로직이 커지면 서비스로 옮길지 먼저 본다.
- 기능 스위치로 꺼지는 저장소를 옮길 때는 그 빈 조건을 유지하고, 꺼짐·켜짐의 빈 구성을 실제 `@MapperScan`을 거치는 컨텍스트 테스트로 확인한다(1단계에서는 확인하지
  않았다). 1단계의 세 저장소는 원래 스위치와 무관하게 항상 만들어졌으므로 매퍼도 항상 만들어진다.

### 2.1 예외: 행 매핑에 스프링 빈이 필요한 조회 (2026-12-05 결정, 2단계)

매퍼 인터페이스에는 빈을 주입할 수 없다. **결과 행을 호출자 계약의 record로 만드는 데 스프링 빈이 필요한 조회만** 도메인의 `repository` 패키지에
`…Reader`(`@Repository`)를 둔다. 지금 그런 빈은 작성자 이미지 URL을 만드는 `ProfileImageUrls` 하나다.

| 도메인 | `…Reader`에 있는 메서드(호출자가 부르는 것) | 매퍼의 원본 열 조회·행 | 그 밖의 모든 메서드 |
| --- | --- | --- | --- |
| 게시글 | `post.repository.PostReader.summaries`·`detail` (`SummaryRow`·`DetailRow`·`AuthorRow`) | `PostMapper.selectSummaries`·`selectDetail` (`RawSummaryRow`·`RawDetailRow`) | `PostMapper`를 서비스가 직접 쓴다 |
| 댓글 | `comment.repository.CommentReader.page`·`find` (`CommentRow`) | `CommentMapper.selectPage`·`selectById` (`RawCommentRow`) | `CommentMapper`를 서비스가 직접 쓴다 |
| 팔로우(3단계) | `member.repository.FollowReader.page` (`MemberRow`) | `FollowMapper.selectPage` (`RawMemberRow`) | `FollowMapper`를 서비스가 직접 쓴다 |
| 프로필(3단계) | `member.repository.ProfileReader.profile` (`ProfileRow`) | `ProfileMapper.selectProfile` (`RawProfileRow`) | `ProfileMapper`를 서비스가 직접 쓴다 |
| 알림(4단계) | `notification.repository.NotificationReader.page`·`findOwned` (`NotificationRow`) | `NotificationMapper.selectPage`·`selectOwned` (`RawNotificationRow`, 종류는 문자열로 받아 `…Reader`가 enum으로 바꾼다) | `NotificationMapper`를 서비스·정리 작업이 직접 쓴다 |
| 회원 검색(3단계) | `member.repository.MemberSearchReader.searchActiveByNicknamePrefix` (`MemberMatch`) | `MemberSearchMapper.selectActiveByNicknamePrefix`(`default`, 이스케이프) (`RawMemberMatch`) | 없음 |

- 기준: 반환 record에 빈이 계산한 값이 들어가면 `…Reader`, 아니면 매퍼다. SQL 앞뒤의 순수 Java(빈 목록, 검색어 이스케이프, 문자열 절단)는 `default` 메서드에 둔다.
- `…Reader`는 **행 → record 변환만** 한다. SQL·조건·정렬 로직을 두지 않고, 위 표의 조회 말고 다른 메서드를 위임하지 않는다. 빈 `IN` 목록을 막는 확인은 둘 수 있다.
- `Raw…Row`는 `mapper` 패키지의 매퍼 중첩 record로 두고 `…Reader` 밖에서 쓰지 않는다. 매퍼의 `selectSummaries` 등은 인터페이스라 공개되지만 서비스가 직접 부르지 않는다.
- 변환은 DB 없는 단위 테스트(`PostReaderTest`, `CommentReaderTest`, `MemberReaderTest`, `NotificationReaderTest`)로 본다: key만 있음, 저장 URL만 있음, 둘 다 없음.
- 빈을 `TypeHandler`로 등록해 매핑 안에 숨기지 않는다. `String` 같은 흔한 타입의 전역 핸들러가 되면 다른 매퍼의 매핑까지 바뀐다.

## 3. XML과 애너테이션

**SQL은 XML에만 쓴다.** `@Select`·`@Insert` 등 SQL 애너테이션과 `@SelectProvider`는 쓰지 않는다.

- 여러 줄 SQL, `IN` 목록(`<foreach>`), 조건 조각(`<if>`)을 `<script>` 문자열 없이 쓸 수 있다.
- 결과 매핑(`<resultMap>`)과 열 목록(`<sql>`)을 문장끼리 공유한다.
- SQL을 찾는 곳이 하나다. 두 방식이 섞이면 같은 문장 id가 양쪽에 생길 수 있다.

테스트가 실제 SQL을 봐야 하면(EXPLAIN 등) 문자열 상수를 두지 말고
`sqlSessionFactory.getConfiguration().getMappedStatement("<FQN>.<id>").getBoundSql(파라미터 Map)`에서 SQL(`?` 자리표시자)과 파라미터 순서를 얻는다
(`PricePredictionApiIntegrationTest.queriesUseIndexes`).

## 4. 설정(`application.yml`의 `mybatis`)

| 키 | 값 | 이유 |
| --- | --- | --- |
| `mapper-locations` | `classpath:mapper/**/*.xml` | 위 위치 규칙 |
| `configuration.auto-mapping-behavior` | `none` | `<resultMap>`에 적지 않은 열이 이름 추측으로 채워지지 않게 한다 |
| `configuration.map-underscore-to-camel-case` | `false` | 열과 record 구성요소의 대응을 `<resultMap>`에 모두 적는다 |
| `configuration.local-cache-scope` | `statement` | 5장 |
| `configuration.cache-enabled` | `false` | 5장 |
| `configuration.log-prefix` | `mybatis.` | 8장 |

`type-aliases-package`·`type-handlers-package`는 쓰지 않는다. XML에는 전체 클래스 이름을 적고 중첩 record는 `바깥$안`으로 적는다.

## 5. 캐시

- **1차(로컬) 캐시: `statement`.** MyBatis 기본값 `session`은 같은 Spring 트랜잭션 안에서 같은 조회를 반복하면 DB에 가지 않고 **같은 객체**를 돌려준다.
  같은 트랜잭션에서 JdbcTemplate이 쓴 변경은 이 캐시를 비우지 않아 낡은 값을 읽는다. 옮기기 전(JdbcTemplate)처럼 호출마다 조회하게 한다.
  (`statement`는 중첩 select의 문장 내부 캐시만 남긴다.)
- **2차(namespace) 캐시: 끔.** `<cache/>`·`<cache-ref/>`를 두지 않는다. 가격 행은 ML 적재 프로세스처럼 이 매퍼를 거치지 않는 쓰기가 있고, 인스턴스가 늘면
  메모리 캐시끼리 어긋난다. 캐시가 필요하면 매퍼 설정이 아니라 별도 설계로 정한다.

## 6. 결과 매핑과 타입

record는 `<resultMap>`의 `<constructor>`로 만든다. `<arg>`는 **record 구성요소와 같은 순서**로 쓰고 `name`·`column`·`javaType`을 모두 적는다
(`name` 대응은 `-parameters` 컴파일에 의존하며 Spring Boot 부모 POM이 켠다). `resultType`은 `LocalDate`·`Long` 같은 단일 값에만 쓴다.

| DB 열 | Java | `javaType` | 주의 |
| --- | --- | --- | --- |
| `BIGINT NOT NULL` | `long` | `_long` | `_long`은 원시형, `long`은 `Long`이다 |
| `INT NOT NULL` | `int` | `_int` | |
| `BOOLEAN NOT NULL` | `boolean` | `_boolean` | |
| nullable 숫자·불리언 | `Long`·`Integer`·`Boolean` | `java.lang.Long` 등 | 원시형으로 받으면 NULL에서 실패한다 |
| `VARCHAR`·`TEXT` | `String` | `java.lang.String` | |
| `DATE` | `LocalDate` | `java.time.LocalDate` | 내장 핸들러가 `getObject(.., LocalDate.class)`를 쓴다 |
| `DATETIME(6)` | `LocalDateTime` | `java.time.LocalDateTime` | KST 벽시계 시각을 변환 없이 읽고 쓴다(마이크로초 유지). `Instant`·`Timestamp`로 받지 않는다. 오프셋은 서비스가 `ClockConfig.KST`로 붙인다 |
| `DECIMAL` | `BigDecimal` | `java.math.BigDecimal` | 열의 자릿수가 그대로 온다(`1234.5000`). 비교는 `compareTo`. 반올림은 매퍼에서 하지 않는다 |
| 상태 문자열 | enum | enum FQN + `typeHandler` | 아래 |

- **NULL:** nullable 열은 참조형으로 받고 그대로 `null`을 넘긴다. SQL에서 다른 값으로 채우지 않는다.
- **enum:** 내장 `EnumTypeHandler`(`valueOf`)에 기대지 말고, 도메인에 정해진 변환(예: `PriceStatus.fromDatabase`)이 있으면 그것을 부르는 `BaseTypeHandler`를
  `<arg typeHandler="…">`로 지정한다. 전역 등록은 하지 않는다. `EnumOrdinalTypeHandler`는 쓰지 않는다.
- **단일 행:** `Optional<T>`를 반환한다. 유일 키가 아니면 SQL에 `ORDER BY … LIMIT 1`을 둔다(두 행 이상이면 `TooManyResultsException`).
  `MAX()`처럼 NULL 한 행이 오는 조회도 `Optional`이면 빈 값이 된다.
- **목록:** 행이 없으면 빈 목록이다. 정렬은 SQL의 `ORDER BY`로 정하고 동률이 가능하면 유일한 열까지 적는다.
- **전부 NULL인 행:** MyBatis는 선택한 열이 모두 NULL인 행을 객체가 아니라 `null`로 만든다. NOT NULL 열(보통 ID)을 하나 이상 선택한다.

## 7. 파라미터와 동적 SQL

- **파라미터는 `#{}`로만 바인딩한다. `${}`는 쓰지 않는다**(문자열 치환이라 SQL 주입이 된다). 정렬처럼 식별자가 바뀌어야 하면 `<choose>`로 정해진 SQL 조각을
  고른다. 주석에도 `${`를 남기지 않는다(`PriceMapperIntegrationTest.configuration`이 모든 XML에서 이 문자열을 거부한다).
- 파라미터가 있는 추상 메서드는 하나여도 `@Param`을 붙인다.
- 동적 SQL은 **호출 인자에 따라 문장 모양이 실제로 달라질 때만** 쓴다: `IN` 목록(`<foreach>`), 선택 조건(`<if>`), 정해진 정렬 중 하나(`<choose>`).
  서로 뜻이 다른 조회를 하나의 문장에 합치지 않는다.
- **빈 `IN` 목록은 SQL 오류다.** `default` 메서드에서 먼저 빈 결과를 돌려준다. `<if>`로 `IN` 절만 빼면 조건이 사라져 전체 행이 나오므로 그렇게 하지 않는다.
- `<`는 XML에서 `&lt;`로 쓴다.

## 8. 로그

MyBatis는 로거 `log-prefix + 문장 id`의 DEBUG에서 SQL을, 같은 곳에서 **파라미터 값**을(TRACE에서는 결과 행까지) 남긴다.

- 접두어를 `mybatis.`로 둬서 `com.agrihungry: DEBUG`(local)에 딸려 켜지지 않는다.
- `application-prod.yml`은 `logging.level.mybatis: INFO`로 고정한다. `root`나 `com.agrihungry`를 환경 변수로 올려도 SQL 파라미터는 나가지 않는다.
  운영에서 `logging.level.mybatis`를 DEBUG 이하로 올리지 않는다.
- 로컬에서 SQL을 보려면 개인 설정에 `logging.level.mybatis: DEBUG`를 둔다.
- `mybatis.configuration.log-impl`(특히 `StdOutImpl`)은 설정하지 않는다. 로그 레벨을 거치지 않는다.

## 9. 트랜잭션

MyBatis와 JdbcTemplate(테스트 픽스처)은 **같은 `DataSource`와 같은 트랜잭션 매니저**를 쓴다. 트랜잭션 매니저는 Spring Boot가 자동 구성하는
`JdbcTransactionManager`(`DataSourceTransactionManager`의 하위 타입)다. `@Transactional` 안에서는 한 커넥션·한 트랜잭션이며 `readOnly = true`의 일관
스냅샷도 같이 적용된다. 별도 `SqlSessionFactory`·트랜잭션 매니저를 만들지 않는다. 트랜잭션 밖의 호출은 문장마다 자동 커밋이다.

- **변경 감지가 없다.** 조회한 객체(`Member` 등)의 값을 바꿔도 저장되지 않는다. 모든 갱신은 매퍼의 `UPDATE` 문장이다. 갱신 문장은 `updated_at`도 직접 쓴다.
- **쓰기는 호출 즉시 실행된다.** 커밋 시점의 flush가 없으므로 제약 위반은 그 호출에서 난다.
- **커밋·롤백 실패의 타입:** `JdbcTransactionManager`는 번역할 수 있는 `SQLException`을 `DataAccessException` 계열로, 그 밖은
  `TransactionSystemException`으로 던진다. 커밋 실패를 가려 잡는 코드는 둘 다 고려한다.

SCRUM-93 전(JPA 혼용 시기)에 확인한 경로의 기록이다. 아래 "JPA" 설명은 모두 없어졌고 트랜잭션 경계는 그대로다.

- **2단계(2026-12-05, 게시글·댓글·좋아요·조회 기록·탈퇴):** 같은 트랜잭션의 JPA 호출이 없어 `flush()`를 더하지 않았다.
- **3단계(2026-12-06, 회원·팔로우·프로필·세션 정리)의 트랜잭션 경계:**

| 경로(트랜잭션) | 매퍼 SQL |
| --- | --- |
| `FollowService.followers`·`followings`(`readOnly`) | `isActive`, 목록 |
| `FollowService.follow`·`unfollow`(`DeadlockRetryTransaction`) | 회원 `FOR SHARE`, 관계 INSERT·DELETE, 팔로워 수, 알림 |
| `ProfileService`의 조회(`readOnly`) | 프로필·소셜 제공자·글 ID, 게시글 요약(2단계 매퍼) |
| `ProfileService.update`(`@Transactional`) | 회원 `FOR UPDATE`, 닉네임 확인·갱신, 자기소개 갱신, 같은 트랜잭션의 재조회 |
| `ProfileImageService.replace`·`detach`(`TransactionTemplate`) | 회원 `FOR UPDATE`, 이미지 갱신, 삭제 대기열 기록 |
| `MemberWithdrawalService`의 한 시도 | 회원 잠금 → 이미지 해제·기록 → `WITHDRAWN`·소셜 해제 → 세션 정리 기록 → 좋아요·팔로우 삭제 |
| `PasswordChangeService`·`PasswordResetService`의 커밋(`REQUIRES_NEW`) | 조건부 비밀번호 UPDATE 하나 |
| `ProfileImageCleanup`·`WithdrawnSessionCleanup`의 가져가기(`TransactionTemplate`) | 대기열 잠금·임대 |

- **6단계(2026-12-07, 가입 저장·인증 조회):**

| 경로(트랜잭션) | 매퍼 SQL |
| --- | --- |
| `MemberService.signUp`(`@Transactional`) | 중복 확인, `MemberMapper.insert` → `MemberSignupConsentMapper.insert` |
| `MemberService.isEmailAvailable`·`isNicknameAvailable`(`readOnly`) | 중복 확인 |
| `SocialSignupService`의 사전 검사(짧은 `TransactionTemplate`) | `findByActiveSocialIdentity`, 중복 확인 2개 |
| `SocialSignupService`의 저장(`DeadlockRetryTransaction`) | 회원 → 소셜 계정 → 동의 INSERT |
| `AccessAuthenticator`·`AuthService`·`SocialLoginService`의 회원 조회 | 트랜잭션·동기화 모두 없음(자동 커밋) |

- **예외:** `mybatis-spring`이 DB 예외를 Spring `DataAccessException` 계열로 바꾼다. 다만 매핑 오류 등은 `MyBatisSystemException`이 되므로, 특정 예외를 잡던
  저장소를 옮길 때는 그 경로를 테스트로 확인한다.

- **4단계에서 확인한 경로(2026-12-06, 알림):** 알림 매퍼의 쓰기·조회 트랜잭션에도 JPA 호출이 없다. 원천 트랜잭션의 쓰기(팔로우·게시글·댓글)와 알림 저장이
  모두 매퍼가 됐고 같은 트랜잭션·커넥션이다. `flush()`를 더하지 않았다.

### 9.1 동기화만 켜진 범위의 매퍼 호출과 커넥션 반환 (3단계, 2026-12-06)

`@Transactional(propagation = NEVER)`(`NOT_SUPPORTED`, 트랜잭션 밖의 `SUPPORTS`도 같다)인 메서드 안에는 **실제 트랜잭션은 없고 트랜잭션 동기화만 켜진다.**
이 범위에서 트랜잭션 밖의 매퍼를 부르면 `mybatis-spring`이 `SqlSession`을 스레드에 묶고, 그 세션의 커넥션은 **범위가 끝날 때까지** 풀로 돌아가지 않는다.
같은 스레드가 이어서 새 트랜잭션을 열면 묶인 세션은 잠시 내려놓지만 커넥션은 그대로라 한 스레드가 풀 커넥션 2개를 잡는다. 동시 요청이 풀 크기만큼이면
모두가 하나를 쥔 채 두 번째를 기다린다. JdbcTemplate은 문장이 끝나면 참조 수가 0이 되어 새 트랜잭션이 시작될 때 반환했으므로, 저장소를 옮기면서 생긴 차이다.

- **규칙: 동기화만 켜진 범위(또는 거기서 호출될 수 있는 코드)의 매퍼 호출은 `TransactionTemplate`의 짧은 트랜잭션 안에서 한다.** 트랜잭션이 끝나면 커넥션이
  반환된다. 문장마다 하나씩 감싸면 이전의 자동 커밋과 커밋 단위가 같다.
- 그 트랜잭션 안에 Redis·객체 저장소 같은 외부 호출을 넣지 않는다.
- 트랜잭션도 동기화도 없는 호출(`@Transactional`이 없는 서비스, `@Scheduled`)은 문장마다 커넥션을 얻고 반환하므로 감쌀 필요가 없다. 다만 같은 코드를
  `NEVER` 범위에서도 부르면 감싼다.
- `NEVER`·`NOT_SUPPORTED`·`SUPPORTS` 메서드를 새로 만들거나 그 안에 호출을 더하면, 호출되는 매퍼 경로를 이 규칙으로 확인한다.
- 확인 방법: 실제 풀(Hikari MXBean의 활성 수)로 지점마다 세고, 여유 커넥션 1개로 경로가 끝나는지 본다(`MemberWithdrawalConnectionIntegrationTest`). DB 없는 mock
  `TransactionTemplate`으로는 이 문제가 드러나지 않는다.

2026-12-06 점검(1~3단계 매퍼 전체):

| 동기화만 켜진 범위 | 안에서 부르는 매퍼 | 결과 |
| --- | --- | --- |
| `MemberWithdrawalService.withdraw`(둘) → `WithdrawnSessionCleanup.purgeNow` → `ProfileImageCleanup.deleteNow` | 두 정리 대기열 매퍼 | 가져가기 밖의 호출(활성·참조 확인, 항목 삭제·임대 해제·실패 기록)을 짧은 트랜잭션으로 감쌌다. 탈퇴 본문은 `DeadlockRetryTransaction` 안이다 |
| `SocialSignupService.signUp`(둘) | 회원 조회·저장 매퍼와 Redis(2026-12-06 점검 당시에는 JPA 저장소) | 매퍼는 없지만 **JPA 저장소만 써도 같은 문제가 난다**(2026-12-06 실측: `@Query` 저장소 조회가 EntityManager 커넥션을 범위 끝까지 쥐고, Hibernate `DELAYED_ACQUISITION_AND_HOLD`, 쓰기 트랜잭션에서 2개). 트랜잭션 밖 조회 3개를 짧은 `TransactionTemplate` 트랜잭션으로 감싸 1개가 됐다. `SocialSignupConnectionIntegrationTest` |

그 밖의 매퍼 호출은 실제 트랜잭션 안이거나, 트랜잭션·동기화가 모두 없는 경로(비밀번호 확인, 이미지 읽기·전달, 정리 스케줄러 등)다. `SUPPORTS`·`NOT_SUPPORTED`와
직접 등록한 동기화는 없고, `AFTER_COMMIT` 리스너(`NotificationStreams`)는 매퍼를 부르지 않는다.

2026-12-06 점검(4단계 알림 매퍼). 동기화만 켜진 범위에서 불리는 경로가 없어 짧은 트랜잭션을 더하지 않았다.

| 호출 경로 | 매퍼 호출 시점의 트랜잭션 |
| --- | --- |
| `FollowService.follow` → `NotificationWriter.followed` | 실제 트랜잭션(`DeadlockRetryTransaction`), 작성기는 `MANDATORY` |
| `PostCommandService.create`·`CommentService.create`·`CommentService.update`(R-4, `commentEdited`) → `NotificationWriter` | 실제 트랜잭션(`@Transactional`), `MANDATORY` |
| `NotificationService.list`·`unreadCount`·`markRead` | 실제 트랜잭션 |
| `NotificationService.markAllRead`(N-4) | 트랜잭션·동기화 모두 없음(자동 커밋). 호출자는 컨트롤러뿐 |
| `NotificationRetentionScheduler` → `NotificationRetention` | 트랜잭션·동기화 모두 없음(문장마다 자동 커밋) |
| `NotificationStreams`의 `AFTER_COMMIT` 리스너 | 매퍼를 부르지 않는다(작업 풀에 신호를 예약한다) |

2026-12-06 점검(5단계 가격 적재 매퍼). 해당 경로가 없어 짧은 트랜잭션을 더하지 않았다. 적재 서비스에는 `@Transactional`이 없고 호출자는 `PriceLoadRunner`
(`ApplicationRunner`)뿐이다.

| 호출 경로 | 매퍼 호출 시점의 트랜잭션 |
| --- | --- |
| `ActualLoadService`의 쓰기 전체 | 실제 트랜잭션 하나(`TransactionTemplate`) |
| `PredictionLoadService`의 `findBatch`, 재실행 비교(`results`와 카탈로그 조회), `markFailed`의 재조회 | 트랜잭션·동기화 모두 없음(문장마다 자동 커밋). 이 뒤에 여는 트랜잭션에 커넥션을 넘겨 들고 가지 않는다 |
| `PredictionLoadService`의 T1·T2·T3 | 각각 실제 트랜잭션(`TransactionTemplate`) |

여유 커넥션 하나로 실측 적재와 예측 생성·재실행·실패 표시가 끝나는 것을 `PriceLoadIntegrationTest.loadPathsNeedOneConnection`이 고정한다. 적재 서비스를
`NEVER` 같은 범위에서 부르는 코드를 만들면 이 점검을 다시 한다.

2026-12-15 점검(SCRUM-143 탈퇴 회원 개인정보 정리).

| 동기화만 켜진 범위 | 안에서 부르는 매퍼 | 결과 |
| --- | --- | --- |
| `WithdrawnMemberPurge.purgeDue` → 회원별 트랜잭션, `ProfileImageCleanup.deleteNow` | `MemberPurgeMapper`, 이미지 삭제 대기열 매퍼 | 대상 조회(`selectDueIds`)를 짧은 트랜잭션으로 감쌌다. 회원별 매퍼 호출과 `record`는 `DeadlockRetryTransaction` 안이고, `deleteNow`의 호출은 이미 짧은 트랜잭션이다. `WithdrawnMemberPurgeConnectionIntegrationTest` |

## 10. 테스트

- **매퍼 테스트:** `<도메인>/mapper/<대상>MapperIntegrationTest`(1단계는 `price/mapper/PriceMapperIntegrationTest`). 실제 MySQL(Testcontainers,
  `TestcontainersConfiguration`) + `@SpringBootTest` + `@ActiveProfiles("test")` + `@Transactional`(끝나면 되돌림). H2나 `@MybatisTest` 슬라이스는 쓰지 않는다
  (콜레이션·`DATETIME(6)`·CHECK가 계약이다).
- 문장마다 최소한 **결과 없음, nullable 열, 정렬 동률, 날짜·시각 경계(양끝 포함 여부)** 중 해당하는 것을 본다. 설정(4장)과 "모든 추상 메서드에 문장이 있다"도
  단언한다. XML 누락·오타는 컴파일이 아니라 호출할 때 드러난다.
- 픽스처는 JdbcTemplate으로 넣어도 된다. 검증 대상인 매퍼로 넣고 같은 매퍼로 읽지 않는다.
- **호출자의 단위 테스트**는 매퍼 인터페이스를 Mockito로 대신한다. `mock()`은 `default` 메서드도 대체하므로 계약 메서드를 그대로 stub한다.
- **저장소를 옮기는 순서:** 옮기기 전에 그 저장소를 쓰는 통합 테스트의 통과 건수를 기록하고, 옮긴 뒤 단언을 바꾸지 않고 같은 건수가 통과하는지 본다.

## 11. 쓰기·잠금 매퍼 (2단계: 게시글·댓글)

1단계는 읽기 전용이었다. 쓰기 저장소를 옮길 때는 아래를 따른다.

### 11.1 생성 키

`useGeneratedKeys`는 값을 파라미터 객체에 **써 넣는다**. record·`@Param` 낱개 값에는 쓸 수 없으므로 매퍼 인터페이스의 중첩 `final class New…`(불변 필드 +
`id`만 `@Setter`)를 만들고, 계약 이름의 `default` 메서드가 객체를 만들어 `insert…Row`를 부른 뒤 ID를 돌려준다. XML은
`useGeneratedKeys="true" keyProperty="<@Param 이름>.id" keyColumn="id"`다. ID가 없으면 `IllegalStateException`이다(옮기기 전과 같다).
호출자 단위 테스트는 `default` 메서드(`insertPost` 등)를 stub하므로 이 객체를 볼 일이 없다.

### 11.2 영향 행 수

매퍼의 `int` 반환은 JdbcTemplate처럼 드라이버의 `executeUpdate` 값이다(batch executor를 쓰지 않는다). `attachImage`(1/0), `consumeUploadReservation`,
`PostLikeMapper.delete`가 이 값에 기대며 매퍼 통합 테스트로 고정한다. `INSERT … ON DUPLICATE KEY UPDATE`의 값은 드라이버 설정에 따라 달라 돌려주지 않는다.

### 11.3 NULL 파라미터

nullable 파라미터에는 `jdbcType`을 적는다(`#{itemId,jdbcType=BIGINT}`, `#{guestHash,jdbcType=VARBINARY}`). enum을 문자열 열에 쓸 때는 내장 핸들러가
`name()`을 바인딩한다(`CleanupReason`).

### 11.4 여러 행 삽입

`insertImages`·`insertMentions`는 `default` 메서드가 **한 행에 INSERT 한 문장**을 순서대로 실행한다. 저장소의 `DB_URL` 예시(`.env.example`,
`deploy/prod.env.example`)에는 `rewriteBatchedStatements`가 없어 옮기기 전 `batchUpdate`도 서버에는 행마다 INSERT가 갔다. `<foreach>` 다중 VALUES나 batch
executor로 바꾸면 문장 모양이나 영향 행 수·예외가 달라진다. 원자성은 호출자의 `@Transactional`이 준다.

예외는 `NotificationMapper.insertAll`이다(SCRUM-175). 팔로워 수만큼 왕복하던 것을 줄이려고 500행씩 `<foreach>` 다중 VALUES 한 문장(`insertRows`)으로 넣는다.
넣는 순서는 입력 순서다. 유일 키 위반은 그대로 `DuplicateKeyException`이며 `INSERT IGNORE`·`ON DUPLICATE KEY`를 쓰지 않는다.

### 11.5 잠금·원자적 갱신

`FOR SHARE`·`FOR UPDATE`·`SKIP LOCKED`, `attempts = attempts + 1`, `LEAST(…)` upsert는 문장 그대로 옮긴다. 서비스의 트랜잭션 경계와 잠금 순서는 바꾸지 않는다.
존재 여부만 보는 잠금 조회는 `Long`을 받는 `select…`와 `boolean`을 돌려주는 `default` 메서드로 나눈다.

### 11.6 동적 SQL

- 선택 조건은 `<sql id="filter">` 하나를 `count`와 `pageIds`가 같이 쓴다. 값은 모두 `#{}`다.
- 검색어는 Java(`PostMapper.escapeLike`, 이스케이프 문자 `!`)에서 와일드카드를 이스케이프한 뒤 `%…%`로 바인딩하고 SQL에 `ESCAPE '!'`를 둔다.
- 정렬은 `<choose>`가 enum 상수마다 고정 `ORDER BY` 조각을 고른다. `<otherwise>`를 두지 않아 분기가 빠진 새 상수는 다른 정렬로 대신되지 않고 SQL 오류가 난다.
  새 정렬을 더하면 XML 분기와 `PostMapperIntegrationTest.sortsAndPaging`을 같이 고친다.
- 다른 매퍼의 `<resultMap>`·`<sql>`은 전체 이름(`com.agrihungry.post.mapper.PostMapper.imageRow`)으로 참조한다.

### 11.7 예외 변환

`mybatis-spring`을 거친 뒤에도 호출자가 잡는 타입은 같다. 매퍼 통합 테스트로 확인한다.

| 상황 | 타입 | 잡는 곳 |
| --- | --- | --- |
| 유일 키 위반(좋아요, 이미지 위치, 언급) | `DuplicateKeyException` | `PostLikeService` → 409 `ALREADY_LIKED` |
| 잠금 대기 초과 | `PessimisticLockingFailureException` 계열 | `PostViewService`(기록만 건너뜀) |
| 교착(MySQL 1213) | `PessimisticLockingFailureException` 계열, 원인 사슬에 `SQLException` | `DeadlockRetryTransaction`(`PostEngagementCrossCheckIntegrationTest`의 실제 경합) |
| 외래 키 위반 | `DataIntegrityViolationException` | 없음 |
| 유일 키 위반(가입의 `uk_member_active_email`·`uk_member_active_nickname`) | `DuplicateKeyException` | `MemberService` → 409 `EMAIL_DUPLICATED`·`NICKNAME_DUPLICATED`(`DuplicateKeys`가 인덱스 이름을 읽는다) |
| 유일 키 위반(소셜 가입의 위 둘·`uk_social_account_provider_active_subject`) | `DuplicateKeyException` | `SocialSignupService` → `SOCIAL_EMAIL_CONFLICT`·`NICKNAME_DUPLICATED`·`SIGNUP_TOKEN_INVALID` |
| 유일 키 위반(팔로우 `uk_follow_follower_id_following_id`) | `DuplicateKeyException` | `FollowService` → 409 `ALREADY_FOLLOWING` |
| 유일 키 위반(닉네임 `uk_member_active_nickname`) | `DuplicateKeyException` | `ProfileService` → 409 `NICKNAME_DUPLICATED` |
| 유일 키 위반(알림 `uk_notification_source_recipient`) | `DuplicateKeyException` | 없음. 원천 트랜잭션까지 롤백되고 500(`NotificationApiIntegrationTest`) |
| 커넥션 획득 실패 | `DataAccessException`(하위 타입은 JdbcTemplate과 다르다, 11.10) | 비밀번호 변경·재설정·탈퇴 재인증 → 503 `AUTH_STATE_UNAVAILABLE` |

### 11.8 테스트에서 매퍼 spy

`@MockitoSpyBean`으로 매퍼(JDK 프록시)를 감싸면 추상 메서드에는 `invocation.callRealMethod()`를 쓸 수 없다. 실제 호출은
`mockingDetails(spy).getMockCreationSettings().getDefaultAnswer().answer(invocation)`로 넘긴다(`PostLikeDeadlockRetryIntegrationTest`).

### 11.9 상수 조건과 존재·필수 단일 행 (3단계)

- 호출 인자에 따라 바뀌지 않는 상태 값(`'ACTIVE'`, `'WITHDRAWN'`)은 파라미터로 넘기지 않고 XML에 리터럴로 적는다. 계약 메서드가 추상 메서드로 남아 감싸는
  `default`가 필요 없다.
- `queryForList("SELECT 1 …")`로 존재를 보던 메서드는 `Integer`를 받는 `select…`와 `boolean` `default` 메서드로 나눈다(11.5와 같은 방식).
- 행이 반드시 있어야 하는 `queryForObject`를 원시형으로 바로 선언하지 않는다. 행이 없으면 `DataAccessException`이 아닌 `BindingException`이 난다.
  `Integer`로 받고 `default` 메서드가 `EmptyResultDataAccessException`을 던진다(`MemberPasswordMapper.lockAuthVersion`).
- 컬럼 이름이 방향에 따라 바뀌는 목록은 `<choose>`가 고정 컬럼 이름을 고른다(`FollowMapper.selectPage`의 `Direction`, `<otherwise>` 없음).

### 11.10 저장소 애너테이션이 사라지며 달라지는 것 (3단계)

- 커넥션을 얻지 못하면 JdbcTemplate은 `CannotGetJdbcConnectionException`, 매퍼는 `MyBatisSystemException` 계열이다. 둘 다 `DataAccessException`이고
  호출자는 그 타입으로 잡는다(`MapperConnectionFailureTest`). 하위 타입으로 분기하는 코드를 새로 만들지 않는다.
- 매퍼는 `@Repository`가 아니라서 저장소 안에서 던진 `IllegalStateException`(생성 키 없음)이 `@Repository` 예외 변환을 거치지 않는다. 정상 경로에서는 나지 않는다.
- `JdbcRepository`를 `@MockitoSpyBean`하던 테스트는 매퍼로 바꾸면 11.8의 위임이 필요하다. `doThrow`처럼 실제 호출이 없는 stub은 그대로다.

### 11.11 컬렉션 삽입·예외 타입 비교·프록시 대역 (4단계: 알림)

- 행마다 다른 값이 **getter가 아닌 메서드**에서 나오면(`NotificationType.sourceType()`) XML에서 필드 리플렉션에 기대지 말고 `default` 메서드가 `@Param`
  값으로 담아 넘긴다(`NotificationMapper.insertAll` → `InsertRow` → `insertRows`).
- 알림의 여러 행 INSERT(11.4)는 한 행이 실패하면 **그 문장의 행이 하나도 들어가지 않는다.** 500행을 넘어 나뉜 앞 문장은 남으므로 원자성이 필요한 호출은
  트랜잭션 안이어야 한다(알림 작성기는 `MANDATORY`).
- 호출자가 잡지 않는 제약 위반(알림의 외래 키·CHECK)도 타입이 같은지는, 옮기기 전과 같은 SQL의 `NamedParameterJdbcTemplate.batchUpdate`와 매퍼를 한 테스트에서
  같은 위반으로 실행해 비교한다(`NotificationMapperIntegrationTest.sameExceptionTypesAsJdbcBatch`).
- 스프링 컨텍스트의 spy 없이 일부 호출만 실패시키는 대역은 `mock(매퍼.class, delegatesTo(실제 빈))`으로 만들고, stub 안에서는 실제 빈을 직접 부른다
  (`NotificationRetentionIntegrationTest.failureKeepsCommittedBatches`).

### 11.12 조건부 기능의 매퍼·전용 매퍼·하위 패키지 (5단계: 가격 적재)

- **실행 방식:** 적재기는 별도 프로세스가 아니라 웹 앱이 기동하면서 같은 컨텍스트에서 돈다(`app.price.load.enabled=true`,
  `deploy/compose.price-load.yaml`). 따라서 매퍼 스캔이 그대로 적용된다.
- **스위치와 매퍼 빈:** `price.load.mapper.PriceWriteMapper` 빈은 스위치가 꺼져 있어도 항상 만들어진다. 스캔이 `MyBatisConfig` 하나이고 스캔 등록에는 기능별
  조건을 붙일 수 없기 때문이다. 매퍼는 상태가 없고 부르기 전에는 SQL을 실행하지 않는다. 꺼짐에서 만들지 않는 것은 부르는 쪽(적재 서비스·러너·저널,
  `PriceLoadConfiguration`)이며, 실제 `@MapperScan`을 거치는 `PriceLoadGateTest`(DB 없음)와 `PriceWriteMapperIntegrationTest.defaultOffContext`가 본다.
- **하위 패키지:** 한 도메인 안의 닫힌 기능이 자기 SQL을 가지면 `com.agrihungry.<도메인>.<기능>.mapper`에 둔다(스캔 규칙 `com.agrihungry.**.mapper`에 맞는다).
  XML은 2장대로 `mapper/<도메인>/`이다.
- **전용 의도:** 옮기기 전 `PriceWriteJdbcRepository`는 package-private였다. 매퍼는 다른 패키지(`price.load`)에서 불러야 해 공개 인터페이스가 된다.
  `PriceWriteMapperUsageTest`가 main에서 `com.agrihungry.price.load.mapper`를 참조하는 파일이 `price/load` 아래뿐인지 본다. 쓰기 SQL이 있으므로 조회
  API에서 쓰지 않는다.
- **호출자의 package-private 타입을 인자로 받기:** 매퍼 패키지에서 보이지 않는 입력 record(`SeriesId`, `Day`)를 공개하지 않고, 매퍼가 필요한 값만 중첩
  인터페이스(`ItemKey`, `DailyValue`)로 선언하고 그 record가 구현한다. 호출 코드는 그대로이고 매퍼는 `price.load`를 참조하지 않는다. 계약 메서드(`default`)가
  값을 꺼내 `@Param`으로 넘긴다.
- **예외 클래스가 기록에 남는 곳:** 적재 기록의 `DB_ERROR` 위치는 예외의 단순 클래스 이름이다. 유일 키·외래 키·CHECK·길이 초과는 JdbcTemplate과 같은 클래스인
  것을 `PriceWriteMapperIntegrationTest.sameExceptionTypesAsJdbcTemplate`이 비교한다(통합 테스트의 임시 CHECK 위반은 `UncategorizedSQLException`).
  **다른 것은 커넥션 획득 실패다:** 트랜잭션 밖 호출(`findBatch` 등)에서 위치가 `CannotGetJdbcConnectionException`에서 `MyBatisSystemException`으로
  바뀐다(코드 `DB_ERROR`는 같다, 11.10). 트랜잭션 시작 실패는 `TransactionException`이라 바뀌지 않는다.

### 11.13 도메인 객체를 저장·조회하는 매퍼 (6단계: 회원·소셜 계정·가입 동의)

- `Member`는 record가 아니라 서비스가 그대로 쓰는 도메인 객체다. `MemberMapper.xml`의 `<resultMap>`은 `<constructor>` 대신 `<id>`·`<result>`로
  인자 없는 생성자 뒤에 필드를 채운다. 필드를 더하면 `<resultMap>`·열 목록(`columns`)·INSERT를 같이 고친다(자동 매핑이 꺼져 있다).
- INSERT는 계약 이름의 `default` `insert(객체, now)`가 `createdAt`·`updatedAt`을 채우고(`BaseTimeEntity.markCreated`) `insertRow`를 부른다. `now`는
  호출자가 `Clock`을 KST로 바꿔 만든다. 생성 키는 객체의 `id` 필드에 바로 써 넣는다(11.1의 별도 `New…` 클래스를 두지 않는다).
- 낙관적 잠금(`@Version`)은 원래 없었다. 동시 변경은 `auth_version` 조건부 UPDATE와 행 잠금이 막는다.
- **스키마 검증:** `ddl-auto: validate`의 기동 시 열·타입 검사는 없어졌고 대신하는 기동 검사는 두지 않는다. 마이그레이션은 Flyway가 적용·검증하고, 매퍼
  SQL과 스키마의 어긋남은 통합 테스트(`MemberAccountMapperIntegrationTest` 등)가 잡는다.

## 12. 남은 것

- 6단계(회원)까지 옮겨 main에 JdbcTemplate·JPA 사용처가 없다. 테스트의 픽스처·검증은 JdbcTemplate을 계속 쓴다(10장).
- 새 SQL 저장소는 이 문서를 따라 매퍼로 만든다.

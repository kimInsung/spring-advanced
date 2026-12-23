# SPRING ADVANCED

Spring Boot 기반 일정 관리(Todo) 서비스의 코드 품질 개선, N+1 해결, 테스트 수정, Interceptor·AOP 기반 어드민 로깅, 그리고 외부 API 연동 성능·안정성 개선을 단계별로 수행한 프로젝트입니다.

## 기술 스택

- Java 17 / Spring Boot 3.3.3
- Spring Web, Spring Data JPA, Spring Validation, Spring AOP
- MySQL, JJWT 0.11.5, BCrypt, Lombok
- JUnit 5, Mockito, AssertJ, MockMvc

---

## Lv 0 ~ Lv 5 구현 요약

| 단계 | 주제 | 주요 구현 및 개선 내용 |
| --- | --- | --- |
| **Lv 0** | 프로젝트 세팅 및 분석 | 로컬 환경(`application.properties`, JWT 시크릿 키, DB 연결) 구성 및 도메인·인증 흐름 분석 |
| **Lv 1** | ArgumentResolver | `WebConfig`에 `AuthUserArgumentResolver`를 등록하여 `@Auth AuthUser` 파라미터 바인딩이 정상 동작하도록 수정 |
| **Lv 2-1** | 코드 개선 - Early Return | `AuthService.signup()`에서 비밀번호 인코딩보다 이메일 중복 검증을 먼저 수행해 불필요한 연산 방지 |
| **Lv 2-2** | 코드 개선 - 조건문 정리 | `WeatherClient.getTodayWeather()`의 불필요한 중첩 `if-else` 제거로 가독성 개선 |
| **Lv 2-3** | 코드 개선 - Validation 분리 | `UserService.changePassword()`의 비밀번호 정책 검증을 `UserChangePasswordRequest` DTO(`@Pattern`, `@Valid`)로 이전 |
| **Lv 3** | N+1 문제 해결 | `TodoRepository.findAllByOrderByModifiedAtDesc()`의 JPQL `fetch join`을 `@EntityGraph(attributePaths = {"user"})`로 전환해 페이징 조회 시 N+1 방지 |
| **Lv 4** | 테스트 코드 수정 | `PasswordEncoderTest` 인자 순서 수정, `CommentServiceTest`/`ManagerServiceTest` 기대 예외·메시지 정정, `ManagerService.saveManager()`의 `todo.getUser() == null` NPE 방어 추가 |
| **Lv 5** | Interceptor & AOP 로깅 | `JwtFilter`에서 `/admin` 인가 로직을 분리(Filter=인증, Interceptor=어드민 인가·로깅)하고 `AdminAuthInterceptor`를 `WebConfig`(`/admin/**`)에 등록. `spring-boot-starter-aop` 추가 후 `aop.AdminAccessLoggingAspect`(`@Around`)로 `CommentAdminController.deleteComment()`, `UserAdminController.changeUserRole()` 실행 전후 사용자 ID·요청 시각·URL·요청/응답 본문(JSON) 로깅 및 테스트 8건 추가 |

---

## Lv 6. 내가 정의한 문제와 해결 과정

> **주제**: `WeatherClient` 일별 캐싱 적용 및 외부 API 타임아웃·예외 처리 개선

### 1. 문제 인식 및 정의

일정 생성 API(`POST /todos`) 호출 흐름을 추적하던 중 `TodoService.saveTodo()`와 `WeatherClient.getTodayWeather()`에서 세 가지 구조적 문제를 발견했습니다.

1. **불필요한 외부 HTTP API 중복 호출 (성능 병목)**
   - `TodoService.saveTodo()`는 일정이 생성될 때마다 `weatherClient.getTodayWeather()`를 호출합니다.
   - `WeatherClient`는 매 요청마다 외부 정적 JSON(`https://f-api.github.io/f-api/weather.json`) 전체를 HTTPS로 새로 내려받아 오늘 날짜(`MM-dd`)의 날씨를 선형 탐색합니다.
   - 날짜별 날씨는 하루 동안 변하지 않는 값임에도 동일 날짜에 일정이 100건 생성되면 동일한 외부 HTTP 요청이 100회 반복됩니다.
2. **타임아웃 미설정 + `@Transactional` 내부 외부 I/O로 인한 장애 전파 위험**
   - `WeatherClient`가 `new RestTemplateBuilder().build()` 기본값 그대로 `RestTemplate`을 생성하여 Connect/Read Timeout이 설정되어 있지 않습니다.
   - 게다가 `weatherClient.getTodayWeather()`가 `@Transactional` 메서드(`TodoService.saveTodo()`) 내부에서 실행되므로, 외부 API가 지연되면 DB 커넥션 풀(HikariCP)의 커넥션이 무한 대기 상태에 빠져 전체 서비스 장애로 확산될 위험이 있습니다.
3. **외부 API 오류 시 일관되지 않은 예외 처리 및 테스트 부재**
   - `RestTemplate.getForEntity()`는 4xx/5xx 응답이나 네트워크·타임아웃 오류 시 `RestClientException`을 즉시 던지기 때문에, 하단의 `if (!HttpStatus.OK.equals(...))` 분기에 도달하지 못하고 `ServerException` 대신 처리되지 않은 500 오류가 전파됩니다.
   - 또한 `LocalDate.now()`에 직접 의존해 날짜 경계 테스트가 어렵고, `WeatherClient` 단위 테스트 자체가 전무(0건)했습니다.

---

### 2. 의사결정 과정

오늘의 날씨 조회 성능과 장애 내성을 개선하기 위해 아래 3가지 캐싱 전략을 비교했습니다.

| 대안 | 장점 | 단점 | 채택 여부 |
| --- | --- | --- | --- |
| **대안 1. Spring Cache (`@Cacheable` + Caffeine/Redis)** | 선언적 캐시 관리, 분산 캐시(Redis)로 확장 용이 | 추가 의존성(`spring-boot-starter-cache`, Caffeine/Redis) 및 인프라 필요. 기본 `ConcurrentMapCache`는 TTL/eviction 미지원 | 보류 (단일 인스턴스 과제 범위에 과설계) |
| **대안 2. `ConcurrentHashMap<String, String>` 캐시** | 외부 의존성 없이 구현 간단, `computeIfAbsent`로 중복 호출 억제 | 날짜가 누적될수록 과거 날짜 엔트리가 자동 정리되지 않음(별도 eviction 필요) | 보류 |
| **대안 3. `volatile` + Double-Checked Locking (`CachedWeather` 단일 레코드)** | **O(1) 메모리**(오늘 날짜 1건만 보관, 자정 이후 자동 교체), 캐시 히트 시 **Lock-free 읽기**, 콜드 스타트 동시 요청 시 **Cache Stampede 방지(단 1회 호출)**, 추가 의존성 없음 | 단일 JVM 메모리 기반이므로 다중 인스턴스 환경에서는 인스턴스별 하루 1회 호출 발생 | **채택** |

**추가 설계 의사결정**
- **타임아웃 기준**: Connect `3초` / Read `5초`를 적용해 외부 장애 시 스레드와 DB 커넥션이 무한 블로킹되지 않도록 제한했습니다.
- **실패 비캐싱(Fail-safe)**: 외부 API 호출 중 `ServerException`이 발생하면 `cachedWeather`를 갱신하지 않아, 일시적 장애가 복구되면 다음 요청에서 즉시 정상 조회되도록 설계했습니다.
- **테스트 가능성 확보**: `Clock`과 대상 `URI`·타임아웃을 package-private 생성자로 주입 가능하게 열어두고, 운영 빈 생성자에는 `@Autowired`를 명시해 프로덕션 동작은 유지하면서 자정 날짜 변경·타임아웃·동시성 테스트를 100% 결정론적으로 검증할 수 있게 했습니다.

---

### 3. 해결 과정

#### 핵심 변경 파일
- `src/main/java/org/example/expert/client/WeatherClient.java`
  - `DateTimeFormatter("MM-dd")`와 기본 `URI`, 기본 타임아웃(`3s`/`5s`)을 `static final` 상수로 정리
  - `private record CachedWeather(String date, String weather)`와 `private volatile CachedWeather cachedWeather` 도입
  - `getTodayWeather()`에 Fast Path(Lock-free `volatile` 읽기) + Slow Path(`synchronized` Double-Checked Locking) 적용
  - `fetchTodayWeather()`에서 `RestClientResponseException`(4xx/5xx)과 `RestClientException`(타임아웃/네트워크 오류)을 모두 `ServerException`으로 일관되게 변환하고 로그 기록
- `src/test/java/org/example/expert/client/WeatherClientTest.java` *(신규, 8개 테스트)*
  - JDK 내장 `com.sun.net.httpserver.HttpServer`로 로컬 모의 HTTP 서버를 띄워 실제 TCP 통신·Jackson 역직렬화·소켓 타임아웃을 검증
  - 동일 날짜 100회 호출 시 HTTP 1회 호출 검증
  - `MutableClock`으로 날짜 변경(`12-23` → `12-24`) 시 캐시 자동 갱신 검증
  - 10개 스레드 `CountDownLatch` 동시 진입 시 Cache Stampede 없이 HTTP 1회 호출 검증
  - Read Timeout 초과 시 `ServerException` 발생 및 실패 미캐싱 → 복구 후 재시도 성공 검증
  - 500 응답, 빈 배열(`[]`), 오늘 날짜 미존재 예외 처리 검증
  - 캐시 적용 전/후 30회 연속 호출(50ms 지연) 벤치마크 비교 테스트 추가

---

### 4. 전후 데이터 비교

로컬 모의 HTTP 서버(`HttpServer`, 응답 지연 `50ms` 설정)를 대상으로 `WeatherClientTest`에서 실측한 결과입니다.

| 측정 항목 | 개선 전 (Before) | 개선 후 (After) | 변화 / 개선율 |
| --- | --- | --- | --- |
| **30회 연속 호출 시 외부 HTTP 호출 수** *(50ms 지연)* | 30회 | **1회** | **96.7% 감소** |
| **30회 연속 호출 총 소요 시간** *(50ms 지연)* | 1,873ms | **61ms** | **96.7% 단축 (약 30.7배 향상)** |
| **호출당 평균 응답 시간** *(30회 기준)* | 62.43ms | **2.03ms** | **96.7% 단축** *(캐시 히트 구간 < 0.1ms)* |
| **동일 날짜 100회 호출 시 외부 HTTP 호출 수** | 100회 | **1회** | **99.0% 감소** |
| **10개 스레드 콜드 스타트 동시 호출 시 HTTP 요청 수** | 10회 | **1회** | **90.0% 감소 (Cache Stampede 차단)** |
| **외부 API Connect / Read Timeout** | 미설정 (무한 대기) | **3초 / 5초** | 무한 블로킹 방지 |
| **네트워크·4xx/5xx 오류 예외 처리** | `RestClientException` 미처리 | **`ServerException` 일관 변환** | 장애 응답 표준화 + 실패 비캐싱 |
| **`WeatherClient` 단위 테스트 수** | 0개 | **8개** | 프로젝트 전체 단위·슬라이스 테스트 `15개 → 23개` |

> 실측 로그 (`WeatherClientTest`):
> `[WeatherClient Benchmark (30 calls, 50ms latency)] Before: 30 HTTP calls, 1873ms (avg 62.43ms) | After: 1 HTTP calls, 61ms (avg 2.03ms)`

---

### 5. 회고

- **잘한 점**
  - 단순히 "캐시를 붙였다"에서 멈추지 않고, 멀티스레드 환경의 **Cache Stampede**, 자정 이후 **날짜 경계 갱신**, **타임아웃 초과 및 장애 복구(실패 비캐싱)**까지 엣지 케이스를 구조적으로 설계하고 실제 HTTP 서버 기반 테스트로 수치까지 검증했습니다.
  - 외부 라이브러리나 인프라를 추가하지 않고 표준 Java 동시성(`volatile` + DCL)과 `Clock` 추상화만으로 가볍고 결정론적인 테스트가 가능한 코드를 만들었습니다.
- **한계점 및 추후 개선 방향**
  - 현재 캐시는 단일 JVM 메모리에 저장되므로, 추후 다중 인스턴스(Scale-out) 환경으로 확장한다면 Redis 같은 분산 캐시로 전환해 인스턴스 간 캐시를 공유하는 것이 바람직합니다.
  - 또한 캐시 미스(하루 최초 1회) 시점에도 DB 트랜잭션 커넥션을 잡지 않도록, `TodoService.saveTodo()`에서 외부 API 호출을 트랜잭션 경계 바깥으로 분리하거나 `TransactionTemplate`으로 DB 저장 구간만 트랜잭션으로 감싸는 리팩토링을 추가 고려할 수 있습니다.

---

## Lv 7. 테스트 커버리지

> *(테스트 커버리지 측정 후 결과 스크린샷 및 요약 수치를 첨부할 예정입니다.)*

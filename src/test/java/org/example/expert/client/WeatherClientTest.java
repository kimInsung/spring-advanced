package org.example.expert.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.example.expert.client.dto.WeatherDto;
import org.example.expert.domain.common.exception.ServerException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WeatherClientTest {

    private static final String SAMPLE_WEATHER_JSON = """
            [
              {"date": "12-23", "weather": "맑음"},
              {"date": "12-24", "weather": "눈"}
            ]
            """;

    private HttpServer mockServer;
    private URI mockUri;
    private AtomicInteger requestCount;
    private AtomicInteger responseStatus;
    private AtomicReference<String> responseBody;
    private AtomicLong responseDelayMs;

    @BeforeEach
    void setUp() throws IOException {
        requestCount = new AtomicInteger(0);
        responseStatus = new AtomicInteger(200);
        responseBody = new AtomicReference<>(SAMPLE_WEATHER_JSON);
        responseDelayMs = new AtomicLong(0);

        mockServer = HttpServer.create(new InetSocketAddress(0), 0);
        mockServer.createContext("/f-api/weather.json", this::handleWeatherRequest);
        mockServer.setExecutor(Executors.newCachedThreadPool());
        mockServer.start();

        mockUri = URI.create("http://localhost:" + mockServer.getAddress().getPort() + "/f-api/weather.json");
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    private void handleWeatherRequest(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        long delay = responseDelayMs.get();
        if (delay > 0) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        byte[] bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(responseStatus.get(), bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Test
    void 같은_날짜에_100회_호출해도_외부_날씨_API는_단_1회만_호출된다() {
        // given
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        // when
        for (int i = 0; i < 100; i++) {
            String weather = weatherClient.getTodayWeather();
            assertThat(weather).isEqualTo("맑음");
        }

        // then
        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void 날짜가_변경되면_캐시가_갱신되어_새로운_날씨를_조회한다() {
        // given
        MutableClock mutableClock = new MutableClock(Instant.parse("2026-12-23T14:59:59Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), mutableClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        // when
        String day1Weather = weatherClient.getTodayWeather();
        mutableClock.setInstant(Instant.parse("2026-12-24T00:00:01Z"));
        String day2WeatherFirst = weatherClient.getTodayWeather();
        String day2WeatherSecond = weatherClient.getTodayWeather();

        // then
        assertThat(day1Weather).isEqualTo("맑음");
        assertThat(day2WeatherFirst).isEqualTo("눈");
        assertThat(day2WeatherSecond).isEqualTo("눈");
        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void 멀티스레드_동시_요청_시_Cache_Stampede_없이_외부_API를_1회만_호출한다() throws Exception {
        // given
        responseDelayMs.set(50);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threadCount; i++) {
                futures.add(executor.submit(() -> {
                    readyLatch.countDown();
                    startLatch.await();
                    return weatherClient.getTodayWeather();
                }));
            }

            readyLatch.await();
            startLatch.countDown();

            for (Future<String> future : futures) {
                assertThat(future.get()).isEqualTo("맑음");
            }
        } finally {
            executor.shutdownNow();
        }

        // then
        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void 외부_API_응답_지연이_Read_Timeout을_초과하면_ServerException이_발생하고_캐시되지_않는다() {
        // given
        responseDelayMs.set(400);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofMillis(200), Duration.ofMillis(100));

        // when & then (timeout failure)
        ServerException exception = assertThrows(ServerException.class, weatherClient::getTodayWeather);
        assertThat(exception.getMessage()).contains("날씨 데이터를 가져오는데 실패했습니다");

        // when & then (subsequent retry succeeds because failure was not cached)
        responseDelayMs.set(0);
        String recoveredWeather = weatherClient.getTodayWeather();
        assertThat(recoveredWeather).isEqualTo("맑음");
        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void 외부_API가_500_에러를_반환하면_ServerException으로_변환한다() {
        // given
        responseStatus.set(500);
        responseBody.set("Internal Server Error");
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        // when & then
        ServerException exception = assertThrows(ServerException.class, weatherClient::getTodayWeather);
        assertThat(exception.getMessage()).contains("상태 코드: 500");
    }

    @Test
    void 날씨_배열이_비어있으면_ServerException이_발생한다() {
        // given
        responseBody.set("[]");
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        // when & then
        ServerException exception = assertThrows(ServerException.class, weatherClient::getTodayWeather);
        assertThat(exception.getMessage()).isEqualTo("날씨 데이터가 없습니다.");
    }

    @Test
    void 오늘_날짜에_해당하는_데이터가_없으면_ServerException이_발생한다() {
        // given
        Clock fixedClock = Clock.fixed(Instant.parse("2026-01-01T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient weatherClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));

        // when & then
        ServerException exception = assertThrows(ServerException.class, weatherClient::getTodayWeather);
        assertThat(exception.getMessage()).isEqualTo("오늘에 해당하는 날씨 데이터를 찾을 수 없습니다.");
    }

    @Test
    void 캐시_적용_전후_외부_HTTP_호출_횟수와_응답_시간을_비교한다() {
        // given: 모의 외부 API 응답 지연 50ms, 동일 날짜 30회 연속 조회
        int iterations = 30;
        responseDelayMs.set(50);

        // Before: 캐시 없이 매 요청 외부 HTTP 호출
        RestTemplate uncachedRestTemplate = new RestTemplateBuilder().build();
        requestCount.set(0);
        long beforeStartNs = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            WeatherDto[] body = uncachedRestTemplate.getForEntity(mockUri, WeatherDto[].class).getBody();
            assertThat(body).isNotNull();
        }
        long beforeElapsedMs = Duration.ofNanos(System.nanoTime() - beforeStartNs).toMillis();
        int beforeHttpCalls = requestCount.get();

        // After: WeatherClient 일별 캐시 적용
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        WeatherClient cachedClient = new WeatherClient(
                new RestTemplateBuilder(), fixedClock, mockUri, Duration.ofSeconds(3), Duration.ofSeconds(5));
        requestCount.set(0);
        long afterStartNs = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            assertThat(cachedClient.getTodayWeather()).isEqualTo("맑음");
        }
        long afterElapsedMs = Duration.ofNanos(System.nanoTime() - afterStartNs).toMillis();
        int afterHttpCalls = requestCount.get();

        System.out.printf(
                "[WeatherClient Benchmark (%d calls, 50ms latency)] Before: %d HTTP calls, %dms (avg %.2fms) | After: %d HTTP calls, %dms (avg %.2fms)%n",
                iterations,
                beforeHttpCalls, beforeElapsedMs, (double) beforeElapsedMs / iterations,
                afterHttpCalls, afterElapsedMs, (double) afterElapsedMs / iterations
        );

        // then
        assertThat(beforeHttpCalls).isEqualTo(iterations);
        assertThat(afterHttpCalls).isEqualTo(1);
        assertThat(afterElapsedMs).isLessThan(beforeElapsedMs / 5);
    }

    private static class MutableClock extends Clock {
        private Instant currentInstant;
        private final ZoneId zone;

        private MutableClock(Instant initialInstant, ZoneId zone) {
            this.currentInstant = initialInstant;
            this.zone = zone;
        }

        void setInstant(Instant newInstant) {
            this.currentInstant = newInstant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(currentInstant, zone);
        }

        @Override
        public Instant instant() {
            return currentInstant;
        }
    }
}

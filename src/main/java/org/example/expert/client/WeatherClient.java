package org.example.expert.client;

import lombok.extern.slf4j.Slf4j;
import org.example.expert.client.dto.WeatherDto;
import org.example.expert.domain.common.exception.ServerException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

@Slf4j
@Component
public class WeatherClient {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);
    private static final URI DEFAULT_WEATHER_API_URI = UriComponentsBuilder
            .fromUriString("https://f-api.github.io")
            .path("/f-api/weather.json")
            .encode()
            .build()
            .toUri();

    private final RestTemplate restTemplate;
    private final Clock clock;
    private final URI weatherApiUri;

    private volatile CachedWeather cachedWeather;

    @Autowired
    public WeatherClient(RestTemplateBuilder builder) {
        this(builder, Clock.systemDefaultZone(), DEFAULT_WEATHER_API_URI, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    WeatherClient(
            RestTemplateBuilder builder,
            Clock clock,
            URI weatherApiUri,
            Duration connectTimeout,
            Duration readTimeout
    ) {
        this.restTemplate = builder
                .setConnectTimeout(connectTimeout)
                .setReadTimeout(readTimeout)
                .build();
        this.clock = clock;
        this.weatherApiUri = weatherApiUri;
    }

    public String getTodayWeather() {
        String today = getCurrentDate();
        CachedWeather current = cachedWeather;
        if (current != null && today.equals(current.date())) {
            return current.weather();
        }

        synchronized (this) {
            current = cachedWeather;
            if (current != null && today.equals(current.date())) {
                return current.weather();
            }

            String weather = fetchTodayWeather(today);
            cachedWeather = new CachedWeather(today, weather);
            return weather;
        }
    }

    private String fetchTodayWeather(String today) {
        ResponseEntity<WeatherDto[]> responseEntity;
        try {
            responseEntity = restTemplate.getForEntity(weatherApiUri, WeatherDto[].class);
        } catch (RestClientResponseException e) {
            log.warn("날씨 API 응답 오류: status={}, uri={}", e.getStatusCode(), weatherApiUri, e);
            throw new ServerException("날씨 데이터를 가져오는데 실패했습니다. 상태 코드: " + e.getStatusCode());
        } catch (RestClientException e) {
            log.error("날씨 API 호출 실패(네트워크/타임아웃): uri={}", weatherApiUri, e);
            throw new ServerException("날씨 데이터를 가져오는데 실패했습니다: " + e.getMessage());
        }

        if (!HttpStatus.OK.equals(responseEntity.getStatusCode())) {
            throw new ServerException("날씨 데이터를 가져오는데 실패했습니다. 상태 코드: " + responseEntity.getStatusCode());
        }

        WeatherDto[] weatherArray = responseEntity.getBody();
        if (weatherArray == null || weatherArray.length == 0) {
            throw new ServerException("날씨 데이터가 없습니다.");
        }

        for (WeatherDto weatherDto : weatherArray) {
            if (today.equals(weatherDto.getDate())) {
                return weatherDto.getWeather();
            }
        }

        throw new ServerException("오늘에 해당하는 날씨 데이터를 찾을 수 없습니다.");
    }

    private String getCurrentDate() {
        return LocalDate.now(clock).format(DATE_FORMATTER);
    }

    private record CachedWeather(String date, String weather) {
    }
}

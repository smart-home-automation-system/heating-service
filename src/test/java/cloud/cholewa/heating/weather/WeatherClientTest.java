package cloud.cholewa.heating.weather;

import cloud.cholewa.heating.weather.WeatherClient.Temperature;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

//HAS-547: the temperature outside from weather-service, as the client of gate-service reads it - no temperature is no
//cold, a failure of weather-service is a failed call, never a warm day
class WeatherClientTest {

    private MockWebServer server;
    private WeatherClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        client = new WeatherClient(WebClient.builder().baseUrl("http://localhost:" + server.getPort()).build());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private static MockResponse json(final String body) {
        return new MockResponse.Builder()
            .code(200)
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body(body)
            .build();
    }

    @Test
    void should_read_the_temperature_of_the_station() throws InterruptedException {
        server.enqueue(json("""
            {"temperature":{"value":7.5,"measuredAt":"2026-12-01T18:19:40","stale":false},
             "humidity":{"value":81,"measuredAt":"2026-12-01T18:19:40","stale":false}}
            """));

        client.outside().as(StepVerifier::create).expectNext(new Temperature(7.5, false)).verifyComplete();

        final RecordedRequest request = server.takeRequest();
        assertThat(request.getUrl().encodedPath()).isEqualTo("/home/weather/current");
    }

    @Test
    void should_carry_a_stale_reading_as_stale() {
        server.enqueue(json("""
            {"temperature":{"value":-3,"measuredAt":"2026-12-01T12:00:00","stale":true}}
            """));

        client.outside().as(StepVerifier::create).expectNext(new Temperature(-3.0, true)).verifyComplete();
    }

    //a reading nobody vouches for is no cold
    @Test
    void should_take_a_reading_without_stale_for_stale() {
        server.enqueue(json("""
            {"temperature":{"value":4.2}}
            """));

        client.outside().as(StepVerifier::create).expectNext(new Temperature(4.2, true)).verifyComplete();
    }

    @Test
    void should_answer_no_temperature_without_the_metric_or_a_number() {
        server.enqueue(json("{}"));
        server.enqueue(json("""
            {"temperature":{"value":null,"stale":false}}
            """));
        server.enqueue(json("""
            {"temperature":{"value":"7.5","stale":false}}
            """));

        client.outside().as(StepVerifier::create).verifyComplete();
        client.outside().as(StepVerifier::create).verifyComplete();
        client.outside().as(StepVerifier::create).verifyComplete();
    }

    @Test
    void should_fail_when_weather_service_fails_or_answers_without_a_body() {
        server.enqueue(new MockResponse.Builder().code(503).build());
        server.enqueue(new MockResponse.Builder().code(200).build());

        client.outside().as(StepVerifier::create)
            .expectErrorSatisfies(e -> assertThat(e).isInstanceOf(IllegalStateException.class)
                .hasMessage("weather-service answered 503"))
            .verify();
        client.outside().as(StepVerifier::create)
            .expectErrorSatisfies(e -> assertThat(e).isInstanceOf(IllegalStateException.class)
                .hasMessage("weather-service answered without a body"))
            .verify();
    }
}

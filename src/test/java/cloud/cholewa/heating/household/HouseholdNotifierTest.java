package cloud.cholewa.heating.household;

import cloud.cholewa.commons.notification.NotificationPublisher;
import cloud.cholewa.home.model.HouseholdEvent;
import cloud.cholewa.home.model.HouseholdNotification;
import cloud.cholewa.home.model.RoomName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

//HAS-547: the household category - the JSON of smart-home-sdk, true once the broker confirmed it, false (never an
//error) when it could not be told or the broker did not answer within 30 s
@ExtendWith(MockitoExtension.class)
class HouseholdNotifierTest {

    private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 18, 0);
    private static final HouseholdNotification OPEN_COLD = HouseholdNotification.builder()
        .event(HouseholdEvent.ROOM_OPENING_OPEN_COLD)
        .subject("Sanctum door")
        .deviceId(162L)
        .room(RoomName.SANCTUM)
        .openSince(OPENED)
        .temperature(7.5)
        .reminder(0)
        .occurredAt(OPENED.plusMinutes(15))
        .build();

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private NotificationPublisher notificationPublisher;

    private HouseholdNotifier notifier() {
        return new HouseholdNotifier(notificationPublisher, jsonMapper);
    }

    @Test
    void should_publish_the_payload_notification_service_reads() {
        final ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        when(notificationPublisher.publishHousehold(json.capture())).thenReturn(Mono.empty());

        notifier().tell(OPEN_COLD).as(StepVerifier::create).expectNext(true).verifyComplete();

        final JsonNode sent = jsonMapper.readTree(json.getValue());
        assertThat(sent.path("event").asString()).isEqualTo("room opening open cold");
        assertThat(sent.path("subject").asString()).isEqualTo("Sanctum door");
        assertThat(sent.path("deviceId").asLong()).isEqualTo(162L);
        assertThat(sent.path("room").asString()).isEqualTo("sanctum");
        assertThat(sent.path("openSince").asString()).isEqualTo("2026-12-01T18:00:00");
        assertThat(sent.path("temperature").asDouble()).isEqualTo(7.5);
        assertThat(sent.path("reminder").asInt()).isZero();
        assertThat(sent.path("occurredAt").asString()).isEqualTo("2026-12-01T18:15:00");
        verify(notificationPublisher).publishHousehold(json.getValue());
    }

    @Test
    void should_answer_false_when_the_broker_refuses() {
        when(notificationPublisher.publishHousehold(anyString()))
            .thenReturn(Mono.error(new IllegalStateException("nack")));

        notifier().tell(OPEN_COLD).as(StepVerifier::create).expectNext(false).verifyComplete();
    }

    @Test
    void should_cut_off_a_publish_after_thirty_seconds() {
        when(notificationPublisher.publishHousehold(anyString())).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> notifier().tell(OPEN_COLD))
            .thenAwait(Duration.ofSeconds(30))
            .expectNext(false)
            .verifyComplete();
    }
}

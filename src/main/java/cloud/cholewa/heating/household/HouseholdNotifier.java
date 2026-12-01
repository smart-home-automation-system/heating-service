package cloud.cholewa.heating.household;

import cloud.cholewa.commons.notification.NotificationPublisher;
import cloud.cholewa.home.model.HouseholdNotification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

//Tells the household (HAS-547) - the household category of the notification exchange, the JSON HouseholdNotification of
//smart-home-sdk worded in Polish by notification-service >= 0.17.0: a room opening left open in the cold and its closing.
//Never fails nor stalls what it reports on: true once the broker confirmed the message (the correlated confirms of
//NotificationPublisher.publishHousehold), false when it could not be told - a WARN, the publish cut off after
//PUBLISH_TIMEOUT. The caller marks a message told only by true, and tries again the next pass
@Slf4j
@Component
@RequiredArgsConstructor
public class HouseholdNotifier {

    static final Duration PUBLISH_TIMEOUT = Duration.ofSeconds(30);

    private final NotificationPublisher notificationPublisher;
    private final JsonMapper jsonMapper;

    public Mono<Boolean> tell(final HouseholdNotification notification) {
        return Mono.fromCallable(() -> jsonMapper.writeValueAsString(notification))
            .flatMap(notificationPublisher::publishHousehold)
            .timeout(PUBLISH_TIMEOUT)
            .then(Mono.fromCallable(() -> told(notification)))
            .onErrorResume(failure -> notTold(notification, failure));
    }

    private static boolean told(final HouseholdNotification notification) {
        log.info("The household told: {} of {} (reminder {})", notification.getEvent().getValue(),
            notification.getSubject(), notification.getReminder());
        return true;
    }

    private static Mono<Boolean> notTold(final HouseholdNotification notification, final Throwable failure) {
        log.warn("The household could not be told: {} of {} - {}", notification.getEvent().getValue(),
            notification.getSubject(), failure.toString());
        return Mono.just(false);
    }
}

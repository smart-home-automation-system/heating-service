package cloud.cholewa.heating.window;

import cloud.cholewa.commons.scheduling.ScheduledPass;
import cloud.cholewa.heating.config.ColdAlarmProperties;
import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import cloud.cholewa.heating.db.repository.RoomOpeningColdAlertRepository;
import cloud.cholewa.heating.household.HouseholdNotifier;
import cloud.cholewa.heating.weather.WeatherClient;
import cloud.cholewa.heating.weather.WeatherClient.Temperature;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Action;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Closed;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.EndSilently;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Opening;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Raise;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Remind;
import cloud.cholewa.home.model.HouseholdEvent;
import cloud.cholewa.home.model.HouseholdNotification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

//A room opening left open while it is cold outside (HAS-547, epic HAS-543), judged every minute for every opening sensor
//of the rooms of heating.window.cold-alarm.rooms (first sanctum) by RoomOpeningColdEvaluator. One pass reads the open
//episodes (V8) and the sensors read open now; only when there is one of either it asks weather-service for the
//temperature outside - a read that fails is no cold, never a stop of the pass. Then it does what the evaluator says,
//sensor after sensor, each guarded. An episode is written only once the broker took its message (raised, repeated or
//closed), so a broker away repeats it the next pass and a write is never one per pass; a sensor switched off, gone from
//the registry or moved out of the watched rooms ends its episode without a word. Nothing told ever fails or stalls the
//pass (HouseholdNotifier); a write that fails is a WARN. One statement at a time - the read of the episodes, then a write
//per action - so it fits the pool of 2 beside the other tasks. Bounded below the minute of its delay
@Slf4j
@Component
@RequiredArgsConstructor
public class RoomOpeningColdAlarm {

    static final Duration LIMIT = Duration.ofSeconds(50);

    private final WindowSensors windowSensors;
    private final WeatherClient weatherClient;
    private final RoomOpeningColdAlertRepository repository;
    private final HouseholdNotifier householdNotifier;
    private final ColdAlarmProperties properties;
    private final Clock clock;

    //the episodes still open and the sensors of the watched rooms read open, by sensor id, at the time of the pass
    record Pass(
        Map<Long, RoomOpeningColdAlertEntity> episodes,
        Map<Long, WindowSensors.OpenSensor> open,
        LocalDateTime now
    ) {

        TreeSet<Long> sensors() {
            final TreeSet<Long> sensors = new TreeSet<>(episodes.keySet());
            sensors.addAll(open.keySet());
            return sensors;
        }
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    Mono<Void> judge() {
        return ScheduledPass.bounded("heating room opening cold alarm", LIMIT, this::judgeOnce);
    }

    //deferred: Spring subscribes again to the same Mono for every run - "now" is read for each
    Mono<Void> judgeOnce() {
        return Mono.defer(this::openEpisodes)
            .map(this::pass)
            .filter(pass -> !pass.sensors().isEmpty())
            .flatMap(this::judgeWithTemperature)
            .onErrorResume(failure -> {
                //the episodes could not be read: nothing is told this pass, the next one reads again
                log.error("Error while judging the room openings left open in the cold", failure);
                return Mono.empty();
            });
    }

    private Mono<Map<Long, RoomOpeningColdAlertEntity>> openEpisodes() {
        return repository.findByClosedAtIsNull()
            .collectMap(RoomOpeningColdAlertEntity::sensorId);
    }

    private Pass pass(final Map<Long, RoomOpeningColdAlertEntity> episodes) {
        final LocalDateTime now = LocalDateTime.now(clock);
        final Map<Long, WindowSensors.OpenSensor> open = windowSensors.open(properties.rooms(), now).stream()
            .collect(Collectors.toMap(WindowSensors.OpenSensor::id, Function.identity()));
        return new Pass(episodes, open, now);
    }

    private Mono<Void> judgeWithTemperature(final Pass pass) {
        return temperature().flatMap(temperature -> judgeAll(pass, temperature));
    }

    //no temperature, or none that is fresh, is no cold
    private Mono<Optional<Temperature>> temperature() {
        return weatherClient.outside()
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .onErrorResume(failure -> {
                log.warn("The temperature outside could not be read, no cold alarm this pass: {}", failure.toString());
                return Mono.just(Optional.empty());
            });
    }

    private Mono<Void> judgeAll(final Pass pass, final Optional<Temperature> temperature) {
        return Flux.fromIterable(pass.sensors())
            .concatMap(sensor -> guarded(sensor, pass, temperature))
            .then();
    }

    //one failing sensor must not hide the others - deferred, so a failure while the judgement is built is caught too
    private Mono<Void> guarded(final long sensor, final Pass pass, final Optional<Temperature> temperature) {
        return Mono.defer(() -> judge(sensor, pass, temperature)).onErrorResume(failure -> {
            log.error("Error while judging whether the opening sensor {} is left open in the cold", sensor, failure);
            return Mono.empty();
        });
    }

    //a sensor no longer watched - switched off, gone from the registry, moved out of the watched rooms - ends its
    //episode without a word
    private Mono<Void> judge(final long sensor, final Pass pass, final Optional<Temperature> temperature) {
        final Optional<RoomOpeningColdAlertEntity> episode = Optional.ofNullable(pass.episodes().get(sensor));
        return windowSensors.describe(sensor)
            .filter(described -> properties.rooms().contains(described.room()))
            .map(described -> judgeWatched(described, episode, pass, temperature))
            .orElseGet(() -> Mono.justOrEmpty(episode).flatMap(this::endUnwatched));
    }

    private Mono<Void> judgeWatched(
        final WindowSensors.Sensor sensor,
        final Optional<RoomOpeningColdAlertEntity> episode,
        final Pass pass,
        final Optional<Temperature> temperature
    ) {
        final Opening opening = openingOf(sensor.id(), pass);
        return Mono.justOrEmpty(RoomOpeningColdEvaluator.decide(
                opening, temperature, episode, pass.now(), clock.getZone(), properties))
            .flatMap(action -> act(sensor, action, temperature, pass.now()));
    }

    private Opening openingOf(final long sensor, final Pass pass) {
        final WindowSensors.OpenSensor open = pass.open().get(sensor);
        if (open != null) {
            return Opening.open(open.openSince(), open.stateAt());
        }
        return windowSensors.valueOf(sensor, pass.now())
            .filter(value -> !value.open())
            .map(value -> Opening.closed())
            .orElseGet(Opening::unknown);
    }

    private Mono<Void> endUnwatched(final RoomOpeningColdAlertEntity episode) {
        log.info("Opening sensor {} is no longer watched, its cold alarm ends without a word", episode.sensorId());
        return write(episode.closed(LocalDateTime.now(clock)));
    }

    private Mono<Void> act(
        final WindowSensors.Sensor sensor,
        final Action action,
        final Optional<Temperature> temperature,
        final LocalDateTime now
    ) {
        final Double degrees = temperature.map(Temperature::degrees).orElse(null);
        return switch (action) {
            case Raise(LocalDateTime openSince) -> tellThenWrite(
                notification(HouseholdEvent.ROOM_OPENING_OPEN_COLD, sensor, openSince, 0, degrees, now),
                RoomOpeningColdAlertEntity.raised(sensor.id(), sensor.room().getValue(), openSince, now));
            case Remind(RoomOpeningColdAlertEntity episode) -> tellThenWrite(
                notification(HouseholdEvent.ROOM_OPENING_OPEN_COLD, sensor, episode.openSince(),
                    episode.reminders() + 1, degrees, now),
                episode.reminded(now));
            case EndSilently(RoomOpeningColdAlertEntity episode) -> write(episode.closed(now));
            case Closed(RoomOpeningColdAlertEntity episode) -> tellThenWrite(
                notification(HouseholdEvent.ROOM_OPENING_CLOSED, sensor, episode.openSince(), 0, null, now),
                episode.closed(now));
        };
    }

    //the episode is written only once the broker took the message
    private Mono<Void> tellThenWrite(final HouseholdNotification notification, final RoomOpeningColdAlertEntity episode) {
        return householdNotifier.tell(notification)
            .filter(Boolean::booleanValue)
            .flatMap(told -> write(episode));
    }

    private static HouseholdNotification notification(
        final HouseholdEvent event,
        final WindowSensors.Sensor sensor,
        final LocalDateTime openSince,
        final int reminder,
        final Double temperature,
        final LocalDateTime now
    ) {
        return HouseholdNotification.builder()
            .event(event)
            .subject(sensor.name())
            .deviceId(sensor.id())
            .room(sensor.room())
            .openSince(openSince)
            .temperature(temperature)
            .reminder(reminder)
            .occurredAt(now)
            .build();
    }

    private Mono<Void> write(final RoomOpeningColdAlertEntity episode) {
        return repository.save(episode)
            .then()
            .onErrorResume(failure -> {
                log.warn("The cold alarm episode of opening sensor {} could not be written: {}", episode.sensorId(),
                    failure.toString());
                return Mono.empty();
            });
    }
}

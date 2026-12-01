package cloud.cholewa.heating.window;

import cloud.cholewa.heating.config.ColdAlarmProperties;
import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import cloud.cholewa.heating.db.repository.RoomOpeningColdAlertRepository;
import cloud.cholewa.heating.household.HouseholdNotifier;
import cloud.cholewa.heating.weather.WeatherClient;
import cloud.cholewa.heating.weather.WeatherClient.Temperature;
import cloud.cholewa.home.model.HouseholdEvent;
import cloud.cholewa.home.model.HouseholdNotification;
import cloud.cholewa.home.model.RoomName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

//HAS-547: the pass of every minute - the episodes and the open sensors read, the temperature asked for only when there is
//something to judge, an episode written only once the broker took its message, a sensor no longer watched ended without
//a word, one failing sensor never hiding the others
@ExtendWith(MockitoExtension.class)
class RoomOpeningColdAlarmTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 18, 20);
    private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 18, 0);
    private static final Set<RoomName> WATCHED = Set.of(RoomName.SANCTUM);
    private static final WindowSensors.Sensor DOOR =
        new WindowSensors.Sensor(162, "Sanctum door", RoomName.SANCTUM, "7c:c6:b6:61:e5:b4", true);
    private static final WindowSensors.OpenSensor DOOR_OPEN =
        new WindowSensors.OpenSensor(162, "Sanctum door", RoomName.SANCTUM, OPENED, OPENED);
    private static final Temperature COLD = new Temperature(7.5, false);

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private WindowSensors windowSensors;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private WeatherClient weatherClient;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private RoomOpeningColdAlertRepository repository;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private HouseholdNotifier householdNotifier;

    private RoomOpeningColdAlarm sut;

    @BeforeEach
    void setUp() {
        sut = alarm(Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE));
    }

    private RoomOpeningColdAlarm alarm(final Clock clock) {
        return new RoomOpeningColdAlarm(windowSensors, weatherClient, repository, householdNotifier,
            new ColdAlarmProperties(WATCHED, Duration.ofMinutes(15), 15.0, Duration.ofMinutes(30), 10), clock);
    }

    private void judge() {
        sut.judgeOnce().as(StepVerifier::create).verifyComplete();
    }

    private void saved() {
        when(repository.save(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
    }

    private HouseholdNotification told() {
        final ArgumentCaptor<HouseholdNotification> captor = ArgumentCaptor.forClass(HouseholdNotification.class);
        verify(householdNotifier).tell(captor.capture());
        return captor.getValue();
    }

    private static RoomOpeningColdAlertEntity episode(final int reminders, final LocalDateTime lastMessageAt) {
        return new RoomOpeningColdAlertEntity(5L, 162L, "sanctum", OPENED, OPENED.plusMinutes(15), lastMessageAt,
            reminders, null);
    }

    @Test
    void should_tell_the_sanctum_door_open_in_the_cold_and_write_the_episode() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of(DOOR_OPEN));
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenReturn(Optional.of(DOOR));
        when(householdNotifier.tell(any())).thenReturn(Mono.just(true));
        saved();

        judge();

        final HouseholdNotification notification = told();
        assertThat(notification.getEvent()).isEqualTo(HouseholdEvent.ROOM_OPENING_OPEN_COLD);
        assertThat(notification.getSubject()).isEqualTo("Sanctum door");
        assertThat(notification.getDeviceId()).isEqualTo(162L);
        assertThat(notification.getRoom()).isEqualTo(RoomName.SANCTUM);
        assertThat(notification.getOpenSince()).isEqualTo(OPENED);
        assertThat(notification.getTemperature()).isEqualTo(7.5);
        assertThat(notification.getReminder()).isZero();
        assertThat(notification.getOccurredAt()).isEqualTo(NOW);
        verify(repository).save(RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED, NOW));
    }

    //a broker away: nothing written, so the next pass tells it again
    @Test
    void should_not_write_an_episode_the_broker_did_not_take() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of(DOOR_OPEN));
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenReturn(Optional.of(DOOR));
        when(householdNotifier.tell(any())).thenReturn(Mono.just(false));

        judge();

        verify(repository, never()).save(any());
    }

    @Test
    void should_repeat_with_the_next_reminder_and_count_it() {
        final RoomOpeningColdAlertEntity held = episode(0, NOW.minusMinutes(30));
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.just(held));
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of(DOOR_OPEN));
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenReturn(Optional.of(DOOR));
        when(householdNotifier.tell(any())).thenReturn(Mono.just(true));
        saved();

        judge();

        assertThat(told().getReminder()).isEqualTo(1);
        verify(repository).save(held.reminded(NOW));
    }

    @Test
    void should_tell_the_closing_once_and_end_the_episode() {
        final RoomOpeningColdAlertEntity held = episode(1, NOW.minusMinutes(10));
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.just(held));
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of());
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenReturn(Optional.of(DOOR));
        when(windowSensors.valueOf(162, NOW)).thenReturn(Optional.of(new WindowSensors.WindowValue(false, NOW)));
        when(householdNotifier.tell(any())).thenReturn(Mono.just(true));
        saved();

        judge();

        final HouseholdNotification notification = told();
        assertThat(notification.getEvent()).isEqualTo(HouseholdEvent.ROOM_OPENING_CLOSED);
        assertThat(notification.getOpenSince()).isEqualTo(OPENED);
        assertThat(notification.getReminder()).isZero();
        assertThat(notification.getTemperature()).isNull();
        verify(repository).save(held.closed(NOW));
    }

    @Test
    void should_end_the_episode_of_a_sensor_no_longer_watched_without_a_word() {
        final RoomOpeningColdAlertEntity held = episode(1, NOW.minusMinutes(10));
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.just(held));
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of());
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenReturn(Optional.empty());
        saved();

        judge();

        verify(householdNotifier, never()).tell(any());
        verify(repository).save(held.closed(NOW));
    }

    //nothing open, no episode: weather-service is not asked
    @Test
    void should_not_ask_for_the_temperature_with_nothing_to_judge() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of());

        judge();

        verifyNoInteractions(weatherClient, householdNotifier);
    }

    //a failed read of the weather is no cold, never a stop of the pass: nothing raised, a running episode kept as it is
    @Test
    void should_take_a_failed_temperature_for_no_cold() {
        final RoomOpeningColdAlertEntity held = episode(0, NOW.minusMinutes(35));
        final WindowSensors.OpenSensor window =
            new WindowSensors.OpenSensor(170, "Window", RoomName.SANCTUM, OPENED, OPENED);
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.just(held));
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of(DOOR_OPEN, window));
        when(weatherClient.outside()).thenReturn(Mono.error(new IllegalStateException("weather-service answered 503")));
        when(windowSensors.describe(162)).thenReturn(Optional.of(DOOR));
        when(windowSensors.describe(170))
            .thenReturn(Optional.of(new WindowSensors.Sensor(170, "Window", RoomName.SANCTUM, "aa", true)));

        judge();

        verifyNoInteractions(householdNotifier);
        verify(repository, never()).save(any());
    }

    @Test
    void should_complete_when_the_episodes_cannot_be_read() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.error(new IllegalStateException("pool exhausted")));

        judge();

        verifyNoInteractions(weatherClient, householdNotifier);
    }

    //the first of two sensors fails: the second is told all the same
    @Test
    void should_not_let_one_failing_sensor_hide_the_others() {
        final WindowSensors.Sensor window = new WindowSensors.Sensor(170, "Sanctum window", RoomName.SANCTUM, "aa", true);
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of(DOOR_OPEN,
            new WindowSensors.OpenSensor(170, "Sanctum window", RoomName.SANCTUM, OPENED, OPENED)));
        when(weatherClient.outside()).thenReturn(Mono.just(COLD));
        when(windowSensors.describe(162)).thenThrow(new IllegalStateException("broken"));
        when(windowSensors.describe(170)).thenReturn(Optional.of(window));
        when(householdNotifier.tell(any())).thenReturn(Mono.just(true));
        saved();

        judge();

        assertThat(told().getDeviceId()).isEqualTo(170L);
    }

    //Spring subscribes again to the same Mono for every run: "now" is read for each
    @Test
    void should_read_now_anew_for_every_run_of_the_same_pass() {
        final AtomicReference<LocalDateTime> now = new AtomicReference<>(NOW);
        final Clock moving = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZONE;
            }

            @Override
            public Clock withZone(final ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get().atZone(ZONE).toInstant();
            }
        };
        sut = alarm(moving);
        final Mono<Void> pass = sut.judgeOnce();
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(windowSensors.open(WATCHED, NOW)).thenReturn(List.of());
        when(windowSensors.open(WATCHED, NOW.plusMinutes(1))).thenReturn(List.of());

        pass.as(StepVerifier::create).verifyComplete();
        now.set(NOW.plusMinutes(1));
        pass.as(StepVerifier::create).verifyComplete();

        verify(windowSensors).open(WATCHED, NOW.plusMinutes(1));
    }
}

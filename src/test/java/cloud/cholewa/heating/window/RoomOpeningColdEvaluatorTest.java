package cloud.cholewa.heating.window;

import cloud.cholewa.heating.config.ColdAlarmProperties;
import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import cloud.cholewa.heating.weather.WeatherClient.Temperature;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Action;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Closed;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.EndSilently;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Opening;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Raise;
import cloud.cholewa.heating.window.RoomOpeningColdEvaluator.Remind;
import cloud.cholewa.home.model.RoomName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

//HAS-547: what one pass does about one opening sensor of a watched room - the rules of the cold alarm of the garage gates
class RoomOpeningColdEvaluatorTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 18, 0);
    private static final ColdAlarmProperties PROPERTIES = new ColdAlarmProperties(
        Set.of(RoomName.SANCTUM), Duration.ofMinutes(15), 15.0, Duration.ofMinutes(30), 10);
    private static final Optional<Temperature> COLD = Optional.of(new Temperature(7.5, false));
    private static final Optional<Temperature> MILD = Optional.of(new Temperature(15.0, false));

    private static Optional<Action> decide(final Opening opening, final Optional<Temperature> temperature,
                                           final RoomOpeningColdAlertEntity episode, final LocalDateTime now) {
        return RoomOpeningColdEvaluator.decide(opening, temperature, Optional.ofNullable(episode), now, ZONE, PROPERTIES);
    }

    private static RoomOpeningColdAlertEntity episode(final int reminders, final LocalDateTime lastMessageAt) {
        return new RoomOpeningColdAlertEntity(3L, 162L, "sanctum", OPENED, OPENED.plusMinutes(15), lastMessageAt,
            reminders, null);
    }

    @Test
    void should_raise_the_alarm_once_the_opening_is_open_for_fifteen_minutes_in_the_cold() {
        assertThat(decide(Opening.open(OPENED, OPENED), COLD, null, OPENED.plusMinutes(15)))
            .contains(new Raise(OPENED));
    }

    @Test
    void should_wait_while_the_opening_is_younger_than_fifteen_minutes() {
        assertThat(decide(Opening.open(OPENED, OPENED), COLD, null, OPENED.plusMinutes(14).plusSeconds(59))).isEmpty();
    }

    //the age is the time the gateway heard the window value it holds, as for the stuck-open alert
    @Test
    void should_age_the_opening_by_the_time_its_window_value_was_heard() {
        final Opening heardLater = Opening.open(OPENED, OPENED.plusMinutes(5));

        assertThat(decide(heardLater, COLD, null, OPENED.plusMinutes(15))).isEmpty();
        assertThat(decide(heardLater, COLD, null, OPENED.plusMinutes(20))).contains(new Raise(OPENED));
    }

    //below 15 C, not at it
    @Test
    void should_say_nothing_at_fifteen_degrees_outside() {
        assertThat(decide(Opening.open(OPENED, OPENED), MILD, null, OPENED.plusHours(1))).isEmpty();
    }

    @Test
    void should_take_a_stale_or_missing_temperature_for_no_cold() {
        assertThat(decide(Opening.open(OPENED, OPENED), Optional.of(new Temperature(-5.0, true)), null,
            OPENED.plusHours(1))).isEmpty();
        assertThat(decide(Opening.open(OPENED, OPENED), Optional.empty(), null, OPENED.plusHours(1))).isEmpty();
    }

    @Test
    void should_repeat_the_alarm_thirty_minutes_after_the_last_message() {
        final LocalDateTime told = OPENED.plusMinutes(15);

        assertThat(decide(Opening.open(OPENED, OPENED), COLD, episode(0, told), told.plusMinutes(29))).isEmpty();
        assertThat(decide(Opening.open(OPENED, OPENED), COLD, episode(0, told), told.plusMinutes(30)))
            .contains(new Remind(episode(0, told)));
    }

    //the reminder of the payload is 0-10: the publisher stops repeating at 10
    @Test
    void should_stop_repeating_after_ten_reminders() {
        final LocalDateTime told = OPENED.plusHours(5);

        assertThat(decide(Opening.open(OPENED, OPENED), COLD, episode(9, told), told.plusMinutes(30)))
            .contains(new Remind(episode(9, told)));
        assertThat(decide(Opening.open(OPENED, OPENED), COLD, episode(10, told), told.plusHours(3))).isEmpty();
    }

    @Test
    void should_end_the_episode_without_a_word_once_the_cold_is_gone_while_it_stays_open() {
        final RoomOpeningColdAlertEntity held = episode(1, OPENED.plusMinutes(45));

        assertThat(decide(Opening.open(OPENED, OPENED), MILD, held, OPENED.plusMinutes(50)))
            .contains(new EndSilently(held));
    }

    //one failed read of weather-service must not end the alarm: the next good one would be a new first alarm, texted again
    @Test
    void should_keep_a_running_episode_while_the_temperature_is_not_known() {
        final RoomOpeningColdAlertEntity held = episode(1, OPENED.plusMinutes(45));

        assertThat(decide(Opening.open(OPENED, OPENED), Optional.empty(), held, OPENED.plusHours(2))).isEmpty();
        assertThat(decide(Opening.open(OPENED, OPENED), Optional.of(new Temperature(-5.0, true)), held,
            OPENED.plusHours(2))).isEmpty();
    }

    @Test
    void should_tell_the_closing_once_of_an_open_episode() {
        final RoomOpeningColdAlertEntity held = episode(0, OPENED.plusMinutes(15));

        assertThat(decide(Opening.closed(), COLD, held, OPENED.plusMinutes(42))).contains(new Closed(held));
        //whatever the weather: the closing ends what was told
        assertThat(decide(Opening.closed(), Optional.empty(), held, OPENED.plusMinutes(42))).contains(new Closed(held));
    }

    @Test
    void should_say_nothing_of_a_closed_opening_without_an_episode() {
        assertThat(decide(Opening.closed(), COLD, null, OPENED.plusHours(1))).isEmpty();
    }

    //closed and opened again between two passes: the earlier episode is closed, the new opening judged the next pass
    @Test
    void should_close_the_episode_of_an_earlier_opening_first() {
        final RoomOpeningColdAlertEntity held = episode(2, OPENED.plusMinutes(75));
        final LocalDateTime reopened = OPENED.plusMinutes(80);

        assertThat(decide(Opening.open(reopened, reopened), COLD, held, reopened.plusMinutes(20)))
            .contains(new Closed(held));
    }

    @Test
    void should_do_nothing_with_a_sensor_not_known() {
        assertThat(decide(Opening.unknown(), COLD, episode(0, OPENED.plusMinutes(15)), OPENED.plusHours(2))).isEmpty();
        assertThat(decide(Opening.unknown(), COLD, null, OPENED.plusHours(2))).isEmpty();
    }

    //2026-03-29: 02:00 became 03:00 - fifteen minutes on the clock of the house over the change are fifteen minutes
    @Test
    void should_count_the_age_over_the_change_of_the_clock_as_instants() {
        final LocalDateTime opened = LocalDateTime.of(2026, 3, 29, 1, 50);

        assertThat(decide(Opening.open(opened, opened), COLD, null, LocalDateTime.of(2026, 3, 29, 3, 4))).isEmpty();
        assertThat(decide(Opening.open(opened, opened), COLD, null, LocalDateTime.of(2026, 3, 29, 3, 5)))
            .contains(new Raise(opened));
    }
}

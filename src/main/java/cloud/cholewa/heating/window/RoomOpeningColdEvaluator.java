package cloud.cholewa.heating.window;

import cloud.cholewa.heating.config.ColdAlarmProperties;
import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import cloud.cholewa.heating.weather.WeatherClient.Temperature;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

//What one pass does about one opening sensor of a watched room (HAS-547) - pure, so every rule is tested on a clock. The
//rules of the cold alarm of the garage gates (HAS-475), for a window or a door:
//- not known (a silent gateway, a reading read back and not yet confirmed): nothing, its episode kept as it is
//- closed: an open episode ends with one closing message
//- open since another time than its episode (it closed and opened again between two passes): that earlier episode ends
//  with one closing message; the new opening is judged the next pass, so two open episodes of one sensor never meet
//- open, no episode: the alarm when its window value is open-for old and the temperature outside is fresh and below
//  the bound - a stale, missing or failed reading is no cold. The age is the stateAt of the open sensor, as for the
//  stuck-open alert: when its gateway heard the window value it holds
//- open, its episode holds: repeated every repeat-every, at most max-reminders times; the cold gone while it stays open
//  (a fresh reading at or above the bound) ends the episode without a word; a temperature not known keeps it as it is
public final class RoomOpeningColdEvaluator {

    private RoomOpeningColdEvaluator() {
    }

    /** What a gateway stands for of a sensor now. */
    public enum State { OPEN, CLOSED, UNKNOWN }

    /**
     * A sensor of a watched room as a pass sees it.
     *
     * @param openSince since when it reads open, null unless open
     * @param stateAt   when its gateway heard the window value it holds, null unless open
     */
    public record Opening(State state, LocalDateTime openSince, LocalDateTime stateAt) {

        public static Opening open(final LocalDateTime openSince, final LocalDateTime stateAt) {
            return new Opening(State.OPEN, openSince, stateAt);
        }

        public static Opening closed() {
            return new Opening(State.CLOSED, null, null);
        }

        public static Opening unknown() {
            return new Opening(State.UNKNOWN, null, null);
        }
    }

    /** What a pass does: tell a new episode, repeat one, end one without a word, or tell the opening closed. */
    public sealed interface Action {
    }

    public record Raise(LocalDateTime openSince) implements Action {
    }

    public record Remind(RoomOpeningColdAlertEntity episode) implements Action {
    }

    public record EndSilently(RoomOpeningColdAlertEntity episode) implements Action {
    }

    public record Closed(RoomOpeningColdAlertEntity episode) implements Action {
    }

    public static Optional<Action> decide(
        final Opening opening,
        final Optional<Temperature> temperature,
        final Optional<RoomOpeningColdAlertEntity> episode,
        final LocalDateTime now,
        final ZoneId zone,
        final ColdAlarmProperties properties
    ) {
        return switch (opening.state()) {
            case UNKNOWN -> Optional.empty();
            case CLOSED -> episode.map(Closed::new);
            case OPEN -> decideOpen(opening, fresh(temperature), episode, now, zone, properties);
        };
    }

    //A temperature not known (stale, missing, failed) raises nothing and keeps a running episode as it is - neither
    //repeated nor ended: ending it would make the next good reading a new first alarm, texted again
    private static Optional<Action> decideOpen(
        final Opening opening,
        final Optional<Double> fresh,
        final Optional<RoomOpeningColdAlertEntity> episode,
        final LocalDateTime now,
        final ZoneId zone,
        final ColdAlarmProperties properties
    ) {
        final boolean cold = fresh.filter(degrees -> degrees < properties.below()).isPresent();
        if (episode.isEmpty()) {
            final boolean aged = !between(opening.stateAt(), now, zone).minus(properties.openFor()).isNegative();
            return aged && cold ? Optional.of(new Raise(opening.openSince())) : Optional.empty();
        }
        final RoomOpeningColdAlertEntity held = episode.get();
        if (!opening.openSince().equals(held.openSince())) {
            return Optional.of(new Closed(held));
        }
        if (fresh.isEmpty()) {
            return Optional.empty();
        }
        if (!cold) {
            return Optional.of(new EndSilently(held));
        }
        final boolean due = held.reminders() < properties.maxReminders()
            && !between(held.lastMessageAt(), now, zone).minus(properties.repeatEvery()).isNegative();
        return due ? Optional.of(new Remind(held)) : Optional.empty();
    }

    //the degrees of a fresh reading; a stale, missing or failed one is not known
    private static Optional<Double> fresh(final Optional<Temperature> temperature) {
        return temperature
            .filter(outside -> !outside.stale())
            .map(Temperature::degrees);
    }

    //two times of the house compared as instants of its zone, so the night the clocks change counts the hour right
    private static Duration between(final LocalDateTime from, final LocalDateTime to, final ZoneId zone) {
        return Duration.between(from.atZone(zone), to.atZone(zone));
    }
}

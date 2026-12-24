package cloud.cholewa.heating.model;

import cloud.cholewa.heating.window.WindowState;
import cloud.cholewa.home.model.RoomName;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * A room as a client sees it - a copy of the state held in memory, taken when it was asked for.
 * Whatever has not been measured or reported yet is left out, never filled with a default:<br>
 * {@code temperature} - the last reading of the room; after a start of the service the last one
 * stored. {@code updatedAt} is when this service received the reading - for one restored at a
 * start, the time stored with it. Missing only for a room that never reported.<br>
 * {@code humidity} - missing until a humidity is reported; nothing reports one today.<br>
 * {@code heatingEnabled} - whether any heater of the room was working at the end of the last pass
 * that got as far as its heaters; a pass that ends early leaves it as it was. Missing until such
 * a pass has run since the service started - for good in a room without a heater, and in
 * SANCTUM, whose radiator is switched outside this service.<br>
 * {@code window} - the windows and doors of the room at the moment of the question (HAS-232).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RoomReply(
    RoomName name,
    RoomMode mode,
    Boolean heatingEnabled,
    Reading temperature,
    Reading humidity,
    Window window,
    List<Heater> heaters
) {

    public record Reading(double value, LocalDateTime updatedAt) {
    }

    /**
     * Worked out when asked, from the opening sensors the registry places in the room - every
     * window and door of it.<br>
     * {@code state} - {@code open}: one is open; {@code closed}: every one is closed; {@code no
     * sensor}: the room has none and heats as it always did; {@code unknown}: a sensor has not been
     * heard of for too long (or since the start) and none is open - the room heats as without it.<br>
     * {@code openSince} - since when the window that has stood open longest is open; only while
     * {@code state} is open.<br>
     * {@code hold} - whether the heating of the room is held now: one has stood open for
     * {@code heating.window.hold-after} (three minutes). The heaters follow within the minute (HAS-352):
     * {@code working} of a heater says what the relay last did.<br>
     * {@code openings} - every opening sensor of the room the three above were judged by (HAS-637), by its
     * registry id; left out for a room without one.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Window(
        WindowState state,
        LocalDateTime openSince,
        boolean hold,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Opening> openings
    ) {
    }

    /**
     * One window or door sensor of the room, a switched-off one left out. weather-service names the open windows
     * by it when it rains, so the fields are wire contract (HAS-637).<br>
     * {@code deviceId}, {@code name} - the registry id and name of the sensor.<br>
     * {@code state} - {@code open}, {@code closed}, or {@code unknown}: it never reported, its gateway has been
     * silent for too long, or no gateway has confirmed its state since the start.<br>
     * {@code since} - for an open one since when it is open; for a closed one when its gateway last heard
     * "closed", which a repeated "closed" moves. Left out while unknown, and for a closed one without a time.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Opening(long deviceId, String name, WindowState state, LocalDateTime since) {
    }

    /**
     * {@code working} - what the relay last reported, missing until it has answered once.<br>
     * {@code updatedAt} - when it reported that; the relay is asked again with a reading of the
     * room, so a silent sensor or a relay that went away leaves both as they were.<br>
     * {@code inSchedule} - decided with the last reading the service received, and missing until
     * one has been since the service started: a temperature restored at a start decides nothing.
     * A schedule covered that moment <b>and</b> the room was colder
     * than the schedule asks for. A room that is warm enough is not "in schedule"; a room whose
     * sensor fell silent keeps the last decision, and the switch of the whole heating is not part
     * of it - with the heating off a heater can be "in schedule" and not working.<br>
     * {@code targetTemperature} - the temperature of that schedule, present only while
     * {@code inSchedule} is true.<br>
     * {@code scheduledTemperature} - what the schedules ask for at the moment of the question,
     * whether or not the room has reached it: the highest temperature of the schedules that are
     * on now, missing when none is. Worked out when asked, by the clock of the house - it needs
     * no reading and is there from the start of the service. It is the figure to show as the
     * target of a room; {@code targetTemperature} disappears as soon as the room is warm enough.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Heater(
        HeaterType type,
        Boolean working,
        LocalDateTime updatedAt,
        Boolean inSchedule,
        Double targetTemperature,
        Double scheduledTemperature,
        List<HeaterSchedule> schedules
    ) {
    }

    /**
     * {@code id} - the stored schedule (HAS-355), the one to name when it is changed.<br>
     * {@code type} - what the temperature is a limit of: HEATING warms the room up to it, and is the only
     * one.<br>
     * {@code days} - from Monday to Sunday.<br>
     * {@code startTime}, {@code endTime} - local time of the house; both ends are exclusive.<br>
     * {@code enabled} - a disabled schedule is listed and never covers a moment: it is no part of
     * {@code scheduledTemperature} and the control loop never heats to it.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HeaterSchedule(
        Long id,
        ScheduleType type,
        List<DayOfWeek> days,
        LocalTime startTime,
        LocalTime endTime,
        double temperature,
        boolean enabled
    ) {
    }
}

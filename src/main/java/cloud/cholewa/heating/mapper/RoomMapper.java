package cloud.cholewa.heating.mapper;

import cloud.cholewa.heating.calendar.HouseCalendar;
import cloud.cholewa.heating.model.HeaterActor;
import cloud.cholewa.heating.model.Humidity;
import cloud.cholewa.heating.model.Room;
import cloud.cholewa.heating.model.RoomReply;
import cloud.cholewa.heating.model.Schedule;
import cloud.cholewa.heating.model.Temperature;
import cloud.cholewa.heating.window.RoomOpening;
import cloud.cholewa.heating.window.RoomWindow;
import cloud.cholewa.heating.window.WindowSensors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.List;

//Written by hand, not by MapStruct: the point of the reply is what it leaves out. The state in
//memory starts with defaults - a temperature of 0.0, a heater that is "not working" - and only
//the timestamp next to a value tells whether it was ever measured or reported
@Component
@RequiredArgsConstructor
public class RoomMapper {

    private final Clock clock;
    private final WindowSensors windowSensors;
    private final HouseCalendar houseCalendar;

    public RoomReply toReply(final Room room) {
        return new RoomReply(
            room.getName(),
            room.getMode(),
            room.isHeatingDecided() ? room.isRoomHeatingEnabled() : null,
            toReading(room.getTemperature()),
            toReading(room.getHumidity()),
            toWindow(windowSensors.windowOf(room.getName(), LocalDateTime.now(clock))),
            room.getHeaterActors().stream().map(this::toHeater).toList()
        );
    }

    private RoomReply.Window toWindow(final RoomWindow window) {
        return new RoomReply.Window(window.state(), window.openSince(), window.hold(),
            window.openings().stream().map(this::toOpening).toList());
    }

    private RoomReply.Opening toOpening(final RoomOpening opening) {
        return new RoomReply.Opening(opening.deviceId(), opening.name(), opening.state(), opening.since());
    }

    private RoomReply.Reading toReading(final Temperature temperature) {
        if (temperature == null) {
            return null;
        }
        //a reading is written as one (HomeService), so it is read as one
        final Temperature reading = temperature.snapshot();
        return toReading(reading.getValue(), reading.getUpdatedAt());
    }

    private RoomReply.Reading toReading(final Humidity humidity) {
        if (humidity == null) {
            return null;
        }
        final Humidity reading = humidity.snapshot();
        return toReading(reading.getValue(), reading.getUpdatedAt());
    }

    private RoomReply.Reading toReading(final double value, final LocalDateTime updatedAt) {
        return updatedAt == null ? null : new RoomReply.Reading(value, updatedAt);
    }

    private RoomReply.Heater toHeater(final HeaterActor heaterActor) {
        final LocalDateTime updatedAt = heaterActor.getLastStatusUpdate();
        //the listener writes the two one after the other while this thread reads them, so each is read
        //once and the reply is made to agree with itself: a target only with "in schedule", and both or none
        //"decided" is read first, as it is written last: read after the value, the first decision of
        //a heater could be told as "no" while it was being written as "yes"
        final boolean decided = heaterActor.isScheduleDecided();
        final Double targetTemperature = heaterActor.getTargetTemperature();
        final boolean inSchedule = heaterActor.isInSchedule() && targetTemperature != null;
        //read once: the list is replaced whole when the schedules are loaded again (HAS-355), and the
        //target and the list of one reply must come from the same one
        final List<Schedule> schedules = heaterActor.getSchedules();

        return new RoomReply.Heater(
            heaterActor.getType(),
            updatedAt == null ? null : heaterActor.isWorking(),
            updatedAt,
            decided ? inSchedule : null,
            decided && inSchedule ? targetTemperature : null,
            toScheduledTemperature(schedules),
            schedules.stream().map(this::toSchedule).toList()
        );
    }

    //Unlike the two above, not a decision of the control loop: worked out when asked, by the clock
    //of the house, from the schedules alone. The highest of the schedules that are on, because
    //that is what the loop heats to - it takes the first one the room is still colder than
    private Double toScheduledTemperature(final List<Schedule> schedules) {
        final LocalDateTime now = LocalDateTime.now(clock);
        final DayOfWeek day = houseCalendar.scheduleDay(now.toLocalDate());

        return schedules.stream()
            .filter(schedule -> schedule.covers(now.toLocalTime(), day))
            .map(Schedule::getTemperature)
            .max(Double::compare)
            .orElse(null);
    }

    private RoomReply.HeaterSchedule toSchedule(final Schedule schedule) {
        return new RoomReply.HeaterSchedule(
            schedule.getId(),
            schedule.getType(),
            //the days are a set, and the order of a Set.of differs from one start of the JVM to the next
            schedule.getDays().stream().sorted().toList(),
            schedule.getStartTime(),
            schedule.getEndTime(),
            schedule.getTemperature(),
            schedule.isEnabled()
        );
    }
}

package cloud.cholewa.heating.db.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

//an alarm episode of a room opening left open in the cold (HAS-547, V8); the times are house time
@Table("room_opening_cold_alert")
public record RoomOpeningColdAlertEntity(
    @Id Long id,
    Long sensorId,
    String room,
    LocalDateTime openSince,
    LocalDateTime raisedAt,
    LocalDateTime lastMessageAt,
    Integer reminders,
    LocalDateTime closedAt
) {

    public static RoomOpeningColdAlertEntity raised(final long sensorId, final String room, final LocalDateTime openSince,
                                                    final LocalDateTime at) {
        return new RoomOpeningColdAlertEntity(null, sensorId, room, openSince, at, at, 0, null);
    }

    public RoomOpeningColdAlertEntity reminded(final LocalDateTime at) {
        return new RoomOpeningColdAlertEntity(id, sensorId, room, openSince, raisedAt, at, reminders + 1, null);
    }

    public RoomOpeningColdAlertEntity closed(final LocalDateTime at) {
        return new RoomOpeningColdAlertEntity(id, sensorId, room, openSince, raisedAt, lastMessageAt, reminders, at);
    }
}

package cloud.cholewa.heating.window;

import java.time.LocalDateTime;

/**
 * One opening sensor of a room at a moment (HAS-637).
 *
 * @param deviceId the registry id of the sensor
 * @param name     its registry name
 * @param state    open, closed, or unknown while no gateway stands for a state of it
 * @param since    open - since when it is open, not moved by a repeated "open"; closed - when its gateway last heard
 *                 "closed"; never later than now. Null while unknown, and for a closed one whose gateway gave no time
 */
public record RoomOpening(long deviceId, String name, WindowState state, LocalDateTime since) {
}

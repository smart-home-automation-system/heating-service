-- The alarms of a room opening left open while it is cold outside (HAS-547): one episode per window or door sensor of a
-- room of heating.window.cold-alarm.rooms, from the first message to the end, so a restart neither repeats nor loses
-- one. sensor_id - the registry id of the sensor; room - its room as the registry gave it; open_since - since when it
-- reads open (house time); raised_at - the first message; last_message_at - the last message of the episode;
-- reminders - the repeats told (at most 10, the reminder of the payload); closed_at - when the episode ended (the
-- closing told, or the cold gone, or the sensor no longer watched), null while open. A row is written only once the
-- broker took its message, never on a plain pass
CREATE TABLE room_opening_cold_alert
(
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sensor_id       BIGINT      NOT NULL,
    room            VARCHAR(32) NOT NULL,
    open_since      TIMESTAMP   NOT NULL,
    raised_at       TIMESTAMP   NOT NULL,
    last_message_at TIMESTAMP   NOT NULL,
    reminders       INTEGER     NOT NULL,
    closed_at       TIMESTAMP,
    CONSTRAINT room_opening_cold_alert_reminders CHECK (reminders BETWEEN 0 AND 10)
);

-- one open episode per sensor
CREATE UNIQUE INDEX room_opening_cold_alert_open_uq ON room_opening_cold_alert (sensor_id) WHERE closed_at IS NULL;

# heating-service

---

[![CI](https://github.com/smart-home-automation-system/heating-service/actions/workflows/CI.yml/badge.svg)](https://github.com/smart-home-automation-system/heating-service/actions/workflows/CI.yml)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_heating-service&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_heating-service)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_heating-service&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_heating-service)

![GitHub Release Date - Published_At](https://img.shields.io/github/release-date/smart-home-automation-system/heating-service?style=plastic)
![GitHub Release](https://img.shields.io/github/v/release/smart-home-automation-system/heating-service?style=plastic)

---

![GitHub top language](https://img.shields.io/github/languages/top/smart-home-automation-system/heating-service?style=plastic)
![Java](https://img.shields.io/badge/java-21-yellow?style=plastic)
![SpringBoot](https://img.shields.io/badge/SpringBoot-4.1.2-blue?style=plastic)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_heating-service&metric=coverage)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_heating-service)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_heating-service&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_heating-service)


![GitHub issues](https://img.shields.io/github/issues/smart-home-automation-system/heating-service?style=plastic)
![GitHub contributors](https://img.shields.io/github/contributors/smart-home-automation-system/heating-service?style=plastic)
![GitHub pull requests](https://img.shields.io/github/issues-pr-raw/smart-home-automation-system/heating-service?style=plastic)

![GitHub last commit](https://img.shields.io/github/last-commit/smart-home-automation-system/heating-service?style=plastic)
![GitHub commit activity](https://img.shields.io/github/commit-activity/m/smart-home-automation-system/heating-service?style=plastic)

---

# Description

Controls the house heating. Temperature readings arrive over RabbitMQ — they are published
by `amx-service` from the sensors of the AMX control system, and are expected at least once
per hour. For every reading the service stores the measurement, then decides per room
whether the heater should run: it compares the reading with the target temperature of the
room's active schedule and drives the matching Shelly Pro 4 relay over HTTP. Relay state is
cached and re-read from the device only when it is older than five minutes, so a burst of
readings does not turn into a burst of device calls. Radiator and floor heaters are handled
separately — when any floor heater is on, the floor pump is switched on as well.

**A room without an Eaton room sensor is read from its Shelly thermometer** (HAS-360): the switched-on
temperature sensors of the device registry with a Shelly binding - the Plus H&T of sanctum - read with the
window sensors every five minutes. Their `status/temperature:0` on the device queue is a reading of the room
like one from `amx-service` (stored, decided, in the history and the silence check), their
`status/humidity:0` the humidity of the room. Since HAS-364 a **BLU H&T** heard by a BTHome gateway too (the
bathrooms, the `bthome` binding): its temperature and humidity components found on the gateways the window sensors
read, their values taken from that read (the first reading after a start) and from the `bthomesensor` status topics,
each dated when the gateway heard it - a value not heard for 30 minutes is not taken. A room with an Eaton room
sensor keeps the Eaton reading (a BLU reading there is logged, not taken); of two thermometers in a room the newer
reading counts. A thermometer of a room this service does not have is ignored - never read, never stored - and named
once at INFO when the thermometers are read from the registry (HAS-601).

**The radiator of sanctum is a standalone heater** (HAS-361): a Shelly Plug S Gen1 of its own
(`shelly.actor.relay.standalone.sanctum`), not a relay of a Pro 4. It follows its schedules and the house switch like
every heater - by the readings of the H&T of the room - but it never counts in what the furnace hears
(`GET /home/heating/status/active`, polled by `boiler-service`), nor for the floor pump. Its schedules are written
through the API and the dashboard editor like the others.

**Since HAS-388 the radiator of sanctum is left to its air conditioner**: the house runs no standalone radiator any
more (`shelly.actor.relay.standalone` is empty, the plug is neither read nor switched), and sanctum is in
`shelly.actor.relay.schedule-only` - its radiator keeps its schedules (stored, loaded, written through the API, answered
in `GET /rooms` with `scheduledTemperature`), which `aircon-service` follows to heat the room with the unit. Its
`working` is left out: nothing here reads it. The standalone radiator stays a configuration of the service.

**The heating schedules are stored in Postgres** (table `heating_schedule`, HAS-355): per heater
the days, the hours and the temperature, and whether the schedule is enabled. They are read into
memory at the start, before the service consumes a reading, and the control loop decides from
memory; a start without them fails, so a rollout stops at the new pod and the old one keeps
heating. The rooms and their heaters stay in the code (`HomeConfig`). Until 1.12.0 the schedules
were in the code too, and the migration `V5` inserted those 30 verbatim. Since HAS-356 they are
written through the API (below): a write is checked, stored and loaded into the heaters before it
answers, so the next pass of the room - within a minute - heats by it.

**A day off on Monday to Friday runs the Sunday schedules** (HAS-358): a Polish holiday or a day off
of the household, by the calendar of the house in `database-service` (`GET /home/calendar/days`),
heats as the weekend - every schedule of the house lists Saturday and Sunday together. A workday stays
its weekday, a Saturday or a Sunday stays itself. The type of today is asked once a day (at the start and
in the first pass of the minute decision after midnight) and kept in memory; a calendar that cannot be
read leaves the day to its weekday, with a WARN, and is asked again after 10 minutes. `GET /rooms`
(`scheduledTemperature`, `inSchedule`) follows the same day.

The aggregate state ("is heating required right now") is exposed over REST and polled by
`boiler-service`, which uses it to decide whether to fire the furnace. The heating system
can also be switched on and off through the API; that switch is persisted in Postgres and
restored on startup.

The service also watches the sensors themselves. Once an hour it compares the last stored
reading of every room with the clock: a sensor silent for more than 24 hours is reported
through `notification-service` (which posts it on Discord), the report is repeated every 24
hours for as long as the sensor stays silent, and one more message says that it is reporting
again. Which sensors are currently reported is kept in Postgres, so a restart neither repeats
an alert nor loses the "back again" message. A room that has never stored a reading is not
watched — the service cannot tell a broken sensor from a room without one. A sensor taken
out of service is silenced by listing its room in `heating.sensor-monitor.muted-rooms`.

**Open windows and doors** (HAS-232). The window and door sensors of the house (Shelly BLU
Door/Window, adopted by BTHome gateways) are read from the device registry of
`database-service` - every `opening sensor` with its room - and from the gateways that hear
them, at the start and every five minutes; in between, the gateways publish every change on
`/device`. A window or a door of a room that has stood open for `heating.window.hold-after`
(**3 minutes**) holds the heating of the whole room: no heater of it switches on, and one that
is working is switched off within a minute. When it closes, the room heats again with its next
reading. A room without a sensor heats as it always did. A sensor that is not heard of - never
since it was listed, or its gateway silent for `heating.window.gateway-silent-after` (30
minutes; a BLU sensor sends only on a change, so its own silence proves nothing) - never holds
its room: the room heats as without it, and the sensor is reported on Discord the way a silent
temperature sensor is (once, every 24 hours, and once more when it is back).

A sensor may also be **stuck open** (HAS-350): a BLU sensor sends its window state only on a change, so a lost
"closed" packet leaves its room held for good. When a sensor has read open for `heating.window.stuck-open-after`
(**6 hours**; a bare number is hours, 1 hour to 7 days) without a new window value from its gateway, while it holds
its room and the room would heat without the hold (the heating of the house on, a heater of the room in schedule
below its target), the household is told once on Discord (warn) to open and close it; one info follows when the
gateway hears a newer value. No reminders; above the target - in summer - nothing is said. The hold itself stays
as it is. The rows are in `opening_sensor_open_alert` (V6), so a restart repeats nothing.

A window or a door **left open while it is cold outside** is told to the household (HAS-547, epic HAS-543 - the
notification of the garage gates of `gate-service`, first for the door of sanctum). Every minute each opening sensor of
the rooms of `heating.window.cold-alarm.rooms` (`sanctum`) is judged: open for `open-for` (**15 minutes**, counted from
the time its gateway heard the window value, as for the stuck-open alert) while the temperature outside is below
`below` (**15 C**) is the alarm `room opening open cold`, repeated every `repeat-every` (**30 minutes**) at most
`max-reminders` (**10**) times; its closing is told once (`room opening closed`). The cold gone while it stays open
ends the alarm without a word; a sensor not known does nothing; a sensor switched off, gone from the registry or moved
out of the watched rooms ends it without a word. The temperature is the one of the weather station, from
`GET /home/weather/current` of `weather-service`, asked for only while a watched sensor is open or an alarm runs - a
stale, missing or failed reading is no cold. The message is the JSON `HouseholdNotification` of `smart-home-sdk` 1.28.0
in the `household` category (subject the registry name of the sensor, its id, the room, since when it is open, the
temperature, the reminder), worded, texted and pushed by `notification-service` >= 0.17.0. The alarms are in
`room_opening_cold_alert` (V8), one open per sensor, written only once the broker took the message - a broker away
repeats it the next pass, a restart repeats nothing. A bare number of a duration is minutes.

The **last reading of every sensor survives a restart** (HAS-419): on 2026-11-10 a grid outage restarted the BTHome
gateways and this service together, and the gateways brought back the "open" half of short open/close pairs with its
old time - the "closed" a few seconds later was gone from their storage, and nothing here remembered it. Every new
reading of a sensor (a new value, or the same value heard later - never a plain confirmation) is now stored in
`window_sensor_reading` (V7, one row per sensor), and read back at the start before the first read of the gateways.
A reading read back is **not known** until a gateway stands for it: it neither holds nor frees a room, it is only what
the gateway's value is compared with - an older one is ignored (an INFO once per sensor and start, with both values
and their times), an equal or newer one confirms or replaces it. Not confirmed within the 30 minutes, the sensor is
silent as before. A failed write is a WARN and never stops a read or the listener; the rows of a sensor gone from the
registry go with the next read.

The scheduled tasks - the hourly sensor check, the decision of every room every minute, the read of the window sensors
every five minutes, the cold alarm of the room openings every minute (HAS-547) and the retention at night - run on a
pool of threads, and every pass ends at a bound of its own (15 min, 50 s, 4 min, 50 s and 5 min) with a WARN: one that
hangs no longer stops the others (HAS-303).

Every night at 03:35 of the house the room temperatures (`room_temperature`) and the changes of the heating switch
(`heating_status`) older than `heating.retention` (**730 days**; a bare number is days, 366 to 3650) are deleted,
never the latest change of the switch - it is the state the service loads at the start (HAS-413). Each table on its
own: its count deleted at INFO, a failure a WARN tried again the next night; the pass is bounded at 5 min. The
alerts and the schedules are kept as they are.

## Run locally

```bash
mvn verify
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

`mvn verify` needs a running Docker: the tests of the history query and of the stored schedules start a PostgreSQL in it
(Testcontainers).

| | Application | Actuator |
|---|---|---|
| `local` profile | 6002 | 8002 |
| in the cluster (`home` profile) | 6200 | 8200 |

Needs a PostgreSQL database (R2DBC at runtime, Flyway for migrations), a RabbitMQ broker
with the `/temperature`, `/notification` and `/device` virtual hosts, and `database-service`
for the device registry (`internal.service.database.url`, `http://localhost:6005` in the
`local` profile), and `weather-service` for the temperature outside (`internal.service.weather.url`,
`http://localhost:6010` in the `local` profile; without it no cold alarm is raised). Connection details come from the `database.*`
properties and `spring.rabbitmq.*`; in the cluster they are injected from Kubernetes
secrets. The `local` profile points RabbitMQ at `localhost` and uses the
`temperature.dev.heating` and `device.dev.heating` queues, and publishes its notifications with `env=dev`.

The `ConnectionFactory` itself is built by `cholewa-commons`, not by this service. Only the
pool size is pinned here — `database.pool.max-size: 2` — because the managed database allows
22 backend connections in total, shared by four services, and during a rollout the old and
the new pod each hold a pool, with one more connection for Flyway; the remaining pool settings come
from the library defaults, which since `cholewa-commons` 1.5 include validating every
connection on acquire.

## API

All paths are served under the `/home/heating` base path (`spring.webflux.base-path`), which
is also the path the Kubernetes ingress routes to this service.

| Method | Path | Description |
|---|---|---|
| `GET` | `/home/heating` | Current state of the heating system switch, with the timestamp of the last change |
| `POST` | `/home/heating?turn=on\|off` | Enables or disables the heating system and persists the change |
| `GET` | `/home/heating/temperature/sensors` | Last reading of every temperature sensor: `room`, `lastReadingAt`, `stale` (silent for longer than `heating.sensor-monitor.stale-after`) and `muted` (excluded from the alerts); rooms that never reported are left out |
| `GET` | `/home/heating/rooms` | Every room of the house with its temperature, heaters and schedules — see below |
| `GET` | `/home/heating/rooms/{name}` | One room; `404` with the code `NOT_FOUND_ROOM` for an unknown name |
| `GET` | `/home/heating/rooms/{name}/temperature/history?from=&to=` | The stored temperatures of one room over a range of at most 31 days, averaged into buckets — see below |
| `POST` | `/home/heating/rooms/{name}/heaters/{heater}/schedules` | A new schedule of a heater (`radiator`, `floor`), switched on; `201` with the stored schedule — see below |
| `PUT` | `/home/heating/schedules/{id}` | Replaces the days, the window and the temperature of a schedule; whether it is enabled stays; `200` with the stored schedule |
| `PUT` | `/home/heating/schedules/{id}/enabled?value=true\|false` | Switches a schedule on or off; `204` |
| `DELETE` | `/home/heating/schedules/{id}` | Removes a schedule; `204` |
| `GET` | `/home/heating/floor-pump` | What the relay of the floor pump last reported: `working`, `updatedAt` |
| `GET` | `/home/heating/status/active` | Whether the system is enabled and any heater is currently active — polled by `boiler-service` |

### Rooms and the floor pump

`/rooms`, `/rooms/{name}` and `/floor-pump` answer the state the service holds in memory;
they ask neither a device nor the database.

```json
{
  "name": "living room",
  "mode": "HEATING",
  "heatingEnabled": true,
  "temperature": {"value": 19.4, "updatedAt": "2026-10-08T18:30:00"},
  "window": {
    "state": "open",
    "openSince": "2026-10-08T18:25:00",
    "hold": true,
    "openings": [
      {"deviceId": 66, "name": "Door", "state": "open", "since": "2026-10-08T18:25:00"},
      {"deviceId": 71, "name": "Window", "state": "unknown"}
    ]
  },
  "heaters": [
    {
      "type": "radiator",
      "working": true,
      "updatedAt": "2026-10-08T18:31:00",
      "inSchedule": true,
      "targetTemperature": 20.5,
      "scheduledTemperature": 20.5,
      "schedules": [
        {"id": 1, "type": "HEATING", "days": ["MONDAY", "TUESDAY"], "startTime": "07:00:00", "endTime": "23:00:00", "temperature": 20.5, "enabled": true}
      ]
    }
  ]
}
```

- **`window`** is worked out when asked, from every window and door sensor of the room (HAS-232):
  `state` is `open` (one is open), `closed` (every one is closed), `no sensor` (the room has
  none) or `unknown` (one has not been heard of for too long and none is open); `openSince` -
  since when the one open longest is open, only while `open`; `hold` - the heating of the room
  is held now (open for `heating.window.hold-after`). The values of `state` are those of the
  window of a blind in `blinds-service`.
- **`window.openings`** names every window and door sensor of the room (HAS-637), by its registry id
  (`deviceId`), with its registry `name` and its `state`: `open`, `closed` or `unknown` (it never reported,
  its gateway has been silent for too long, or no gateway has confirmed its state since the start of the
  service). `since` of an open one is since when it is open; of a closed one, when its gateway last heard
  "closed" - a repeated "closed" moves it. It is left out while unknown, and for a closed one whose gateway
  gave no time. A switched-off sensor is not listed, and a room without a sensor has no `openings`.
- **A missing field means "not known", never "off" or zero.** `temperature` is missing until
  the first reading of the room, `humidity` until one is reported (a Shelly thermometer, since HAS-360 -
  sanctum),
  `working` and `updatedAt` of a heater until its relay has answered, `inSchedule` and
  `heatingEnabled` until a control pass has decided them, `mode` for a room that has none
  configured. `heaters` is always there, empty for a room without a heater. The two
  temperatures of a heater are the exception: `targetTemperature` and `scheduledTemperature`
  are missing when there is none to tell - no schedule is on - which is known, not unknown.
- **A room starts with its last stored temperature.** At every start the service reads the
  last reading of each room from the database, with the time it was measured at - so
  `temperature.updatedAt` can be days old for a silent sensor, and only a room that never
  reported has no `temperature`. The heaters are not restored: `working` is missing until the
  relay is asked, and `inSchedule` and `heatingEnabled` until a pass has decided them - all
  of which happens within a minute of the start (HAS-352).
- **Every room is decided every minute and right after the switch** (HAS-352), not only when its
  reading comes: switching the heating on starts every room below its target at once, switching it off
  stops every relay, and a schedule starts and ends within the minute of its boundary. A relay is
  commanded only when it has to change and its state read every five minutes, so a quiet minute calls
  no device.
- `heatingEnabled` says whether any heater of the room was working at the end of the last
  control pass that reached its heaters. For a room without a heater it is never there.
- `working` is what the relay last reported and `updatedAt` when: a relay is asked again only
  with a reading of its room, so both stay as they were while the sensor is silent.
- `inSchedule` is the decision made with the last reading: a schedule covered that moment
  **and** the room was colder than it asks for. It is as old as the `temperature` of the room,
  and the switch of the whole heating is not part of it: with the heating off a heater can be
  "in schedule" and not working. `targetTemperature` is there only while `inSchedule` is
  true, so it disappears as soon as the room is warm enough.
- `scheduledTemperature` is what the schedules ask for at the moment of the call, whether or
  not the room has reached it: the highest temperature of the schedules that are on now,
  missing when none is. **It is the figure to show as the target of a room** - a client does
  not work it out from `schedules` with a clock of its own. It is computed when asked, by the
  clock of the house, so it needs no reading and is there right after a start; the control loop
  does not use it.
- `days` run from Monday to Sunday; `startTime` and `endTime` are local times of the house.
- A schedule has the `id` of its stored row and `enabled` (HAS-355): a disabled schedule is listed
  and never on - it is no part of `scheduledTemperature` and the control loop never heats to it.
  `type` is always `HEATING`.
- `{name}` is the name the list gives a room (`living room`, percent-encoded in the path), in
  any case. An unknown one is a `404` with the code `NOT_FOUND_ROOM`; a `404` without a code
  is a path that is not served.
- `/floor-pump` answers `{"working": true, "updatedAt": "…"}`, and `{}` until the relay of
  the pump has answered once.

### Writing the schedules

```http
POST /home/heating/rooms/living%20room/heaters/radiator/schedules
{"days": ["SATURDAY", "SUNDAY"], "startTime": "09:00", "endTime": "22:00", "temperature": 21.0}
```

answers `201` with `{"id": 31, "room": "living room", "heater": "radiator", "days": [...],
"startTime": "09:00:00", "endTime": "22:00:00", "temperature": 21.0, "enabled": true}` - the times
written as `GET /rooms` writes them. `PUT /schedules/{id}` takes the same body. The rules
(`ScheduleRules`, copied by the dashboard):

- every field is required, nothing has a default;
- `days`: at least one, the constant names `MONDAY` … `SUNDAY`, none twice;
- `startTime` / `endTime`: `HH:mm`, the start before the end - a window never runs across midnight;
- `temperature`: 5 to 30 °C in steps of 0.5;
- no window of the same heater on a day in common may overlap it, a disabled one included; windows
  that touch (08:00-17:00 and 17:00-22:00) are allowed - both ends are exclusive.

A broken rule is a `400` with the code `INVALID_SCHEDULE` and the reason in `details`; an unknown id
is a `404` `NOT_FOUND_SCHEDULE`; a heater the room does not have or the service does not drive a `404`
`NOT_FOUND_HEATER` (the radiator of the sanctum takes schedules since HAS-361, and keeps them since HAS-388 though
nothing switches it); an unknown room `NOT_FOUND_ROOM`. A write
answers once the heaters hold it.

### Temperature history of a room

`/rooms/{name}/temperature/history` answers what the sensors of one room reported between two
moments, as averages - the data of a chart. Unlike the rooms above it asks the database.

```json
{
  "room": "living room",
  "from": "2026-10-08T00:00:00",
  "to": "2026-10-09T00:00:00",
  "bucketSeconds": 1200,
  "points": [
    { "at": "2026-10-08T00:00:00", "value": 21.44 },
    { "at": "2026-10-08T00:20:00", "value": 21.38 }
  ]
}
```

- `from` and `to` are both required: local date-times without an offset
  (`2026-10-08T00:00:00`), read by the clock of the house. A value with `Z` or an offset is a
  `400` rather than read with the offset dropped. `from` has to lie before `to`, the range may
  span at most 31 days, and both have to be within the years 2000 to 9999; anything else is a
  `400` that says which rule was broken. A range that reaches into the future is fine - there
  are simply no points there.
- The range includes its start and excludes its end, so adjacent ranges never count a reading
  twice.
- **The service chooses the width of a bucket** from the length of the range and says it in
  `bucketSeconds`: 20 minutes for up to 2 days, 1 hour for up to 8 days, 3 hours beyond - so
  no range answers more than about 250 points. The widths follow from the sensors, which
  report - by the median of a room - every 42 seconds to 16 minutes.
- A point is one bucket: `at` is its start, `value` the average of the readings in it, rounded
  to 2 decimals. **A bucket without a reading has no point** - two points further apart than
  `bucketSeconds` are a gap in the readings. A range without any reading is a `200` with an
  empty `points`.
- Buckets are aligned to the clock of the house (00:00, 00:20, …), not to `from`: when `from`
  lies inside a bucket, the first point starts before it and averages only the readings from
  `from` on. Ask from a bucket boundary - a midnight, a full hour - to avoid that.
- The times are wall-clock times of the house. On the night the summer time ends, the hour
  that happens twice is averaged into the same buckets; on the night it begins, the hour that
  does not happen has no points and reads as a gap of an hour.
- `{name}` is the name the list of rooms gives a room, in any case, as for `/rooms/{name}`; an
  unknown one is the same `404` with the code `NOT_FOUND_ROOM`. A room of the house that never
  reported answers `200` with no points.

Actuator endpoints, including the `readiness` and `liveness` health groups used by the
Kubernetes probes, live on the management port, not on the application one.

## Messaging

| Direction | Queue / exchange | Virtual host | Payload |
|---|---|---|---|
| consumes | queue `temperature.prod.heating` (`temperature.dev.heating` in the `local` profile) | `/temperature` | `cloud.cholewa.home.model.TemperatureMessage` (`smart-home-sdk`) |
| consumes | queue `device.prod.heating` (`device.dev.heating` in the `local` profile), bound with `#` to `amq.topic` | `/device` | the events of every device; only `<gateway>.status.bthomesensor:<id>` of a known window sensor is read (`{id, value, last_updated_ts}`), `<deviceId>.status.temperature:0` / `humidity:0` of a Shelly thermometer of the registry (`tC`, `rh`, HAS-360), and `<gateway>.status.bthomesensor:<id>` of the temperature or humidity of a BLU H&T (HAS-364) |
| publishes | exchange `notification` (headers), `category=alert\|info`, `env=prod` (`dev` in the `local` profile), `level=error\|warn\|info` | `/notification` | plain text (`text/plain`, UTF-8) |
| publishes | exchange `notification` (headers), `category=household`, `env=prod` (`dev` in the `local` profile) | `/notification` | JSON `cloud.cholewa.home.model.HouseholdNotification` (`smart-home-sdk`): `room opening open cold` / `room opening closed` (HAS-547) |

Messages are produced by `amx-service`; both sides use `JacksonJsonMessageConverter`. The
listener acknowledges manually — it returns a `Mono`, so the acknowledgement has to wait for
the reactive pipeline to finish — and the prefetch (3) bounds how many messages are in
flight, so a backlog is held by the broker instead of the service. A message needs a database
connection only while its reading is saved, which is why the prefetch may exceed the pool size
(2).

Notifications about silent sensors go to the `notification` exchange, which lives on another
virtual host, so the service holds a second connection for it (user `notification`, password
from `notification-rabbitmq-password`). Neither that password nor the one of the listener
(`rabbitmq-password`), nor the one of the device events (`device-rabbitmq-password`, user
`device`) has a default in the cluster: **without one of them, or with an empty one, the
service does not start** and says which is missing (`cholewa.required-properties` of
`cholewa-commons`, before anything is connected or migrated). The `local` profile falls back to a dummy for all three, so a run on a
workstation needs them only to really consume or publish. The publisher and the connection it uses come from `cholewa-commons`
(`NotificationPublisher` over a `NotificationConnection`, since 1.8.0); the service only says
where to connect, in its own `notification.*` properties, and leaves
`cholewa.notification.enabled` of the library unset — that switch is for a service whose only
connection already leads to the notifications. The exchange is a headers exchange: the routing key is
ignored and the queue — `notification.<env>.<category>` — is chosen by the `category` and
`env` headers. A sensor that went silent or is still silent is an `alert`, a sensor that came
back an `info`. A third header, `level`, is not routed by: `notification-service` picks the
color on Discord from it — `error` for the first alert, `warn` for the reminders, `info` for
the recovery. A notification counts as sent only when the broker has confirmed it and has
not returned it as unroutable; until then the sensor state is not updated and the next check
tries again. The check is configured under `heating.sensor-monitor` (`cron`, `stale-after`,
`reminder-interval` — a bare number is hours, the minimum is one hour — and `muted-rooms`,
a list of room names such as `[garden, living-room]`).

The events of the devices are consumed over a third connection, to `/device`, with a listener
container of its own (manual acknowledgement, prefetch 10). All connections are named after the
pod, by `cholewa-commons`: the broker shows `heating-service-<pod id>` for the listener and the
same name with `/notification` for the publisher and `/device` for the device events, and `heating-service-local` for a run outside the cluster.

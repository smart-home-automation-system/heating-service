# heating-service

Controls the house heating. Temperature readings arrive over RabbitMQ from `amx-service`;
for every reading the service stores the measurement, decides per room whether the heater
should run and drives the matching Shelly relay over HTTP - and since HAS-352 it decides every room
again every minute and right after the switch of the house, without waiting for a reading. The aggregate state ("is heating
required right now") is polled by `boiler-service`, which fires the furnace from it.

Part of the smart-home-automation-system organization — org-wide conventions, the
repository map and working rules come from the workspace-level context
(`organization-repository/claude/organization.md`). The user writes the code in this
repository themselves; Claude's default role here is analysis, code review and security
review - the owner had Claude implement the window hold (HAS-232), the decision of every room (HAS-352), the
Shelly thermometers (HAS-360, HAS-364, HAS-368), the standalone radiator of sanctum (HAS-361), the stuck-open
alert of the window sensors (HAS-350), the stored window readings (HAS-419), the cold alarm of the room openings
(HAS-547), the leave of the sauna (HAS-601) and the state of every opening sensor in `GET /rooms` (HAS-637).

## Role in the system

- Consumes: `temperature.prod.heating` on the `/temperature` virtual host
  (`TemperatureMessage` from `smart-home-sdk`), published by `amx-service`; and since HAS-232
  `device.prod.heating` on `/device` - the events of every device, of which only the window
  sensors and, since HAS-360, the Shelly thermometers are read.
- Publishes: plain-text notifications about silent temperature and window sensors to the headers exchange
  `notification` on the `/notification` virtual host (HAS-94), consumed by
  `notification-service` and posted on Discord; and since HAS-547 the JSON `HouseholdNotification` of a room opening
  left open in the cold (`room opening open cold` / `room opening closed`) in the `household` category.
- Is called by: `boiler-service` (`GET /home/heating/status/active`) and, through
  `api-gateway-service`, by whoever switches the heating on and off (`/home/heating`).
- Calls: the Shelly relays on the LAN over HTTP, PostgreSQL, `database-service` (the device
  registry: opening sensors and BTHome gateways, the temperature sensors since HAS-360; the calendar of the house
  since HAS-358), `weather-service` (`GET /home/weather/current`, the temperature outside, since HAS-547) and the BTHome
  gateways (`Shelly.GetComponents` through `ShellyRpcClient` of `shelly-client`).
- Owns its own database, `home-automation-heating` — it got one in HAS-123 because the
  legacy database carried a `V1` migration that no longer matched; never `flyway repair`.
- Uses libraries: `cholewa-commons`, `smart-home-sdk`, `shelly-client`.

## Build & run

- Build + tests: `mvn verify` - needs a running Docker (four tests start a PostgreSQL in it - `WindowSensorStoreTest` since HAS-419)
- Local run: `home,local` Spring profiles, port `6002` (Actuator `8002`); in-cluster port
  `6200`, Actuator `8200`. Needs PostgreSQL and a RabbitMQ broker; the `local` profile uses
  the `temperature.dev.heating` and `device.dev.heating` queues, `database-service` on
  `localhost:6005` and a dummy for the three passwords of the broker, so it starts without
  `rabbitmq-password`, `notification-rabbitmq-password` and `device-rabbitmq-password` - under
  `home` alone the start is refused without them (below).
- Spring Boot **4.2.1** since HAS-637 (4.2.0 since HAS-547, 4.1.2 since HAS-303, 4.1.1 since HAS-151) with logbook 4.2.0; `cholewa-commons` 2.0.0
  with it in one change - Boot 4.2.0 moved the classic RabbitMQ support to `spring-boot-starter-rabbitmq` and
  `org.springframework.boot.rabbitmq.autoconfigure`, and the broker of the notification and device connections is read
  from the `RabbitConnectionDetails` bean (`getFirstAddress()`; `RabbitProperties.determineHost` / `determinePort` are
  deprecated for removal); `smart-home-sdk` 1.33.0 since HAS-637 and `shelly-client` 2.9.0 since HAS-601
  (no-op bumps; SDK 1.28.0 of HAS-547 brought the household events of a room opening, 1.14.0 `DomainExceptionProcessor`;
  shelly-client 2.4.0 the add-on sensors of a Gen1 status, HAS-368); own libraries on the latest releases, as the org rule
  asks of every service task.
- **Imports, never a fully qualified class name in code** (owner, 2026-11-12; HAS-433 removed the last ones): a class
  of another package is imported, also in tests - no `java.util.Map.entry(...)`, `org.assertj.core.api.Assertions.assertThat`
  or `@org.junit.jupiter.api.BeforeEach` inline; a MapStruct `expression` names its classes through
  `@Mapper(imports = ...)` (`HeatingStatusMapper`). Before a change is done, search the diff for a package path
  followed by a class name outside the `import` and `package` lines.

## Specifics

- **Every scheduled task is bounded and runs on a pool** (HAS-303, `cholewa-commons` 1.11.0). Spring
  runs a reactive `@Scheduled(fixedDelay)` method by blocking a scheduler thread until its `Mono`
  completes; with Boot's one thread a hung pass stopped every task of blinds-service on 2026-10-22.
  The library defaults `spring.task.scheduling.pool.size` to 10 (`HeatingServiceApplicationTest`
  pins it), and each task wraps its pass in `ScheduledPass.bounded` - the pass built
  anew for every run, cancelled at its `LIMIT` with a WARN, always completing:
  `SensorMonitorScheduler` (hourly cron, 15 min), `HeatingRetention` (03:35, 5 min, HAS-413), `DecisionScheduler` (every minute, 50 s - the
  `WindowHoldScheduler` until HAS-352),
  `WindowSensorsRefresh` (every five minutes, 4 min) and `RoomOpeningColdAlarm` (every minute, 50 s, HAS-547). Their own `onErrorResume` with the ERROR stays
  inside the bound. A cut window hold leaves a heater the next minute switches off; a cut refresh
  leaves the last sensors and checks the silent ones with the next read. What became concurrent
  was checked: the state the tasks share - `WindowSensors` (`AtomicReference`,
  `ConcurrentHashMap`), the volatile fields of `Room` / `HeaterActor` - was already read and written
  by the two listeners at the same time, and the database passes (hourly check, the alerts of the
  window sensors) take one connection per statement, so with the listener they still fit the pool
  of 2 (a third waits `max-acquire-time`, as before).

- **Logbook logs from the reactive chain, through `cholewa-commons` 1.10.0** (HAS-298): the
  server through `LogbookWebFilter` (the library defaults `logbook.reactive.server-mode` to
  `web-filter`), every `WebClient` of the injected builder - the relays, `database-service`, the
  BTHome gateways of `shelly-client` - through `LogbookExchangeFilterFunction`. That is why the
  request and response lines carry `traceId` and `spanId` since then, and why **no
  `LogbookClientHandler` is added to an `HttpClient` here any more** (`AppConfig`,
  `RegistryWebClientConfig`, the former `shellyCallsInTheLog` bean): a handler logs outside the
  chain, without the trace, and next to the filter it logged every call twice. A `WebClient`
  built with `WebClient.create()` would not be logged - every one here comes from the builder.
  Since 1.10.1 the library also keeps the actuator out of the server side of the log
  (`logbook.server.predicate.exclude` defaulted to `/actuator/**`): the probes of the kubelet
  and the scrape of Prometheus leave no line. Do not add a `logbook.server.predicate.exclude`
  of our own without `/actuator/**` in it - a list of ours replaces the default whole.
- **The notification connection is deliberately not a bean** (`NotificationRabbitConfig`).
  The exchange is on another virtual host, so it takes a second connection — but a
  `ConnectionFactory` or `RabbitOperations` bean makes `RabbitAutoConfiguration` back off, and
  the temperature listener would lose the auto-configured connection with its manual ack,
  prefetch and observation. Since HAS-206 the factory and the template are built by
  `NotificationConnection` of `cholewa-commons` (1.8.0), which keeps both to itself: the beans
  here are that connection and the `NotificationPublisher` it gives, **never what
  `rabbitOperations()` returns**. Observation is switched on by the library, because
  `spring.rabbitmq.template.*` never reaches this template. The connection is opened on the
  first publish, so a wrong password shows up in the hourly check, not at startup. **A missing
  or empty one fails the start**, for the three passwords of the broker -
  `spring.rabbitmq.password`, `notification.password` and `device.password`: since HAS-232 by
  `cholewa.required-properties` of `cholewa-commons` 1.9.0, before the first bean (the own
  `BrokerPasswordCheck` of HAS-217 is gone). None has a default in a document a pod runs with,
  and that alone did not do it: the binder leaves a placeholder it cannot resolve as its literal
  text, so the password would bind as the string `${...}` and the pod turn Ready with every
  publish refused. `RequiredPropertiesTest` ties the list to the placeholders; the `local`
  document gives all three a dummy and the `test` document a value.
  The connection is closed with the context (`close()`, found by Spring as the destroy method),
  and closed is final: a publish during the shutdown fails instead of opening a connection
  again. `HeatingServiceApplicationTest` and `NotificationRabbitConfigTest` pin all of it — one
  `ConnectionFactory` bean, the listener on it with manual ack, prefetch 3 and observation —
  and both fail when the template is exposed as a bean (tried).
- **The publisher and the connection name are the library's; the `notification.*` group is
  not** (HAS-206). `NotificationConnectionProperties` (virtual host, user, password, exchange,
  env) stays here, because the library has no properties for a second connection; its own
  group, `cholewa.notification.*`, **stays unset** — `cholewa.notification.enabled` would
  create a publisher over the connection of the listener, on `/temperature`, where there is
  no notification exchange. The deleted copy of the publisher differed from the library's in
  three things: a refused, returned or unconfirmed message is a `NotificationPublishException`
  (it was a `HeatingException`, and Reactor's `TimeoutException` for the timeout) — nothing
  here matches on the type, `SensorMonitorService` resumes on any error of a sensor; what
  follows a publish, the write of the alert row, runs on `boundedElastic` and no longer on the
  thread of the broker connection; and the shutdown above. The tests of the confirm, return
  and timeout paths live in the library now.
- **A publish completes only on a broker confirm without a return** (the library's
  `NotificationPublisher`, correlated confirms + mandatory). A `send` that merely returns
  proves nothing: an unroutable message is confirmed too, and the alert row would be written
  for a notification that reached no queue.
- **The `level` header (`error` / `warn` / `info`) is for the reader, not for the broker**: the
  exchange routes by `category` and `env` only, and `notification-service` colors the Discord
  message by `level`. The first alert is an `error`, a reminder a `warn` — both on the `alert`
  queue — and a recovery an `info`.
- **Notifications are plain text, not JSON.** `notification-service` reads the message as a
  `String` with the default converter; through `JacksonJsonMessageConverter` the text would
  arrive quoted and typed `application/json`.
- **The sensor check publishes first and writes the alert row second.** A failed write repeats
  the message on the next pass; the other order would lose it. `temperature_sensor_alert`
  holds one row per sensor that is silent right now — it changes on a state change or a
  reminder, never on a plain check. "Now" is truncated to the minute there, so two passes a
  reminder interval apart do not miss each other by scheduler jitter.
- **`heating.sensor-monitor.muted-rooms`** takes a sensor out of the alerts (a retired one would
  otherwise remind every day forever). The values bind to `RoomName` by constant name
  (`living-room`, not `living room`); an unknown name fails the startup. A muted room is still
  listed by the endpoint, with `muted: true`, and an alert row it still had is deleted without
  a message.
- **The check reads the rooms with `queryReadableSensors`**: a room whose last reading cannot
  be read is logged and skipped, so one failing query does not end the pass for the rooms
  after it. The endpoint uses the strict `querySensors` and fails as a whole.
- **"Now" is read inside the chain** in `SensorMonitorService` and `TemperatureSensorService`:
  Spring calls the reactive `@Scheduled` method once and re-subscribes to the same `Mono`.
  The test subscribes twice with the clock moved on.
- **The last reading is one indexed query per room** (`room_temperature (room, date DESC)`, `V3`),
  run one room at a time so a pass holds a single pooled connection. A `GROUP BY` over the
  whole table would read every row.
- **The temperature history of a room is averaged by the database** (HAS-199:
  `GET /rooms/{name}/temperature/history?from=&to=`, `TemperatureHistoryReply`). The JSON is
  the contract of the charts of the web dashboard, pinned whole and strict in
  `TemperatureHistoryControllerTest`. What to keep:
  - **The rules of the range are those of the reports of `presence-service`** (`HistoryRange`):
    local date-times without an offset - an offset is a 400, by the pattern on the controller -
    `from` before `to`, start included and end not, at most 31 days. A range in the future is
    valid and simply has no points.
  - **The service chooses the width of the bucket** from the length of the range: 20 min up to
    2 days, 1 h up to 8, 3 h up to 31 - at most 144, 192 and 248 points, one more when the range
    starts inside a bucket. Sized by the sensors:
    the median gap between two readings of a room is 42 s to 16 min (production, 2026-10-09 - a
    median, not a rate: a sensor reports on a change and pauses for long, the busiest room
    stored 15 254 rows in a month), and a bucket narrower than the slowest sensor leaves a hole
    in its line. **Every width divides a day**, which is what makes
    a bucket start on the clock of the house; `HistoryRangeTest` pins that for a width added
    later.
  - **A bucket is aligned to the clock of the house, not to `from`**: a range that starts
    inside a bucket gets a first point whose `at` is before `from`, averaged from the readings
    within the range only - and so is its last one. On that clock the hour repeated when the
    summer time ends is averaged into the same buckets twice, and the hour skipped when it
    begins has no bucket: once a year the 20 min and 1 h histories show a gap of an hour that
    no sensor caused.
  - **The years are bounded** (2000 to 9999): `LocalDateTime` holds years the timestamp of the
    database does not, and a short range out there passed every other rule and failed in the
    query, as a 500 (found in review). That is the upper bound; the lower one is no limit of the
    database, only of sense - the house has no reading from before 2026.
  - **A bucket without a reading has no point** - no nulls, no zeros. The reader breaks the line
    where two points are further apart than `bucketSeconds`, which is why the width is in the
    answer.
  - **The readings are asked for by the name of the configuration** (`RoomService.queryRoomName`),
    never by the text of the path: they are stored as `living room`, and asked for as
    `Living Room` the query would find nothing and answer an empty history with a 200.
  - **The query is PostgreSQL's own** (`TemperatureRepository.findHistory`), so its test runs
    it against a PostgreSQL 16 in Docker: `TemperatureRepositoryTest`, the one test here that
    executes SQL - the repository is a mock in every other (Testcontainers, added at the
    owner's word, 2026-10-10). **`mvn verify` therefore needs a running Docker**; without one
    that test fails, on purpose - it is not skipped. It is a `@DataR2dbcTest` slice: the
    connection comes from `spring.r2dbc.*`, not from the pooled factory of `cholewa-commons`,
    so the container needs no SSL, and the tables are created by the migrations of the service,
    run by hand in the test with the defaults of Flyway (the `test` profile switches Flyway
    off) - a `spring.flyway.*` setting added later has to be repeated there. The JVM of that
    test is put on the zone of the house, as the image is, so a conversion of a date-time on its
    way to the database would show on the two nights of the clock change it asks about. What it does not cover is
    the way from the request to the query - for that the jar was started with `home,local` on
    such a database and the endpoint called; there the container has to speak SSL (`-c ssl=on`
    with the snakeoil certificate of the image), and with no broker on the configured port the
    service starts all the same and drives nothing.
  - It is one statement on one pooled connection, through the index on `(room, date)`; a month
    of the busiest room is some 15 000 rows read and 248 answered, in 170 ms on the production
    database (2026-10-09). It shares the pool of 2 with the listener: a client that asked for
    many rooms at once, over and over, would make the readings wait - the dashboard asks for
    one room at a time. Nothing limits it here.
  - **The refusals of the range carry no code** (a `ResponseStatusException`, as in
    `presence-service`): the dashboard never sends a range the rules refuse, so nothing
    branches on them. A client that has to tell them apart needs a `HeatingErrorId` first.
- **`database.pool.max-size` is 2, and `prefetch` stays 3 — above the pool, on purpose.** The
  pool was 8 (prefetch 5) until 1.3.2 and 4 up to and including 1.6.0; the managed database
  has 22 connections for everyone (heating 2 / database 4 / water 2 / presence 2 = 10). The
  size is what keeps a rollout inside that budget (HAS-169): the Deployment rolls, so the old
  and the new pod each hold a pool and Flyway adds one JDBC connection — with this split even
  the three rolling services at once stay at 21.
  The old rule "prefetch below the pool size" assumed that an in-flight message holds a
  connection. It does not: the message takes one for the `save` of its reading, hands it
  back, and spends the rest of its time in the Shelly calls. So three messages in flight
  compete for two connections only for the length of a write, while a prefetch of 1 would
  make the whole chain serial — one slow relay holding up the readings of every room.
  What the small pool costs: with both connections in use — a write, a query of the hourly
  sensor pass, an endpoint — the next statement waits and fails after `max-acquire-time`
  (10 s). In the listener that failure is retried as transient (`Retry.backoff(2, …)`), so a
  starved write can hold its slot for about 30 s before the reading is logged and dropped;
  `POST /home/heating` answers it as its usual 400 "Heater problem". It works because nothing
  here holds two connections at once — no transaction, no parallel queries; code that does
  needs the size re-thought first. Watch `r2dbc_pool_pending_connections`:
  `HeatingServiceApplicationTest` pins the size, not the load.
- **Every Shelly call has a connect and a response timeout** — `shelly.actor.connect-timeout`
  (10 s) and `shelly.actor.response-timeout` (5 s), the defaults of `ShellyTimeoutProperties`
  (HAS-169; the values of `boiler-service`), set on the `HttpClient` in `AppConfig`. A bare
  number is seconds and anything outside 1–60 s is refused at startup — zero would switch
  netty's timeout off, and "5000" meant as milliseconds would be 83 minutes. Until then a relay that accepted the connection and never answered
  held its message for good, and three such messages stalled the consumer. The response
  timeout is netty's: the longest silence while the response is read, not a limit on the
  whole call — a device trickling bytes is not cut off, and waiting for a pooled HTTP
  connection (45 s by default) is not covered either.
  A timeout ends the call the way every device error does: `ShellyClient` logs it at ERROR
  and wraps it in a `BoilerException` that carries the cause. **What that aborts** was the
  point of the review. `HeatingService.handleHeaterActor` skips an actor whose device call
  failed (WARN) — the other actors of the room are still driven and the pass goes on to
  `anyHeaterActive` and the floor pump. Before, one actor cancelled the rest and the pass ended
  there; harmless while a slow relay merely answered late, not once slow became an error.
  Only a `BoilerException` is skipped: anything else — a room missing from `ShellyConfig` or
  the relay map — still ends the pass, and `HomeService` logs why. A heater neither a relay nor a
  standalone radiator (below) is not driven at all: `HeatingService.processHeatingRequest` decides only
  the heaters of `RelayConfig.drives` and answers a room with none as it is (`defaultIfEmpty`, HAS-360),
  so its pass goes on to "any heater active" and the floor pump.
  What to know about the skip:
  - State is written only from a device response, never from the intent, so a skipped actor
    keeps what it last reported. **That value can be old, and it still feeds
    `roomHeatingEnabled`, `anyHeaterActive` and the floor pump**: a relay that went away
    while "on" keeps the furnace requested for as long as it is away. That was so before
    the skip too (every other room's pass recomputed the flag from the same state); nothing
    here ages the state out.
  - After a failed **status read** the timestamp stays stale and the next pass of the
    room asks again - within the minute since HAS-352. After a failed **switch command** the status was just refreshed, so the
    relay is not re-read for five minutes — if it did switch and only answered too late, the
    service is wrong about it for that long.
  - The floor pump is still fail-fast: a failed pump status read ends the message before
    `setFloorPump`, so the pump waits for the next pass - the decision of every minute since HAS-352.
  - A new step in that chain gets its own error handling; do not write state before the
    device answered.
  `ShellyTimeoutPropertiesTest` pins the values and the bounds, `AppConfigTest` that they
  reach the client and that a silent device ends as a timeout, `HeatingServiceTest` the skip.
- **The rooms are served from memory, as replies of their own** (HAS-197: `GET /rooms`,
  `/rooms/{name}`, `/floor-pump`; `RoomReply`, `FloorPumpReply`, mapped by hand in
  `RoomMapper`). The internal `Room` is mutable and starts with defaults — a temperature of
  0.0, a heater that is "not working" — so the mapper leaves a value out unless the timestamp
  next to it says it was measured or reported: **never serialize `Room`, `HeaterActor` or
  `FloorPump` themselves**, and a new field of the state gets the same question ("how does a
  reader tell it was never set?"). The JSON is the contract of the web dashboard, pinned whole
  and strict in `RoomControllerTest`. `scheduledTemperature` is the one
  field worked out when asked (`RoomMapper`, by the `Clock` bean) instead of copied from the
  state: the highest of the schedules that are on now, by `Schedule.covers` - the rule the
  control loop decides by as well, so change it there and nowhere else. Two things a reader of it has to know: `inSchedule` /
  `targetTemperature` are the control loop's decision at the last reading (a schedule is on
  **and** the room is colder than it asks), not "a schedule is on"; and the state is read from
  an HTTP thread while the listener writes it — the fields are `volatile`, so a reader sees what
  was written, but a reply is not an atomic snapshot. Two pairs are made consistent: a
  temperature and its time are written, seeded and read as one, through the synchronized
  `update` / `updateIfAbsent` / `snapshot` of `Temperature` (`HomeService`,
  `RoomTemperatureSeeder`, `RoomMapper`), and `RoomMapper` makes
  `inSchedule` and `targetTemperature` agree with each other. At a start `RoomTemperatureSeeder` gives every room its
  last stored temperature with the time of the measurement (owner, 2026-10-08), so a rollout does
  not blank the dashboard. No pass is started by it - **but since HAS-352 the decision of every
  minute acts on a seeded value**: the task asks for every room with a known temperature, and the
  seeded one is the last stored reading (a sensor silent for days is the alert of the sensor monitor,
  and the room keeps deciding by its last reading, as it always kept its last state). It never fails the startup, runs after the heating switch is loaded
  (`@Order` on the two runners) and does not replace a reading the listener delivered in the
  meantime. The heaters are not seeded, and
  `inSchedule` / `heatingEnabled` are left out of a reply until a pass has decided them: the
  setters `HeaterActor.setInSchedule` and `Room.setRoomHeatingEnabled` are written by hand and
  mark "decided" - set those fields through them only. The builders write the fields directly
  and leave "decided" false, which is what the tests of the control loop use them for; a
  builder is no way to hand a decision to `RoomMapper`.
  An unknown room is a 404 with the code `NOT_FOUND_ROOM`; the names of `HeatingErrorId` are
  wire contract, pinned by `HeatingErrorIdTest`, and the WARN of the processor by
  `RoomControllerTest`. The processor is `DomainExceptionProcessor(NOT_FOUND, NOT_FOUND_ROOM)` of `cholewa-commons`
  since HAS-215 (the own `RoomNotFoundExceptionProcessor` deleted): its `details` is the exception message, so
  `RoomNotFoundException(name)` carries the whole `Room name: <name>` the dashboard has always read. `HeaterType` goes out as `radiator` / `floor` (`@JsonValue`); `mode`,
  the schedule `type` and `days` as constant names.
- **The listener acknowledges manually** (`acknowledge-mode: manual`): with the default the
  container acks before the reactive pipeline runs, so the prefetch would throttle nothing.
- **`.contextCapture()` is the last operator of the listener chain** in
  `RabbitTemperatureConsumer` and has to stay there — Spring AMQP does not put the listener
  observation into the reactor context, so without it everything a message triggers is
  logged without a `traceId`.
- **The pooled `ConnectionFactory` comes from `cholewa-commons`** via the `database.*` group;
  there is no `DbConfig` here and no `@EnableR2dbcRepositories`. Since `cholewa-commons` 1.5
  the pool validates every connection on acquire (`SELECT 1`, 2 s) — before that this
  service kept a broken connection for as long as it was in use.
- **The RabbitMQ connection is named after the pod** (HAS-106; since HAS-206 by
  `RabbitConnectionNameAutoConfiguration` of `cholewa-commons`, bean
  `cholewaPodConnectionNameStrategy`): the broker shows
  `heating-service-<pod id>`, which tells the old pod from the new one during a rollout.
  `HOSTNAME` is taken only when it starts with `spring.application.name` — outside the cluster
  it is missing, empty, a workstation or a container id, and the name is then
  `heating-service-local`. The same convention holds in every service that talks to the broker.
  The second connection, the one publishing notifications, takes the name from the same
  strategy and adds `/notification` (`NotificationConnection`). **A `ConnectionNameStrategy`
  bean declared here switches the library's off** — there is none any more, and
  `NotificationRabbitConfigTest` pins the names of both connections.
- **Open windows hold the heating of a room** (HAS-232, package `window`). What to keep:
  - **`WindowSensors` is a copy of the one of `blinds-service` (HAS-290)**, judged per room
    instead of per blind - two copies stay (the commons rule). It reads every `opening sensor`
    and the switched-on `bthome gateway` devices of the registry (`DeviceRegistryClient`, a copy
    too) and each gateway with `ShellyRpcClient.dynamicComponents` at the start and every five
    minutes (`WindowSensorsRefresh`); between reads the `bthomesensor` status topics of
    `device.prod.heating`, picked by the routing key before a body is read
    (`WindowEventRouter`). A BLU sensor has no heartbeat: a state stands while its gateway
    confirms it within `heating.window.gateway-silent-after` (PT30M).
  - **Per room**: every opening sensor whose registry `room` is the room, doors included; a
    switched-off one is left out; a room without one heats as before. `open` beats `unknown`
    beats `closed`. **An unknown sensor never holds** - a dead battery must not leave a room
    cold (owner, 2026-10-16).
  - **The hold**: open for `heating.window.hold-after` (**PT3M**, owner 2026-10-17; 1 min - 1 h,
    pinned by `WindowPropertiesTest`), counted from `last_updated_ts` of the gateway (never
    later than now), by the window open longest. `HeatingService` judges it once per pass and
    treats a held room as out of schedule - off, never on; `inSchedule` / `targetTemperature`
    stay the decisions of the schedule. The decision of every minute (HAS-352,
    `HomeService.decideRooms`) applies the hold within the minute and lets the room heat again within
    the minute after the window closes - the pass of the held rooms alone (`stopHeldRooms`) is gone.
  - **The silent sensors** (`OpeningSensorMonitor`, after every refresh): a switched-on sensor
    of a room of `Home` without a known state for gateway-silent-after - since the registry first
    listed it switched on, or since a gateway last stood for a state - is an alert, a reminder
    every `heating.sensor-monitor.reminder-interval`, an `info` when a gateway stands for it
    again; `opening_sensor_alert` (V4) holds the rows, the message first and the row second (the
    writes deferred). Unknown but not yet silent - the half hour after a restart - leaves a row
    as it is: closing it there announced a false recovery after every rollout (found in review).
    A row of a sensor removed, switched off or moved to an unheated room goes without a message.
    During a rollout both pods run the pass - a duplicate alert is possible, as for the
    temperature sensors.
  - **A sensor stuck open** (HAS-350, `StuckOpenMonitor`, after the silent ones in every refresh): the hold stays
    (owner, 2026-10-30), the household is told once - level warn on the alert queue (`publishReminder`, the one
    warn-level alert of the library) - when at a pass all three hold: the sensor reads open and its gateway has heard
    no new window value for `heating.window.stuck-open-after` (**PT6H**, owner; hours, 1 h - 7 days, pinned by
    `WindowPropertiesTest`); its room is held (`RoomWindow.hold`); the room would heat without the hold - the house
    switch on and a heater of the room `isInSchedule` (the loop sets it only below the target, so nothing in summer).
    **The age is `WindowSensors.OpenSensor.stateAt`**: the window component's `last_updated_ts` (never after now,
    `openSince` without one) - never the last packet of the device, whose battery beacons keep coming while the
    window value is frozen (`should_age_an_open_window_by_its_window_value_only`). `opening_sensor_open_alert` (V6),
    the message first and the row second, one per sensor and open period, no reminder; it ends with one info when the
    gateway stands for a newer value (closed, or an open heard after `state_updated_at`), silently for a sensor
    switched off, gone or in an unheated room; not known keeps it (the silent alert tells that). A room warmed above
    its target keeps its row quietly. blinds-service keeps its copy of `WindowSensors` without it - one message, not two.
    Rehearsed (2026-11-04) in a Docker network `--internal`: a run outside the cluster could switch a real relay on
    the LAN - the isolated network keeps every device out of reach.
  - **The third connection** (`DeviceRabbitConfig`): `DeviceConnection` builds the factory to
    `/device` (user `device`, `device-rabbitmq-password`) by hand and keeps it - a copy of the
    setup of `NotificationConnection` without confirms - and the listener has its own container
    factory `deviceListenerContainerFactory` (manual ack, prefetch 10, observation), because
    `spring.rabbitmq.listener.simple.*` reaches only the auto-configured one.
    `HeatingServiceApplicationTest` pins both listeners on their connections.
  - `GET /rooms` answers `window` (`state` / `openSince` / `hold`), worked out when asked;
    the values of `state` are those of `blinds-service` - the dashboard copies them.
  - **`window.openings`: every opening sensor of the room with its own state** (HAS-637; `RoomOpening`,
    `RoomReply.Opening`: `deviceId`, `name`, `state`, `since`). Wire contract - weather-service picks its watched sensors
    by `deviceId` when it rains (HAS-638, HAS-639). What to keep:
    - **The room is judged by its openings** (`WindowSensors.windowOf`): every reading is read once, so `state` /
      `openSince` / `hold` and `openings` of one answer never disagree while the listener writes.
    - `since` of an open one is `openSince` (a repeated "open" does not move it); of a closed one the
      `last_updated_ts` of its gateway, which a repeated "closed" moves - the table stores no time of the closing, and
      this one survives a restart. No time of the gateway - no `since`: the confirmation moves with every read.
    - Unknown as `isKnown` says - so the first moments after a restart; a switched-off sensor is not listed; a room
      without a sensor has no `openings` (`NON_EMPTY`).
  - **The last reading of every sensor is stored** (HAS-419, epic HAS-418; `WindowSensorStore`,
    `window_sensor_reading` V7). On 2026-11-10 a grid outage restarted the gateways (firmware 2.1.1) with the service;
    the gateways restored the "open" half of short open/close pairs with its old `last_updated_ts` and lost the
    "closed", and the rule "of two reports the one heard later counts" had nothing to compare with. What to keep:
    - **Written on a change of the reading only** - a new value, or the same value with a newer `updated_at`; never on a
      confirmation (a read repeating what is held). `WindowSensors.report` answers the change, `apply` / `observe`
      hand it to the store: the read of a gateway stores its changes one after the other, the listener subscribes to
      what `observe` answers. **A failed write is a WARN and completes** - it never stops a refresh or the listener -
      and **a write is bounded** (`WindowSensorStore.WRITE_TIMEOUT`, 30 s, HAS-421): it is part of the chain of the
      device listener (prefetch 10), and one hung on a dead connection held its slot for good.
    - **The upsert keeps the later reading** (`ON CONFLICT ... WHERE EXCLUDED.updated_at >= updated_at`): the listener
      and the read write side by side, and an older one must not win in the table either.
    - **Read back before the first read of a gateway** by `HeatingScheduleLoader` (the `SmartLifecycle` of phase 0 -
      the scheduled read and the device listener start after it), after the schedules and the calendar, **never fatal**
      (bounded at 30 s).
      A reading read back has `confirmedAt` null, so `isKnown` is false: it neither holds nor frees a room, it is the
      history a gateway value is compared with. The first gateway value confirms it (equal), replaces it (newer) or is
      ignored (older - an INFO once per sensor and start with both values and times). Not confirmed within
      gateway-silent-after, the sensor is silent as before (from the first listing).
    - The rows of the sensors the registry no longer lists are deleted once a successful refresh lists another set of
      sensors than the last trim (`retain`); **a registry that lists none keeps every row** - one empty answer must not
      wipe what a restart compares with. One statement per call; the load is one query - the pool of 2 holds.
    - **blinds-service gets the same change in its copy** (HAS-420) - two copies, the commons rule.
  - **A room opening left open in the cold** (HAS-547, epic HAS-543; `RoomOpeningColdAlarm`, `RoomOpeningColdEvaluator`):
    the cold alarm of the garage gates of gate-service (HAS-475) for the openings of the rooms of
    `heating.window.cold-alarm.rooms` (`sanctum` - the door, registry 162, HAS-544; owner 2026-11-28). What to keep:
    - **The evaluator is pure**, per sensor and pass: not known - nothing, the episode kept; closed - one `room opening
      closed` of an open episode; open since another time than its episode - that episode closed first, the new opening
      judged the next pass (two open episodes of one sensor never meet, the partial unique index of V8); open, no
      episode - `room opening open cold` (reminder 0) once its age reaches `open-for` (PT15M) and a **fresh** temperature
      is below `below` (15 C); an episode that holds - repeated every `repeat-every` (PT30M) up to `max-reminders` (10,
      the bound of the reminder of the payload); the cold gone while it stays open (a fresh reading at or above the bound) -
      ended without a word; **a temperature not known keeps a running episode as it is** (found in review: ending it on
      one failed read made the next good one a new first alarm, texted again). No hysteresis at the bound, as in gate-service. **The age is
      `OpenSensor.stateAt`**, as for the stuck-open alert; the episode is identified by `openSince`, which a repeated
      "open" of the gateway does not move. Times compared as instants of the zone (the night of the clock change).
    - **The temperature** is `GET /home/weather/current` of weather-service (`WeatherClient`, a copy of gate-service;
      `internal.service.weather`, its own pool in `RegistryWebClientConfig`) - asked for only when a watched sensor is
      open or an episode is open, so a quiet house makes no call; a stale, missing or failed reading is no cold (a WARN).
    - **The episodes are `room_opening_cold_alert` (V8)**, history kept (`closed_at`), one open per sensor. A row is
      written **only once the broker took the message** (`HouseholdNotifier` - `publishHousehold` with the correlated
      confirms of the library, cut off after 30 s, true / false, never an error), so a broker away repeats it the next
      pass and a plain pass writes nothing. A sensor switched off, gone from the registry or moved out of the watched
      rooms ends its episode without a word. A failed write is a WARN - a raise repeated the next pass, accepted as in
      gate-service.
    - **Every minute, `ScheduledPass.bounded` at 50 s**; each sensor guarded (deferred, so a failure while its judgement
      is built is caught too); one read of the episodes, then one write per action - it fits the pool of 2.
    - The payload (`HouseholdNotification`): subject the registry name of the sensor, `deviceId` its registry id, `room`,
      `openSince`, `temperature` (the alarm only), `reminder`, `occurredAt`; no `acknowledgePath`. notification-service
      >= 0.17.0 words it (HAS-546). **Never staged through the frost protection of sanctum** - proven by a real opening
      of the door in cold weather.
  - No `/events/gen1` here (the Gen1 door sensor of the sauna building is sauna-service's since HAS-605). The static
    `OpeningSensor` / `OpeningType` of `HomeConfig` are gone.
- **The radiator of sanctum is left to its air conditioner** (HAS-388): `shelly.actor.relay.standalone` is empty in
  `home`, and `shelly.actor.relay.schedule-only` names sanctum. `RelayConfig` has three questions since: `drives` (a
  relay or a standalone radiator - what the decision switches), `keepsSchedules` (driven, or schedule-only - what
  `HeatingScheduleService` loads and writes, so its schedules and `scheduledTemperature` stay in `GET /rooms`, the
  contract `aircon-service` heats by, HAS-387) and `drivesRelay` (a relay of a Pro 4 - **what the furnace hears**,
  `determineAnyHeaterActive`; it was "not standalone", which a schedule-only radiator would have passed). The plug is
  neither read nor switched, its `working` left out; the decision skips the heater as one it does not drive. The
  standalone machinery below stays (the test document still has one, for its tests).
- **The radiator of sanctum is a standalone heater** (HAS-361, until HAS-388; until then a scene in the Shelly cloud switched it
  from the H&T of the room, owner 2026-10-06): a Shelly Plug S Gen1 of its own, `shelly.actor.relay.standalone`
  (room -> address, `RelayConfig.isStandalone` / `standaloneAddress`), not a relay of a Pro 4. What to keep:
  - **Driven like every heater**: `RelayConfig.drives` is true for it, so its schedules are stored, loaded and
    written through the API, the rule of every room decides it (in schedule and below the target, no hysteresis),
    every minute and on the switch - the house switch switches it off (`HomeDecisionTest`).
  - **Never what the furnace hears**: `HomeService.determineAnyHeaterActive` leaves it out, so
    `GET /status/active` (boiler-service) never sees it - the only place it could touch the furnace; the floor
    pump counts FLOOR actors only. `heatingEnabled` of the room does follow it.
  - **Read and switched through `ShellyGen1Client`** (`/relay/0`, `ShellyClient`): its own bean
    `standaloneHeaterClient` with the timeouts of the Pro 4 calls (`AppConfig`), its answer told as a Pro 4
    relay; a plug that answers no `ison` is a failed call (`BoilerException`), never "off". The test document
    points it at `localhost:1`.
  - The heater switches with the readings of the H&T (every two hours or on a change) - the cloud scene had the
    same limit; the scene is disabled, not removed, by the owner after the deploy (as with the lights).
- **A room without an Eaton room sensor is read from its Shelly thermometer** (HAS-360, package
  `thermometer`): `Thermometers` reads the switched-on `temperature sensor` devices of the registry
  with the window sensors (`WindowSensorsRefresh`, every 5 min; a failed read keeps the last) and keeps
  deviceId -> room of those with a Shelly binding, **in a room with no Eaton room sensor** - a room with
  both keeps the Eaton reading, one series in the history (`ThermometersTest`). `ThermometerEventRouter` picks `<deviceId>.status.temperature:0` / `humidity:0` of a
  known one by the routing key before a body is read: the temperature a `TemperatureMessage` of the
  room with the house time (`TemperatureService.handleTemperature`, as an Eaton reading), the
  humidity `Humidity.update` (one reading, `snapshot` for `RoomMapper`). A status without a value is
  skipped. The Plus H&T of sanctum (registry 104) publishes at every wake-up - every two hours or on
  a change - so the 24 h silence check covers it.
- **A BLU H&T is read through the gateway that hears it** (HAS-364; the bathrooms, registry 136 / 137 - HAS-363).
  What to keep:
  - **One read of a gateway serves both**: `WindowSensors` keeps what every gateway answered
    (`gatewayComponents`, a failed one keeps its last answer, one gone from the registry none), and
    `WindowSensorsRefresh` hands it to `ThermometerReadings.fromGateways` after the windows. `BluThermometers` (a
    sibling of `WindowSensors`, not a generalised map) finds the temperature (`0x45`) and humidity (`0x2E`)
    components of the `bthome` thermometers of `Thermometers` (by address, every room) and builds its map anew
    from every read; `ThermometerEventRouter` takes their `bthomesensor` status topics between reads.
  - **The read is the first reading after a start**: a BLU sensor publishes on a change only, but the gateway
    stamps every packet (about one a minute, measured 2026-11-01), so the read brings a newer reading every five
    minutes even when nothing changed - the 24 h silence check and the history cover the room by themselves.
  - **One way in, `ThermometerReadings`** (the Wi-Fi H&T too): a reading is dated when the device was heard (the
    gateway's `last_updated_ts`, never after now; now for the Wi-Fi one); one heard more than `STALE_AFTER` (30 min)
    ago is not taken - a dead battery would otherwise hand its last value over at every start.
    `Thermometers.accept` takes a temperature only in a room without an Eaton sensor and only when newer than the
    last one taken there - before the first, than the one the room holds (seeded), so a rollout does not store the
    gateway's reading twice; so of two thermometers in a room the newer reading counts (the lower registry id
    rule of HAS-360 is gone). The gate moves before the write: a failed write loses that reading, the next comes
    within five minutes. Humidity: `Humidity.updateIfNewer`.
  - **A room on its Eaton sensor** logs the BLU temperature at INFO ("not taken: the room keeps its Eaton
    sensor") - every five minutes per bathroom until HAS-365 removes the Eaton sensors 8 / 11.
- **The sauna is no room of this service** (HAS-601, epic HAS-588; owner 2026-12-07: the sauna never had anything to do
  with the heating). sauna-service reads the probe of its cabin (registry 138, the Shelly 1 with the temperature add-on)
  since HAS-592; here the room `sauna` left `HomeConfig`, and with it `Gen1Thermometers` and
  `heating.thermometer.gen1-poll` (HAS-368, the only Gen1 thermometer) and the sauna of the silence check. What to keep:
  - **`GET /rooms` lists 14 rooms; `/rooms/sauna` and its temperature history are a 404 `NOT_FOUND_ROOM`** - the
    dashboard reads the sauna from sauna-service since HAS-599, aircon-service reads the rooms as text and has no unit
    there. `HomeConfigTest` pins the list.
  - **A thermometer of a room the service does not have is ignored** (`Thermometers.Known.ignored`, by registry id):
    never mapped, so never read and never stored, whatever its binding - named in the INFO of a change of the
    thermometers, so once at the start and again only when the registry changes (`ThermometersTest`). An Eaton room
    sensor or a switched-off device is not named. Device 138 stays in the registry for sauna-service.
  - **The stored rows of the sauna in `room_temperature` stay** - no migration, no delete; the nightly retention
    (730 days) takes them like any other. A `temperature_sensor_alert` row of the sauna would no longer be read.
- **Every room is decided every minute and on the switch** (HAS-352, `HomeService.decideRooms`). A room
  was decided only when its reading came (about every 10 minutes): on 2026-10-30 two rooms started nine
  minutes after the switch, a switched-off house kept its relays on, and a schedule boundary waited for the
  next reading. What to keep:
  - **The path of a reading without its temperature**: `ScheduleService.processSchedule`, then
    `HeatingService.processHeatingRequest`, for every room whose temperature has a time (a seeded one
    too), one after the other; then "any heater active" and the floor pump once. A room without a
    temperature is skipped, a room that fails is logged and the others go on. `HomeDecisionTest` pins it
    on the real services with only the relays faked (the switch on and off, the 05:00 example, a skipped
    and a failing room, the pass subscribed again with the clock moved on).
  - **Every minute** by `DecisionScheduler` (`ScheduledPass.bounded`, 50 s), and **after the switch** by
    `HeatingStatusService`, detached from the reply (bounded 50 s, a failure logged): a caller waits for
    the switch only - the dashboard times a call out after 10 s, and a pass with slow relays takes longer.
  - **No extra device traffic**: a relay is commanded only when its state differs, its status read only
    when older than five minutes - so every relay is now re-read every five minutes, not with its reading.
  - **The logs stay quiet**: `ScheduleService` logs a schedule decision only when it changes, `HomeService`
    "any heater active" only on a change; a relay change keeps its INFO.
  - **Concurrency**: the minute pass, a pass after the switch and the temperature listener may decide one
    room at once - as the held-room pass did with the listener. The fields of `Room` / `HeaterActor` are
    volatile; two passes deciding one relay can both command it (an idempotent switch) and the later
    response wins - nothing is written before a device answered.
- **The heating schedules are stored in `heating_schedule`** (HAS-355, V5; the `Schedule.builder()`
  calls of `HomeConfig` are gone - the rooms and heaters stay there). What to keep:
  - **Loaded into memory, never read at a reading**: `HeatingScheduleService.load` reads every row (by
    id - the order of a heater's schedules is the order the loop tries them in) and replaces the list of
    every heater of `Home` whole (`HeaterActor.replaceSchedules`, a volatile immutable list: the loop and
    the readers iterate it while it is replaced). The write API (HAS-356, below) calls the same load after a write.
  - **Loaded before anything decides a room**: `HeatingScheduleLoader` is a `SmartLifecycle` of phase 0,
    so it runs before the two listener containers, the web server and the scheduled tasks; a
    `CommandLineRunner` would run after them, and a reading in between would switch off every heater as
    out of schedule. **Fatal when it fails** (three tries, 30 s), as the heating switch is: a pod without
    its schedules would hold every room cold, so the rollout stops at it.
  - **A row this version cannot place is skipped with a WARN**, the others load: a room or heater the
    house does not have, one this service does not drive (`RelayConfig.drives` - neither a relay nor a standalone
    radiator: a schedule there would make the loop drive a relay it has no entry for), a name or a day it
    does not know. A heater without a row is never in a schedule.
  - **`enabled`**: a disabled schedule is listed in `GET /rooms` and `Schedule.covers` is false for it -
    still the one rule. `ScheduleType` is `HEATING` alone (`COOLING` was never used); the table has no type.
  - The table refuses what no schedule can be: no day, a day that does not exist, an end not after its
    start (`covers` never crosses midnight). Temperatures are `NUMERIC(3,1)`; `created_at` /
    `updated_at` default to the clock of the house for the seeded rows.
  - `HeatingScheduleRepositoryTest` (PostgreSQL in Docker) loads the seeded rows into the heaters of the
    real `HomeConfig` and compares them one by one with the 30 schedules of 1.12.0, and runs a create,
    a replace, a switch and a remove through the service against the table.
- **The schedules are written through the API** (HAS-356, `HeatingScheduleController`):
  - **Every rule is in `ScheduleRules`** - pure, pinned rule by rule by `ScheduleRulesTest`; the dashboard
    copies it, so a rule changed here changes there too. No `@Valid`: the body (`ScheduleBody`) is text
    and `BigDecimal`, so a broken rule answers `INVALID_SCHEDULE` with its reason, not an unreadable body.
  - **No overlap within a heater** on a day in common, a disabled schedule included (switching one on is
    then never checked); touching windows are allowed. So at most one schedule of a heater is on at a
    moment and the order of the rows no longer decides anything - the seeded 30 had no overlap.
  - **A write answers once the heaters hold it**: stored, then `load()` again, then the answer - the next
    pass of the room (within a minute, HAS-352) heats by it. A load failing after the row was stored fails
    the write; the heaters keep what they had until the next write or a restart. `load()` and the reads
    of a write are deferred: nothing of a write runs before the one ahead of it has ended.
  - **The writes go one after the other** (`HeatingScheduleService.oneAtATime`: each subscribes when the
    one ahead has ended, however it ended), or two at once could each pass the overlap check. A write is
    bounded (`WRITE_TIMEOUT`, 30 s) - one hung on the database would hold every later one - and one cancelled
    while it waited lets the next go only once the write ahead of it has ended. One pod
    only: the two pods of a rolling deploy are not written to at once (one writer at a time - the
    dashboard or Bruno).
  - A heater is found as the reads find a room (its name in any case) and by its type; one the room has
    not, or the service does not drive (`RelayConfig.drives`), is `NOT_FOUND_HEATER` - the radiator of SANCTUM was until
    HAS-361. The codes
    `INVALID_SCHEDULE`, `NOT_FOUND_SCHEDULE` and `NOT_FOUND_HEATER` are wire contract (`HeatingErrorIdTest`),
    answered by `ScheduleExceptionProcessor` at WARN.
- **A day off on a weekday runs the Sunday schedules** (HAS-358, package `calendar`):
  - **`Schedule.covers(time, day)` judges the day it is given**, never the weekday of the clock: the
    control loop (`ScheduleService`) and `GET /rooms` (`RoomMapper`) both take it from
    `HouseCalendar.scheduleDay(date)` - a `day off` on Monday to Friday is `SUNDAY`, anything else its
    weekday (a Saturday holiday stays Saturday). The rule relies on every schedule listing Saturday and
    Sunday together; one for Sunday without Saturday would be the one a holiday runs.
  - **The calendar is read outside `covers`**: `HouseCalendar.refresh()` asks `CalendarClient` (a copy
    of blinds-service's, `GET /home/calendar/days?from=&to=`, the type, never the reason) about today
    once - in the minute decision before the rooms (`DecisionScheduler`) and at the start right after the
    schedules (`HeatingScheduleLoader`, never fatal) - and keeps a few days around today in memory. A
    failed read is the weekday with a WARN, asked again after `RETRY_AFTER` (10 min); a date never asked
    about is its weekday. `refresh()` never fails; a read is bounded by the client (3 s + 5 s).
  - A new day is known from the first pass after midnight; a reading in the minute before it judges the
    new date by its weekday - schedules start at 05:00 at the earliest.
- **The retention of the readings** (HAS-413, `HeatingRetention`, package `scheduler`): every night at 03:35 (cron on
  the JVM zone - the image runs on the zone of the house, as every cron here) `room_temperature` and `heating_status`
  lose their rows older than `heating.retention` (`RetentionProperties`, 730d; days, 366 - 3650, pinned by
  `RetentionPropertiesTest`). What to keep:
  - **The latest change of the switch is never deleted** (`HeatingStatusRepository.deleteBeforeKeepingTheLatest`, the
    latest by date, then id): it is what `HomeStatusConfig` loads at the start, and a switch left alone for two years
    would otherwise start the house off. `HeatingStatusRepositoryTest` (PostgreSQL in Docker) pins it.
  - **No index on `date`**: the delete of `room_temperature` is a sequential scan - the index is `(room, date)` and
    PostgreSQL 16 does not skip its first column. Production on 2026-11-10: 788 287 rows (95 MB), the oldest of
    2026-01-17 - about 1.6 million at the retention. Rehearsed on 2.5 million rows (332 MB): 70 ms for a night's rows. A second index would cost every write of a reading for a pass a night.
  - Each table its own WARN (`MeterRetention` of water-service, the pattern); "now" read inside the chain
    (`Mono.defer`, `HeatingRetentionTest` subscribes twice); `ScheduledPass.bounded` at 5 min. The oldest reading is of
    2026-01-17, so nothing is deleted before 2028-01-17 - until then every night logs 0.
  - The alert tables (V3, V4, V6) and `heating_schedule` are not touched.
- **Surefire activates the `test` profile for every class** (`spring.profiles.active` in the
  pom), so a test without `@ActiveProfiles` does not fall through to the shared document and
  switch the log output to JSON for the classes that follow.
- **The `test` document points everything that leads out of the JVM at a dead address**
  (HAS-206, the convention of `boiler-service` since HAS-181): the broker and the database at
  `localhost:1`, the four Shelly hosts at `localhost` with port 1, the queue
  `temperature.test.heating` and `notification.env: test`, which no binding of the exchange
  matches. A `@SpringBootTest` context starts the listener and the two runners that read the
  database; until then it ran with the broker host, the queue and the `env` of production and
  was harmless only because `rabbitmq-headless` does not resolve outside the cluster.
  `database.host` is a literal there, so a `database-host` in the environment of the machine
  does not reach a test. `ApplicationYamlTest` reads the file per profile without starting
  anything and pins what the test document now hides from the context test: the values of
  production (`home`) and of `local`. **A new outward address gets a line in the `test`
  document and in that test** - `database-service` and the device queue have theirs since
  HAS-232. Scheduling is off under `test` since then (`SchedulingConfig`, `@Profile("!test")`):
  the read of the window sensors starts at once.
- **Tests still use the legacy `com.squareup.okhttp3:mockwebserver`**, which brings JUnit 4
  onto the classpath — a JUnit 4 test compiles and never runs. `mockwebserver3` is the
  replacement (see `presence-service`); not migrated yet.

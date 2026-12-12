package cloud.cholewa.heating.thermometer;

import cloud.cholewa.heating.model.Home;
import cloud.cholewa.heating.model.Room;
import cloud.cholewa.heating.model.Temperature;
import cloud.cholewa.heating.registry.DeviceRegistryClient;
import cloud.cholewa.heating.registry.RegistryCallException;
import cloud.cholewa.home.model.BthomeBinding;
import cloud.cholewa.home.model.DeviceKind;
import cloud.cholewa.home.model.EatonBinding;
import cloud.cholewa.home.model.EatonGatewayType;
import cloud.cholewa.home.model.RoomName;
import cloud.cholewa.home.model.ShellyBinding;
import cloud.cholewa.home.model.SmartDevice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

//which Shelly thermometers of the registry are read: the Wi-Fi ones by their deviceId (HAS-360) and the BLU ones by
//their address (HAS-364); a room with an Eaton room sensor keeps it, and of two thermometers the newer reading counts;
//a thermometer of a room the service does not have - the probe of the sauna since HAS-601 - is ignored
@ExtendWith(OutputCaptureExtension.class)
class ThermometersTest {

    private static final String SANCTUM_HT = "shellyplusht-b0b21c138428";

    private final DeviceRegistryClient registry = mock(DeviceRegistryClient.class);
    //the rooms of the house that matter here; the sauna is not one of them since HAS-601
    private static final Set<RoomName> ROOMS = Set.of(RoomName.CINEMA, RoomName.SANCTUM, RoomName.BATHROOM_UP,
        RoomName.BATHROOM_DOWN, RoomName.GARDEN);
    private final Thermometers thermometers = new Thermometers(registry, new Home(ROOMS.stream()
        .map(name -> Room.builder().name(name).temperature(Temperature.builder().build()).build())
        .toList()));

    private static final String BATH_UP = "38:39:8f:86:5f:bf";
    private static final String BATH_DOWN = "7c:c6:b6:2b:0d:e0";
    private static final LocalDateTime NOON = LocalDateTime.of(2026, 11, 1, 12, 0);

    static SmartDevice blu(final long id, final RoomName room, final String address) {
        return new SmartDevice(id).name("Thermometer").room(room).kind(DeviceKind.TEMPERATURE_SENSOR).enabled(true)
            .bthome(new BthomeBinding().address(address));
    }

    private static SmartDevice eaton(final long id, final RoomName room, final int point) {
        return new SmartDevice(id).name("Temperature sensor " + point).room(room).kind(DeviceKind.TEMPERATURE_SENSOR)
            .enabled(true).eaton(new EatonBinding().gateway(EatonGatewayType.BLINDS).point(point));
    }

    private static SmartDevice shelly(final long id, final RoomName room, final String deviceId) {
        return new SmartDevice(id).name("Temperature sensor").room(room).kind(DeviceKind.TEMPERATURE_SENSOR)
            .enabled(true).shelly(new ShellyBinding().address("192.0.2.32").generation(2).deviceId(deviceId));
    }

    @Test
    void should_read_the_shelly_thermometer_of_a_room_without_an_eaton_sensor() {
        when(registry.getTemperatureSensors()).thenReturn(Mono.just(List.of(eaton(10, RoomName.CINEMA, 54),
            shelly(104, RoomName.SANCTUM, SANCTUM_HT))));

        thermometers.refresh().as(StepVerifier::create).verifyComplete();

        assertThat(thermometers.roomOf(SANCTUM_HT)).contains(RoomName.SANCTUM);
        assertThat(thermometers.roomOf("shellyplusht-000000000000")).isEmpty();
        assertThat(thermometers.roomOf(null)).isEmpty();
    }

    //DoD: a room with an Eaton room sensor keeps the Eaton reading - its Shelly thermometer is not read
    @Test
    void should_never_read_a_shelly_thermometer_of_a_room_with_an_eaton_sensor() {
        assertThat(Thermometers.read(List.of(eaton(10, RoomName.CINEMA, 54),
            shelly(120, RoomName.CINEMA, "shellyplusht-c0c0c0c0c0c0")), ROOMS).wifi()).isEmpty();
    }

    //amx-service publishes a switched-off Eaton sensor all the same: its room stays Eaton
    @Test
    void should_never_read_a_shelly_thermometer_of_a_room_with_a_switched_off_eaton_sensor() {
        assertThat(Thermometers.read(List.of(eaton(10, RoomName.CINEMA, 54).enabled(false),
            shelly(120, RoomName.CINEMA, "shellyplusht-c0c0c0c0c0c0")), ROOMS).wifi()).isEmpty();
    }

    @Test
    void should_skip_a_switched_off_thermometer() {
        final Thermometers.Known read = Thermometers.read(List.of(shelly(104, RoomName.SANCTUM, SANCTUM_HT).enabled(false),
            blu(136, RoomName.BATHROOM_UP, BATH_UP).enabled(false)), ROOMS);

        assertThat(read.wifi()).isEmpty();
        assertThat(read.blu()).isEmpty();
    }

    //HAS-601: the probe of the sauna (registry 138, a Gen1 binding) stays in the registry for sauna-service, and the sauna
    //is no room of this service - a thermometer of such a room is never read, whatever its binding
    @Test
    void should_ignore_a_thermometer_of_a_room_the_service_does_not_have() {
        final SmartDevice probe = new SmartDevice(138L).name("Sauna temperature").room(RoomName.SAUNA)
            .kind(DeviceKind.TEMPERATURE_SENSOR).enabled(true)
            .shelly(new ShellyBinding().address("192.0.2.42").generation(1));
        final SmartDevice wifi = shelly(150, RoomName.SAUNA, "shellyplusht-5a5a5a5a5a5a");
        final SmartDevice blu = blu(151, RoomName.SAUNA, "7c:c6:b6:5a:5a:5a");

        final Thermometers.Known read = Thermometers.read(List.of(probe, wifi, blu,
            shelly(104, RoomName.SANCTUM, SANCTUM_HT)), ROOMS);

        assertThat(read.wifi()).containsExactly(Map.entry(SANCTUM_HT, RoomName.SANCTUM));
        assertThat(read.blu()).isEmpty();
        assertThat(read.ignored()).containsExactly(Map.entry(138L, RoomName.SAUNA), Map.entry(150L, RoomName.SAUNA),
            Map.entry(151L, RoomName.SAUNA));
    }

    //a switched-off thermometer, or an Eaton room sensor of a room the service does not have, is not worth a word
    @Test
    void should_not_name_a_switched_off_thermometer_or_an_eaton_sensor_as_ignored() {
        final SmartDevice off = shelly(150, RoomName.SAUNA, "shellyplusht-5a5a5a5a5a5a").enabled(false);

        assertThat(Thermometers.read(List.of(off, eaton(20, RoomName.SAUNA, 60)), ROOMS).ignored()).isEmpty();
    }

    //one INFO at the start names the ignored probe, and the next reads of the same registry say nothing
    @Test
    void should_tell_an_ignored_thermometer_once(final CapturedOutput output) {
        final SmartDevice probe = new SmartDevice(138L).name("Sauna temperature").room(RoomName.SAUNA)
            .kind(DeviceKind.TEMPERATURE_SENSOR).enabled(true)
            .shelly(new ShellyBinding().address("192.0.2.42").generation(1));
        when(registry.getTemperatureSensors()).thenReturn(Mono.just(List.of(probe)));

        thermometers.refresh().as(StepVerifier::create).verifyComplete();
        thermometers.refresh().as(StepVerifier::create).verifyComplete();

        assertThat(Stream.of(output.getOut().split("\\R"))
            .filter(line -> line.contains("ignored, of rooms this service does not have: {138=sauna}")))
            .singleElement()
            .satisfies(line -> assertThat(line).contains("INFO"));
    }

    //HAS-364: a BLU H&T by its address in lower case, in any room - mapped in an Eaton room too, where accept drops it
    @Test
    void should_read_a_blu_thermometer_by_its_address() {
        when(registry.getTemperatureSensors()).thenReturn(Mono.just(List.of(eaton(8, RoomName.BATHROOM_UP, 52),
            blu(136, RoomName.BATHROOM_UP, BATH_UP.toUpperCase()), blu(137, RoomName.BATHROOM_DOWN, BATH_DOWN))));

        thermometers.refresh().as(StepVerifier::create).verifyComplete();

        assertThat(thermometers.bluRoomOf(BATH_UP)).contains(RoomName.BATHROOM_UP);
        assertThat(thermometers.bluRoomOf(BATH_DOWN.toUpperCase())).contains(RoomName.BATHROOM_DOWN);
        assertThat(thermometers.bluRoomOf("7c:c6:b6:00:00:00")).isEmpty();
        assertThat(thermometers.bluRoomOf(null)).isEmpty();
        assertThat(thermometers.roomOf(BATH_UP)).isEmpty();
    }

    //DoD: a room with an Eaton sensor ignores a BLU thermometer - its readings are never taken
    @Test
    void should_never_take_a_reading_into_a_room_with_an_eaton_sensor() {
        when(registry.getTemperatureSensors()).thenReturn(Mono.just(List.of(eaton(8, RoomName.BATHROOM_UP, 52),
            blu(136, RoomName.BATHROOM_UP, BATH_UP), blu(137, RoomName.BATHROOM_DOWN, BATH_DOWN))));
        thermometers.refresh().as(StepVerifier::create).verifyComplete();

        assertThat(thermometers.reads(RoomName.BATHROOM_UP)).isFalse();
        assertThat(thermometers.accept(RoomName.BATHROOM_UP, NOON, null)).isFalse();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON, null)).isTrue();
    }

    //the same reading read again from its gateway, or an older one of a second thermometer, is not taken again
    @Test
    void should_take_only_a_reading_newer_than_the_last_one_of_the_room() {
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON, null)).isTrue();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON, null)).isFalse();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON.minusMinutes(1), null)).isFalse();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON.plusMinutes(1), null)).isTrue();
        assertThat(thermometers.accept(RoomName.BATHROOM_UP, NOON, null)).isTrue();
        assertThat(thermometers.accept(RoomName.BATHROOM_UP, null, null)).isFalse();
        assertThat(thermometers.accept(null, NOON, null)).isFalse();
    }

    //HAS-364: two thermometers in one room are both read - the newer reading counts (accept), not the lower id
    @Test
    void should_read_both_thermometers_of_one_room() {
        assertThat(Thermometers.read(List.of(shelly(140, RoomName.SANCTUM, "shellyplusht-later"),
            shelly(104, RoomName.SANCTUM, SANCTUM_HT)), ROOMS).wifi()).containsOnlyKeys(SANCTUM_HT, "shellyplusht-later");
    }

    //after a start the reading the room holds (the last stored one, seeded) counts until a reading is taken: the gateway
    //still holding that same reading does not store it twice
    @Test
    void should_count_the_reading_the_room_holds_before_the_first_one_taken() {
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON, NOON)).isFalse();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON.plusMinutes(1), NOON)).isTrue();
        assertThat(thermometers.accept(RoomName.BATHROOM_DOWN, NOON.plusMinutes(2), NOON.plusHours(1))).isTrue();
    }

    @Test
    void should_keep_the_last_thermometers_when_the_registry_cannot_be_read() {
        when(registry.getTemperatureSensors()).thenReturn(Mono.just(List.of(shelly(104, RoomName.SANCTUM, SANCTUM_HT))),
            Mono.error(new RegistryCallException("database-service answered 500")));

        thermometers.refresh().as(StepVerifier::create).verifyComplete();
        thermometers.refresh().as(StepVerifier::create).verifyComplete();

        assertThat(thermometers.roomOf(SANCTUM_HT)).contains(RoomName.SANCTUM);
    }
}

package cloud.cholewa.heating.service;

import cloud.cholewa.heating.client.ShellyClient;
import cloud.cholewa.heating.config.RelayConfig;
import cloud.cholewa.heating.infrastructure.error.BoilerException;
import cloud.cholewa.heating.infrastructure.error.HeatingException;
import cloud.cholewa.heating.model.HeaterActor;
import cloud.cholewa.heating.model.HeaterType;
import cloud.cholewa.heating.model.HomeStatus;
import cloud.cholewa.heating.model.Room;
import cloud.cholewa.heating.window.RoomWindow;
import cloud.cholewa.heating.window.WindowSensors;
import cloud.cholewa.heating.window.WindowState;
import cloud.cholewa.home.model.RoomName;
import cloud.cholewa.shelly.model.ShellyPro4StatusResponse;
import cloud.cholewa.shelly.model.ShellyProRelayResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static cloud.cholewa.heating.model.HeaterType.FLOOR;
import static cloud.cholewa.heating.model.HeaterType.RADIATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class HeatingServiceTest {

    @Mock
    private Clock clock;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private ShellyClient shellyClient;
    @Spy
    private HomeStatus homeStatus;
    @Mock
    private WindowSensors windowSensors;
    @Mock
    private RelayConfig relayConfig;

    @InjectMocks
    HeatingService sut;

    //a room without a window sensor heats as it always did; the tests of the hold say otherwise
    @BeforeEach
    void noWindowSensors() {
        lenient().when(windowSensors.windowOf(any())).thenReturn(RoomWindow.NO_SENSOR);
        lenient().when(relayConfig.drives(any(), any())).thenReturn(true);
    }

    //HAS-360: the radiator of SANCTUM is switched outside this service - its reading decides nothing there, asks no
    //device and answers the room, so the pass goes on to "any heater active" and the floor pump
    @Test
    void should_answer_a_room_whose_heaters_this_service_does_not_drive_as_it_is() {
        when(relayConfig.drives(RoomName.SANCTUM, HeaterType.RADIATOR)).thenReturn(false);
        final Room sanctum = Room.builder().name(RoomName.SANCTUM)
            .heaterActor(HeaterActor.builder().type(HeaterType.RADIATOR).build()).build();

        sut.processHeatingRequest(sanctum).as(StepVerifier::create)
            .expectNext(sanctum)
            .verifyComplete();

        verifyNoMoreInteractions(shellyClient);
        assertThat(sanctum.isHeatingDecided()).isFalse();
    }

    @Test
    void should_return_system_active_state() {
        when(homeStatus.isEnabledHomeHeatingSystem()).thenReturn(true);
        when(homeStatus.isAnyHeaterActive()).thenReturn(true);

        sut.queryHeatingSystemEnabledAndActive()
            .as(StepVerifier::create)
            .assertNext(reply -> assertThat(reply.getActive()).isTrue())
            .verifyComplete();

        verify(homeStatus).isEnabledHomeHeatingSystem();
        verifyNoMoreInteractions(homeStatus, shellyClient);
    }

    @Test
    void should_enable_room_heating_when_actor_not_working_for_and_schedule_active() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).working(false).inSchedule(true).build())
            .build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        verify(shellyClient, times(1)).getHeaterActorStatus(any(), any());
        verify(shellyClient, times(1)).controlHeaterActor(any(), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_enable_room_heating_when_actor_working_for_and_schedule_active_and_fresh_status() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).working(true).lastStatusUpdate(LocalDateTime.of(
                2026,
                1,
                19,
                11,
                56
            )).inSchedule(true).build())
            .build();

        mockClock();

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        verify(shellyClient, never()).getHeaterActorStatus(any(), any());
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_enable_room_heating_when_actor_not_working_for_and_schedule_active_and_fresh_status() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder()
                .type(RADIATOR)
                .working(false)
                .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 56))
                .inSchedule(true)
                .build())
            .build();

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        mockClock();

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        verify(shellyClient, never()).getHeaterActorStatus(any(), any());
        verify(shellyClient, times(1)).controlHeaterActor(any(), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_enable_room_heating_when_any_actor_working_for_two_heaters_schedule_first_active_second_inactive() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).inSchedule(true).working(false).build())
            .heaterActor(HeaterActor.builder().type(FLOOR).inSchedule(false).working(false).build())
            .build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(eq(RADIATOR), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.getHeaterActorStatus(eq(FLOOR), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(eq(RADIATOR), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        verify(shellyClient, times(1)).getHeaterActorStatus(eq(RADIATOR), any());
        verify(shellyClient, times(1)).getHeaterActorStatus(eq(FLOOR), any());
        verify(shellyClient, times(1)).controlHeaterActor(eq(RADIATOR), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(eq(FLOOR), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_enable_room_heating_when_all_actor_working_for_two_heaters_schedule_all_active() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).inSchedule(true).working(false).build())
            .heaterActor(HeaterActor.builder().type(FLOOR).inSchedule(true).working(false).build())
            .build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(eq(RADIATOR), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.getHeaterActorStatus(eq(FLOOR), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(eq(RADIATOR), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        when(shellyClient.controlHeaterActor(eq(FLOOR), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        verify(shellyClient, times(1)).getHeaterActorStatus(eq(RADIATOR), any());
        verify(shellyClient, times(1)).getHeaterActorStatus(eq(FLOOR), any());
        verify(shellyClient, times(1)).controlHeaterActor(eq(RADIATOR), any(), eq(true));
        verify(shellyClient, times(1)).controlHeaterActor(eq(FLOOR), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_disable_room_heating_when_no_actor_working() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).inSchedule(false).working(false).build())
            .build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isFalse())
            .verifyComplete();

        verify(shellyClient, times(1)).getHeaterActorStatus(any(), any());
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(any(), any(), eq(false));
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_refresh_actor_status_when_stale() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        HeaterActor actor = HeaterActor.builder()
            .type(RADIATOR)
            .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 50)) // 10 minutes ago
            .inSchedule(true)
            .working(false)
            .build();

        mockClock(); // 2026-01-19 12:00

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> {
                assertThat(actor.getLastStatusUpdate()).isEqualTo(LocalDateTime.of(2026, 1, 19, 12, 0));
                assertThat(actor.isWorking()).isTrue();
            })
            .verifyComplete();

        verify(shellyClient).getHeaterActorStatus(RADIATOR, RoomName.BEDROOM);
    }

    @Test
    void should_not_refresh_actor_status_when_fresh() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        HeaterActor actor = HeaterActor.builder()
            .type(RADIATOR)
            .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 58)) // 2 minutes ago
            .inSchedule(true)
            .working(false) // Not working but in schedule
            .build();

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        mockClock(); // 2026-01-19 12:00

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> {
                assertThat(actor.getLastStatusUpdate()).isEqualTo(LocalDateTime.of(2026, 1, 19, 12, 0));
                assertThat(result.isRoomHeatingEnabled()).isTrue();
            })
            .verifyComplete();

        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, true);
        verify(shellyClient, never()).getHeaterActorStatus(any(), any());
    }

    @Test
    void should_turn_off_actor_when_system_disabled_and_output_on() {
        homeStatus.setEnabledHomeHeatingSystem(false);

        HeaterActor actor = HeaterActor.builder().type(RADIATOR).inSchedule(true).working(true).build();

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(true).build()));

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(false).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> {
                assertThat(result.isRoomHeatingEnabled()).isFalse();
                assertThat(actor.isWorking()).isFalse();
            })
            .verifyComplete();

        verify(shellyClient).getHeaterActorStatus(RADIATOR, RoomName.BEDROOM);
        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, false);
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_turn_off_actor_when_out_of_schedule_and_output_on() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        HeaterActor actor = HeaterActor.builder().type(RADIATOR).inSchedule(false).working(true).build();

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(true).build()));

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(false).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> {
                assertThat(result.isRoomHeatingEnabled()).isFalse();
                assertThat(actor.isWorking()).isFalse();
            })
            .verifyComplete();

        verify(shellyClient).getHeaterActorStatus(RADIATOR, RoomName.BEDROOM);
        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, false);
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_control_actor_when_output_differs_from_expected() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        HeaterActor actor = HeaterActor.builder().type(RADIATOR).inSchedule(true)
            .working(false) // expected not working
            .build();

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build())); // but output is on

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(actor.isWorking()).isTrue())
            .verifyComplete();

        verify(shellyClient).getHeaterActorStatus(RADIATOR, RoomName.BEDROOM);
        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, true);
        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_update_actor_status_from_relay_response() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        HeaterActor actor = HeaterActor.builder().type(RADIATOR).inSchedule(true).working(false).build();

        Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(actor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(any(), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> {
                assertThat(actor.isWorking()).isTrue();
                assertThat(actor.getLastStatusUpdate()).isNotNull();
            })
            .verifyComplete();
    }

    //a failing actor - since the calls have a timeout, also a slow one - must not cancel the others
    @Test
    void should_control_the_other_actor_and_finish_the_pass_when_a_status_read_fails(final CapturedOutput output) {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final HeaterActor radiator = HeaterActor.builder().type(RADIATOR).inSchedule(true).working(false).build();
        final HeaterActor floor = HeaterActor.builder().type(FLOOR).inSchedule(true).working(false).build();
        final Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(radiator).heaterActor(floor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(eq(RADIATOR), any()))
            .thenReturn(Mono.error(new BoilerException("no answer", new IllegalStateException("read timed out"))));

        when(shellyClient.getHeaterActorStatus(eq(FLOOR), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(eq(FLOOR), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        //the state of the failed actor is what it last reported, and stays stale to be re-read
        assertThat(radiator.isWorking()).isFalse();
        assertThat(radiator.getLastStatusUpdate()).isNull();
        assertThat(floor.isWorking()).isTrue();

        verify(shellyClient).controlHeaterActor(eq(FLOOR), any(), eq(true));
        verify(shellyClient, never()).controlHeaterActor(eq(RADIATOR), any(), anyBoolean());

        //the skip is the handled outcome: WARN with the cause, the ERROR is the client's
        assertThat(output.getAll().lines().filter(line -> line.contains("Skipping heater actor")))
            .singleElement()
            .satisfies(line -> assertThat(line).contains("WARN").contains("read timed out"));
    }

    //the relay may have switched and answered too late: the state stays what the status read said
    @Test
    void should_control_the_other_actor_and_finish_the_pass_when_a_switch_command_fails() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final HeaterActor radiator = HeaterActor.builder().type(RADIATOR).inSchedule(true).working(true).build();
        final HeaterActor floor = HeaterActor.builder().type(FLOOR).inSchedule(true).working(false).build();
        final Room room = Room.builder().name(RoomName.BEDROOM).heaterActor(radiator).heaterActor(floor).build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenReturn(Mono.just(ShellyPro4StatusResponse.builder().output(false).build()));

        when(shellyClient.controlHeaterActor(eq(RADIATOR), any(), anyBoolean()))
            .thenReturn(Mono.error(new BoilerException("no answer")));

        when(shellyClient.controlHeaterActor(eq(FLOOR), any(), anyBoolean()))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
            .verifyComplete();

        //the status read said "off" and the command got no answer, so "off" it stays
        assertThat(radiator.isWorking()).isFalse();
        assertThat(floor.isWorking()).isTrue();

        verify(shellyClient).controlHeaterActor(eq(RADIATOR), any(), eq(true));
        verify(shellyClient).controlHeaterActor(eq(FLOOR), any(), eq(true));
    }

    //skipping is for a device that fails; a broken configuration must not pass as a quiet skip.
    //ShellyConfig throws while the request is built, before the client's own error mapping
    @Test
    void should_end_the_pass_when_the_failure_is_not_a_device_failure() {
        homeStatus.setEnabledHomeHeatingSystem(true);

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).inSchedule(true).working(false).build())
            .build();

        mockClock();

        when(shellyClient.getHeaterActorStatus(any(), any()))
            .thenThrow(new HeatingException("Unknown configuration for room heater: BEDROOM"));

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .verifyError(HeatingException.class);
    }

    //HAS-232: a window or a door open for hold-after keeps every heater of the room from switching on
    @Test
    void should_not_switch_a_heater_on_while_a_window_of_the_room_is_held_open() {
        homeStatus.setEnabledHomeHeatingSystem(true);
        when(windowSensors.windowOf(RoomName.BEDROOM))
            .thenReturn(new RoomWindow(WindowState.OPEN, LocalDateTime.of(2026, 1, 19, 11, 50), true, List.of()));

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).working(false)
                .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 56)).inSchedule(true).build())
            .heaterActor(HeaterActor.builder().type(FLOOR).working(false)
                .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 56)).inSchedule(true).build())
            .build();

        mockClock();

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isFalse())
            .verifyComplete();

        verifyNoMoreInteractions(shellyClient);
    }

    //a room already heating stops once the window has stood open for hold-after
    @Test
    void should_switch_a_working_heater_off_once_a_window_of_the_room_is_held_open() {
        homeStatus.setEnabledHomeHeatingSystem(true);
        when(windowSensors.windowOf(RoomName.BEDROOM))
            .thenReturn(new RoomWindow(WindowState.OPEN, LocalDateTime.of(2026, 1, 19, 11, 50), true, List.of()));
        when(shellyClient.controlHeaterActor(RADIATOR, RoomName.BEDROOM, false))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(false).build()));

        final Room room = Room.builder()
            .name(RoomName.BEDROOM)
            .heaterActor(HeaterActor.builder().type(RADIATOR).working(true)
                .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 56)).inSchedule(true).build())
            .build();

        mockClock();

        sut.processHeatingRequest(room)
            .as(StepVerifier::create)
            .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isFalse())
            .verifyComplete();

        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, false);
        verifyNoMoreInteractions(shellyClient);
    }

    //open, but not yet for hold-after - a short trip through a door - and a sensor not heard of: both heat
    @Test
    void should_heat_while_a_window_is_open_too_briefly_or_its_sensor_is_unknown() {
        homeStatus.setEnabledHomeHeatingSystem(true);
        when(windowSensors.windowOf(RoomName.BEDROOM))
            .thenReturn(new RoomWindow(WindowState.OPEN, LocalDateTime.of(2026, 1, 19, 11, 59), false, List.of()));
        when(windowSensors.windowOf(RoomName.OFFICE)).thenReturn(new RoomWindow(WindowState.UNKNOWN, null, false, List.of()));
        when(shellyClient.controlHeaterActor(any(), any(), eq(true)))
            .thenReturn(Mono.just(ShellyProRelayResponse.builder().ison(true).build()));

        mockClock();

        for (final RoomName name : new RoomName[]{RoomName.BEDROOM, RoomName.OFFICE}) {
            final Room room = Room.builder()
                .name(name)
                .heaterActor(HeaterActor.builder().type(RADIATOR).working(false)
                    .lastStatusUpdate(LocalDateTime.of(2026, 1, 19, 11, 56)).inSchedule(true).build())
                .build();

            sut.processHeatingRequest(room)
                .as(StepVerifier::create)
                .assertNext(result -> assertThat(result.isRoomHeatingEnabled()).isTrue())
                .verifyComplete();
        }

        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.BEDROOM, true);
        verify(shellyClient).controlHeaterActor(RADIATOR, RoomName.OFFICE, true);
        verifyNoMoreInteractions(shellyClient);
    }

    private void mockClock() {
        when(clock.instant())
            .thenReturn(LocalDateTime.of(2026, 1, 19, 12, 0).atZone(ZoneId.systemDefault()).toInstant());

        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
    }
}

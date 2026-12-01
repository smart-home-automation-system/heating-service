package cloud.cholewa.heating.db.repository;

import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;

/**
 * HAS-547, the episodes of a room opening left open in the cold in room_opening_cold_alert (V8), run on a PostgreSQL in
 * Docker against the tables of the migrations as in TemperatureRepositoryTest: the partial unique index is
 * PostgreSQL's. One open episode per sensor, a closed one makes room for the next, a reminder above 10 is refused.
 */
@DataR2dbcTest
@Testcontainers
@ActiveProfiles("test")
class RoomOpeningColdAlertRepositoryTest {

    private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 18, 0);
    private static final LocalDateTime TOLD = OPENED.plusMinutes(15);

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Autowired
    private RoomOpeningColdAlertRepository repository;

    @DynamicPropertySource
    static void connectToTheContainer(final DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://%s:%d/%s".formatted(
            POSTGRES.getHost(), POSTGRES.getMappedPort(5432), POSTGRES.getDatabaseName()));
        registry.add("spring.r2dbc.username", POSTGRES::getUsername);
        registry.add("spring.r2dbc.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void migrate() {
        Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .load()
            .migrate();
    }

    @BeforeEach
    void forgetTheEpisodes() {
        repository.deleteAll().as(StepVerifier::create).verifyComplete();
    }

    @Test
    void should_raise_repeat_and_close_an_episode_and_list_only_the_open_ones() {
        final RoomOpeningColdAlertEntity raised = repository.save(
            RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED, TOLD)).block();
        final RoomOpeningColdAlertEntity reminded = repository.save(raised.reminded(TOLD.plusMinutes(30))).block();

        repository.findByClosedAtIsNull().as(StepVerifier::create)
            .expectNext(new RoomOpeningColdAlertEntity(raised.id(), 162L, "sanctum", OPENED, TOLD, TOLD.plusMinutes(30),
                1, null))
            .verifyComplete();

        repository.save(reminded.closed(TOLD.plusMinutes(40))).as(StepVerifier::create).expectNextCount(1).verifyComplete();
        repository.findByClosedAtIsNull().as(StepVerifier::create).verifyComplete();
    }

    @Test
    void should_refuse_a_second_open_episode_of_one_sensor() {
        repository.save(RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED, TOLD))
            .as(StepVerifier::create).expectNextCount(1).verifyComplete();

        repository.save(RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED.plusHours(1), TOLD.plusHours(1)))
            .as(StepVerifier::create).expectError(DataIntegrityViolationException.class).verify();
    }

    @Test
    void should_take_a_new_episode_once_the_earlier_one_is_closed() {
        final RoomOpeningColdAlertEntity earlier = repository.save(
            RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED, TOLD)).block();
        repository.save(earlier.closed(TOLD.plusMinutes(5))).as(StepVerifier::create).expectNextCount(1).verifyComplete();

        repository.save(RoomOpeningColdAlertEntity.raised(162, "sanctum", OPENED.plusHours(1), TOLD.plusHours(1)))
            .as(StepVerifier::create).expectNextCount(1).verifyComplete();
    }

    @Test
    void should_refuse_a_reminder_above_ten() {
        final RoomOpeningColdAlertEntity tenth = new RoomOpeningColdAlertEntity(null, 162L, "sanctum", OPENED, TOLD,
            TOLD.plusHours(5), 10, null);
        final RoomOpeningColdAlertEntity told = repository.save(tenth).block();

        repository.save(told.reminded(TOLD.plusHours(6)))
            .as(StepVerifier::create).expectError(DataIntegrityViolationException.class).verify();
    }
}

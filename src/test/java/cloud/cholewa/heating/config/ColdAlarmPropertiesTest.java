package cloud.cholewa.heating.config;

import cloud.cholewa.home.model.RoomName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

//application.yaml as the profiles read it (HAS-547): every duration of the cold alarm decides when the household is
//told, so each carries its unit and its bounds
class ColdAlarmPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().getPropertySources()
            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(Properties.class);

    //owner, 2026-11-28: the notification of the garage gates for the door of sanctum - 15 min, below 15 C, every 30 min
    @Test
    void should_watch_sanctum_for_fifteen_minutes_below_fifteen_degrees_repeated_every_half_hour() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home")
            .run(context -> assertThat(context.getBean(ColdAlarmProperties.class)).isEqualTo(new ColdAlarmProperties(
                Set.of(RoomName.SANCTUM), Duration.ofMinutes(15), 15.0, Duration.ofMinutes(30), 10)));
    }

    //without the unit a bare number would bind as milliseconds: every opening would be told at once, every pass
    @Test
    void should_read_a_bare_number_as_minutes() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "heating.window.cold-alarm.open-for=20",
                "heating.window.cold-alarm.repeat-every=60")
            .run(context -> {
                final ColdAlarmProperties properties = context.getBean(ColdAlarmProperties.class);
                assertThat(properties.openFor()).isEqualTo(Duration.ofMinutes(20));
                assertThat(properties.repeatEvery()).isEqualTo(Duration.ofHours(1));
            });
    }

    //the rooms bind by constant name, as heating.sensor-monitor.muted-rooms does
    @Test
    void should_bind_the_rooms_by_constant_name() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "heating.window.cold-alarm.rooms=sanctum,living-room")
            .run(context -> assertThat(context.getBean(ColdAlarmProperties.class).rooms())
                .containsExactlyInAnyOrder(RoomName.SANCTUM, RoomName.LIVING_ROOM));
    }

    //a reminder above 10 is outside the payload; a repeat below 5 min would text the household every pass
    @ParameterizedTest
    @ValueSource(strings = {
        "heating.window.cold-alarm.open-for=0",
        "heating.window.cold-alarm.open-for=PT59S",
        "heating.window.cold-alarm.open-for=PT6H1M",
        "heating.window.cold-alarm.open-for=",
        "heating.window.cold-alarm.below=-30.1",
        "heating.window.cold-alarm.below=30.1",
        "heating.window.cold-alarm.below=",
        "heating.window.cold-alarm.repeat-every=4",
        "heating.window.cold-alarm.repeat-every=PT24H1M",
        "heating.window.cold-alarm.repeat-every=",
        "heating.window.cold-alarm.max-reminders=-1",
        "heating.window.cold-alarm.max-reminders=11",
        "heating.window.cold-alarm.max-reminders=",
        "heating.window.cold-alarm.rooms=attic"
    })
    void should_not_start_with_a_value_out_of_its_range(final String value) {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", value)
            .run(context -> assertThat(context).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(ColdAlarmProperties.class)
    static class Properties {
    }
}

package cloud.cholewa.heating.config;

import cloud.cholewa.heating.model.Home;
import cloud.cholewa.heating.model.Room;
import cloud.cholewa.home.model.RoomName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

//the rooms of the house as GET /rooms lists them, the sensor check watches them and a reading or a thermometer is
//taken into them - the sauna is not one since HAS-601: it never had a heater, and sauna-service reads its probe
class HomeConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withUserConfiguration(HomeConfig.class);

    @Test
    void should_build_the_rooms_of_the_house_without_the_sauna() {
        contextRunner.run(context -> assertThat(context.getBean(Home.class).rooms())
            .extracting(Room::getName)
            .containsExactly(RoomName.OFFICE, RoomName.TOBI, RoomName.LIVIA, RoomName.BEDROOM, RoomName.WARDROBE,
                RoomName.BATHROOM_UP, RoomName.LOFT, RoomName.LIVING_ROOM, RoomName.CINEMA, RoomName.BATHROOM_DOWN,
                RoomName.ENTRANCE, RoomName.GARAGE, RoomName.SANCTUM, RoomName.GARDEN)
            .doesNotContain(RoomName.SAUNA));
    }
}

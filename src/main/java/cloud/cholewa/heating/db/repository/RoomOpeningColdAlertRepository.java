package cloud.cholewa.heating.db.repository;

import cloud.cholewa.heating.db.model.RoomOpeningColdAlertEntity;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;

public interface RoomOpeningColdAlertRepository extends ReactiveCrudRepository<RoomOpeningColdAlertEntity, Long> {

    //the episodes still open, of every sensor - a handful of rows, read once a pass
    Flux<RoomOpeningColdAlertEntity> findByClosedAtIsNull();
}

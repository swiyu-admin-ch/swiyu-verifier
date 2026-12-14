package ch.admin.bj.swiyu.verifier.domain.callback;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.NonNull;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CallbackEventRepository extends JpaRepository<CallbackEvent, UUID> {

    /**
     * Returns the ids of all pending callback events, oldest first.
     *
     * <p>Nothing is locked here; every event is locked on its own with {@link #findByIdForDelivery(UUID)}
     * right before it is sent.</p>
     *
     * @return ids of the pending events in timestamp order
     */
    @NonNull
    @Query("SELECT e.id FROM CallbackEvent e ORDER BY e.timestamp ASC, e.id ASC")
    List<UUID> findAllIdsOrderByTimestamp();

    /**
     * Loads and locks a single callback event for delivery, skipping it if it is locked
     * ({@code SELECT ... FOR UPDATE SKIP LOCKED}).
     *
     * <p>Must be called within a transaction; the row lock is held until that transaction ends, so no other
     * instance sends the same event at the same time. Using
     * <a href="https://docs.jboss.org/hibernate/orm/7.0/userguide/html_single/Hibernate_User_Guide.html#locking-LockMode">UPGRADE_SKIPLOCKED from Hibernate User Guide</a>.</p>
     *
     * @param id the id of the callback event
     * @return the locked event, or empty if it was already delivered or another instance is delivering it
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(value = {@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2")})
    @Query("SELECT e FROM CallbackEvent e WHERE e.id = :id")
    Optional<CallbackEvent> findByIdForDelivery(@Param("id") UUID id);

    /**
     * Fetch all records with a timestamp before the provided instant.
     * @param timestamp
     * @return
     */
    @NonNull
    List<CallbackEvent> findAllByTimestampBefore(Instant timestamp);
}

package com.growloop.business.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RegistrationRepository extends JpaRepository<RegistrationEntity, UUID> {

    Optional<RegistrationEntity> findByIdempotencyKey(String idempotencyKey);

    /** Locks one workable registration; SKIP LOCKED makes inline and worker attempts mutually exclusive. */
    @Query(value = "select * from business_registrations where id = ?1 and state in ('PENDING_IDENTITY', 'STUCK') "
            + "for update skip locked", nativeQuery = true)
    Optional<RegistrationEntity> lockWorkable(UUID id);

    @Query(value = "select id from business_registrations where state in ('PENDING_IDENTITY', 'STUCK') "
            + "and next_attempt_at <= now() order by next_attempt_at limit ?1", nativeQuery = true)
    List<UUID> findDueIds(int limit);
}

package com.growloop.business.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface IdentityOperationRepository extends JpaRepository<IdentityOperationEntity, UUID> {

    @Query(value = "select * from identity_operations where id = ?1 and state in ('PENDING', 'STUCK') for update skip locked",
            nativeQuery = true)
    Optional<IdentityOperationEntity> lockWorkable(UUID id);

    @Query(value = "select id from identity_operations where state in ('PENDING', 'STUCK') and next_attempt_at <= now() "
            + "order by created_at limit ?1", nativeQuery = true)
    List<UUID> findDueIds(int limit);
}

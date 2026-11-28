package com.growloop.identity.persistence;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface RefreshSessionRepository extends JpaRepository<RefreshSessionEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from RefreshSessionEntity s where s.tokenHash = ?1")
    Optional<RefreshSessionEntity> findByTokenHashForUpdate(String tokenHash);

    List<RefreshSessionEntity> findByFamilyId(UUID familyId);

    @Query("select s from RefreshSessionEntity s where s.userId = ?1 and s.activeBusinessId = ?2 and s.status = 'ACTIVE'")
    List<RefreshSessionEntity> findActiveByUserAndBusiness(UUID userId, UUID businessId);
}

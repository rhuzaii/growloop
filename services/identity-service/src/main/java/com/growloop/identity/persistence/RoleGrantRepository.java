package com.growloop.identity.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoleGrantRepository extends JpaRepository<RoleGrantEntity, UUID> {

    List<RoleGrantEntity> findByUserIdOrderByCreatedAt(UUID userId);

    List<RoleGrantEntity> findByBusinessIdOrderByCreatedAt(UUID businessId);

    Optional<RoleGrantEntity> findByUserIdAndBusinessId(UUID userId, UUID businessId);

    boolean existsByUserId(UUID userId);
}

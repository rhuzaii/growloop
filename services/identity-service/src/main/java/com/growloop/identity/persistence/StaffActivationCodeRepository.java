package com.growloop.identity.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StaffActivationCodeRepository extends JpaRepository<StaffActivationCodeEntity, UUID> {

    List<StaffActivationCodeEntity> findByIdentityIdOrderByCreatedAtDesc(UUID identityId);
}

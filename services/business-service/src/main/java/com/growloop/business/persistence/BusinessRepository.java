package com.growloop.business.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BusinessRepository extends JpaRepository<BusinessEntity, UUID> {

    @Query("select b from BusinessEntity b where b.joinSlug = ?1 and b.status <> 'REGISTRATION_FAILED'")
    Optional<BusinessEntity> findLiveBySlug(String joinSlug);

    @Query(value = "select nextval('business_code_seq')", nativeQuery = true)
    long nextBusinessCode();
}

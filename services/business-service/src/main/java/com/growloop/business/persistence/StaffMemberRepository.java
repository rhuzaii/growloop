package com.growloop.business.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface StaffMemberRepository extends JpaRepository<StaffMemberEntity, UUID> {

    Page<StaffMemberEntity> findByBusinessId(UUID businessId, Pageable pageable);

    Page<StaffMemberEntity> findByBusinessIdAndStatus(UUID businessId, String status, Pageable pageable);

    /** Tenant-scoped lookup: a staff id from another business is simply not found. */
    Optional<StaffMemberEntity> findByIdAndBusinessId(UUID id, UUID businessId);

    @Query("select s from StaffMemberEntity s where s.businessId = ?1 and lower(s.email) = lower(?2)")
    Optional<StaffMemberEntity> findByBusinessIdAndEmail(UUID businessId, String email);

    boolean existsByBusinessIdAndStatus(UUID businessId, String status);
}

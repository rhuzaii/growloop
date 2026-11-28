package com.growloop.identity.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface IdentityRepository extends JpaRepository<IdentityEntity, UUID> {

    @Query("select i from IdentityEntity i where i.principalType = 'STAFF' and lower(i.email) = lower(?1)")
    Optional<IdentityEntity> findStaffByEmail(String email);

    @Query("select i from IdentityEntity i where i.principalType = 'CUSTOMER' and i.mobileNumber = ?1")
    Optional<IdentityEntity> findCustomerByMobile(String mobileNumber);
}

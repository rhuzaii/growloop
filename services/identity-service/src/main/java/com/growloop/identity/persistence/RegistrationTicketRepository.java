package com.growloop.identity.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RegistrationTicketRepository extends JpaRepository<RegistrationTicketEntity, UUID> {

    Optional<RegistrationTicketEntity> findByTicketHash(String ticketHash);

    List<RegistrationTicketEntity> findByIdentityId(UUID identityId);
}

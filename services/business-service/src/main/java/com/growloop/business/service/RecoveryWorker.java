package com.growloop.business.service;

import com.growloop.business.persistence.IdentityOperationRepository;
import com.growloop.business.persistence.RegistrationRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Retries due registrations and identity operations (ADR-002 §3–4). Each item runs in its own transaction. */
@Component
@ConditionalOnProperty(name = "growloop.business.worker-enabled", havingValue = "true", matchIfMissing = true)
class RecoveryWorker {

    private static final Logger log = LoggerFactory.getLogger(RecoveryWorker.class);

    private final RegistrationRepository registrations;
    private final RegistrationProcessor registrationProcessor;
    private final IdentityOperationRepository operations;
    private final IdentityOperationProcessor operationProcessor;

    RecoveryWorker(RegistrationRepository registrations, RegistrationProcessor registrationProcessor,
            IdentityOperationRepository operations, IdentityOperationProcessor operationProcessor) {
        this.registrations = registrations;
        this.registrationProcessor = registrationProcessor;
        this.operations = operations;
        this.operationProcessor = operationProcessor;
    }

    @Scheduled(fixedDelayString = "${growloop.business.worker-delay:2s}")
    void run() {
        for (UUID id : registrations.findDueIds(10)) {
            safely(() -> registrationProcessor.attempt(id), "registration", id);
        }
        for (UUID id : operations.findDueIds(20)) {
            safely(() -> operationProcessor.attempt(id), "identity operation", id);
        }
    }

    private static void safely(Runnable task, String kind, UUID id) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.error("Recovery of {} {} failed; will retry", kind, id, e);
        }
    }
}

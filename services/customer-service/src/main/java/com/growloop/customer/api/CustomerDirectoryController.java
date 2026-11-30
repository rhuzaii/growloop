package com.growloop.customer.api;

import com.growloop.customer.api.DirectoryDtos.BusinessCustomer;
import com.growloop.customer.api.DirectoryDtos.BusinessCustomerPage;
import com.growloop.customer.api.DirectoryDtos.CustomerSummary;
import com.growloop.customer.service.BusinessSummaryService;
import com.growloop.customer.service.CustomerDirectoryService;
import com.growloop.customer.service.CustomerDirectoryService.Query;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Business-user customer search and details (Phase 3; contracts/customer/openapi.yaml "business-customers"). */
@RestController
class CustomerDirectoryController {

    private final CustomerDirectoryService directory;
    private final BusinessSummaryService summaries;

    CustomerDirectoryController(CustomerDirectoryService directory, BusinessSummaryService summaries) {
        this.directory = directory;
        this.summaries = summaries;
    }

    @GetMapping("/api/v1/customers")
    BusinessCustomerPage search(@RequestParam(required = false) String q, @RequestParam(required = false) List<UUID> ids,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(defaultValue = "registeredAt,desc") String sort) {
        List<UUID> idList = ids == null ? List.of() : ids;
        if (idList.size() > 100 || page < 0 || size < 1 || size > 100 || (q != null && q.length() > 100)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                    "Use at most 100 ids, a q of at most 100 characters, page ≥ 0 and size 1-100.");
        }
        return directory.search(GrowLoopPrincipal.require(), new Query(q, idList, status, page, size, sort));
    }

    @GetMapping("/api/v1/customers/summary")
    CustomerSummary summary() {
        return summaries.summary(GrowLoopPrincipal.require());
    }

    @GetMapping("/api/v1/customers/{customerId}")
    BusinessCustomer get(@PathVariable UUID customerId) {
        return directory.get(GrowLoopPrincipal.require(), customerId);
    }
}

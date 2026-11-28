package com.growloop.business.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "businesses")
public class BusinessEntity {

    @Id
    private UUID id;
    @Column(name = "business_code", nullable = false)
    private String businessCode;
    @Column(nullable = false)
    private String name;
    private String description;
    private String phone;
    @Column(name = "address_line1")
    private String addressLine1;
    @Column(name = "address_line2")
    private String addressLine2;
    @Column(name = "address_city")
    private String addressCity;
    @Column(name = "address_state")
    private String addressState;
    @Column(name = "address_postal")
    private String addressPostal;
    @Column(name = "address_country")
    private String addressCountry;
    @Column(name = "logo_url")
    private String logoUrl;
    @Column(name = "operating_hours")
    private String operatingHours;
    @Column(name = "join_slug", nullable = false)
    private String joinSlug;
    @Column(nullable = false)
    private String status;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    /** Business-visible version (ETag); incremented on every change. */
    @Column(nullable = false)
    private long version;

    protected BusinessEntity() {
    }

    public BusinessEntity(String businessCode, String name, String joinSlug) {
        this.id = UUID.randomUUID();
        this.businessCode = businessCode;
        this.name = name;
        this.joinSlug = joinSlug;
        this.status = "PENDING_ACTIVATION";
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
        this.version = 1;
    }

    public void changed() {
        version++;
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getBusinessCode() { return businessCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getAddressLine1() { return addressLine1; }
    public String getAddressLine2() { return addressLine2; }
    public String getAddressCity() { return addressCity; }
    public String getAddressState() { return addressState; }
    public String getAddressPostal() { return addressPostal; }
    public String getAddressCountry() { return addressCountry; }
    public void setAddress(String line1, String line2, String city, String state, String postal, String country) {
        this.addressLine1 = line1;
        this.addressLine2 = line2;
        this.addressCity = city;
        this.addressState = state;
        this.addressPostal = postal;
        this.addressCountry = country;
    }
    public String getLogoUrl() { return logoUrl; }
    public void setLogoUrl(String logoUrl) { this.logoUrl = logoUrl; }
    public String getOperatingHours() { return operatingHours; }
    public void setOperatingHours(String operatingHours) { this.operatingHours = operatingHours; }
    public String getJoinSlug() { return joinSlug; }
    public void setJoinSlug(String joinSlug) { this.joinSlug = joinSlug; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public long getVersion() { return version; }
}

# GrowLoop – Product Requirements Document (PRD)

**Product Definition · Version 1.0 · November 2026**

**Product:** GrowLoop – Customer Loyalty & Engagement Platform  
**Product type:** B2B2C SaaS platform  
**Initial business:** Café / Coffee Shop  
**Primary interfaces:** Business Portal and Customer Portal  
**Backend:** Java + Spring Boot Microservices  
**Frontend:** React.js

## 1. Executive Summary

### 1.1 What is GrowLoop?

GrowLoop is a web-based customer loyalty and engagement platform designed to help businesses build long-term relationships with their customers.

Today, many small and medium-sized businesses rely on paper loyalty cards, manual customer records, spreadsheets, and generic promotional offers. These methods make it difficult to maintain customer information, track purchase activity, manage loyalty rewards, and understand customer retention.

GrowLoop brings these activities into one centralized digital platform.

It provides two connected experiences:

1. **Business Portal:** Allows business owners and authorized staff to manage customers, record purchases, configure loyalty programs, manage rewards, create promotional campaigns, and monitor business performance.
2. **Customer Portal:** Allows customers to register, access their digital loyalty account, track points or stamps, view purchase history, discover rewards, and receive promotional offers.

Both portals communicate with a shared Spring Boot microservices backend.

### 1.2 Product vision

To become a centralized customer loyalty and engagement platform that enables businesses to understand their customers, reward their loyalty, and encourage repeat purchases through simple digital experiences.

### 1.3 Core value proposition

**For businesses:**
- Replace traditional paper-based loyalty systems.
- Maintain centralized customer records.
- Automate loyalty calculations and reward eligibility.
- Reach customers through targeted promotional campaigns.
- Understand customer purchasing behaviour.
- Improve repeat purchases and retention.

**For customers:**
- Access loyalty benefits without installing a mobile application.
- Track loyalty points and stamps digitally.
- Discover available rewards and offers.
- Access their purchase and reward history.
- Receive relevant updates from businesses.

### 1.4 What GrowLoop is NOT

The initial product will deliberately avoid unnecessary complexity. GrowLoop is not:
- A restaurant POS or billing system.
- An online food ordering or delivery platform.
- A payment gateway.
- A social networking platform.
- A gamification platform.
- A marketplace connecting multiple cafés.
- An accounting or inventory management system.

GrowLoop focuses specifically on customer loyalty, engagement, and retention.

---

## 2. Product Structure

GrowLoop will initially support one type of business: a café or coffee shop. However, its architecture should be designed to support multiple businesses in the future without requiring a complete redesign.

### 2.1 User-facing applications

**Application 1 – Business Portal (Business-facing)**

A responsive web dashboard used by café owners, managers, and authorized staff.

**Application 2 – Customer Portal (Customer-facing)**

A mobile-first web application accessed through a business-specific QR code. Customers do not need to install an application.

**Application 3 – Platform Administration (Future)**

A platform-level interface for managing registered businesses, subscriptions, platform configurations, and operational monitoring. Not required for the initial MVP.

### 2.2 User roles

| Role | Access and responsibility |
|---|---|
| Platform Admin | Manages the overall GrowLoop platform (future) |
| Business Owner | Full access to their café's GrowLoop account |
| Business Manager | Manages customers, purchases, loyalty and campaigns |
| Business Staff | Records purchases and handles reward redemption |
| Customer | Accesses their own profile, loyalty account, offers and rewards |

Role-based access control will ensure that users can only perform actions permitted by their assigned roles.

---

## 3. Problem Statement

### 3.1 Problems faced by businesses

| Problem | Current difficulty |
|---|---|
| Customer management | Customer information is scattered or manually maintained |
| Loyalty tracking | Paper cards and manual point calculations are inconvenient |
| Customer retention | Businesses have limited visibility into returning customers |
| Promotions | Generic offers are sent without understanding customer behaviour |
| Reward management | Reward eligibility and redemption are difficult to track |
| Customer insights | Businesses lack a centralized view of purchasing patterns |
| Communication | Customer updates and promotions are not centrally managed |

### 3.2 How GrowLoop solves these problems

GrowLoop provides a centralized system that connects customer identities, purchase records, loyalty balances, rewards, promotional campaigns, and analytics.

Instead of maintaining separate systems, the business manages its customer engagement operations from one dashboard. The customer accesses their loyalty account through a simple QR-based web experience.

---

## 4. Complete Product Workflow

This section describes the end-to-end lifecycle of a business and its customers.

1. **Business registration:** The café owner registers with GrowLoop and creates a business profile.
2. **Business configuration:** The owner configures business details, loyalty rules, rewards, and customer engagement settings.
3. **QR code generation:** GrowLoop generates a unique business QR code for customer onboarding.
4. **Customer registration:** Customers scan the QR code and register through the customer web application.
5. **Purchase recording:** Authorized café staff records a customer's purchase through the business portal.
6. **Automatic loyalty processing:** GrowLoop calculates the eligible stamps or points based on configured rules.
7. **Reward eligibility:** When a customer meets the configured requirements, the system makes the corresponding reward available.
8. **Customer engagement:** The business creates campaigns and sends relevant promotional offers or notifications.
9. **Reward redemption:** The customer presents a redemption code or eligible reward for verification by café staff.
10. **Analytics and reporting:** GrowLoop processes customer and purchase activity to provide business insights.

### Example scenario

Consider a café named Coffee House. The owner joins GrowLoop and creates a loyalty program: **Buy 5 coffees and get the 6th coffee free.**

1. Rahul scans the QR code displayed at the counter.
2. He registers using his mobile number.
3. The café staff records his coffee purchase.
4. GrowLoop awards one stamp.
5. Rahul opens his customer portal and sees his updated stamp balance.
6. He visits the café four more times and earns four additional stamps.
7. The system unlocks his free coffee reward.
8. Rahul presents the reward at the counter.
9. Staff verifies and redeems it.
10. The business dashboard reflects the redemption.

The café owner can now see Rahul's purchase history, loyalty status, and engagement activity. This is the fundamental product workflow around which the rest of GrowLoop will be developed.

---

## 5. Functional Requirements – Business Portal

The Business Portal is the primary control centre for the café.

### 5.1 Business Registration and Profile Management

**Objective:** Allow a café to create and maintain its GrowLoop business account.

Functional requirements:
- Business owner registration.
- Business login and logout.
- Business name, description, address, contact details, and logo.
- Business operating information.
- Business profile editing.
- Unique business identifier.
- Unique QR code associated with the business.
- Business account activation and status management.

**Example business profile:**

| Field | Example |
|---|---|
| Business Name | Coffee House |
| Business Type | Café |
| Business ID | CAF-10001 |
| Contact | Registered business phone |
| Address | Bengaluru |
| QR Code | Unique generated QR |

The business ID will be used to associate customers, purchases, campaigns, and loyalty records with the correct business.

### 5.2 Business Dashboard

**Objective:** Give the café owner an overview of customer engagement and business performance.

| Metric | Description |
|---|---|
| Total Customers | Total registered customers |
| New Customers | Recently registered customers |
| Active Customers | Customers active during a defined period |
| Returning Customers | Customers with repeat purchases |
| Total Purchases | Number of recorded transactions |
| Loyalty Points Issued | Total points awarded |
| Rewards Redeemed | Number of redeemed rewards |
| Active Campaigns | Currently running campaigns |
| Campaign Performance | Engagement and redemption results |

Dashboard visualizations:
- Customer registration trends.
- Daily, weekly, and monthly purchase trends.
- New versus returning customers.
- Loyalty point distribution.
- Reward redemption trends.
- Campaign performance.

All metrics should support appropriate date filters.

### 5.3 Customer Management

**Objective:** Allow businesses to manage their registered customers.

Functional requirements:
- View all registered customers.
- Search customers by name, phone number, or customer ID.
- Filter customers based on activity.
- View individual customer profiles.
- View customer registration dates.
- View purchase history.
- View loyalty balances.
- View available and redeemed rewards.
- View campaign engagement history.
- View customer activity status.

| Field | Description |
|---|---|
| Customer ID | Unique customer identifier |
| Name | Customer name |
| Phone | Registered phone number |
| Email | Optional email address |
| Registration Date | Date customer joined |
| Total Purchases | Recorded purchase count |
| Loyalty Balance | Current points or stamps |
| Last Purchase | Most recent purchase date |

The business should not be able to modify customer loyalty balances directly without a controlled adjustment operation and audit record.

### 5.4 Purchase Management

**Objective:** Provide a way for the café to record purchases and trigger loyalty processing.

Since GrowLoop is not a POS system, purchases will initially be recorded manually by authorized café staff.

Functional requirements:
- Search and select an existing customer.
- Create a purchase record.
- Enter transaction amount.
- Add purchased items or a basic purchase description.
- Record purchase date and time.
- Generate a unique transaction ID.
- Calculate loyalty eligibility.
- Trigger automatic points or stamp allocation.
- View purchase history.
- Handle transaction cancellation or reversal through controlled operations.
- Prevent duplicate purchase processing.

**Example purchase:**

| Item | Quantity | Price |
|---|---:|---:|
| Cappuccino | 1 | ₹150 |
| Brownie | 1 | ₹100 |
| **Total** | | **₹250** |

The purchase is recorded in GrowLoop. The Loyalty Service checks the configured rules and awards the appropriate points or stamps. The customer sees the updated balance in their portal.

Important business rule: only completed and eligible purchases should earn loyalty benefits. Cancelled or reversed purchases must have their corresponding loyalty benefits reversed through an auditable process.

### 5.5 Loyalty Program Management

**Objective:** Allow businesses to create and configure digital loyalty programs.

GrowLoop should initially support two loyalty mechanisms.

**A. Stamp-based loyalty**
- One eligible coffee purchase = one stamp.
- Five stamps = one free coffee.
- After redemption, the customer begins earning toward the next reward.

**B. Points-based loyalty**
- Every ₹100 spent = 10 points.
- 100 points = ₹50 reward value.

Business owners should be able to configure:
- Loyalty program name.
- Program description.
- Loyalty type: points or stamps.
- Earning conditions.
- Minimum purchase requirements.
- Eligible products or categories (where configured).
- Reward threshold.
- Program start and end dates.
- Program activation and deactivation.
- Program terms and conditions.

**Important:** Loyalty rules should be configurable rather than hardcoded. For the MVP, the café can use one active primary loyalty program. Supporting multiple simultaneous programs can be introduced later.

### 5.6 Rewards Management

**Objective:** Allow the café to define rewards customers can earn and redeem.

Functional requirements:
- Create rewards.
- Edit reward details.
- Activate and deactivate rewards.
- Set reward names and descriptions.
- Define points or stamps required.
- Set reward availability.
- Define redemption limits.
- Configure expiry dates.
- View reward redemption history.

| Reward | Requirement |
|---|---|
| Free Cappuccino | 5 stamps |
| ₹50 Discount | 100 points |
| Free Brownie | 80 points |

Customers should only be able to redeem rewards for which they meet the eligibility requirements.

**Reward redemption workflow:**
1. Customer selects an eligible reward.
2. GrowLoop generates a unique, time-limited redemption code.
3. Customer presents the code to café staff.
4. Staff verifies the code through the Business Portal.
5. GrowLoop checks eligibility, ownership, validity, and redemption status.
6. The reward is marked as redeemed.
7. The transaction is recorded.
8. The customer's loyalty balance is updated according to the applicable program rules.

Redemption must be atomic and protected against duplicate usage.

### 5.7 Campaign and Promotional Management

**Objective:** Allow cafés to create promotional campaigns and communicate with customers.

Functional requirements:
- Create promotional campaigns.
- Define campaign title and description.
- Select campaign type.
- Configure discounts or promotional benefits.
- Define campaign start and end dates.
- Select target customers.
- Set eligibility conditions.
- Activate, pause, or end campaigns.
- View campaign performance.

| Campaign | Description |
|---|---|
| Welcome Offer | Discount for newly registered customers |
| Birthday Offer | Special offer during a customer's birthday period |
| Comeback Offer | Offer for customers who have not visited recently |
| Seasonal Promotion | Special discounts during a particular season |
| Product Promotion | Promotion for selected products |
| General Announcement | Inform customers about new products or business updates |

**Customer targeting examples:**
- Newly registered customers.
- Customers who have made repeat purchases.
- Customers who have not purchased in the last 30 days.
- Customers with a particular loyalty balance.
- Customers who have not redeemed a reward.

The business should be able to preview the intended audience before launching a campaign. For the MVP, customer segmentation can be based on simple predefined rules. Advanced predictive targeting is outside the initial scope.

### 5.8 Notification Management

**Objective:** Deliver relevant business and loyalty updates to customers.

Supported notification categories:
- Registration confirmation.
- Purchase confirmation.
- Points or stamp updates.
- Reward unlocked.
- Reward redemption confirmation.
- Promotional offers.
- Birthday messages.
- Campaign announcements.

Potential communication channels:
- Email.
- SMS.
- WhatsApp Business integration.

The initial implementation should prioritize one practical notification channel and use an extensible provider integration so additional channels can be added later.

The system should support:
- Notification templates.
- Delivery status tracking.
- Retry handling.
- Failed notification logging.
- Customer communication preferences.
- Marketing consent and opt-out management.

Transactional notifications and promotional communications must be handled separately.

### 5.9 Business Analytics and Reporting

**Objective:** Help the café understand its customer base and loyalty program performance.

**Customer analytics**
- Total customers.
- New customer registrations.
- Active and inactive customers.
- Returning customer percentage.
- Customer registration trends.

**Purchase analytics**
- Total purchase count.
- Total recorded purchase value.
- Average purchase value.
- Repeat purchase trends.
- Purchase frequency.

**Loyalty analytics**
- Points and stamps issued.
- Points and stamps redeemed or consumed.
- Outstanding loyalty balances.
- Rewards unlocked.
- Rewards redeemed.
- Reward redemption rate.

**Campaign analytics**
- Campaign reach.
- Campaign delivery.
- Campaign engagement where supported by the channel.
- Offer redemptions.
- Campaign performance comparison.

All analytics must be restricted to the business's own data.

---

## 6. Functional Requirements – Customer Portal

The Customer Portal is a mobile-first web application. Customers should be able to access it through a QR code without installing an application.

### 6.1 QR-Based Customer Onboarding

**Objective:** Make it easy for customers to join a business's loyalty program.

Workflow:
1. Customer scans the café's QR code.
2. The QR code opens the GrowLoop customer web application.
3. The application identifies the business associated with the QR code.
4. Customer enters registration details.
5. The system verifies the phone number using OTP.
6. A customer account is created.
7. The customer is associated with that business.
8. The customer is redirected to their loyalty dashboard.

Registration fields:
- Full name.
- Mobile number.
- Email (optional).
- Date of birth (optional).
- Password or passwordless authentication, depending on the selected authentication design.
- Required consent and terms acceptance.

The QR code must not contain sensitive customer information or grant access to protected operations.

### 6.2 Customer Dashboard

The customer dashboard should display:
- Business name and branding.
- Customer profile.
- Current points or stamps.
- Loyalty progress.
- Available rewards.
- Recent purchases.
- Active offers.
- Notifications.

**Illustrative dashboard:**

> **Coffee House — Member**  
> **Your loyalty stamps: 4 / 5**  
> One more eligible purchase to unlock your free coffee.  
> **Available reward:** Free Cappuccino (requires 5 stamps).  
> **Recent activity:** Cappuccino purchase (+1 stamp); Previous coffee purchase (+1 stamp).

This is an illustrative interface concept, not a final UI specification.

### 6.3 Customer Profile Management

Customers should be able to:
- View their profile.
- Update permitted personal details.
- View their registered mobile number.
- Manage communication preferences.
- View account information.
- Request account deletion subject to applicable retention requirements.

### 6.4 Loyalty Account

Customers should be able to:
- View current loyalty balance.
- Track stamps or points earned.
- View loyalty program rules.
- View points or stamps expiry where applicable.
- Access their loyalty transaction history.
- Understand how they earned or used loyalty benefits.

Every loyalty transaction should have a corresponding history record.

### 6.5 Rewards and Redemption

Customers should be able to:
- View available rewards.
- View reward requirements.
- Check eligibility.
- Redeem eligible rewards.
- Receive a redemption code.
- View redemption status.
- View previously redeemed rewards.
- View reward expiry details.

### 6.6 Purchase History

Customers should be able to view:
- Transaction ID.
- Purchase date.
- Purchased items or description.
- Total purchase amount.
- Loyalty points or stamps earned.
- Transaction status.

Customers should not be able to modify their purchase records.

### 6.7 Offers and Campaigns

Customers should be able to:
- View active offers.
- View offer descriptions.
- View offer validity.
- View terms and conditions.
- Check eligibility.
- Redeem eligible offers.
- View expired or previously redeemed offers.

### 6.8 Customer Notifications

Customers should receive updates about:
- Account registration.
- Loyalty balance changes.
- Reward availability.
- Reward redemption.
- Promotional campaigns.
- Business announcements.

Customers should be able to manage promotional communication preferences.

---

## 7. QR Code and Business Association System

QR codes are a fundamental part of the GrowLoop customer acquisition workflow. Each business should receive a unique, business-specific QR code.

### 7.1 QR Code functionality

The QR code should:
- Identify the associated business.
- Redirect customers to the correct customer portal.
- Support customer registration.
- Support existing customer login.
- Associate new customers with the correct business.
- Remain reusable for multiple customers.

### 7.2 Example

A café receives: `growloop.com/join/coffee-house`

The QR code points to this business-specific onboarding route. When a customer scans it, GrowLoop identifies Coffee House and loads the appropriate customer experience.

### 7.3 Important design consideration

The QR code identifies the business, not the customer. Customer identity must be established through authentication. The backend must independently verify business association and authorization rather than trusting frontend-supplied business identifiers.

---

## 8. Core Business Logic and Rules

### 8.1 Customer association

- A customer can register through a specific business QR code.
- The system must associate the customer with the correct business.
- A customer identity should not be duplicated because of repeated registrations.
- The initial MVP may restrict customer accounts to one café.
- The data model should support one customer having relationships with multiple businesses in the future.

### 8.2 Loyalty calculation

- Loyalty calculations must be performed on the backend.
- The system must use the active loyalty configuration.
- Only eligible purchases should earn loyalty benefits.
- Duplicate transaction processing must not award duplicate benefits.
- Loyalty changes must be recorded in a transaction ledger.
- Business rule changes must not silently alter historical transactions.

### 8.3 Reward eligibility

- Customers must satisfy reward requirements.
- Rewards must be valid and active.
- Rewards must not exceed configured redemption limits.
- Expired rewards must not be redeemable.
- Redemption must be protected against concurrent requests and duplicate usage.

### 8.4 Campaign eligibility

- Campaigns must be active.
- Campaign validity dates must be respected.
- Customer eligibility must be checked.
- Offer limits must be enforced.
- Each campaign redemption must be recorded.

### 8.5 Auditability

The system must record important business actions:
- Purchase creation.
- Purchase cancellation.
- Loyalty allocation.
- Loyalty adjustment.
- Reward creation.
- Reward redemption.
- Campaign activation.
- Campaign modification.
- Customer account changes.
- Staff actions.

---

## 9. Microservices Architecture Requirements

GrowLoop will use a Spring Boot microservices architecture. The system should be separated by business capabilities rather than creating one large backend application.

### 9.1 Proposed microservices

| Microservice | Primary responsibility |
|---|---|
| API Gateway | Central entry point and request routing |
| Identity & Auth Service | Authentication, JWT and authorization |
| Business Service | Business profiles and configurations |
| Customer Service | Customer profiles and business associations |
| Purchase Service | Purchase recording and transaction management |
| Loyalty Service | Loyalty rules, balances and ledger |
| Rewards Service | Reward catalogue, eligibility and redemption |
| Campaign Service | Campaign creation, targeting and offer management |
| Notification Service | Email, SMS and WhatsApp notifications |
| Analytics Service | Business metrics and reporting |

### 9.2 Service responsibilities

**Identity & Auth Service**
- Business owner authentication.
- Staff authentication.
- Customer authentication.
- JWT generation and validation.
- Role and permission management.
- Account status management.

**Business Service**
- Business registration.
- Business profile.
- Business settings.
- QR code configuration.
- Business-level preferences.

**Customer Service**
- Customer profiles.
- Customer registration.
- Customer-business association.
- Customer activity information.
- Customer search and filtering.

**Purchase Service**
- Purchase creation.
- Purchase details.
- Purchase status.
- Transaction history.
- Purchase cancellation and reversal events.

**Loyalty Service**
- Loyalty program configuration.
- Points-based rules.
- Stamp-based rules.
- Loyalty transaction ledger.
- Balance calculations.
- Loyalty adjustments.

**Rewards Service**
- Reward catalogue.
- Reward eligibility.
- Redemption code generation.
- Reward verification.
- Reward redemption.
- Redemption history.

**Campaign Service**
- Campaign creation.
- Campaign scheduling.
- Customer segmentation.
- Offer eligibility.
- Campaign redemption tracking.

**Notification Service**
- Notification templates.
- Notification dispatch.
- Delivery tracking.
- Retry mechanisms.
- Notification preferences.

**Analytics Service**
- Customer metrics.
- Purchase metrics.
- Loyalty metrics.
- Campaign metrics.
- Dashboard reporting.

### 9.3 High-level architecture

```text
                  React Frontend Applications
              Business Portal | Customer Portal
                            |
                            v
                       API Gateway
          Routing | Rate Limiting | Validation
                            |
                            v
                   Spring Boot Services
  +------------------+------------------+------------------+
  | Identity & Auth  | Business         | Customer         |
  | Purchase         | Loyalty          | Rewards          |
  | Campaign         | Notification     | Analytics        |
  +------------------+------------------+------------------+
               |                       |
               v                       v
         REST APIs               Apache Kafka
     Synchronous calls         Asynchronous events
               |                       |
               +-----------+-----------+
                           v
                  Data & Infrastructure
       PostgreSQL | Redis | Object Storage | AWS
```

This is a logical architecture, not a requirement that every service must share one database.

### 9.4 Database ownership

Each microservice should own its data and expose it through its APIs or events.

| Service | Primary data |
|---|---|
| Identity | Users, credentials, roles |
| Business | Business profiles and settings |
| Customer | Customer profiles and associations |
| Purchase | Purchase records and items |
| Loyalty | Programs, rules and ledger |
| Rewards | Reward catalogue and redemptions |
| Campaign | Campaigns, segments and offers |
| Notification | Notification records and templates |
| Analytics | Aggregated reporting data |

PostgreSQL can be used across services, with separate databases or schemas and independent ownership. Services must not directly modify another service's tables.

### 9.5 Communication patterns

Use REST when an immediate response is needed. Examples:
- Customer login.
- Business profile retrieval.
- Purchase submission.
- Loyalty balance retrieval.
- Reward eligibility verification.

Use Kafka for asynchronous events. Example events:
- `CustomerRegistered`
- `PurchaseCreated`
- `PurchaseCancelled`
- `LoyaltyPointsAwarded`
- `StampAwarded`
- `RewardUnlocked`
- `RewardRedeemed`
- `CampaignActivated`
- `NotificationRequested`

The event-driven architecture should support eventual consistency, retries, idempotency, and failed-event handling.

---

## 10. Technology Stack

| Layer | Technology | Purpose |
|---|---|---|
| Frontend | React.js | Business and customer portals |
| Language | Java | Backend development |
| Framework | Spring Boot | Microservices |
| Cloud framework | Spring Cloud | Gateway and service infrastructure |
| Security | Spring Security | Authentication and authorization |
| Token | JWT | Secure API authentication |
| Database | PostgreSQL | Persistent storage |
| Cache | Redis | Caching and temporary data |
| Messaging | Apache Kafka | Event-driven communication |
| API documentation | OpenAPI / Swagger | API documentation |
| Build | Maven | Dependency and build management |
| Containerization | Docker | Application containers |
| CI/CD | GitHub Actions | Automated testing and deployment |
| Cloud | AWS | Infrastructure and deployment |
| Testing | JUnit 5, Mockito, Testcontainers | Automated testing |

Additional infrastructure can be introduced when needed:
- Spring Cloud Config for centralized configuration.
- OpenTelemetry for distributed tracing.
- Prometheus and Grafana for monitoring.
- AWS S3 for business assets and other files.
- Centralized log aggregation.

These should be introduced according to actual project requirements rather than added merely to increase the number of technologies.

---

## 11. Security and Authorization Requirements

Security is particularly important because GrowLoop manages customer information, purchases, and loyalty balances.

### 11.1 Authentication

- Secure business login.
- Secure staff login.
- Secure customer login.
- JWT-based authentication.
- Password hashing.
- Token expiration.
- Secure refresh-token handling.
- Account lockout or rate limiting for repeated failed attempts.

### 11.2 Role-based access control

| Operation | Owner | Manager | Staff | Customer |
|---|---|---|---|---|
| View business dashboard | Yes | Yes | Limited | No |
| Manage business settings | Yes | Limited | No | No |
| View customers | Yes | Yes | Limited | No |
| Record purchases | Yes | Yes | Yes | No |
| Configure loyalty rules | Yes | Yes | No | No |
| Redeem rewards | Yes | Yes | Yes | Request only |
| View own loyalty account | No | No | No | Yes |
| View own purchase history | No | No | No | Yes |

### 11.3 Data isolation

Although the MVP starts with one café, business data must be associated with a business identifier.

For future multi-business support:
- Every business-owned record must have tenant ownership.
- Business users must only access their own business data.
- Customer access must be restricted to their own account and authorized business relationships.
- API authorization must be validated server-side.
- Cross-tenant access must be prevented.
- Background events must retain the appropriate tenant context.

### 11.4 Additional security requirements

- HTTPS communication.
- Input validation.
- SQL injection protection.
- CORS configuration.
- API rate limiting.
- Secure QR onboarding.
- Audit logging.
- Sensitive information protection.
- Secure notification links and redemption codes.

---

## 12. Key End-to-End System Workflows

These workflows define how the microservices cooperate to complete the platform's most important operations.

### 12.1 Customer registration workflow

```text
Customer scans QR
       |
       v
Customer Portal
       |
       v
Identify Business
       |
       v
Customer Registration
       |
       v
OTP Verification
       |
       v
Identity Service creates account
       |
       v
Customer Service creates profile
       |
       v
Associate Customer with Business
       |
       v
Customer Dashboard
```

Expected result:
- A customer account is created.
- Customer profile is stored.
- Business association is established.
- Customer can access the loyalty portal.

### 12.2 Purchase and loyalty workflow

```text
Staff logs into Business Portal
       |
       v
Select Customer
       |
       v
Enter Purchase Details
       |
       v
Purchase Service validates purchase
       |
       v
PurchaseCreated Event
       |
       v
Loyalty Service processes event
       |
       v
Evaluate Loyalty Rules
       |
       v
Award Points / Stamps
       |
       v
Update Loyalty Ledger
       |
       v
Publish LoyaltyUpdated Event
       |
       v
Notify Customer and Update Analytics
```

Expected result:
- Purchase is recorded.
- Eligible loyalty benefits are awarded.
- Customer balance is updated.
- Purchase and loyalty history remain accessible.
- Business analytics are updated asynchronously.

### 12.3 Reward redemption workflow

```text
Customer selects reward
       |
       v
Check eligibility
       |
       v
Create redemption request
       |
       v
Generate unique redemption code
       |
       v
Customer presents code
       |
       v
Staff verifies code
       |
       v
Validate reward and customer
       |
       v
Atomically mark redeemed
       |
       v
Update loyalty balance if applicable
       |
       v
Send confirmation
```

### 12.4 Promotional campaign workflow

```text
Business creates campaign
       |
       v
Configure offer and conditions
       |
       v
Select target audience
       |
       v
Preview eligible customers
       |
       v
Activate / Schedule campaign
       |
       v
Campaign Service identifies recipients
       |
       v
Notification Service sends communication
       |
       v
Track delivery and engagement
       |
       v
Track offer redemptions
       |
       v
Business Analytics
```

---

## 13. Data Model – High-Level Entities

| Entity | Purpose |
|---|---|
| Business | Stores business information |
| User | Stores login identity |
| Role | Defines permissions |
| StaffMember | Associates staff with a business |
| Customer | Stores customer profile |
| CustomerBusiness | Represents customer-business association |
| Purchase | Stores purchase information |
| PurchaseItem | Stores individual purchase items |
| LoyaltyProgram | Defines loyalty program |
| LoyaltyRule | Defines earning and redemption conditions |
| LoyaltyAccount | Stores customer loyalty account |
| LoyaltyTransaction | Maintains points/stamp ledger |
| Reward | Defines available rewards |
| RewardRedemption | Tracks redemption records |
| Campaign | Stores promotional campaigns |
| CampaignAudience | Stores campaign targeting criteria |
| CampaignRedemption | Tracks offer usage |
| Notification | Stores notification records |
| AuditLog | Maintains important activity history |

### Important data design decisions

1. Use UUIDs or another globally unique identifier strategy for entities shared across services.
2. Store monetary values using appropriate decimal precision, never floating-point types.
3. Maintain a separate loyalty transaction ledger rather than relying only on a mutable balance field.
4. Maintain historical records for purchase and reward operations.
5. Use timestamps consistently and store them in UTC.
6. Store business-specific configuration separately from global application configuration.
7. Define foreign references between microservices without creating cross-service database dependencies.

---

## 14. Non-Functional Requirements

| Category | Requirement |
|---|---|
| Performance | Common interactive API requests should target a response time below 500 ms at the 95th percentile under the agreed MVP load |
| Availability | Target 99.5% monthly availability for the initial production deployment |
| Scalability | Services should be independently scalable |
| Security | Enforce authentication, authorization and business data isolation |
| Reliability | Critical purchase and loyalty operations must not produce duplicate transactions |
| Consistency | Use strong transactional consistency within each service and controlled eventual consistency across services |
| Maintainability | Keep services modular and independently testable |
| Observability | Centralized logging, metrics and distributed tracing |
| Accessibility | Responsive, accessible customer and business interfaces |
| Backup | Automated database backups and a tested restoration process |
| Compatibility | Support current major desktop and mobile browsers |

Performance and availability values are initial engineering targets, not claims about achieved production performance.

### Additional reliability requirements

- Idempotent event consumers.
- Retry handling for transient failures.
- Dead-letter queues for unprocessable events.
- Transactional outbox pattern for reliable event publishing.
- API pagination for large datasets.
- Database indexing for frequently queried fields.
- Graceful handling of external notification provider failures.

---

## 15. MVP Scope and Development Priorities

The MVP should focus on making the complete customer loyalty lifecycle work before introducing advanced features.

### Phase 1 – Foundation

- Project structure and repository setup.
- Spring Boot microservices foundation.
- API Gateway.
- Authentication and authorization.
- Business registration.
- Customer registration.
- Business and customer portal foundations.
- PostgreSQL integration.
- Basic business data isolation.

**Deliverable:** Business owners and customers can securely access their respective portals.

### Phase 2 – Customer and Purchase Management

- Customer profiles.
- QR code generation.
- QR-based customer onboarding.
- Customer-business association.
- Staff management.
- Purchase recording.
- Purchase history.
- Purchase validation and cancellation.

**Deliverable:** A café can onboard customers and record purchases.

### Phase 3 – Loyalty Engine

- Loyalty program creation.
- Stamp-based loyalty.
- Points-based loyalty.
- Configurable earning rules.
- Loyalty ledger.
- Customer loyalty dashboard.
- Automatic loyalty calculation.
- Loyalty history.

**Deliverable:** Customers automatically earn and track loyalty benefits.

### Phase 4 – Rewards Management

- Reward catalogue.
- Reward eligibility.
- Redemption code generation.
- Redemption verification.
- Reward redemption history.
- Reward notifications.

**Deliverable:** Customers can unlock and redeem rewards.

### Phase 5 – Campaigns and Notifications

- Campaign creation.
- Offer configuration.
- Basic customer segmentation.
- Campaign scheduling.
- Notification integration.
- Customer communication preferences.
- Campaign redemption tracking.

**Deliverable:** Businesses can engage customers through promotional offers.

### Phase 6 – Analytics and Reporting

- Business dashboard.
- Customer analytics.
- Purchase analytics.
- Loyalty analytics.
- Reward redemption reports.
- Campaign performance reports.
- Date-based filters.

**Deliverable:** Café owners can understand customer engagement and business performance.

### Phase 7 – Production Readiness

- Dockerization.
- CI/CD pipelines.
- AWS deployment.
- Centralized logs.
- Metrics and monitoring.
- Security testing.
- Integration testing.
- Load testing.
- Backup and recovery validation.

**Deliverable:** A deployable, production-oriented GrowLoop MVP.

---

## 16. Features Outside the Initial MVP

To prevent scope creep, the following features should be considered future enhancements.

| Feature | Priority |
|---|---|
| Multiple businesses and multi-tenant onboarding | Future expansion |
| Multiple branches per business | Future |
| POS integration | Future |
| Automated purchase ingestion | Future |
| AI-based customer recommendations | Future |
| Predictive customer churn analysis | Future |
| Advanced customer segmentation | Future |
| WhatsApp Business integration | Future |
| Subscription and billing management | Future |
| Platform administration dashboard | Future |
| Advanced campaign automation | Future |
| Multiple simultaneous loyalty programs | Future |

The architecture should not unnecessarily prevent these capabilities, but they should not delay the first working product.

---

## 17. MVP Acceptance Criteria

The MVP will be considered functionally complete when the following scenarios work end-to-end.

- [ ] A business owner can register and log in.
- [ ] A business owner can configure their business profile.
- [ ] A business-specific QR code can be generated.
- [ ] A customer can scan the QR code and register.
- [ ] The customer is associated with the correct business.
- [ ] Business staff can log in with restricted permissions.
- [ ] Staff can record customer purchases.
- [ ] Duplicate purchase submissions are safely handled.
- [ ] Loyalty points or stamps are awarded according to configured rules.
- [ ] Customers can view their updated loyalty balances.
- [ ] Customers can view their purchase history.
- [ ] Business owners can configure loyalty rules.
- [ ] Business owners can create rewards.
- [ ] Eligible customers can redeem rewards.
- [ ] Redemption codes cannot be reused.
- [ ] Business owners can create promotional campaigns.
- [ ] Customers can view eligible offers.
- [ ] Notifications can be delivered through the selected channel.
- [ ] Business owners can view basic customer and loyalty analytics.
- [ ] Business data is protected from unauthorized access.
- [ ] Automated unit and integration tests cover critical workflows.
- [ ] The application can be deployed using Docker and the selected cloud infrastructure.

---

## 18. Product Success Metrics

GrowLoop should measure whether the platform actually helps businesses improve customer relationships.

| Metric | What it tells us |
|---|---|
| Customer Registration Rate | How effectively the QR onboarding process acquires customers |
| Repeat Purchase Rate | Percentage of customers making repeat purchases |
| Customer Retention Rate | Percentage of customers retained over a defined period |
| Purchase Frequency | How often customers return |
| Average Purchase Value | Average value of recorded purchases |
| Loyalty Redemption Rate | How frequently earned benefits are redeemed |
| Campaign Redemption Rate | How effectively promotions encourage action |
| Customer Reactivation Rate | Percentage of inactive customers who return |

These metrics should have clearly defined formulas, date ranges, and customer eligibility rules before implementation.

---

## 19. Important Product Decisions to Finalize Before Development

| Decision | Recommended MVP choice |
|---|---|
| Business type | Café / Coffee Shop |
| User applications | Two separate portals |
| Customer access | QR-based responsive web application |
| Business access | Authenticated dashboard |
| Customer registration | Mobile number + OTP |
| Purchase recording | Manual staff entry |
| Loyalty mechanism | Points and stamps |
| Loyalty configuration | Business-configurable rules |
| Reward redemption | Unique, verifiable redemption code |
| Customer engagement | Campaigns and notifications |
| Analytics | Business dashboard and reports |
| Architecture | Spring Boot microservices |
| Deployment | Docker + AWS |
| Multi-tenancy | Future-ready data model |

**One decision worth making carefully:** For the MVP, implement one active loyalty program per café, with either points or stamps. Keep the data model flexible enough to support both mechanisms and multiple programs later.

---

## 20. Final Product Definition

### What exactly are we building?

GrowLoop is a two-sided digital customer loyalty and engagement platform.

**For businesses:** A centralized dashboard to manage customers, purchases, loyalty programs, rewards, promotional campaigns, notifications, and customer analytics.

**For customers:** A QR-accessible web application to register with businesses, track loyalty points or stamps, view purchase history, discover offers, and redeem rewards.

**Behind the scenes:** A modular Spring Boot microservices architecture handles authentication, business management, customer management, purchases, loyalty processing, rewards, campaigns, notifications, and analytics.

**The ultimate objective:** Help businesses move away from manual loyalty management and build a structured digital ecosystem that encourages customers to return.

### Suggested development approach

1. First, establish the authentication, business and customer foundations.
2. Build the complete customer onboarding and QR flow.
3. Implement purchase recording and the loyalty engine.
4. Build reward management and redemption.
5. Add campaigns and notifications.
6. Finish with analytics, monitoring and deployment.

This order ensures that every development phase contributes to an actual working product rather than isolated microservices.

**The most important principle:** Build a complete working café loyalty platform first. Then make it scalable into a multi-business SaaS product.

---

You now have the product scope, user journeys, functional requirements, proposed architecture, technology stack, security expectations, and MVP acceptance criteria needed to begin technical design and implementation.

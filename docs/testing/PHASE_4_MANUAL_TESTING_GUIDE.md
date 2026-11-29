# Phase 4 manual testing guide: loyalty engine

This guide takes you through every Phase 4 behaviour by hand, in about 40 minutes. Each step gives what to type and what you should see.

- **Business Portal:** http://localhost:5173
- **Customer Portal:** http://localhost:5174 (a phone-sized window works best)
- **Gateway API:** http://localhost:8080
- **Loyalty Service** (metrics only, never through the Gateway): http://localhost:8085

> Everything runs locally with development settings. No SMS is sent and no real money moves.

---

## 0. Start everything

```bash
nvm use
make infra-up
make run-identity     # each in its own terminal tab, or in the background
make run-business
make run-customer
make run-purchase
make run-loyalty
make run-gateway
make dev-portals
```

Check that all six services are ready. Each line should show `"status":"UP"`:

```bash
for p in 8080 8081 8082 8083 8084 8085; do printf "$p "; curl -s localhost:$p/actuator/health/readiness | grep -o '"status":"UP"' | head -1; done
```

**Helpers for the `curl` steps.** Run these once, in the terminal you will use:

```bash
API=http://localhost:8080
token() { curl -s $API/api/v1/auth/login -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"correct-horse-battery-staple\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])'; }
uuid() { python3 -c 'import uuid; print(uuid.uuid4())'; }
db() { docker exec growloop-postgres-1 psql -U growloop_admin -d loyalty_db -c "$1"; }
```

**The customer sign-in code** is the 6-digit `GROWLOOP_DEV_OTP` value in `.env`:

```bash
grep GROWLOOP_DEV_OTP .env
```

> **"Rate limit exceeded. Retry later."** The Gateway allows 10 sign-ins per minute and **5 new cafés per hour** from one computer. This guide creates 2 cafés. If you hit the limit, wait for the window to reset; that shows the protection works.

## Test data

| Who | Value |
|---|---|
| Café 1 (stamps) | **Stamp Street**, owner `sara.owner@example.com`, staff `sam.staff@example.com` |
| Café 2 (points) | **Point Place**, owner `paul.owner@example.com` |
| Customer of café 1 | **Isha Rao**, mobile `91234 56780` |
| Customer of café 2 | **Kiran Das**, mobile `92345 67801` |
| Password for every staff account | `correct-horse-battery-staple` |

If you repeat the guide, use new emails (for example `sara.owner2@example.com`). Mobile numbers may be reused.

**Set-up for café 1:**
1. Register **Stamp Street** at http://localhost:5173/register.
2. Under **Staff**, add `sam.staff@example.com` as Staff and activate the account (exactly as in the Phase 3 guide).
3. In the Customer Portal, open http://localhost:5174/join/stamp-street and join as **Isha Rao** with `91234 56780`.

---

## Test 1: create a stamp-based program

1. Sign in as `sara.owner@example.com`. The menu now shows **Loyalty**; click it.
   - ✅ "You have no loyalty program yet." with a **Create loyalty program** button.
2. Click **Create loyalty program** and enter:
   - **Program name** `Coffee Club`
   - **Loyalty type** Stamp card
   - **Minimum purchase (₹)** `100`
   - **Stamps for a reward** `5`
3. Click **Preview sample purchases**.
   - ✅ "₹99.00 → below the minimum", "₹100.00 → 1 stamp", "₹250.00 → 1 stamp", "₹520.00 → 1 stamp". The calculation comes from the server.
4. Click **Save**.
   - ✅ Back on **Loyalty**: a **Coffee Club** card marked **DRAFT**, showing "1 stamp per purchase of ₹100.00 or more", reward target "5 stamps", version "1 (draft)".

**Validation checks** (click **Save** each time):

| Enter | Message |
|---|---|
| Empty name | "Enter a program name." |
| Minimum `10.555` | "Enter an amount, for example 100 or 99.50." |
| Stamps for a reward `0` | "Enter a whole number from 1 to 100,000." |
| End date before start date | "The end date must be after the start date." |

## Test 2: activate the program

1. On the Coffee Club card, click **Activate**.
   - ✅ A confirmation appears: "Activate this program? Purchases from now on earn with these rules. Earlier purchases are not awarded."
2. Click **Yes, activate**.
   - ✅ "Program activated." The badge reads **ACTIVE** and the version shows "1, in force since …".

Check it in the database:

```bash
db "select type, status, ever_activated, version_count from loyalty_programs;"
db "select version_number, rule_kind, minimum_purchase_amount, reward_threshold, effective_from, effective_to from program_versions order by created_at desc limit 3;"
```

- ✅ `STAMPS | ACTIVE | t | 1`.
- ✅ Version 1 has an `effective_from` time and an empty `effective_to`.

## Test 3: record a qualifying purchase

Sign in as `sam.staff@example.com`, then go to **Purchases → Record purchase**:
1. Search `Ish` and choose **Isha Rao**.
2. Enter amount `150` and description `Cappuccino`.
3. Click **Review → Confirm and record**.

- ✅ "Purchase recorded."

## Test 4: one stamp is awarded

1. As the owner, open **Customers → Isha Rao**.
   - ✅ The **Loyalty** card shows **1 stamp**, a progress bar at 20%, "Reward target: 5 stamps", and an entry "Stamp earned +1 · balance 1".
2. Through the API:

```bash
OWNER=$(token sara.owner@example.com)
CUSTOMER_ID=<Isha's ID: the last part of the address on her customer page>
curl -s $API/api/v1/loyalty/accounts/$CUSTOMER_ID -H "Authorization: Bearer $OWNER" | python3 -m json.tool
```

- ✅ `"loyaltyType": "STAMPS"`, `"balance": 1`, `"availableBalance": 1`, `"rewardThreshold": 5`.
- ✅ `recentEntries[0]` has `"entryType": "EARN"`, `"delta": 1`, `"accountSequence": 1`, `"sourceType": "PURCHASE"`, and a `"sourceId"` equal to the purchase ID.

**Logs.** In the terminal running `make run-loyalty`, you should see:

```text
… PurchaseEventConsumer : Processed eventId=… eventType=PurchaseCreated aggregateId=<purchaseId> outcome=AWARDED
```

## Tests 5 and 6: progress increases correctly

1. As Sam, record two more purchases for Isha: `120` (Latte) and `99` (Cookie).
2. Open Isha's customer page as the owner.
   - ✅ **2 stamps** and 40%. The ₹99 purchase earned nothing because it is below the ₹100 minimum.

```bash
db "select purchase_id, outcome from purchase_outcomes order by created_at desc limit 3;"
```

- ✅ The latest row is `BELOW_MINIMUM`; the two before it are `AWARDED`.

## Test 7: create a points program in a separate café

The MVP allows **one activated program per café**, so the points program needs its own café.

1. In a private window, register **Point Place** with `paul.owner@example.com`.
2. Go to **Loyalty → Create loyalty program** and enter:
   - name `Bean Points`, type **Points**;
   - **Points per step** `10`, **For every (₹)** `100`;
   - **Minimum purchase (₹)** `0`, **Points for a reward** `100`.
3. **Preview** should show:
   - ✅ ₹99.00 → nothing, ₹100.00 → 10 points, ₹250.00 → 20 points, ₹520.00 → 50 points. Points are always rounded **down**.
4. Click **Save → Activate → Yes, activate**.
5. Join Point Place as **Kiran Das** with `92345 67801` at http://localhost:5174/join/point-place.

## Tests 8 and 9: points calculation

1. As Paul (the owner may record purchases too), record a purchase of `250` for **Kiran Das**.
2. Open **Customers → Kiran Das**.
   - ✅ **20 points**: floor(250 ÷ 100) × 10.
3. Record `99.99`.
   - ✅ Still **20 points**, because floor(0.9999) × 10 = 0. The purchase's outcome is `NOTHING_TO_AWARD`.

## Test 10: duplicate purchase events never award twice

Re-send the most recent `PurchaseCreated` event to Kafka, byte for byte, as a redelivery would:

```bash
make -s purchase-events | grep '"eventType":"PurchaseCreated"' | tail -1 > /tmp/last-purchase.txt
docker compose --env-file .env -f infra/docker/docker-compose.yml exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic growloop.purchase.events.v1 \
  --reader-property parse.key=true --reader-property "key.separator=	" < /tmp/last-purchase.txt
```

The separator is a single **Tab** character between the quotes; in a terminal, press Ctrl-V then Tab.

- ✅ The Loyalty log shows the same `eventId` with `outcome=DUPLICATE`.
- ✅ The balance is unchanged.
- ✅ The ledger still has one entry for that purchase:

```bash
db "select source_id, count(*) from loyalty_ledger where entry_type = 'EARN' group by source_id having count(*) > 1;"   # 0 rows
```

Also in the portal: double-clicking **Confirm and record** creates only one purchase (Phase 3 idempotency), so only one award.

## Tests 11 to 14: cancel a purchase, check the reversal and the final balance

1. As `sara.owner@example.com`, open **Purchases**, click Isha's **₹150.00** purchase, choose **Entered in error**, then **Cancel purchase → Yes, cancel purchase**.
2. Open Isha's customer page.
   - ✅ **1 stamp**.
   - ✅ The newest entry is "Stamp reversed −1 · balance 1".
   - ✅ The earlier "Stamp earned +1" entries are still listed, unchanged.
3. Check the ledger, oldest first:

```bash
db "select entry_type, delta, balance_after, account_sequence, source_id, reason from loyalty_ledger
    where customer_id = '<Isha ID>' order by account_sequence;"
```

- ✅ The first `EARN | 1 | 1 | 1` entry (for the ₹150 purchase) still exists, unchanged (test 12).
- ✅ A new `REVERSAL | -1 | 1 | 3 | <same purchase id> | ENTERED_IN_ERROR` exists (test 13).
- ✅ The final balance is 1 = 1 + 1 − 1 (test 14).
- ✅ The ledger can never be edited:

```bash
db "update loyalty_ledger set delta = 99;"        # ERROR: loyalty_ledger is append-only
```

The service's own database role also gets `permission denied`.

4. Cancel the same purchase again, through the API:

```bash
curl -s $API/api/v1/purchases/<purchase id>/cancel -H "Authorization: Bearer $OWNER" -H "Idempotency-Key: $(uuid)" \
  -H 'Content-Type: application/json' -d '{"reasonCode":"DUPLICATE"}'; echo
```

   - ✅ `PURCHASE_ALREADY_CANCELLED`, and no second reversal.
5. **Business activity:** **Loyalty → All activity** lists "Stamp earned" and "Stamp reversed" for Isha, newest first. Filter **Type = Reversed** to see only the reversal.

**Events published by Loyalty:**

```bash
make loyalty-events
```

- ✅ `LoyaltyAwarded` and `LoyaltyReversed` lines, keyed by Isha's customer ID.
- ✅ Each has `accountSequence` 1, 2, 3 …, `balanceAfter`, `programVersionId`, and `causationId` equal to the purchase event's ID.
- ✅ No names or phone numbers.

## Test 15: the Customer Portal shows the right progress

1. Sign in as Isha at http://localhost:5174/login with `91234 56780` and the code. Wait 30 seconds after the last code request.
2. On **Home**, the Stamp Street card shows the **Coffee Club** stamp card:
   - ✅ **1 / 5 stamps**, one filled circle.
   - ✅ "4 stamps to go until 5 stamps."
3. Tap **Loyalty** in the bottom menu.
   - ✅ "How you earn: 1 stamp for every purchase of ₹100.00 or more."
   - ✅ **Activity** lists "Earned +1 stamp" twice and "Reversed (purchase cancelled) −1 stamp".
4. Sign in as Kiran (Point Place).
   - ✅ **20 points**, with a progress bar at 20% and "80 points to go until 100 points".

## Test 16: customers cannot see other customers' accounts

```bash
OTP=$(grep GROWLOOP_DEV_OTP .env | cut -d= -f2)
REQ=$(curl -s $API/api/v1/auth/customer/otp/request -H 'Content-Type: application/json' -d '{"mobileNumber":"+919234567801"}' | python3 -c 'import sys,json; print(json.load(sys.stdin)["otpRequestId"])')
KIRAN=$(curl -s $API/api/v1/auth/customer/otp/verify -H 'Content-Type: application/json' \
  -d "{\"otpRequestId\":\"$REQ\",\"mobileNumber\":\"+919234567801\",\"otp\":\"$OTP\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])')
curl -s -o /dev/null -w "%{http_code}\n" $API/api/v1/loyalty/accounts/$CUSTOMER_ID -H "Authorization: Bearer $KIRAN"    # 403
curl -s $API/api/v1/loyalty/me -H "Authorization: Bearer $KIRAN"; echo                                                    # Kiran's own 20 points only
curl -s "$API/api/v1/loyalty/me?businessId=<Stamp Street business id>" -H "Authorization: Bearer $KIRAN"; echo            # CUSTOMER_LINK_PENDING
```

- ✅ The first call returns `403`: customers cannot use business endpoints.
- ✅ The second shows only Kiran's own POINTS account.
- ✅ The third returns `409 CUSTOMER_LINK_PENDING`: picking a café the customer did not join reveals nothing.

## Test 17: one café cannot see another café's loyalty data

```bash
PAUL=$(token paul.owner@example.com)
curl -s $API/api/v1/loyalty/accounts/$CUSTOMER_ID -H "Authorization: Bearer $PAUL"; echo     # CUSTOMER_LINK_PENDING (Isha is not Point Place's customer)
curl -s "$API/api/v1/loyalty/ledger?customerId=$CUSTOMER_ID" -H "Authorization: Bearer $PAUL"; echo   # "totalElements":0
curl -s -X POST $API/api/v1/loyalty/programs/<Coffee Club program id>/deactivate -H "Authorization: Bearer $PAUL"; echo   # PROGRAM_NOT_FOUND
curl -s $API/api/v1/loyalty/adjustments -H "Authorization: Bearer $PAUL" -H "Idempotency-Key: $(uuid)" -H 'Content-Type: application/json' \
  -d "{\"customerId\":\"$CUSTOMER_ID\",\"businessId\":\"anything\",\"delta\":5,\"reason\":\"Trying another cafe\"}"; echo    # 400 VALIDATION_ERROR
```

- ✅ Each call is refused as shown in its comment.
- ✅ Signed in as `sam.staff@example.com`, the menu has **no Loyalty** item. `curl -X POST $API/api/v1/loyalty/programs …` with Sam's token returns `403`.

---

## Optional: manual adjustment, reconciliation and failed events

**Adjustment** (owner or manager): on Isha's customer page, under **Adjust balance**, enter `1` and the reason `Missed stamp on Monday`, then click **Post adjustment**.
- ✅ "Adjustment posted. New balance: 2."
- ✅ Entering `-5` gives "This adjustment would make the available balance negative."

**Consistency check:** it runs at Loyalty startup and every hour. Look for this in the Loyalty log:

```text
… ReconciliationJob : Loyalty reconciliation: all accounts match their ledger
```

**Metrics:**

```bash
curl -s localhost:8085/actuator/metrics/growloop.loyalty.events                           # counts by type and outcome
curl -s localhost:8085/actuator/metrics/kafka.consumer.fetch.manager.records.lag.max      # consumer lag
curl -s -o /dev/null -w "%{http_code}\n" localhost:8080/actuator/metrics                  # 404: never exposed through the Gateway
```

**Failed events:**

```bash
make loyalty-dead-letters
```

- Prints purchase events Loyalty could not process, with the error in the record headers. Normally there are none.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| Customer page says "Customer is being set up" / API returns `CUSTOMER_LINK_PENDING` | The new membership has not reached Loyalty yet (normally < 1 s). Check that Customer and Loyalty are both running, then retry. |
| Balance does not change after a purchase | Is the program **ACTIVE**? Was the purchase made **after** activation and above the minimum? Check `db "select outcome from purchase_outcomes order by created_at desc limit 5;"`. |
| "PROGRAM_REPLACEMENT_NOT_SUPPORTED" | The MVP allows one activated program per café. Edit the existing program (it creates a new version) or use another café. |
| "Rate limit exceeded" | Wait for the Gateway window to reset (sign-in: 1 minute; café registration: 1 hour). |
| Nothing in `make loyalty-events` | Loyalty publishes through its outbox: `db "select event_type, status, attempts, last_error from outbox_events order by occurred_at desc limit 5;"`. |

## Resetting test data

- **Easiest:** use new emails and mobile numbers. All data is scoped per café and per customer, so old data never interferes.
- **Full reset (deletes ALL local data for every service):** stop the services, then run `make infra-reset && make infra-up` and start the services again.

## Automated equivalents

```bash
./mvnw -pl services/loyalty-service,services/customer-service -am verify
pnpm --filter @growloop/business-portal test && pnpm --filter @growloop/customer-portal test
set -a; source .env; set +a; pnpm --filter @growloop/business-portal exec playwright test e2e/loyalty.spec.ts
```

# Phase 3 manual testing guide: purchase management

This guide walks you through every Phase 3 behaviour by hand, in about 30 minutes. Each test lists exactly what to type and what you should see.

- **Business Portal** (owners, managers, staff): http://localhost:5173
- **Customer Portal** (customers, mobile-first): http://localhost:5174
- **Gateway** (the only API address browsers and `curl` use): http://localhost:8080

> Everything here runs on your own machine with development settings. No real SMS is sent, and no real money is involved.

---

## 0. Start everything (once)

Open a terminal in the repository folder. Run each `make run-*` in its own terminal tab, or in the background.

```bash
nvm use
make infra-up            # PostgreSQL, Kafka, Redis
make run-identity
make run-business
make run-customer
make run-purchase
make run-gateway
make dev-portals         # both portals: http://localhost:5173 and http://localhost:5174
```

Check that each service is ready. You should see `"status":"UP"` five times:

```bash
for p in 8080 8081 8082 8083 8084; do curl -s localhost:$p/actuator/health/readiness; echo; done
```

**The customer's verification code.** No SMS is sent in development. The code is the 6-digit value of `GROWLOOP_DEV_OTP` in your `.env` file. Find it with:

```bash
grep GROWLOOP_DEV_OTP .env
```

**For the `curl` steps,** load a helper once in the terminal you will use:

```bash
API=http://localhost:8080
token() { curl -s $API/api/v1/auth/login -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"correct-horse-battery-staple\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])'; }
uuid() { python3 -c 'import uuid; print(uuid.uuid4())'; }
```

> **"Rate limit exceeded. Retry later."** The Gateway allows 10 sign-ins per minute and 5 new cafés per hour from one computer. If you see this message, wait a minute (sign-in) or up to an hour (café registration). It means the protection works.

---

## Test data used below

| Who | Name | Email or mobile | Password |
|---|---|---|---|
| Owner of café 1 | Asha Rao | `asha.owner@example.com` | `correct-horse-battery-staple` |
| Manager of café 1 | Vikram Shah | `vikram.manager@example.com` | `correct-horse-battery-staple` |
| Staff of café 1 | Ravi Kumar | `ravi.staff@example.com` | `correct-horse-battery-staple` |
| Customer of café 1 | Meera Iyer | mobile `98123 45678` | code from `.env` |
| Owner of café 2 | Olga Pinto | `olga.owner@example.com` | `correct-horse-battery-staple` |

- Café 1 is **Brew Bay**; café 2 is **Other Beans**.
- **Repeating the guide?** Emails must be new. Add a number, for example `asha.owner2@example.com`. A mobile number can be reused: it is the same customer joining again.

### Set-up A: create café 1 and its team

1. Go to http://localhost:5173/register. Enter **Asha Rao**, `asha.owner@example.com`, the password twice, and café name **Brew Bay**. Click **Create café**.
   - ✅ The dashboard opens and shows **Brew Bay**, role **OWNER**, and a QR code with a join link ending in `/join/brew-bay`.
2. Click **Staff**. Add **Vikram Shah**, `vikram.manager@example.com`, role **Manager**. Then add **Ravi Kumar**, `ravi.staff@example.com`, role **Staff**.
3. For each new team member:
   - click **Activation code** and copy the code (for example `7K2QM-9XRT4`);
   - in a **private window**, open http://localhost:5173/activate and enter their email, the code and the password twice.
   - ✅ "Your account is ready."

### Set-up B: the customer joins café 1

1. In a phone-sized browser window (or your phone, if it can reach your computer), open the join link from the owner's dashboard: http://localhost:5174/join/brew-bay
2. Click **Join with your mobile number**, enter `98123 45678`, then click **Send code**. Type the code from `.env` and click **Verify**.
3. Enter the full name **Meera Iyer**, tick **I accept the terms**, and click **Join**.
   - ✅ You land on **Hi, Meera**, and **Brew Bay** is listed under "Your cafés".

---

## Test 1: staff records a purchase

1. Sign in at http://localhost:5173/login as **`ravi.staff@example.com`**.
   - ✅ Role **STAFF**. The menu shows Overview, Purchases and Customers, but **not** Staff or Settings.
2. Click **Purchases**.
   - ✅ The note "You are seeing today's purchases" appears.
3. Click **Record purchase**. In **Find customer**, type `Mee`.
   - ✅ **Meera Iyer** appears with the number **masked**, for example `*********5678`. Staff never see the full number.
4. Click **Meera Iyer**. Then enter:
   - **Amount (₹)**: `250`
   - **Add item**: name `Cappuccino`, quantity `1`, price `150`
   - **Add item**: name `Brownie`, quantity `1`, price `100`
   - ✅ "Items total: ₹250.00" appears.
5. Click **Review**.
   - ✅ The customer, **₹250.00**, both items, and the note "The date and time are set by the server" are shown.
6. Click **Confirm and record**.
   - ✅ "Purchase recorded. ₹250.00 recorded for **Meera Iyer**."
7. Click **View purchase**.
   - ✅ You see the Purchase ID, Meera Iyer, ₹250.00, the date and time, **Recorded by: You**, and status **Completed**.

**What the server refuses:**

| Enter this and click Review / Confirm | Expected message |
|---|---|
| Amount `10.555` | "Use digits with at most two decimal places." (shown under the field) |
| Amount `250`, one item priced `150` | "The items add up to ₹150.00, but the amount is ₹250.00." |
| Amount `250`, no description, no items | "Add a short description or at least one item." |
| Amount `2000000`, description `Catering` | "The amount exceeds the maximum of 1000000.00 INR." (from the server) |

## Test 2: the purchase appears in the café's history

1. Still signed in as Ravi, open **Purchases**.
   - ✅ The ₹250.00 purchase for **Meera Iyer** is listed, status **Completed**, recorded by **You**.
2. In a private window, sign in as **`asha.owner@example.com`** and open **Purchases**.
   - ✅ The same purchase appears; "Recorded by" shows **Ravi Kumar**.
3. Try the filters as the owner:
   - **Status = Cancelled** → "No purchases match these filters."
   - **From date = tomorrow** → no purchases.
   - **Filter by customer**: type `Mee` and choose Meera → only her purchases.
   - **Sort by = Highest amount** → highest amount first.
4. Open **Customers** → **Meera Iyer**.
   - ✅ The full number `+919812345678` and the **Purchase history** with the ₹250.00 purchase.

## Test 3: the customer sees the purchase

1. In the Customer Portal (http://localhost:5174, signed in as Meera), tap **Purchases** in the bottom menu. You can also tap **Your purchases** under Brew Bay.
   - ✅ **₹250.00**, "1 × Cappuccino, 1 × Brownie", the date and time, and **Completed**.
   - ✅ There is **no** button to record or cancel purchases.
2. Optional: sign out, then sign back in at http://localhost:5174/login with `98123 45678` and the code. Wait **30 seconds** after the last code request, because a newer request within 30 s is suppressed.
   - ✅ The same history appears.

## Test 4: a duplicate submission is prevented

**In the portal:**
1. As Ravi, record a purchase for Meera: amount `120`, description `Cold coffee`.
2. On **Review**, double-click **Confirm and record** quickly.
   - ✅ The button turns into "Recording…" after the first click, and only **one** ₹120.00 purchase appears in **Purchases**.

**Directly against the API, simulating a network retry with the same Idempotency-Key:**

```bash
STAFF=$(token ravi.staff@example.com)
CUSTOMER_ID=<paste Meera's ID: open Customers → Meera Iyer, it is the last part of the page address>
KEY=$(uuid)
for i in 1 2; do
  curl -s -i $API/api/v1/purchases -H "Authorization: Bearer $STAFF" -H "Idempotency-Key: $KEY" -H 'Content-Type: application/json' \
    -d "{\"customerId\":\"$CUSTOMER_ID\",\"currency\":\"INR\",\"amount\":\"80.00\",\"description\":\"Masala chai\"}" \
    | grep -iE '^HTTP|idempotent-replayed|"purchaseId"' | head -3; echo ---
done
```

Expected result:
- ✅ Both responses are `HTTP/1.1 201` with the **same** `purchaseId`.
- ✅ The **second** response also has `Idempotent-Replayed: true`.
- ✅ **Purchases** shows only **one** ₹80.00 purchase.

Now reuse the same key with a **different** amount:

```bash
curl -s $API/api/v1/purchases -H "Authorization: Bearer $STAFF" -H "Idempotency-Key: $KEY" -H 'Content-Type: application/json' \
  -d "{\"customerId\":\"$CUSTOMER_ID\",\"currency\":\"INR\",\"amount\":\"81.00\",\"description\":\"Masala chai\"}"; echo
```

- ✅ `422` with `"code":"IDEMPOTENCY_KEY_REUSED"`. Nothing new is created.

## Test 5: staff cannot cancel a purchase

1. As Ravi, open the ₹250.00 purchase (**Purchases** → click its date).
   - ✅ There is **no** "Cancel purchase" section.
2. Try it through the API anyway. First copy the Purchase ID from the details page:

```bash
PURCHASE_ID=<paste the Purchase ID>
curl -s $API/api/v1/purchases/$PURCHASE_ID/cancel -H "Authorization: Bearer $STAFF" -H "Idempotency-Key: $(uuid)" \
  -H 'Content-Type: application/json' -d '{"reasonCode":"ENTERED_IN_ERROR"}'; echo
```

- ✅ `403` with `"code":"ACCESS_DENIED"`. The purchase stays **Completed**.

## Test 6: the owner can cancel a purchase

1. As **Asha** (owner), open the ₹250.00 purchase.
2. Under **Cancel purchase**, notice that the button stays disabled until you choose a reason. Choose **Entered in error**.
3. Click **Cancel purchase**.
   - ✅ A confirmation appears: "Cancel this ₹250.00 purchase? This cannot be undone."
4. Click **Keep purchase** first: nothing changes. Then click **Cancel purchase** → **Yes, cancel purchase**.
   - ✅ The status becomes **Cancelled**.
   - ✅ A **Cancellation** box shows the time, **Cancelled by: You** and **Reason: Entered in error**.
   - ✅ The cancel action disappears.
5. Try **Other** as the reason on another purchase without writing a note.
   - ✅ The button stays disabled until the note has at least 5 characters.

## Test 7: a manager can cancel a purchase

1. Sign in as **`vikram.manager@example.com`** and open the ₹120.00 "Cold coffee" purchase.
2. Choose **Other (explain)**, write the note `Customer changed the order`, click **Cancel purchase**, then **Yes, cancel purchase**.
   - ✅ The status becomes **Cancelled**, with the reason and the note shown.
3. Try to cancel it again as the owner, through the API:

```bash
OWNER=$(token asha.owner@example.com)
curl -s $API/api/v1/purchases/<the ₹120 purchase ID>/cancel -H "Authorization: Bearer $OWNER" -H "Idempotency-Key: $(uuid)" \
  -H 'Content-Type: application/json' -d '{"reasonCode":"DUPLICATE"}'; echo
```

- ✅ `409` with `"code":"PURCHASE_ALREADY_CANCELLED"`. A purchase is cancelled only once.

## Test 8: cancelled purchases stay in history

1. As the owner, open **Purchases** and set **Status = Cancelled**.
   - ✅ Both cancelled purchases are listed, with their **original amounts**. Nothing was deleted.
2. Set **Status = All**.
   - ✅ Completed and cancelled purchases appear together.
3. In the Customer Portal, open Meera's **Purchases**.
   - ✅ The cancelled purchases are still listed, struck through and marked **Cancelled**.
4. Optional, in the database:

```bash
docker exec growloop-postgres-1 psql -U growloop_admin -d purchase_db -c \
  "select status, count(*), sum(amount) from purchases group by status;"
```

- ✅ Cancelled rows still exist with their amounts. The database also refuses deletion: `delete from purchases` fails with "purchases are never deleted".

## Test 9: purchase events are published

Every recorded and cancelled purchase is published to Kafka through the outbox:

```bash
make purchase-events
```

- ✅ One line per event, in the form `<customerId>  {"eventId":…,"eventType":"PurchaseCreated",…}`.
- ✅ A later line has `"eventType":"PurchaseCancelled"` for the cancelled purchases.
- ✅ **The key is the customer's ID**; it is the same for all of Meera's purchases.
- ✅ Each event carries `eventVersion` 1, `producer` "purchase-service", `businessId` and `correlationId`. The payload has `purchaseId`, `customerId`, `businessId`, `amount` ("250.00"), `currency` "INR", `status`, `purchasedAt` and `recordedBy`; cancellation events have `reasonCode`, `cancelledAt` and `cancelledBy`.
- ✅ **No** names, phone numbers, item names, descriptions or cancellation notes appear in any event.

## Test 10: cross-business access is rejected

1. Create café 2: in a private window, register **Olga Pinto** / `olga.owner@example.com` / café **Other Beans** at http://localhost:5173/register.
2. As Olga, open **Purchases**.
   - ✅ "No purchases match these filters." Brew Bay's purchases are invisible.
3. As Olga, paste Brew Bay's ₹250.00 purchase into the address bar: `http://localhost:5173/app/purchases/<PURCHASE_ID>`.
   - ✅ "This purchase does not exist in this café."
4. As Olga, open **Customers** and search `Mee`.
   - ✅ "No customers of this café match", because Meera has not joined Other Beans.
5. Through the API:

```bash
OLGA=$(token olga.owner@example.com)
curl -s -o /dev/null -w "%{http_code}\n" $API/api/v1/purchases/$PURCHASE_ID -H "Authorization: Bearer $OLGA"   # 404
curl -s $API/api/v1/purchases -H "Authorization: Bearer $OLGA"; echo                                              # totalElements 0
curl -s $API/api/v1/purchases -H "Authorization: Bearer $OLGA" -H "Idempotency-Key: $(uuid)" -H 'Content-Type: application/json' \
  -d "{\"customerId\":\"$CUSTOMER_ID\",\"currency\":\"INR\",\"amount\":\"10.00\",\"description\":\"x\"}"; echo
```

- ✅ The first call returns `404`.
- ✅ The second returns `"totalElements":0`.
- ✅ The third returns `409` with `"code":"CUSTOMER_LINK_PENDING"`. Olga's café cannot record a purchase for another café's customer, and the answer does not reveal that the customer exists elsewhere.

6. A `businessId` sent in the body is rejected outright:

```bash
curl -s $API/api/v1/purchases -H "Authorization: Bearer $OLGA" -H "Idempotency-Key: $(uuid)" -H 'Content-Type: application/json' \
  -d "{\"customerId\":\"$CUSTOMER_ID\",\"businessId\":\"anything\",\"currency\":\"INR\",\"amount\":\"10.00\",\"description\":\"x\"}"; echo
```

- ✅ `400` with `"code":"VALIDATION_ERROR"`. The café always comes from the signed-in user's token.

---

## Automated equivalents

```bash
./mvnw -pl services/purchase-service,services/customer-service -am verify   # unit + Testcontainers integration tests
pnpm --filter @growloop/business-portal test && pnpm --filter @growloop/customer-portal test
set -a; source .env; set +a; pnpm --filter @growloop/business-portal exec playwright test e2e/purchases.spec.ts   # Tests 1–8 and 10 end to end
```

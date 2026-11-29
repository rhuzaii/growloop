# Phase 5 manual testing guide: rewards and redemption

This guide takes you through every Phase 5 behaviour by hand, in about 60 minutes. Each step says what to do and what you should see (✅).

- **Business Portal:** http://localhost:5173
- **Customer Portal:** http://localhost:5174 (a phone-sized window works best)
- **Gateway API:** http://localhost:8080
- **Rewards Service** (metrics only, never through the Gateway): http://localhost:8086
- **Loyalty Service** (metrics only): http://localhost:8085

> Everything runs locally with development settings. No SMS is sent and no real money moves. A reward is only ever given at the counter by café staff; GrowLoop records it.

---

## 0. Start everything

Phase 5 adds four settings to `.env`:
- `REWARDS_SERVICE_CLIENT_SECRET` and its SHA-256 (Rewards' login to call Loyalty);
- `REDEMPTION_CODE_PEPPER` (the secret key for code hashing);
- `LOYALTY_INTERNAL_URI`.

`make env` adds missing keys and never changes existing values.

```bash
nvm use
make env
make infra-up
```

Start each service in its own terminal tab, **Identity first**:

```bash
make run-identity
make run-business
make run-customer
make run-purchase
make run-loyalty
make run-rewards
make run-gateway
make dev-portals
```

Check that all seven services are ready. Each line should show `"status":"UP"`:

```bash
for p in 8080 8081 8082 8083 8084 8085 8086; do printf "$p "; curl -s localhost:$p/actuator/health/readiness | grep -o '"status":"UP"' | head -1; done
```

> **Restarting Identity?** Without `JWT_PRIVATE_KEY_PATH` in `.env`, Identity creates a new signing key at every start. Services started before it keep the old key and answer `401` to every new sign-in. **After restarting Identity, restart all other services too.**

**Helpers for the `curl` steps.** Run these once, in the terminal you will use:

```bash
API=http://localhost:8080
token() { curl -s $API/api/v1/auth/login -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"correct-horse-battery-staple\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])'; }
uuid() { python3 -c 'import uuid; print(uuid.uuid4())'; }
rdb() { docker exec growloop-postgres-1 psql -U growloop_admin -d rewards_db -c "$1"; }
ldb() { docker exec growloop-postgres-1 psql -U growloop_admin -d loyalty_db -c "$1"; }
```

**The customer sign-in code** is the 6-digit `GROWLOOP_DEV_OTP` value in `.env`:

```bash
grep GROWLOOP_DEV_OTP .env
```

> **"Rate limit exceeded. Retry later."** The Gateway allows **5 new cafés per hour** from one computer. This guide creates 2. If you hit the limit, wait for the window to reset; that shows the protection works.

## Test data

| Who | Value |
|---|---|
| Café 1 (stamps) | **Bean Corner**, owner `priya.owner@example.com`, staff `sam.staff@example.com` |
| Café 2 (points) | **Brew Lane**, owner `omar.owner@example.com` |
| Customer of café 1 | **Rahul Sharma**, mobile `93456 78901` |
| Password for every staff account | `correct-horse-battery-staple` |

If you repeat the guide, use new emails (for example `priya.owner2@example.com`). Mobile numbers may be reused.

**Set-up for café 1 (as in the Phase 4 guide):**
1. Register **Bean Corner** at http://localhost:5173/register.
2. Under **Staff**, add `sam.staff@example.com` as Staff and activate the account.
3. Under **Loyalty**, create and activate a stamp program:
   - **Program name** `Coffee Club`;
   - **Minimum purchase (₹)** `100`;
   - **Stamps for a reward** `5`.
4. In the Customer Portal, open http://localhost:5174/join/bean-corner and join as **Rahul Sharma** with `93456 78901`.

**Set-up for café 2:**
1. Register **Brew Lane**.
2. Create and activate a **Points** program:
   - **Program name** `Bean Points`;
   - **Points per step** `10`;
   - **For every (₹)** `100`;
   - **Minimum purchase (₹)** `0`;
   - **Points for a reward** `100`.

---

## Test 1: owner creates a free-coffee reward

1. Sign in as `priya.owner@example.com`. The menu now shows **Redeem** and **Rewards**; click **Rewards**.
   - ✅ "No rewards yet. Create one, for example a free coffee for 5 stamps."
2. Click **Create reward** and enter:
   - **Reward name** `Free Cappuccino`
   - **Description** `One regular cappuccino`
   - **Category** `Drinks`
   - **Reward type** Free item
   - **Stamps needed** `5`
   - Leave the limits and dates empty.
   - ✅ The **Summary** box says "Free Cappuccino: Free item for 5 stamps."
   - ✅ The hint says "Your program uses stamps". The loyalty type always comes from the café's program; you cannot pick points here.
3. Click **Save**.
   - ✅ Back on **Rewards**, a card **Free Cappuccino** with a **DRAFT** badge, "Costs 5 stamps", "Per customer: No limit", "Available: Always".

**Database check.** Version 1 is a draft (not yet in force):

```bash
rdb "select r.status, v.version_number, v.required_balance, v.effective_from from rewards r join reward_versions v on v.id = r.current_version_id;"
```
✅ `DRAFT | 1 | 5 |` (empty `effective_from`).

## Test 2: owner creates a points-based reward

Rewards use the café's own program type, so the points reward goes in **Brew Lane**.

1. Sign in as `omar.owner@example.com` → **Rewards** → **Create reward**:
   - **Reward name** `₹50 off`
   - **Reward type** Fixed discount in ₹
   - **Discount (₹)** `50`
   - **Points needed** `100`
2. Click **Save**.
   - ✅ The card shows "₹50.00 off" and "Costs 100 points".

**Wrong type is refused (API).** The program uses points, so a stamps reward is rejected:

```bash
OMAR=$(token omar.owner@example.com)
curl -s $API/api/v1/rewards -H "Authorization: Bearer $OMAR" -H 'Content-Type: application/json' \
  -d '{"name":"Free tea","rewardType":"FREE_ITEM","loyaltyType":"STAMPS","requiredBalance":5}'
```
✅ `422` with `"code":"LOYALTY_TYPE_MISMATCH"` and "Your loyalty program uses POINTS; the reward must use the same type."

## Test 3: owner configures eligibility

Eligibility comes **only** from the reward's configuration and is checked by the server:
- the requirement (stamps or points);
- availability dates;
- a limit per customer;
- a total limit.

1. In **Bean Corner**, click **Edit draft** on **Free Cappuccino** and set **Limit per customer** to `2`. Click **Save**.
   - ✅ "Per customer: At most 2".
2. Try an invalid configuration: **Edit draft**, set **Limit per customer** `5` and **Total limit** `2`.
   - ✅ "The total limit cannot be lower than the per-customer limit." Nothing is saved.
   - Clear **Total limit** and click **Cancel**.
3. **The server checks too.** A client cannot send a business or a status:

```bash
PRIYA=$(token priya.owner@example.com)
curl -s $API/api/v1/rewards -H "Authorization: Bearer $PRIYA" -H 'Content-Type: application/json' \
  -d '{"name":"Hack","rewardType":"FREE_ITEM","loyaltyType":"STAMPS","requiredBalance":1,"status":"ACTIVE"}'
```
✅ `400` `"code":"VALIDATION_ERROR"`.

## Test 4: owner activates the reward

1. On **Free Cappuccino**, click **Activate**.
   - ✅ A confirmation appears: "Activate this reward? Customers who reach the requirement from now on unlock it and can redeem it."
2. Click **Yes, activate**.
   - ✅ "Reward activated. Customers can now unlock and redeem it."
   - ✅ The badge says **ACTIVE**.
3. **Edit after activation** creates a new version. Click **Change (new version)**.
   - ✅ The form says "Saving creates version 2…".
   - Click **Cancel**; there is no need to save.
4. Also activate **₹50 off** in Brew Lane.

**Database check.** Version 1 is now in force and can never be changed:

```bash
rdb "select status, ever_activated from rewards;"
rdb "update reward_versions set required_balance = 1 where version_number = 1;"
```
✅ The first query shows `ACTIVE | t`. The second fails with "reward version … is immutable once in force".

## Test 5: customer earns enough loyalty progress

1. Sign in to the Business Portal as `sam.staff@example.com` (staff). Record **five** purchases of `₹150` for **Rahul Sharma** (**Purchases → Record purchase**).
2. As Priya, open **Customers → Rahul Sharma**.
   - ✅ The loyalty card shows **5 stamps**.

```bash
SAM=$(token sam.staff@example.com)
CUSTOMER=<Rahul's customerId, from the address bar on his customer page>
curl -s $API/api/v1/loyalty/accounts/$CUSTOMER -H "Authorization: Bearer $SAM" | python3 -m json.tool | head -12
```
✅ `"balance": 5`, `"heldBalance": 0`, `"availableBalance": 5`.

## Test 6: the reward becomes unlocked

When the 5th stamp arrives, Rewards sees the balance cross 5 and records **one** unlock for this reward.

```bash
rdb "select status, account_sequence, balance_at_unlock from reward_unlocks;"
make rewards-events
```
✅ One row: `AVAILABLE | 5 | 5`.

✅ One `RewardUnlocked` event, keyed by the customer ID, with:
- `"rewardId"` (the Free Cappuccino);
- `"requiredBalance":5`, `"balanceAtUnlock":5`, `"accountSequence":5`.

It holds no name, phone number or code.

**Expected log (Rewards):**
```
Reward unlocked unlockId=… rewardId=… accountSequence=5
Processed eventId=… eventType=LoyaltyAwarded outcome=UNLOCKED_1
```

## Test 7: customer sees the reward in the wallet

1. Open http://localhost:5174/login and sign in with `93456 78901` and the development code.
2. The menu shows **Rewards** and **Alerts**. **Alerts** shows a badge with **1**.
   - ✅ Open **Alerts**: "You unlocked Free Cappuccino!"
3. Open **Rewards**.
   - ✅ **Available rewards:** "Free Cappuccino", "Free item · 5 stamps", "You can redeem this now".
   - ✅ **My rewards:** "Free Cappuccino", status **Unlocked**.
   - ✅ The filter buttons **All / Unlocked / Redeemed / Expired** change the list.

## Test 8: customer starts a redemption

1. Tap **Free Cappuccino**.
   - ✅ The detail page shows "Free item", "Costs: 5 stamps", "You have: 5 stamps", "Limit: 2 per customer (you have used 0)", a full progress bar, the instructions, and a **Redeem** button.
2. Tap **Redeem**.

**What happens:**
1. Rewards records the redemption as `RESERVING`.
2. It asks Loyalty to **hold** 5 stamps.
3. Only after Loyalty confirms the hold does it issue a code (`ISSUED`).

```bash
ldb "select status, amount from loyalty_holds order by created_at desc limit 1;"
curl -s $API/api/v1/loyalty/accounts/$CUSTOMER -H "Authorization: Bearer $SAM" | grep -o '"heldBalance":[0-9]*\|"availableBalance":[0-9]*'
```
✅ `HELD | 5`. `heldBalance` is 5 and `availableBalance` is 0. The **balance** is still 5: nothing is debited yet.

## Test 9: customer receives an eight-character code

✅ The page shows:
- a code like **`7K3M-Q9TX`** (8 characters, letters and digits, never I, L, O or U);
- a QR code;
- **"Expires in 14:59"**, counting down;
- the three steps "Show this code to the staff…";
- a **Cancel** button.

✅ There is **no** "mark as redeemed" button: only staff can complete a redemption.

**The code is never stored.** Only its keyed hash is stored. Check that the code you see does not appear anywhere:

```bash
CODE=7K3MQ9TX   # your code without the hyphen
rdb "select count(*) from redemptions r where r::text like '%$CODE%';"
rdb "select length(code_lookup) from redemptions order by created_at desc limit 1;"
```
✅ `0` matches; the stored lookup is a 64-character hash. In the Rewards terminal, search for the code: it never appears. Log lines carry only IDs, for example `Redemption transition redemptionId=… from=RESERVING to=ISSUED`.

## Test 10: staff verify the code

1. Sign in to the Business Portal as `sam.staff@example.com`. Staff see **Redeem** but not **Rewards**.
2. Click **Redeem**, type the customer's code (lower case and without the hyphen also work) and click **Check code**.
   - ✅ "Code is valid. Confirm that this is the right customer and reward."
   - ✅ **Customer** "Rahul Sharma", **Reward** "Free Cappuccino", **Give** "Free item", **Uses** "5 stamps".
   - ✅ "Confirm within 120 seconds", counting down. This is the 2-minute verification proof, which works only for **you**, at **this** café.
3. **Checking changes nothing:**

```bash
rdb "select status from redemptions order by created_at desc limit 1;"
```
✅ Still `ISSUED`.

## Test 11: staff complete the redemption

1. Click **Confirm redemption**.
   - ✅ The button changes to "Redeeming…" and cannot be clicked again.
   - ✅ Then: "Redeemed at … You can now give the reward to the customer."
2. On the customer's phone, the code page changes within a few seconds.
   - ✅ "Enjoy! Redeemed …". The code disappears.

**Expected logs:**
```
Redemption transition redemptionId=… from=ISSUED to=REDEEMING actor=STAFF reason=STAFF_CONFIRMED
Loyalty call action=consume id=… result=OK code=null
Redemption transition redemptionId=… from=REDEEMING to=REDEEMED actor=STAFF reason=DEBIT_CONFIRMED
```
In Loyalty: `Hold consumed holdId=… ledgerEntryId=… amount=5`.

## Test 12: the loyalty balance is debited

```bash
curl -s "$API/api/v1/loyalty/accounts/$CUSTOMER/transactions?sort=createdAt,asc" -H "Authorization: Bearer $PRIYA" \
  | python3 -c 'import sys,json; [print(e["entryType"], e["delta"], e["balanceAfter"]) for e in json.load(sys.stdin)["items"]]'
ldb "select status from loyalty_holds order by created_at desc limit 1;"
make loyalty-events | grep LoyaltyRedeemed
```
✅ Five `EARN 1` lines and then **one** `REDEEM -5 0`. The hold is `CONSUMED`.

✅ One `LoyaltyRedeemed` event with:
- `"delta":-5`;
- `"sourceType":"REDEMPTION_HOLD"`;
- `"sourceId"` equal to the redemption ID.

In the Customer Portal, **Loyalty → Activity** shows "Redeemed −5 stamps".

## Test 13: the redeemed reward changes to REDEEMED

1. Customer Portal → **Rewards**.
   - ✅ **My rewards**, filter **Redeemed**: Free Cappuccino, **Redeemed**.
   - ✅ **Redemption history:** Free Cappuccino, **Redeemed**.
2. Business Portal (as Priya) → **Rewards → Redemption history**.
   - ✅ One row: Rahul Sharma, Free Cappuccino (5 stamps), **Redeemed**.
3. Click **Details**.
   - ✅ The history shows:
     - "Reserving · Customer · REQUESTED";
     - "Reserving → Code issued · Customer · HOLD_CONFIRMED";
     - "Code issued → Processing · Staff · STAFF_CONFIRMED";
     - "Processing → Redeemed · Staff · DEBIT_CONFIRMED".

```bash
make rewards-events | grep -o '"eventType":"[A-Za-z]*"'
```
✅ `RewardUnlocked`, `RewardRedemptionRequested`, `RewardRedeemed`. `RewardRedeemed` carries `"amount":5`, `"redeemedBy"` (Sam's ID) and the `"ledgerEntryId"` of the debit.

## Test 14: expired codes are rejected

Codes expire after 15 minutes. You can wait 15 minutes, or make the code expire now by moving its expiry into the past (local testing only).

1. Give Rahul 5 more stamps: Sam records five more `₹150` purchases. The reward unlocks again, because the balance crossed 5 upwards.
2. In the Customer Portal, open Free Cappuccino and tap **Redeem**. Note the code.
3. Make it expire:

```bash
rdb "update redemptions set expires_at = now() - interval '1 second' where status = 'ISSUED';"
```

4. Within 30 seconds the expiry job releases the hold.
   - ✅ The customer page says "Code expired … Your stamps or points have been returned".
   - ✅ **Alerts** shows "Your code for Free Cappuccino expired. Your balance was returned."
5. Staff type the old code on **Redeem**.
   - ✅ "This code has expired. Ask the customer to request the reward again."

```bash
rdb "select status, release_target from redemptions order by created_at desc limit 1;"
ldb "select status from loyalty_holds order by created_at desc limit 1;"
```
✅ `EXPIRED | EXPIRED` and `RELEASED`. Rahul's `availableBalance` is back to 5.

## Test 15: duplicate redemption attempts are rejected

1. **Two open codes for one reward.** In the Customer Portal, tap **Redeem** on Free Cappuccino. Then, through the API, try a second request:

```bash
RAHUL=<a customer access token: sign in through the API as in the Phase 2 guide, or copy it from the portal's network tab>
REWARD=<the Free Cappuccino rewardId>
curl -s -X POST $API/api/v1/rewards/$REWARD/redemptions -H "Authorization: Bearer $RAHUL" -H "Idempotency-Key: $(uuid)"
```
✅ `409` `"code":"REDEMPTION_ALREADY_OPEN"`.

2. **The same request twice (network retry).** Repeat a request with the **same** `Idempotency-Key`:
   - ✅ It returns the **same** `redemptionId` with `Idempotent-Replayed: true`, never a second redemption.
   - ✅ The code in the replay is **new**: codes are never stored, so the earlier one stops working.
3. **Redeem twice.** Staff verify and confirm the code. Then type the same code again.
   - ✅ "This reward has already been redeemed." (`409 REDEMPTION_ALREADY_REDEEMED`).
4. **Per-customer limit.** Rahul has now redeemed Free Cappuccino twice; the limit is 2.
   - ✅ The reward shows "Redemption limit reached".
   - ✅ An API request returns `409 REWARD_LIMIT_REACHED`.

```bash
ldb "select count(*) from loyalty_ledger where entry_type = 'REDEEM';"
```
✅ Exactly one REDEEM entry per redeemed redemption, never more.

## Test 16: another business cannot verify the code

1. In the Customer Portal, cancel any open code. Then, as Priya, raise **Limit per customer** to `5`: click **Change (new version)** and **Save as new version**. Give Rahul 5 more stamps and tap **Redeem** to get a new code.
2. Sign in to the Business Portal as `omar.owner@example.com` (**Brew Lane**), open **Redeem** and type Rahul's code.
   - ✅ "This code is not valid at this café." It is exactly what an unknown code shows; nothing about the customer is revealed.
3. **Bound to the staff member.** As Sam, check the code (do **not** confirm). Copy the `verificationToken` from the browser's network tab (`POST …/verify` response) and try to use it as Priya:

```bash
curl -s -X POST $API/api/v1/rewards/redemptions/<redemptionId>/redeem -H "Authorization: Bearer $PRIYA" \
  -H "Idempotency-Key: $(uuid)" -H 'Content-Type: application/json' -d '{"verificationToken":"<Sam’s token>"}'
```
✅ `409` `"code":"VERIFICATION_PROOF_INVALID"`. The proof works only for the staff member who checked the code, at their café, for 2 minutes.

4. **Too many wrong codes.** At Brew Lane, check `ZZZZ-ZZZZ` (an invalid code) 21 times in a row (any wrong 8-character code works).
   - ✅ From the 22nd attempt: "Too many invalid codes were entered at this café. Try again in a few minutes." (`429 VERIFICATION_RATE_LIMITED`, `Retry-After: 300`).
   - ✅ Bean Corner is not affected.
   - ✅ `rdb "select action from audit_log where action = 'SECURITY_VERIFY_BRUTE_FORCE';"` shows the alert.

## Test 17: the recovery worker handles a failed redemption

**A. Loyalty unavailable while staff confirm**
1. Rahul has an open code (from Test 16). Sam checks it on **Redeem**.
2. **Stop the Loyalty Service** (Ctrl-C in its terminal).
3. Sam clicks **Confirm redemption**.
   - ✅ "Redemption processing. Do not hand over the reward yet; this usually takes a few seconds." The reward is **not** marked redeemed.

```bash
rdb "select status, attempts, next_attempt_at from redemptions order by created_at desc limit 1;"
```
✅ `REDEEMING`. `attempts` grows while Loyalty is down. The status never becomes REDEEMED without Loyalty's confirmation.

4. **Start Loyalty again** (`make run-loyalty`).
   - ✅ Within about a minute (retries back off from 5 seconds up to 5 minutes), Sam's screen changes to "Redeemed… You can now give the reward". The customer sees "Enjoy! Redeemed".

```bash
rdb "select action, result from recovery_attempts order by at;"
ldb "select count(*) from loyalty_ledger where entry_type = 'REDEEM' and source_id = '<redemptionId>';"
```
✅ The recovery history shows the attempts that found Loyalty unavailable (`UNKNOWN`), then `FINISH | RECOVERY_DEBIT_CONFIRMED`. Exactly **1** REDEEM entry: no double debit.

**Expected log (Rewards):** `Recovery redemptionId=… status=REDEEMING action=CONSUME result=UNKNOWN`, then `… action=FINISH result=RECOVERY_DEBIT_CONFIRMED`.

**B. Loyalty unavailable while the customer requests**
1. Give Rahul 5 more stamps. Stop Loyalty. In the Customer Portal, tap **Redeem**.
   - ✅ "Getting your code ready… Reserving your stamps or points". No code is shown, and nothing is assumed.
2. Start Loyalty.
   - ✅ Within about a minute the page shows "Ready to show at the counter" with a **Show my code** button.
   - Tap it; a code appears. Because codes are never stored, a new code is generated.

If a reservation still has not succeeded after 15 minutes, the worker releases it (so a late hold can never succeed) and marks it **Could not be reserved**. Nothing is used from the balance.

**Metrics** (service port only, never through the Gateway):
```bash
curl -s localhost:8086/actuator/metrics/growloop.rewards.recovery.attempts
curl -s "localhost:8086/actuator/metrics/growloop.rewards.redemptions.open?tag=status:REDEEMING"
curl -s localhost:8080/actuator/metrics   # → 404: the Gateway never exposes it
```

## Test 18: redemption history remains available

1. As Priya, **deactivate** Free Cappuccino, then **archive** it.
   - ✅ Customers no longer see it under **Available rewards**.
   - ✅ **Redemption history** and every **Details** page still show the redemptions, with the reward name and version they used.
2. Rewards are never deleted, and redemption history cannot be removed:

```bash
rdb "delete from redemptions;"
rdb "delete from redemption_transitions;"
```
✅ Both fail: "redemptions are never deleted" and "redemption_transitions is append-only".

3. **Configuration history:** on the archived reward, open **Configuration history**.
   - ✅ Every version with its rule and dates.

---

## Optional checks

- **Customer isolation:** sign in to the Customer Portal as a different customer of Bean Corner.
  - ✅ Rahul's redemptions are not visible. A direct `GET /api/v1/rewards/me/redemptions/<Rahul's redemptionId>` returns `404 REDEMPTION_NOT_FOUND`.
- **Roles:**
  - ✅ Staff calling `GET /api/v1/rewards/redemptions` (the business history) or `POST /api/v1/rewards` get `403`.
  - ✅ A customer calling `POST /api/v1/rewards/redemptions/verify` gets `403`.
- **Reconciliation (Loyalty):** at startup and hourly, Loyalty checks that `held_total` matches the open holds.
  - ✅ The log says "Loyalty reconciliation: all accounts match their ledger and open holds".
  - ✅ Holds older than 24 hours are logged as `STALE_HOLDS`, never released automatically.
- **Dead letters:** `make rewards-dead-letters` prints loyalty events that Rewards (or Customer) could not process.

## Troubleshooting

| What you see | Why | What to do |
|---|---|---|
| `401` on every request after restarting Identity | The development signing key changed | Restart all other services (or set `JWT_PRIVATE_KEY_PATH`) |
| `503 SERVICE_UNAVAILABLE` when creating or activating a reward | Rewards could not reach Loyalty to check the program type | Start the Loyalty Service; check `LOYALTY_INTERNAL_URI` in `.env` |
| `422 NO_LOYALTY_PROGRAM` when activating a reward | The café has never activated a loyalty program | Activate a program under **Loyalty** first |
| `409 CUSTOMER_LINK_PENDING` right after joining | Rewards has not seen the membership event yet | Wait a second and retry; the portals retry automatically |
| The wallet stays empty after the 5th stamp | The reward was activated after the balance was already 5 | By design: there is no retroactive unlock (P-20). The catalogue still shows "You can redeem this now" |
| `404 REDEMPTION_CODE_INVALID` for a code the customer shows | The code is from another café, or it was replaced (**Show my code** or a replayed request makes a new one) | Ask the customer to open the code page again |
| Staff screen stays on "Redemption processing" | Loyalty is down or slow | Do not hand over the reward. Start Loyalty; recovery completes it |
| A redemption shows **Needs review** | Loyalty answered something the protocol makes impossible (for example the hold was released) | Do not hand over the reward. Check `recovery_attempts` and `audit_log` (`REDEMPTION_NEEDS_REVIEW`) |
| Rewards refuses to start: "REDEMPTION_CODE_PEPPER is required" | `.env` is missing the Phase 5 keys | Run `make env`, then `make run-rewards` |
| `429` on registration or sign-in | Gateway rate limits | Wait for the window to reset |

## Resetting test data

- **Simplest:** repeat the guide with new owner emails. Café slugs come from the names, so also choose new café names.
- **Start completely fresh** (deletes **all** local data in every service): `make infra-reset`, then `make infra-up` and restart every service. Only do this if you do not need the data.

## Automated equivalents

| Area | Tests |
|---|---|
| Codes, eligibility, reward validation | `RedemptionCodesTest`, `EligibilityTest`, `RewardRequestValidationTest` |
| Catalogue, versions, roles, isolation | `CatalogueIT` |
| Unlocks from loyalty events, duplicates, gaps, lapses | `UnlockIT` |
| Redemption flow, limits, idempotency, concurrency | `RedemptionIT` |
| Verification security, rate limit, secrets never stored | `VerificationSecurityIT` |
| Recovery: Loyalty down, lost response, expiry, NEEDS_REVIEW, concurrent workers | `RecoveryIT` |
| Loyalty holds, concurrency, internal security (non-superuser database role) | `HoldIT` |
| Portals | `frontend/*/src/features/rewards/rewards.test.tsx` |
| Real stack, both portals | `frontend/business-portal/e2e/rewards.spec.ts` |

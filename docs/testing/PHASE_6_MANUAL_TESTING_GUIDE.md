# Phase 6 manual testing guide: missions, streaks and badges

This guide takes you through every Phase 6 behaviour by hand, in about 60 minutes. Each step says what to do and what you should see (✅).

- **Business Portal:** http://localhost:5173
- **Customer Portal:** http://localhost:5174 (a phone-sized window works best)
- **Gateway API:** http://localhost:8080
- **Engagement Service** (metrics only, never through the Gateway): http://localhost:8087
- **Loyalty Service** (metrics only): http://localhost:8085

> Everything runs locally with development settings. No SMS is sent and no real money moves.
>
> **The one rule behind every test:** progress, streaks, completions and badges are worked out **only by the Engagement Service, from purchase and loyalty events**. Neither portal can write them, and there is no API to do so.

---

## 0. Start everything

Phase 6 adds a new service, **Engagement** (port 8087), with its own database `engagement_db`. It also adds three settings to `.env`:
- `ENGAGEMENT_DB_PASSWORD`;
- `ENGAGEMENT_SERVICE_CLIENT_SECRET` and its SHA-256 (Engagement's login to call Loyalty for bonuses).

`make env` adds missing keys and never changes existing values. `make infra-ensure-dbs` creates `engagement_db` in an existing Postgres volume (safe to run again).

```bash
nvm use
make env
make infra-up
make infra-ensure-dbs
make infra-verify
```
✅ `infra-verify` lists `engagement_db` with the others.

Start each service in its own terminal tab, **Identity first** (Identity must know the new `engagement-service` client; Loyalty applies migration `V5__bonus_entries.sql` at start):

```bash
make run-identity
make run-business
make run-customer
make run-purchase
make run-loyalty
make run-rewards
make run-engagement
make run-gateway
make dev-portals
```

Check that all eight services are ready. Each line should show `"status":"UP"`:

```bash
for p in 8080 8081 8082 8083 8084 8085 8086 8087; do printf "$p "; curl -s localhost:$p/actuator/health/readiness | grep -o '"status":"UP"' | head -1; done
```

> **Restarting Identity?** Without `JWT_PRIVATE_KEY_PATH` in `.env`, Identity creates a new signing key at every start. Services started before it keep the old key and answer `401` to every new sign-in. **After restarting Identity, restart all other services too.**

**Helpers for the `curl` steps.** Run these once, in the terminal you will use:

```bash
API=http://localhost:8080
token() { curl -s $API/api/v1/auth/login -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"correct-horse-battery-staple\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])'; }
edb() { docker exec growloop-postgres-1 psql -U growloop_admin -d engagement_db -c "$1"; }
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
| Café 1 (stamps) | **Daily Grind**, owner `asha.owner@example.com`, staff `ravi.staff@example.com` |
| Café 2 (for the isolation test) | **Tea Trail**, owner `vikram.owner@example.com` |
| Customer of café 1 | **Neha Kapoor**, mobile `94567 89012` |
| Password for every staff account | `correct-horse-battery-staple` |

If you repeat the guide, use new emails and café names (for example `asha.owner2@example.com`, **Daily Grind 2**). Mobile numbers may be reused.

**Set-up for café 1 (as in the Phase 4 guide):**
1. Register **Daily Grind** at http://localhost:5173/register as `asha.owner@example.com`.
2. Under **Staff**, add `ravi.staff@example.com` as Staff and activate the account.
3. Under **Loyalty**, create and activate a stamp program:
   - **Program name** `Coffee Club`;
   - **Minimum purchase (₹)** `100`;
   - **Stamps for a reward** `10`.
4. In the Customer Portal, open http://localhost:5174/join/daily-grind and join as **Neha Kapoor** with `94567 89012`.
5. As Asha, open **Customers → Neha Kapoor** and copy her customer ID from the address bar:

```bash
CUSTOMER=<Neha's customerId>
ASHA=$(token asha.owner@example.com)
BUSINESS=$(curl -s $API/api/v1/businesses/me -H "Authorization: Bearer $ASHA" | python3 -c 'import sys,json; print(json.load(sys.stdin)["businessId"])')
echo $BUSINESS
```

**Set-up for café 2:** register **Tea Trail** as `vikram.owner@example.com`. Nothing else is needed.

---

## Test 1: owner creates a mission

1. Sign in as Asha. The menu now shows **Engagement** (owners and managers only).
2. Open **Engagement**.
   - ✅ Eight metrics, all **0**; "No achievements yet"; "No visit streaks yet"; a **Streak and time-zone settings** card showing **Asia/Kolkata**, **Track visit streaks** ticked, **None (strict days in a row)**, milestones `3, 7, 14`.
3. Click **Missions**.
   - ✅ "No missions yet. Create one, for example "Visit 3 times this month"."

## Test 2: owner configures a three-visit mission

1. Click **Create mission** and fill in:
   - **Mission name** `Three-visit week`;
   - **Mission type** "Visit a number of times", **Target** `3`;
   - **Minimum purchase that counts (₹)** `100`;
   - **Who takes part** "Customers join first";
   - **Bonus stamps or points on completion** `2`.
2. Check the **Preview** box.
   - ✅ "Three-visit week: Visit 3 times (purchases of ₹100.00 or more). Reward: 2 bonus stamps or points."
3. Try a bad value: set **Target** to `0` and click **Save**.
   - ✅ "Enter a whole number from 1 to 1,000." Nothing is sent. Put `3` back.
4. Click **Save**.
   - ✅ The mission appears with status **DRAFT**, goal "Visit 3 times", "Customers join", reward "2 bonus stamps or points".

```bash
edb "select name, type, goals, minimum_amount, participation, outcome_kind, outcome_amount, status from missions;"
```
✅ `Three-visit week | VISIT_COUNT | [{"metric": "VISIT_COUNT", "target": 3, ...}] | 100.00 | JOIN_REQUIRED | LOYALTY_BONUS | 2 | DRAFT`.

**The server validates too.** A request with a `businessId` field, or a bonus without an amount, is refused:

```bash
curl -s -X POST $API/api/v1/engagement/missions -H "Authorization: Bearer $ASHA" -H 'Content-Type: application/json' \
  -d '{"name":"Bad","type":"VISIT_COUNT","goals":[{"metric":"VISIT_COUNT","target":3}],"minimumPurchaseAmount":"0.00","startsAt":"2026-12-01T00:00:00Z","participation":"AUTO","outcome":{"kind":"LOYALTY_BONUS","amount":null}}' | python3 -m json.tool
```
✅ `"status": 400`, `"code": "VALIDATION_ERROR"`.

## Test 3: owner activates the mission

1. Click **Activate**, then **Yes, activate** ("Its goals cannot change afterwards").
   - ✅ "Mission active. Customers can see it now." Status **ACTIVE**.
   - Activation checks with Loyalty that the café has an active program, because the bonus is paid in its stamps or points.
2. Click **Edit details**.
   - ✅ "This mission has been activated: its goals are locked." The type, target, minimum, start date, joining and bonus fields are greyed out. Name, description, end date and limit can still change.
3. The database enforces the lock too:

```bash
edb "update missions set goals = '[{\"metric\":\"VISIT_COUNT\",\"target\":1}]' where name = 'Three-visit week';"
```
✅ Fails: the goals of an activated mission cannot change.

```bash
make engagement-events
```
✅ No events yet: activating a mission is configuration, not customer activity. (`MissionStarted` appears in Test 5.)

**Expected log (Engagement):** `Loyalty call action=program id=<businessId> result=OK …` (the bonus check). Audit:

```bash
edb "select action, entity_type from audit_log order by occurred_at;"
```
✅ `MISSION_CREATED`, then `MISSION_ACTIVE`.

## Test 4: customer sees the mission

1. Sign in to the Customer Portal (http://localhost:5174/login) with `94567 89012` and the development code.
2. On **Home**, under Daily Grind:
   - ✅ A small **Your progress** box: "🔥 0-day streak", "🏅 0 of 0 badges", and a **Missions and badges** link.
3. Tap **Progress** in the menu.
   - ✅ **Visit streak:** "Visit on consecutive days to build a streak." and an empty 14-day strip.
   - ✅ **Missions:** "Three-visit week", "Visit 3 times", "Purchases of ₹100.00 or more count", "Reward: 2 bonus stamps or points", and a **Join mission** button.

```bash
NEHA=<the customer access token: in the Customer Portal, open the browser developer tools → Network → any /api/v1 request → Authorization header, without "Bearer ">
curl -s "$API/api/v1/engagement/me/missions?businessId=$BUSINESS" -H "Authorization: Bearer $NEHA" | python3 -m json.tool | grep -E '"name"|"status"|"joinable"|"percent"'
```
✅ `"status": "NOT_JOINED"`, `"joinable": true`, `"percent": 0`.

## Test 5: customer joins the mission

1. Before joining, record one purchase of `₹150` for Neha (as Ravi: **Purchases → Record purchase**).
   - ✅ On **Progress** the mission still shows **Join mission**: for "Customers join first" missions, only visits **after** joining count.
2. Tap **Join mission**.
   - ✅ The button is replaced by a progress bar at **0%** and "0 of 3 visits".
3. Tap the mission name.
   - ✅ The detail page shows "Joined …" and "Only visits after you join count."

```bash
edb "select status, percent, joined_at from mission_participations;"
make engagement-events
```
✅ One row: `IN_PROGRESS | 0 | <now>`. One `MissionStarted` event keyed by Neha's customer ID.

Joining twice changes nothing:

```bash
MISSION=$(curl -s "$API/api/v1/engagement/me/missions?businessId=$BUSINESS" -H "Authorization: Bearer $NEHA" | python3 -c 'import sys,json; print(json.load(sys.stdin)[0]["missionId"])')
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/api/v1/engagement/me/missions/$MISSION/join -H "Authorization: Bearer $NEHA"
edb "select count(*) from mission_participations;"
```
✅ `200`, and still **1** participation.

## Test 6: customer makes a qualifying purchase

1. As Ravi, record a purchase of `₹150` for Neha.
2. Also record a purchase of `₹50`.
   - It is below the mission's `₹100` minimum, so it does **not** qualify.

**Expected log (Engagement):**
```
Processed eventId=… eventType=PurchaseCreated aggregateId=… outcome=PROGRESS
Processed eventId=… eventType=PurchaseCreated aggregateId=… outcome=NO_CHANGE
```

```bash
edb "select amount, cancelled, (purchased_at at time zone 'Asia/Kolkata')::date as cafe_day from visit_purchases order by recorded_at;"
```
✅ The `₹50` purchase is stored as a fact, but it is not counted towards the mission.

## Test 7: mission progress increases

1. Refresh **Progress** in the Customer Portal.
   - ✅ "Three-visit week": progress bar about **33%**, "1 of 3 visits".

```bash
edb "select percent, progress, last_source_type from mission_participations;"
make engagement-events | grep MissionProgressUpdated
```
✅ `33 | [{"metric": "VISIT_COUNT", "target": 3, "current": 1}] | PURCHASE`, and a `MissionProgressUpdated` event with `"current":1`.

> A **visit** is a café-local day with at least one qualifying purchase. A second ₹150 purchase **today** would still be "1 of 3 visits". Test 12 shows this for streaks.

## Test 8: a duplicate purchase event does not increase progress twice

Kafka delivers events **at least once**, so Engagement must ignore repeats. Re-send the last qualifying purchase event exactly as it was:

```bash
docker exec growloop-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic growloop.purchase.events.v1 --from-beginning --property print.key=true --timeout-ms 10000 2>/dev/null \
  | grep '"amount":"150.00"' | tail -1 > /tmp/last-purchase.txt
cat /tmp/last-purchase.txt | docker exec -i growloop-kafka-1 /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 \
  --topic growloop.purchase.events.v1 --property parse.key=true --property "key.separator=$(printf '\t')"
```

**Expected log (Engagement):** `Duplicate event … skipped` (the same `eventId` is already in `processed_events`).

```bash
edb "select count(*) from processed_events where event_type = 'PurchaseCreated';"
edb "select percent from mission_participations;"
```
✅ Progress is still **33** ("1 of 3 visits").

> Even an event with a **new** `eventId` for the same purchase cannot double-count: facts are stored by `purchase_id`, and progress is **recalculated** from the facts, never "+1".

## Test 9: the mission completes after reaching the target

The mission needs visits on **3 different days**. Purchase times are set by the server, so there are two ways to do this.

**A. The real way (3 days):** record one ₹150 purchase for Neha today, tomorrow and the day after.

**B. The quick way (local testing only):** publish two backdated `PurchaseCreated` events for Neha, as the Purchase Service would have published them on the last two days. Loyalty also processes them, so Neha gets 2 extra stamps.

```bash
publish_purchase() {  # $1 = days ago (purchase at 12:00 IST that day)
python3 - "$1" "$CUSTOMER" "$BUSINESS" <<'PY' | docker exec -i growloop-kafka-1 /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic growloop.purchase.events.v1 --property parse.key=true --property "key.separator=|"
import json, sys, uuid
from datetime import datetime, timedelta, timezone
days, customer, business = int(sys.argv[1]), sys.argv[2], sys.argv[3]
ist = timezone(timedelta(hours=5, minutes=30))
at = (datetime.now(ist).replace(hour=12, minute=0, second=0, microsecond=0) - timedelta(days=days)).astimezone(timezone.utc)
when = at.strftime('%Y-%m-%dT%H:%M:%SZ')
purchase = str(uuid.uuid4())
envelope = {"eventId": str(uuid.uuid4()), "eventType": "PurchaseCreated", "eventVersion": 1, "occurredAt": when, "producer": "purchase-service",
  "aggregateType": "Purchase", "aggregateId": purchase, "businessId": business, "correlationId": str(uuid.uuid4()), "causationId": None,
  "payload": {"purchaseId": purchase, "customerId": customer, "businessId": business, "amount": "150.00", "currency": "INR", "status": "COMPLETED",
    "purchasedAt": when, "recordedBy": str(uuid.uuid4()), "channel": "BUSINESS_PORTAL"}}
print(customer + "|" + json.dumps(envelope))
PY
}
```

The backdated purchases are before Neha joined, so for this test they should count. Use them for an **"Everyone automatically"** copy of the mission:

1. As Asha, create **Three-day regular**: "Visit a number of times", **Target** `3`, minimum `100`, **Everyone automatically**, **Starts on** three days ago, bonus `2`. Activate it.
2. Publish the two backdated visits:

```bash
publish_purchase 2
publish_purchase 1
```

**Expected log (Engagement):**
```
Mission completed missionId=… customerId=… completionId=…
Engagement evaluated customerId=… businessId=… source=PURCHASE outcome=COMPLETED_1
```

✅ On **Progress**: "Three-day regular" moves to **Completed missions** with a **Completed** badge, "3 of 3 visits".

```bash
edb "select m.name, p.status, p.percent, p.completed_at from mission_participations p join missions m on m.id = p.mission_id;"
make engagement-events | grep MissionCompleted
```
✅ `Three-day regular | COMPLETED | 100 | …`. Exactly one `MissionCompleted` event.

**Completion happens exactly once.** Publish another backdated visit, and try to undo the completion in the database:

```bash
publish_purchase 3
edb "select count(*) from achievements where kind = 'MISSION_COMPLETED';"
edb "update mission_participations set status = 'IN_PROGRESS' where status = 'COMPLETED';"
```
✅ Still **1** completion achievement. The update fails: a completed participation is final.

## Test 10: customer receives the configured completion outcome

A few seconds after completion, the outcome worker asks Loyalty to add the bonus. It uses the completion ID as the bonus ID, so Loyalty can never add it twice.

**Expected logs:**
- Engagement: `Loyalty call action=bonus id=… result=OK code=null`, then `Engagement bonus granted completionId=… ledgerEntryId=…`.

```bash
edb "select kind, amount, status, ledger_entry_id from outcomes;"
ldb "select entry_type, source_type, delta from loyalty_ledger where entry_type = 'BONUS';"
make loyalty-events | grep LoyaltyBonusAwarded
```
✅ `MISSION | 2 | GRANTED | <id>`. One `BONUS | ENGAGEMENT | 2` ledger entry. One `LoyaltyBonusAwarded` event.

1. In the Customer Portal, on **Progress → Completed missions**:
   - ✅ "Bonus added to your card".
2. Open **Loyalty**.
   - ✅ The card shows 2 more stamps. The history shows "Bonus for a mission or challenge".
3. In the Business Portal, **Missions → Three-day regular → View participants**:
   - ✅ Neha Kapoor, "3/3 (100%)", "Completed …", bonus **granted**.

**When Loyalty is down:** stop Loyalty, complete another bonus mission, then look at `outcomes`.
- ✅ The status stays `PENDING` and `attempts` grows. Nothing is lost.
- Start Loyalty again. ✅ Within about a minute the status becomes `GRANTED`, with exactly **one** BONUS entry.
- Before retrying, the worker first asks Loyalty whether the bonus already exists (`GET /internal/v1/loyalty/bonuses/{id}`), so a lost response never pays twice.

## Test 11: customer builds a visit streak

After Test 9 (option B), Neha has visits on the last 3 days and today.

1. Refresh **Progress**.
   - ✅ **Visit streak:** "🔥 4 days now", **longest 4**, "Last visit <today>", "Next milestone: 7 days".
   - ✅ The 14-day strip has 4 filled squares at the right end.

```bash
curl -s "$API/api/v1/engagement/me/streak?businessId=$BUSINESS" -H "Authorization: Bearer $NEHA" | python3 -m json.tool
edb "select streak_current, streak_longest, last_visit_date, streak_started from customer_engagement;"
edb "select milestone, run_started_on, reached_on from streak_milestones;"
make engagement-events | grep -E 'StreakUpdated|StreakMilestoneReached'
```
✅ `"current": 4`, `"longest": 4`, `"status": "ACTIVE"`, `"today"` is today **in India time**, `"milestonesReached": [3]`. One milestone row for **3**. `StreakUpdated` and one `StreakMilestoneReached` (`"milestone":3`).

✅ In the Business Portal, **Engagement → Visit streaks** shows Neha with current 4, longest 4, **Active**. **Recent customer activity** shows the "3-day streak" milestone.

## Test 12: several purchases on the same day count as one streak day

1. As Ravi, record two more ₹150 purchases for Neha today.
   - ✅ The streak stays at **4**. The strip does not change.

```bash
edb "select count(*) from visit_purchases where not cancelled and (purchased_at at time zone 'Asia/Kolkata')::date = (now() at time zone 'Asia/Kolkata')::date;"
edb "select streak_current from customer_engagement;"
```
✅ Several purchases today, but `streak_current` is still **4**.

**Midnight in the café's time zone.** A purchase at 00:10 IST belongs to the new day in India, even though it is still the previous day in UTC. `StreakBadgeIT.justAfterMidnightCountsForTheBusinessLocalDay` proves this automatically. To see it by hand, publish an event whose `purchasedAt` is 18:40 UTC (= 00:10 IST the next day) and check `cafe_day` as in Test 6.

## Test 13: a missed qualifying day follows the configured reset policy

The default policy is **strict**: a missed day ends the streak (`allowedGapDays = 0`).

1. Use a second customer (join Daily Grind as **Arjun Mehta**, `95678 90123`). Copy his customer ID into `CUSTOMER`.
2. Publish visits 5 and 4 days ago (a 2-day run, then a gap):

```bash
CUSTOMER=<Arjun's customerId>
publish_purchase 5
publish_purchase 4
```
3. Sign in to the Customer Portal as Arjun and open **Progress**.
   - ✅ "🔥 0 days now", **longest 2**, "Your streak ended. Visit today to start a new one."

**Change the policy.** As Asha, on **Engagement → Streak and time-zone settings**, choose **Missed days allowed: 2 days**, then **Save settings**.
- ✅ "Settings saved. Current progress and streaks are being recalculated."
- ✅ Saving uses the settings version (`If-Match`). If two managers save at once, the second gets a conflict instead of silently overwriting.

4. Publish a visit 2 days ago. Between it and the visit 4 days ago, one day was missed, which the new policy allows:

```bash
publish_purchase 2
```
✅ Arjun's streak is now **3** and **ACTIVE**: days 5, 4 and 2 form one run, because up to 2 missed days are allowed.

```bash
edb "select allowed_gap_days, milestones from engagement_settings;"
edb "select action from audit_log where action = 'ENGAGEMENT_SETTINGS_CHANGED';"
```
✅ `2 | {3,7,14}`. The change is audited.

**Invalid settings are refused:** type `Mars/Olympus` as the **Time zone** and save. ✅ The page shows the server's validation error; nothing changes.

Put **Missed days allowed** back to **None** before continuing.

## Test 14: customer unlocks a badge

1. As Asha, open **Engagement → Badges → Create badge**:
   - **Badge name** `First Visit`, **Icon** ☕ cup, **Unlocks on** Visits, **Threshold** `1`.
   - ✅ **Preview:** "☕ First Visit: Visits: 1". Click **Save as draft**.
2. Create a second badge: `Regular`, ⭐ star, **Purchases**, threshold `10`.
3. **Activate** both ("Its condition cannot change afterwards").
4. Badges are checked at the customer's **next** event (there is no mass back-fill). As Ravi, record one more ₹150 purchase for Neha.

**Expected log (Engagement):** `Engagement evaluated … outcome=BADGES_1`.

5. In the Customer Portal (as Neha), open **Progress → Badges**.
   - ✅ **☕ First Visit:** "Unlocked …".
   - ✅ **⭐ Regular:** greyed out, "Locked: N of 10 purchases" (N is her purchase count).

```bash
edb "select b.name, a.kind, a.unlocked_at from achievements a join badges b on b.id = a.badge_id;"
make engagement-events | grep BadgeUnlocked
```
✅ One `First Visit | BADGE_UNLOCKED` row and one `BadgeUnlocked` event.

✅ Business Portal → **Badges**: First Visit "Unlocked by 1 customer"; **View unlocks** lists her.

## Test 15: duplicate events do not unlock duplicate badges

1. Re-send the last purchase event (the commands from Test 8).
2. Record another ₹150 purchase.

```bash
edb "select count(*) from achievements where kind = 'BADGE_UNLOCKED' and customer_id = '$CUSTOMER';"
```
(Set `CUSTOMER` back to Neha's ID first.) ✅ Still **1**: a badge is unlocked once per customer.

The database itself refuses a second unlock and any change to history:

```bash
edb "delete from achievements;"
edb "insert into achievements (id, customer_id, business_id, kind, title, badge_id, source_key, unlocked_at) select gen_random_uuid(), customer_id, business_id, 'BADGE_UNLOCKED', 'x', badge_id, 'manual', now() from achievements where kind = 'BADGE_UNLOCKED' limit 1;"
```
✅ The delete fails ("achievements are append-only"). The insert fails (a duplicate badge for this customer).

**Deactivating** a badge stops new unlocks; existing unlocks stay.

## Test 16: customer sees achievements in the Customer Portal

1. As Neha, open **Progress → Achievements**.
   - ✅ Newest first: "Badge unlocked: First Visit", "Streak milestone: 3-day streak", "Mission completed: Three-day regular", each with a time.
2. Open **Home**.
   - ✅ **Your progress**: "🔥 4-day streak", "🏅 1 of 2 badges", and the mission closest to completion with its percentage.

```bash
curl -s "$API/api/v1/engagement/me/achievements?businessId=$BUSINESS" -H "Authorization: Bearer $NEHA" | python3 -m json.tool | grep -E '"kind"|"title"'
```

**Customers can only read.** Neha cannot write progress, streaks, badges or achievements:

```bash
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/api/v1/engagement/me/missions/$MISSION/progress -H "Authorization: Bearer $NEHA" -H 'Content-Type: application/json' -d '{"current":3}'
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/api/v1/engagement/missions -H "Authorization: Bearer $NEHA" -H 'Content-Type: application/json' -d '{}'
```
✅ `404` or `405` (no such endpoint), then `403`.

## Test 17: business sees engagement information in the Business Portal

As Asha, open **Engagement**.
- ✅ The metrics match the database:
  - **Active missions** 2;
  - **Missions completed** 1 or more;
  - **Participating customers**;
  - **Completions (30 days)**;
  - **Active streaks**;
  - **Badges unlocked** 1;
  - **Challenges completed**;
  - **Cancelled after completion** (see Test 19).
- ✅ **Recent customer activity** shows names ("Neha Kapoor: Badge unlocked, First Visit"). Names come from the Customer Service; Engagement stores only IDs.
- ✅ **Visit streaks** lists Neha and Arjun.

**Mission life cycle:**
1. On **Missions**, **Pause** "Three-visit week".
   - ✅ "Mission paused. Progress is kept; nobody completes until you resume."
2. **Resume** it, then **End** it.
   - ✅ Status **ENDED**; customers can no longer progress; completions are kept.
3. **Archive** it. ✅ Status **ARCHIVED**.

**Challenges:** on **Challenges**, create **December double** from two missions, then activate it. A customer who completes both missions inside the challenge window completes the challenge too (`ChallengeCompleted`, automated in `OutcomeAndSecurityIT.challengesCompleteWhenAllTheirMissionsAreCompleted`).

**Staff see less:** sign in as Ravi.
- ✅ No **Engagement** item in the menu.

```bash
RAVI=$(token ravi.staff@example.com)
curl -s -o /dev/null -w '%{http_code}\n' $API/api/v1/engagement/summary -H "Authorization: Bearer $RAVI"
```
✅ `403`.

## Test 18: cross-business access is rejected

```bash
VIKRAM=$(token vikram.owner@example.com)
curl -s $API/api/v1/engagement/missions/$MISSION -H "Authorization: Bearer $VIKRAM" | python3 -m json.tool | grep -E '"status"|"code"'
curl -s -X POST $API/api/v1/engagement/missions/$MISSION/pause -H "Authorization: Bearer $VIKRAM" | python3 -m json.tool | grep '"code"'
curl -s "$API/api/v1/engagement/missions" -H "Authorization: Bearer $VIKRAM" | python3 -m json.tool | grep totalElements
```
✅ `404 MISSION_NOT_FOUND` (Tea Trail cannot even tell that the mission exists), the same for **pause**, and `"totalElements": 0`.

A customer who is not a member of Daily Grind:
1. Sign in to the Customer Portal with a new number, join **Tea Trail** (http://localhost:5174/join/tea-trail), and copy that customer's token.

```bash
OTHER=<the Tea Trail customer's token>
curl -s -X POST $API/api/v1/engagement/me/missions/$MISSION/join -H "Authorization: Bearer $OTHER" | python3 -m json.tool | grep '"code"'
curl -s "$API/api/v1/engagement/me/missions?businessId=$BUSINESS" -H "Authorization: Bearer $OTHER" | python3 -m json.tool | grep '"code"'
```
✅ `CUSTOMER_LINK_PENDING` for both: the customer has no membership at Daily Grind, so Engagement shows nothing of it.

A token signed by any other key is refused (`401`) at the Gateway and again inside Engagement.

## Test 19: cancellation follows the approved progress correction policy

The policy (E7): a cancelled purchase is removed from **unfinished** progress and **current** streaks. Things already **earned** are never taken back:
- completed missions and challenges;
- unlocked badges;
- reached milestones;
- granted bonuses.

Instead, the business sees the case and it is audited.

**A. Unfinished progress goes down**
1. As Asha, create and activate **Five purchases**: "Make a number of purchases", target `5`, **Everyone automatically**, starts today.
2. As Ravi, record two ₹150 purchases for Neha.
   - ✅ Neha's **Progress**: "2 of 5 purchases", 40%.
3. As Ravi, open the last purchase and **Cancel purchase** (reason "Entered by mistake").
   - ✅ Neha's **Progress**: "1 of 5 purchases", 20%.

```bash
edb "select percent, last_source_type from mission_participations p join missions m on m.id = p.mission_id where m.name = 'Five purchases';"
make engagement-events | grep MissionProgressUpdated | tail -1
```
✅ `20 | PURCHASE_CANCELLATION`. The event carries `"sourceType":"PURCHASE_CANCELLATION"`.

**B. A completed mission stays completed**
1. Cancel one of the purchases that counted towards **Three-day regular** (for example the purchase from Test 9 that was recorded in the portal).
   - ✅ The mission is still **Completed**. The bonus stays on the card (Loyalty itself reverses the purchase's own stamp, as in Phase 4).
   - ✅ **Engagement → Cancelled after completion** goes up by 1.

```bash
edb "select action, entity_type, entity_id from audit_log where action = 'ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION';"
edb "select status from mission_participations p join missions m on m.id = p.mission_id where m.name = 'Three-day regular';"
```
✅ One audit row for the completion; status still `COMPLETED`.

**C. Streak: current is recalculated, longest is never reduced**
- ✅ If the cancelled purchase was the only visit on its day, `streak_current` is recalculated without that day, and `streak_longest` stays the same.
- ✅ The "3-day streak" milestone is not repeated when the run is rebuilt (`StreakBadgeIT.aMilestoneIsNotRepeatedWhenACancellationSplitsTheStreak`).

---

## Kafka inspection

```bash
make engagement-events          # growloop.engagement.events.v1 (MissionStarted, MissionProgressUpdated, MissionCompleted, ChallengeCompleted, StreakUpdated, StreakMilestoneReached, BadgeUnlocked)
make purchase-events            # what Engagement consumes
make loyalty-events             # LoyaltyAwarded/Reversed (LOYALTY_EARNED goals) and LoyaltyBonusAwarded
make engagement-dead-letters    # purchase events Engagement (or Loyalty) could not process
```
✅ Every engagement event is keyed by the customer ID. It carries IDs, numbers and names of missions and badges only: never a phone number, a customer name or a code.

**Dead letters:** send a broken event and see it rejected without blocking the others:

```bash
echo "$CUSTOMER|{\"eventId\":\"not-a-uuid\"}" | docker exec -i growloop-kafka-1 /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic growloop.purchase.events.v1 --property parse.key=true --property "key.separator=|"
make engagement-dead-letters
curl -s localhost:8087/actuator/metrics/growloop.engagement.dead_letters
```
✅ The event appears on the DLT (Loyalty sends it there too). The metric goes up. Later events are processed normally.

## Metrics and operations

Metrics are on the service port only, never through the Gateway:

```bash
for m in events missions.completed streak.updates badges.unlocked outcomes dead_letters reconciliation.corrections challenges.completed; do
  printf "$m: "; curl -s localhost:8087/actuator/metrics/growloop.engagement.$m | grep -o '"value":[0-9.]*' | head -1; echo; done
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/actuator/metrics   # → 404
```

- **Reconciliation** runs at startup and hourly. It recalculates unfinished progress and current streaks from the facts.
  - ✅ Normally the log says "Engagement reconciliation: derived progress and streaks match the facts".
  - To see a correction, damage one unfinished progress value and restart Engagement:
    `edb "update mission_participations set progress = '[{\"metric\":\"PURCHASE_COUNT\",\"target\":5,\"current\":4}]', percent = 80 where status = 'IN_PROGRESS' and mission_id = (select id from missions where name = 'Five purchases');"`
    - ✅ `ENGAGEMENT_RECONCILED customersCorrected=1` in the log and in `audit_log`; the percentage is back to the true value.
  - Completions, achievements, milestones and bonuses are never changed by reconciliation.
- **End job:** missions and challenges end automatically 24 hours after their last day (a grace period for late events).
- **Outcome worker:** retries `PENDING` bonuses with backoff. A definitive refusal from Loyalty (for example, no loyalty card) becomes `FAILED`, with the audit entry `ENGAGEMENT_OUTCOME_FAILED`, shown to the business as bonus **failed**.

## Troubleshooting

| What you see | Why | What to do |
|---|---|---|
| `401` on every request after restarting Identity | The development signing key changed | Restart all other services (or set `JWT_PRIVATE_KEY_PATH`) |
| `make run-engagement` fails: `password authentication failed for user "engagement_svc"` | `engagement_db` was not created in your existing volume | `make env`, then `make infra-ensure-dbs` |
| The **Engagement** pages show "The service is temporarily unavailable" | The Engagement Service is not running, or the Gateway was started before Phase 6 | `make run-engagement`; restart the Gateway |
| `503 SERVICE_UNAVAILABLE` when activating a mission with a bonus | Engagement could not reach Loyalty to check the program type | Start the Loyalty Service; check `LOYALTY_INTERNAL_URI` in `.env` |
| `422 NO_LOYALTY_PROGRAM` when activating a mission with a bonus | The café has never activated a loyalty program | Activate a program under **Loyalty** first |
| A bonus stays **pending** | Loyalty is down, or Engagement cannot get a service token (Identity was started before `make env` added the client secret) | Start Loyalty; restart Identity and then the others |
| `409 CUSTOMER_LINK_PENDING` right after joining a café | Engagement has not seen the membership event yet | Wait a second and retry; the portals retry automatically |
| Progress did not move after a purchase | The purchase is below the mission's minimum, before the join time, outside the mission dates, or on a day that already counted | Check `visit_purchases` and the mission's rules |
| A new badge does not unlock for an existing customer | Badges are checked at the customer's next event (no back-fill) | Record another purchase |
| The streak is one day off | The day is counted in the café's time zone | Check **Time zone** in the settings |
| `429` on registration or sign-in | Gateway rate limits | Wait for the window to reset |

## Resetting test data

- **Simplest:** repeat the guide with new owner emails and café names (slugs come from the names).
- **Only engagement configuration** for one café: archive its missions and challenges and deactivate its badges. History is kept by design; nothing in engagement history can be deleted.
- **Start completely fresh** (deletes **all** local data in every service): `make infra-reset`, then `make infra-up` and restart every service. Only do this if you do not need the data.

## Automated equivalents

| Area | Tests |
|---|---|
| Streak algorithm (runs, gaps, today, milestones) | `StreaksTest` |
| Goal evaluation (windows, join time, rolling days, combinations) | `GoalsTest` |
| Progress from events, duplicates, out-of-order, pause/resume, AUTO limits, cancellation | `ProgressIT` |
| Streaks in the café time zone, milestones once, badges once, append-only history | `StreakBadgeIT` |
| Bonus outcome once (Loyalty down, lost response, rejection), life cycle, validation, tenant isolation, roles, reconciliation, challenges | `OutcomeAndSecurityIT` |
| Loyalty bonus API (idempotent, one bonus per completion, scope) | `services/loyalty-service/.../BonusIT` |
| Rewards unlocks from bonus entries | `services/rewards-service/.../UnlockIT` |
| Identity client scopes | `CustomerOtpAndInternalIT.engagementServiceGetsBonusScopesButNotHolds` |
| Gateway route | `GatewayContractIT` |
| Portals | `frontend/*/src/features/engagement/engagement.test.tsx` |
| Real stack, both portals | `frontend/business-portal/e2e/engagement.spec.ts` (run alone: `pnpm --filter @growloop/business-portal exec playwright test e2e/engagement.spec.ts`) |

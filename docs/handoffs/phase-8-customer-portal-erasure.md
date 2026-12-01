# Claude Phase Handoff — Phase 8 (Customer Portal re-authentication and account deletion)

- **Project:** GrowLoop
- **Owner:** Person B (Customer Portal)
- **Phase / task:** Phase 8, Customer Portal part of customer erasure (ADR-012). The backend is already merged (#2, #3).
- **Branch / commit:** `feat/phase8-customer-portal-erasure` (pull request to `main`, not merged).
- **Contract version:** v1. No contract change: the portal uses the erasure endpoints merged in #2.

## Implemented

**Account deletion page** (`/home/profile/delete`, reached from a new "Delete account" card at the bottom of Profile)
- States what is deleted (name, mobile number, email, date of birth, preferences, reward alerts, unused reward codes with their points or stamps released, and sign-in) and what is kept (purchase, stamp or points and reward records of the cafés, without name or contact details). It says in plain words that this cannot be undone, that sign-in with this number stops working, and that joining again later starts a new account.
- The customer must type `DELETE` (exact capitals, surrounding spaces ignored). The button is disabled until then, and pressing Enter in the field does not submit before then.
- States: submitting ("Deleting…", button disabled, a second submit is ignored), error (the API message in an alert, the form stays usable, the customer stays signed in), success.
- Accessibility: every control is labelled; the page heading takes focus on arrival; the error alert takes focus when it appears; keyboard only works end to end; the layout is mobile first.

**Final screen** (`/account-deleted`, no sign-in needed)
- "We received your request", the request reference, and "you can close this page". After the request succeeds the app goes there, and the screen then signs the customer out, clears the cached data and forgets the cafés remembered on the device. The sign-out happens on this screen on purpose: signing out while the signed-in area is still on screen sends the customer to the sign-in page instead (found by a test).

**Reusable re-authentication**
- When any request answers `403 REAUTHENTICATION_REQUIRED`, the API client (`src/lib/api/http.ts`) asks the app to show a "Confirm it is you" step, then retries the original request **once** with the new token. A second `REAUTHENTICATION_REQUIRED` is shown as an error, never retried again.
- The step reuses the existing `PhoneOtp` component in a fixed-number mode: the code goes to the signed-in customer's own number (shown masked, for example `+91 ******3210`), so the customer cannot switch accounts here.
- Several requests failing at once share one prompt. Cancel and Escape give up: the original error is shown and nothing changes. It is a modal dialog (`role="dialog"`, `aria-modal`, labelled, focus moves in, Tab stays inside, Escape closes, focus returns).
- Mounted once in the app shell (`ReauthHost`), so it works for any future action that needs a recent sign-in.

## Files and services changed
- `frontend/customer-portal/` only: `src/lib/auth/reauth.ts`, `src/lib/api/http.ts`, `src/components/{ReauthHost,PhoneOtp}.tsx`, `src/app/{AppShell,routes}.tsx`, `src/features/account/*`, `src/features/home/ProfilePage.tsx`, `src/lib/{api/types,api/endpoints,phone,cafes}.ts`, `src/mocks/{handlers,browser}.ts`, `src/test/setup.ts`, and tests.
- No backend, Business Portal, gateway, infra, CI or root build file changed. No new dependency.

## API/event contract changes
None. The portal calls `POST /api/v1/customers/me/erasure-requests` (and has a client for `GET .../{id}`). Types come from the generated OpenAPI types (`ErasureRequest`).

## Mock handlers (MSW)
- `POST` and `GET` `/customers/me/erasure-requests`, typed against the generated schema and using the contract examples (`202 REQUESTED`, `200 COMPLETED`).
- `REAUTHENTICATION_REQUIRED` case: the mock mimics the backend rule, an erasure request needs a sign-in from the last 10 minutes, and a successful OTP verify counts as a fresh sign-in. In the dev browser, `__growloopMock.expireAuthentication()` makes the next request ask for a new code.
- Customer OTP request and verify (code `123456`) and logout, so the whole flow runs without any backend. Mocks are dev and test only; the production bundle contains none (checked).

## Database migrations
None.

## Tests and exact results

| Command | Result |
|---|---|
| `pnpm install --frozen-lockfile`, `pnpm contracts:validate`, `pnpm lint`, `pnpm typecheck`, `pnpm build` | all exit 0 |
| `pnpm -r --workspace-concurrency=1 --filter "./frontend/*" test` (twice) | Business Portal 63 passed; **Customer Portal 54 passed** (was 41). Both runs exit 0 |
| Customer Portal alone (`vitest run`, 3 runs) | 54 passed each time |
| `./mvnw -B -ntp verify` | BUILD SUCCESS, 389 tests, 0 failures (this branch changes no backend code; #3 adds 2 more) |

New tests (13): the profile link; the warning text and the disabled button; wrong text keeps the button disabled and sends nothing (including Enter); the happy path (request body, sign-out, cleared device data, final screen with reference); an API error (alert, form kept, still signed in); the in-flight state; re-authentication (dialog, the code goes to the masked own number, one retry with the new token); only one retry; a wrong code keeps the dialog open; Cancel and Escape; one shared prompt for parallel requests; the number mask.

**Test timing on a busy machine.** The existing suites time out sometimes when both portals run at the same moment (plain `pnpm test`), including Business Portal tests I did not touch. I reproduced the same failures on a clean `main` (one run passed, the next failed). I raised the Customer Portal's Testing Library wait to 5 s in its own `setup.ts`, and the Customer Portal now passes alone every time; the Business Portal flake is Person A's to look at, for example longer `findBy` timeouts or limiting vitest workers. CI is not affected.

## Screenshots
Taken in a real browser against the dev server with mocks on (390 px wide): `docs/handoffs/phase-8-customer-portal-erasure-screenshots/`
1. `1-profile-delete-section.png`: the "Delete account" section on Profile.
2. `2-delete-page-button-disabled.png`: the page, with the button disabled.
3. `3-wrong-text-button-still-disabled.png`: typed `delete`, button still disabled.
4. `4-confirmed-button-enabled.png`: typed `DELETE`.
5. `5-reauth-dialog-send-code.png`: the "Confirm it is you" step (own number, masked).
6. `6-error-after-cancelling-reauth.png`: error shown after cancelling the step.
7. `7-reauth-dialog-wrong-code.png`: a wrong code.
8. `8-final-confirmation-signed-out.png`: the final screen after sign-out.

## Manual verification
1. `VITE_ENABLE_MSW=true pnpm --filter @growloop/customer-portal dev`, open http://localhost:5174/login, sign in with any number and code `123456`.
2. Profile, then "Delete my account…", type `DELETE`, submit: the final screen appears and the session is gone.
3. To see the re-authentication step, run `__growloopMock.expireAuthentication()` in the browser console before submitting.
4. Against the real stack, use a token from a fresh OTP sign-in; an old sign-in shows the step. Completion on the server needs Person A's Identity participant.

## Known limitations / follow-up
- The page route is `/home/profile/delete` (the portal's profile lives under `/home`), not `/profile/delete`.
- Wording is a first draft for Person A to review. It lives in `DeleteAccountPage.tsx` and `AccountDeletedPage.tsx`.
- The final screen shows "request received", not "completed": the server finishes asynchronously, and after Identity erases the account the customer can no longer sign in to read the status. The status client (`api.erasureRequest`) exists for later use.
- `pnpm` on this machine needed a workaround (corepack cannot start pnpm 12); not a repository change.

## Security and failure cases checked
- The re-authentication code goes only to the number of the signed-in customer; the customer cannot switch accounts there.
- A retry happens at most once per request; a refused retry is an error, never a loop.
- After success the access token, cached data and remembered cafés are cleared.
- No personal data is put in logs or in the page URL; the final screen shows only the request reference.

**READY_FOR_INTEGRATION:** YES for the portal against the merged backend. End-to-end completion also needs the Identity participant from Person A.

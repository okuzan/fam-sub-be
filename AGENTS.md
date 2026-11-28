# Repository agent guidance

This is the Spring Boot backend of **FamSub**, a shared-subscription cost
splitter for a private friend group. It is one of several repositories that
make up the product; none of them is nested inside the others and there is no
umbrella repository, so read this file before assuming the backend is the whole
system.

## Workspace layout

All sibling repositories live under `/media/ok/Space/Code/mine`:

- `../fam-sub-fe` — the **React 19 + Vite + TypeScript admin/subscriber web
  client**, and the only consumer of this API. Every endpoint added, renamed, or
  removed here needs a matching change in `src/config/api.ts` and the relevant
  component and `src/types/*.ts` file there. Response DTO field names are the
  contract: they are consumed untransformed by the client. Coordinate contract
  changes as two commits, one per repository.
- `../fam-sub-cli` — the **original Java/Maven CSV prototype** (`fam.sub.*`)
  that this service replaced. It still holds the historical seed data under
  `src/main/resources/data/*.csv` and the original `pinned.md` template. Treat
  it as read-only history; do not add features there.
- `../../almonium/almonium-infra` — owns **deployment, DNS, TLS, and secrets**
  for this service. Read its `AGENTS.md` before touching anything about how
  FamSub is deployed or configured in production.
- `../../almonium/almonium-be`, `almonium-fe`, `almonium-mobile` — a separate
  product that shares infrastructure with FamSub (see below). FamSub does not
  depend on Almonium code, and Almonium must not depend on FamSub.

## What is shared with Almonium, and what is not

FamSub is a side project hosted on the Almonium platform's infrastructure. The
following are genuinely shared and must not be duplicated or diverged:

- the Oracle Cloud ARM host, its Traefik reverse proxy, and the
  `almonium.com` domain (`famsub.almonium.com`, `api.famsub.almonium.com`);
- the Zoho CPaaS (formerly ZeptoMail) account, its `agent_1` mail agent, and
  its email credits. FamSub sends as `noreply@famsub.almonium.com`, a domain
  of its own in that account (DKIM and bounce CNAME at Porkbun), so spam
  complaints about FamSub mail stay off Almonium's `almonium.com` sender;
- the Google OAuth client (`28756406725-…apps.googleusercontent.com`), whose
  redirect URIs must list this API's `/v1/login/oauth2/code/google` callbacks;
- the `almonium-infra` Ansible repository and its vault workflow.

Everything else is separate: FamSub has its own Postgres database and user
(`fam_sub` / `fam_sub_user`), its own containers, its own vault file
(`ansible/vars/apps/fam_sub/`), and its own GitHub Actions. Do not read or write
Almonium tables, and do not put FamSub secrets in Almonium vault files.

## Deployment

Pushing to `main` runs `.github/workflows/build-and-deploy.yaml`: Gradle
`bootJar -x test`, a `linux/arm64` image pushed to
`ghcr.io/okuzan/fam-sub-be:<sha>`, then a checkout of `almonium-infra` and
`ansible/playbook-deploy-fam-sub-be.yaml`. The playbook does a blue/green slot
switch (health ports 8881/8882, slot recorded in `.next_color_prod_fam_sub` on
the host) and only supports `prod`. A `workflow_dispatch` with `image_tag`
redeploys an existing image without rebuilding — that is the rollback path.

Deployment configuration is not in this repository. Container environment,
ports, hostnames, and the frontend's nginx SPA config
(`nginx-configs/spa.conf`) live in `almonium-infra`. A change to a Spring
property that must be settable per environment needs a coordinated commit
there; never invent an infra-only variable that this application does not read.

## Architecture

Package-by-feature under `com.almonium.famsubbe`. The money model is a chain,
and each link is append-only in spirit:

`SubscriptionService` (a service and its price) → `Membership` (who is on it,
`[startMonth, endMonth]`, half-open at the end when `endMonth` is null) →
`Charge` (one real bill for one service in one month, unique per
service+month) → `CostCalculationService` splits each charge across that
month's active members in proportion to `Membership.shareWeight` (1 for
everyone is an even split; the weights used are frozen on each entry) into
`LedgerEntry` rows (unique per
charge+subscriber, grouped by a `CostCalculationBatch`) → `InvoiceService`
groups uninvoiced ledger entries per subscriber into an `Invoice`
(DRAFT → SENT → PAID, or VOID). A subscriber whose balance covers the whole new invoice
gets it already PAID from that credit (note `PAID_FROM_CREDIT_NOTE`); its
email is a receipt, sent with the drafts.

Around that chain: `InvoiceDeliveryService` sends every invoice email, after
the invoice has committed and in its own short transaction per invoice, and
only then moves it to SENT. `SubscriberStandingService` is the one place that
computes what a subscriber owes (unpaid invoices minus balance), for the admin
view, the cabinet, and every email. `SituationEmailService` sends the
on-demand and Saturday "where you stand" emails, which list drafts too, so a
real send moves those drafts to SENT; `ReminderPolicy` decides who
gets the Saturday one (not within a week of an invoice email, and debts under
`app.email.reminders.small-debt-threshold` only on the first Saturday of the
month). `BillingTime` owns the
Europe/Kyiv zone: use `BillingTime.currentMonth()`, never `YearMonth.now()`.

Incoming money is read from the bank, not entered by hand: `BankSyncService`
polls the Monobank personal statement (`app.bank.mono`, token in
`MONO_API_TOKEN`) every five minutes in prod. Polling rather than Mono's
webhook is deliberate, because the webhook cannot send `X-Requested-With`.
Each credit from another person becomes a `BankTransaction`, unique per bank
operation. `BankPaymentService` applies it on its own when its purpose carries
a subscriber's `PaymentCode` (`FamSub FS-XXXXXX`). Failing that, it matches by
who sent it: first the sender name holding exactly one subscriber's `name` and
`surname` (any order and case; no surname, no match), then a remembered sender
(`BankSender`) as the fallback for people paying under someone else's name.
Either sender match applies only when the amount is within what the
subscriber owes plus `auto-apply-tolerance`. Anything else waits on the admin bank payments
page. Every email links to the public pay page `/pay/<Subscriber.payToken>`
(`/public/pay/{token}` here). The page prefills that purpose through an NBU QR
code (`NbuQrCode`), which needs the recipient's РНОКПП in
`PAYMENT_RECIPIENT_TAX_ID`. Payments go only to the Mono account in
`app.payment`, because that is the only account that is read. Applying goes through `InvoiceService.applyIncomingPayment`: credit the
balance, then pay invoices from it. `BankPaymentService.undo` takes a mistaken one back: it
reopens the invoices that payment paid, debits the balance, and returns the
transfer to review. It refuses when the credit has since paid something else. A transfer whose money was
already recorded by hand is filed with `markAlreadyRecorded`: IGNORED, but
linked to the subscriber, with their balance untouched.

Money a subscriber spent on the group's or the admin's behalf is a
`CreditNote` (`/admin/credit-notes`): an invoice the other way round, with an
amount, the day they paid and a required reason. It goes through
`applyIncomingPayment` like a transfer, links the invoices it paid by
`Invoice.paidByCreditNoteId`, and emails the subscriber after commit
(`credit-note-email`). Undo mirrors `BankPaymentService.undo` and stamps
`undoneAt` rather than deleting. It is the only way to give someone credit
by hand: the subscriber form no longer sets a balance. Billing-exempt subscribers are refused: they have no
balance.

Outgoing bills are read from the same statement. Every subscription is paid
from that Mono card, and each card payment carries the merchant's own amount
and currency (`$100.00`, `€9.99`) next to the UAH that left the card.
`BankChargeService` keeps a `BankDebit` for every payment whose merchant some
`BankMerchantRule` mentions (merchant substring + currency + exact original
amount → service, or → ignore) and adds a matching one to that service's
`Charge` for its month, creating the charge if needed; a payment on the 25th
or later (`charge-next-month-from-day`) counts for the next month. It never
touches on its own a charge that is already split into ledger entries or was
typed in by hand, and anything unmatched waits on the admin card charges page,
where charging it can remember the amount as a new rule. Payments on hold are
charged once they settle, which is why the sync re-reads the last seven days.
Deleting a charge returns its card payments to review. A service with
`fixedMonthlyCharge` (YouTube, billed by Google in UAH) is instead charged its
price daily-idempotently by `FixedChargeService`.

Subscribers can also track debts between themselves (`peer/`, the cabinet's
Friends tab, `/subscriber/peers`). It is a notebook, deliberately outside the
chain above: a `PeerInvoice` never touches `Invoice`, `Subscriber.balance`,
standing, reminders or the bank sync, because that money goes from one
subscriber to the other and never through the admin's account. Two subscribers
first connect with a `PeerConnection`: one asks by email, the other accepts.
A request is stored and answered the same way whether or not the email is a
subscriber, and a declined one still reads as pending to the requester, so the
feature cannot be used to find out who is in FamSub. Then either can invoice
the other; the creditor marks it paid, reopens or cancels it, and the debtor
can say they paid (which only notifies) or decline. `PeerService` publishes a
`PeerEmail` per change, sent after commit through the one `peer-email`
template with Reply-To set to the other subscriber rather than the family
inbox. The admin has no screen for any of it.

A subscriber is archived when they have no current or upcoming membership,
nothing unpaid or waiting to be invoiced, and a zero balance
(`SubscriberService.isArchived`). It is derived on every read, never stored,
so adding a membership or a charge brings them back on its own.

Two write paths bypass the ledger: manual/duplicated invoices
(`InvoiceOrigin.MANUAL`) and `Subscriber.balance`, a prepaid credit that
`payFromBalance` draws down. The amount drawn is recorded in
`Invoice.balancePaidAmount`, and moving that invoice out of PAID refunds it. Undo is handled by `RecoveryService`, which
deletes a whole cost run or invoice run and stamps the batch/run as undone;
that is why `CostCalculationBatch` and `InvoiceGenerationRun` exist.

Conventions worth preserving:

- JPA entities are mutable classes with nullable `var`s and no-arg
  construction; callers use `requireNotNull(...)` at the mapping boundary.
  Do not convert them to data classes.
- Request/response DTOs are `data class`es in `<Feature>Dto.kt` or a
  dedicated file; mapping extensions are private in the service that owns them.
- Admin endpoints live under `/admin/**` (`hasRole(ADMIN)`), the self-service
  cabinet under `/subscriber/**` (`hasRole(SUBSCRIBER)`), and anything
  unauthenticated under `/public/**` or `/auth/**`. Authorization is enforced
  by URL pattern in `SecurityConfig`, not by annotations — a new top-level path
  segment is unprotected until it is added there.
- **Every admin mutation writes an audit record** via
  `AdminAuditLogService.log(...)` from the controller, with the acting account
  resolved by `AuthenticationUtil.resolveAccountId`. Follow this for any new
  mutating admin endpoint.
- Money is `BigDecimal` with scale 2 and the currency is hardcoded UAH (`₴`).
  Splits go through `CostCalculationService.splitByWeight`, which works in
  integer cents and distributes the remainder to the first participants, so
  the parts always sum to the total. Do not reintroduce floating point or
  naive division.
- `YearMonth` is persisted as `VARCHAR(7)` via
  `converter/YearMonthConverter.kt`.

## Authentication

Google OIDC only, with a server-side session cookie (`JSESSIONID`) and CORS
credentials allowed for `app.web-domain`. CSRF protection is
`RequestedWithHeaderFilter`, not Spring's token: every non-GET request must
carry `X-Requested-With`, and the client sends it through `apiFetch`. Never
exempt an endpoint from it. A release that needs both sides deploys the
frontend first. `AccountOidcUserService` refuses to
create an account unless the email already matches a `Subscriber` row or a
pending `AdminInvite` — signup is closed by design. Admin rights are granted
only by accepting an emailed invite token (SHA-256 hashed at rest, 7-day
expiry). Password accounts do not exist: `Account.password` holds a random UUID
for Google-created accounts and nothing authenticates against it.

## Building and testing

`./gradlew build`. The Spring tests (`FamSubBeApplicationTests`,
`WriteFlowSmokeTest`) are marked `@ThrowawayDatabaseTest`: Testcontainers
starts a `postgres:16` for them, so Docker must be running, and Flyway builds
the schema from V0. Never give a Spring test the datasource from `.env`: it may
be an SSH tunnel to prod, and the smoke test writes services, subscribers,
charges and invoices (it did once, leaving January 2031 invoices in prod). CI
deliberately runs `bootJar -x test` and therefore
never executes tests — if you add a test, it only ever runs locally, so prefer
plain JUnit + Mockito unit tests (as in `invoice/`, `accounting/`, `finance/`)
over Spring-context tests.

Configuration comes from `.env` (gitignored, never commit it) imported through
`spring.config.import`. `application-dev.yaml` sets `app.email.dry-run: true`,
which makes `DefaultInvoiceEmailService` write the rendered HTML to
`temp/rendered_email.html` instead of calling ZeptoMail. Keep it that way for
local work; a dry-run send still returns `true`, and callers deliberately skip
status transitions when `dry-run` is on.

## Known sharp edges

Do not "fix" these silently in an unrelated change; they are load-bearing or
deliberate, or they need their own commit and a decision from the owner.

- `ddl-auto` is `validate`: migrations are the only thing that may change the
  schema, and the application refuses to start if the entities disagree with it.
  `V0__Baseline_schema.sql` captures the tables Hibernate had created implicitly
  before migrations existed. It is guarded so it is a no-op on databases that
  already ran `V1`–`V10`, and it applies out of order there
  (`spring.flyway.out-of-order: true`). Once every environment has V0 recorded,
  that flag can go.
- `Subscriber.balance` cannot be set through the subscriber create/update
  requests; credit moves only through credit notes, bank payments and
  invoices, each of which records why. There is still no balance transaction
  table: the history is spread over those rows and `admin_action`.
- `Subscriber.billingExempt` covers family and dependants: they take part in
  cost splits, so everyone else's share stays correct, but their invoices are
  created already PAID and their balance is never touched. Enabling it also
  settles every invoice they currently owe. It is a waiver, not a payment
  method.
- An invoice can reach VOID only through `voidInvoice`, including when the
  status endpoint is asked for VOID, and it can never leave VOID. Voiding a
  ledger invoice releases its ledger entries back to the uninvoiced
  pool so the cost can be regenerated. Any status can be voided: a PAID
  invoice credits its amount to the subscriber's balance (not when it was a
  billing-exempt waiver) and keeps `paidByBankTransactionId`, so undoing
  that bank payment still debits it; only a SENT one gets the "don't pay
  it" cancellation email.
- To drop lines from an invoice for good, `InvoiceService.writeOffLines`
  marks that `LedgerEntry` written off (`writtenOffAt`, `writtenOffReason`),
  voids the invoice, and reissues the other lines as a new invoice dated
  today (a PAID one is credited back first, as in a void). Voiding a
  ledger invoice in the admin asks whether its lines are billed again
  (plain void) or written off (all lines through `writeOffLines`). A written-off entry stays linked to the voided invoice, which is
  what keeps it out of the uninvoiced pool; voiding never releases one.
  Nobody pays that amount, so its charge's ledger entries no longer sum to
  the charge total. That is the only way to redo part of an
  invoice run after it has gone out — `RecoveryService.undoInvoiceRun` requires
  every invoice in the run to still be DRAFT.

## Finishing work

After completing a requested implementation and its verification, stage only the
files that belong to that task and create a focused commit. Split unrelated
concerns into separate commits rather than one sweep; where a single file
genuinely carries two concerns, say so in the message instead of pretending the
commit is narrower than it is. Do not include unrelated working-tree changes,
and do not amend an existing commit unless asked. Report the commit hashes in
the handoff.

Never end a task with the work sitting uncommitted. The only exceptions are when
the user explicitly asks for that, or when the work is blocked or waiting on a
material decision from them — and in those cases say plainly that the changes
are uncommitted and why.

Then push. The owner's standing instruction for this project is to commit
**and push** every finished task, without asking. Pushing to `main` deploys to
prod, so push only after the build and tests pass, and when a task spans both
repositories push this one before `fam-sub-fe` unless the change needs the
frontend first (see Authentication). Do not push work that is blocked or
waiting on the owner's decision.

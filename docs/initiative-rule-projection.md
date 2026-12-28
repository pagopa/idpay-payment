# Initiative rule projection — Payment-owned initiative rules

**Status: implemented.** Decision of 2026-12-24: `idpay-payment` decouples from the
reward calculator's rule model by **projecting** the portal initiative events into a
Payment-owned collection instead of reading the shared, Drools-oriented `reward_rule` document.
The portal + `idpay-rule-update` topic remain the single source of truth; Payment becomes the
owner of the rules **it enforces**. `idpay-reward-calculator` is unchanged. There is no
read-source flag and no cutover: the system is not in production, and the first production
release reads `payment_initiative_rule` directly.

## Why

After PR #666 Payment evaluates barcode rewards locally (`BarcodeRewardEvaluator`) from a small
slice of the initiative (`BarcodeRewardPolicy`: flat `PERCENTAGE` reward on `DISCOUNT` initiatives,
beneficiary type `PF`/`NF`, validity period, `maxAuthorizations`, product caps, voucher settings).
Reading that slice out of the calculator's `reward_rule` document required ~160 lines of defensive
whitelist decoding that hardcoded the calculator's DTO class name
(`it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO`) and rejected every field it could not
represent — so any calculator schema change failed barcode authorization with
`503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE` on the money path. Several consumers
(merchant, admissibility assessor, ranking, reward notification) already project
`idpay-rule-update` into their own stores; this follows the same pattern.

## The `payment_initiative_rule` collection

One document per initiative, keyed by `_id = initiativeId`. Written only by the projection
pipeline; read by the evaluation read path (`BarcodeRewardPolicyRepository`) and by the
voucher-settings readers (`BarCodeCreationServiceImpl`, `CommonCreationServiceImpl`,
`RetrieveActiveBarcodeImpl`, `PdfServiceImpl`, via `InitiativeRuleRepository`).

| Field | Type | Notes |
| --- | --- | --- |
| `_id` | string | initiative id |
| `initiativeName` | string | display name, used by the voucher/transaction records (the old `RewardRule` reader carried it inside `initiativeConfig`) |
| `policyVersion` | int | always `1`; unknown versions are rejected at read time |
| `rewardPercentage` | decimal | flat reward percentage, 0–100 inclusive |
| `beneficiaryType` | string | `PF` or `NF` |
| `startDate` / `endDate` | date | ordered, validated at write time |
| `maxAuthorizations` | long / null | `trxCount.to` normalized at write time (`toIncluded ? to : to - 1`); null = unlimited |
| `beneficiaryBudgetCents` | long / null | assigned beneficiary budget, when published |
| `productCaps` | map / null | product type → cap cents; absent = uncapped, empty = no product types |
| `voucherDurationDays`, `dynamicVoucherEnabled`, `authorizationExpirationMinutes`, `pdfVoucherTemplate`, `pdfLogoURL` | mixed | voucher settings Payment uses for issuance/expiry/PDF |
| `extendedVoucherEnabled` | boolean / null | BV-167 initiative setting: `false` rejects extended-voucher creation (`400 PAYMENT_EXTENDED_VOUCHER_NOT_ALLOWED`); null/true = allowed |
| `organizationId` | string / null | |
| `sourceUpdateDate` | timestamp | update date of the source event (live projection) or of the `reward_rule` document (backfill); feeds `SnapshotId(initiativeId, updateDate)` and the ordering guard |

## Projection pipeline

`InitiativeRuleUpdateConsumer` (Spring Cloud Stream binding `ruleUpdateConsumer-in-0`, topic
`idpay-rule-update`, group `idpay-rule-update-payment-consumer-group`, `startOffset: latest`)
feeds `InitiativeRuleProjectionService`, which maps the raw payload with
`RuleUpdate2InitiativeRuleMapper` and writes through `InitiativeRuleRepository` (order-safe upsert:
an incoming document is applied only when the stored one is strictly older, so replays,
duplicates and out-of-order deliveries never corrupt or roll back a projection).

Outcomes per event:

| Outcome | Condition | Effect |
| --- | --- | --- |
| `PROJECTED` | representable DISCOUNT initiative | order-safe upsert |
| `REFUND_INITIATIVE` | `REFUND` initiative | nothing projected; any stale policy document removed (a DISCOUNT→REFUND switch must not keep enforcing an old policy); no alert |
| `DEACTIVATED` | `enabled: false` | policy document removed; no alert (deliberate portal action) |
| `REJECTED` | identified initiative Payment cannot represent (non-`PERCENTAGE`/reward-groups rule, missing `rewardValue`, out-of-range percentage, `PG`/missing beneficiary type, missing/unordered dates, `daysOfWeek`/`threshold`/`mccFilter`/non-empty `rewardLimits` predicates, invalid `trxCount`, invalid product caps, unknown reward type) | alert on `idpay-errors` + removal of any stale policy document, so an unusable initiative fails loudly at spend time (`503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE`) instead of enforcing stale rules |
| `MALFORMED` | payload unparseable or missing identity/core sections (`initiativeId`, `updateDate`, `general`, `rewardRule`) | alert on `idpay-errors`; the last known good projection is kept (an untrusted event must not destroy good state) |

Validation happens **at publish time**, never at spend time: a non-representable initiative is
quarantined (no document + alert) when the portal publishes it. Initiative deletion travels on
`idpay-commands` (`DELETE_INITIATIVE`): `ProcessConsumerServiceImpl` now also removes the policy
document, mirroring the calculator's removal of the shared `reward_rule` document.

The event `status` field is intentionally ignored (the previous reader never checked it);
unknown portal fields are ignored — the projection enforces the semantic contract, not a
whitelist of field names. **A portal initiative-contract change to the modeled fields must be
mirrored in `RuleUpdate2InitiativeRuleMapper`.** A calculator schema change no longer affects the
policy evaluation path (reward percentage, period, caps, counts, beneficiary type) nor the
voucher-settings readers.

The portal asyncapi spec (`RuleUpdate`) lags the live payload: the voucher/product-cap fields modeled
here (`productTypeBudgetCents`, `dynamicVoucherEnabled`, `authorizationExpirationMinutes`,
`pdfVoucherTemplate`, `pdfLogoURL`) are not documented there; the projection follows the live event
contract (the `voucher_dinamico` payload in `idpay-functional-testing/be/settings.yaml` carries
`dynamicVoucherEnabled`/`authorizationExpirationMinutes`), and unmodeled fields are ignored by the
shared `JsonConfig` mapper. Note that the calculator's typed mapper drops those two fields when it
writes `reward_rule`, so the projection can carry values the previous read path never saw.

`extendedVoucherEnabled` (BV-167) is modeled too, so the setting survives the decoupling: the portal
publishes it on `idpay-rule-update` (portal PR #411 updates the `RuleUpdate` schema), the calculator
copies it into `reward_rule` (calculator PR #395) and the backfill mapper carries it through; when
the setting is absent the field is `null` and extended vouchers keep being issued, as today.

## Voucher-settings readers

The four voucher-settings readers (`BarCodeCreationServiceImpl`, `CommonCreationServiceImpl`,
`RetrieveActiveBarcodeImpl`, `PdfServiceImpl`) read `payment_initiative_rule` through
`InitiativeRuleRepository.findById` — Payment's typed `RewardRule`/`InitiativeConfig` model and
`RewardRuleRepository` are deleted, so nothing in the codebase reads `reward_rule` anymore except
the one-shot backfill (`RewardRuleDocumentReader`, raw collection-name query).

Document existence now means DISCOUNT: the projection never writes REFUND or non-representable
initiatives, so the old `checkInitiativeType` (which rejected non-DISCOUNT documents with
`INITIATIVE_NOT_DISCOUNT`) became `requireInitiative` (missing document → `INITIATIVE_NOT_FOUND`),
and `requireMatchingInitiative` was deleted (the store keys by `_id = initiativeId`, and the
backfill mapper enforces `initiativeConfig.initiativeId == _id` at write time). `RetrieveActiveBarcodeImpl`
reads the stored `maxAuthorizations`, which the projection normalizes at write time
(`toIncluded ? to : to - 1`) — the value the old reader computed from `trxCount`.

`BarCodeCreationServiceImpl.createExtendedTransaction` additionally enforces the BV-167 setting:
an initiative projected with `extendedVoucherEnabled: false` rejects extended-voucher creation with
`400 PAYMENT_EXTENDED_VOUCHER_NOT_ALLOWED` (the check runs before any budget/amount validation;
`null`/`true` keeps today's behavior, and post-delete recreation is not re-validated, as before).

Behavior deltas versus the `reward_rule` read path:

- a REFUND initiative now fails creation with `INITIATIVE_NOT_FOUND` instead of
  `INITIATIVE_NOT_DISCOUNT` (both HTTP 404; only the body code/message differ) — unavoidable,
  Payment no longer knows non-DISCOUNT initiatives;
- non-representable DISCOUNT initiatives (non-`PERCENTAGE` rewards, temporal predicates,
  degenerate `trxCount`) are never projected: they now fail creation with `INITIATIVE_NOT_FOUND`,
  where the shared-document read used to let creation through and fail later at authorization
  time (`503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE`). Payment serves only what it can
  project — an unusable initiative fails loudly at the first touch instead of half-working;
- degenerate initiatives (`trxCount.to = 0`, `toIncluded = false`) are rejected at projection and
  absent from the collection → `InitiativeNotfoundException` instead of the old clamped `0`.

## Read path and deployment ordering

`BarcodeRewardPolicyRepositoryImpl` (evaluation) and `InitiativeRuleRepository` (voucher settings) are
the read paths: plain typed reads of `payment_initiative_rule` (no whitelist decoding, no
calculator DTO references). There is no read-source flag and no cutover — the system is not in
production, and the first production release ships with this read path directly.

Error semantics are the ones barcode authorization already has: missing policy →
`IllegalStateException` ("missing"); unusable policy → `IllegalStateException` ("Unsupported ...");
callers map both to `503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE`. The snapshot identity
keeps `(initiativeId, updateDate)`, with `updateDate` from `sourceUpdateDate`.

**Deployment ordering (required):**

1. Deploy this release (consumer + backfill). The read path reads
   `payment_initiative_rule` immediately.
2. Run the backfill (`POST /idpay/internal/payment/initiative-rules/backfill`) — direct projection
   from the existing `reward_rule` documents (chosen over a portal republish: no portal access
   needed, no coordinated republish of live initiatives, idempotent). Until it completes,
   initiatives without a policy document fail barcode authorization with the usual 503 (missing
   policy) — acceptable outside production, so run the backfill right after the deploy. Verify
   the summary and a sample of real initiatives against the shared documents.
3. Confirm the consumer group `idpay-rule-update-payment-consumer-group` is live and consuming.

The consumer group starts at `latest` on purpose: history is covered by the backfill, and replaying
the whole topic would resurrect policies of deleted initiatives (deletions travel on
`idpay-commands`, not on `idpay-rule-update`). Backfill and consumer can run concurrently: the
order-safe upsert skips documents that are as new or newer. Known narrow race: a publish landing
while the backfill is reading `reward_rule` can be overwritten by a slightly older backfill
snapshot (the two sources timestamp differently — portal event time vs calculator save time);
run the backfill in a quiet window — the next portal edit re-projects and self-heals.

## Backfill operations

Internal ops route (same exposure model as the other `/idpay/internal` routes — private
in-cluster/VPN, no per-caller credential):

- `POST /idpay/internal/payment/initiative-rules/backfill` — projects every live initiative of
  `reward_rule` into `payment_initiative_rule`; returns `{scanned, projected, skippedRefund,
  rejected, rejections}`. REFUND documents are skipped silently; non-representable DISCOUNT
  documents are reported in the `rejections` list — not alerted: the backfill is an
  operator-initiated one-shot whose HTTP response is the report, and the live consumer's
  publish-time alert remains the alerting mechanism. Numeric fields are coerced from any BSON
  number representation; dates are expected as BSON datetimes (what the calculator's Spring Data
  mapping writes). Idempotent, safe to re-run.

The backfill is a one-shot transition tool: once `reward_rule` is dismissed it and its
reader/mapper can be removed together.

## Calculator side — unchanged

`idpay-reward-calculator` keeps consuming `idpay-rule-update` (`RewardRuleMediatorServiceImpl` →
`DroolsRuleRepository.save`) and keeps writing `reward_rule` for its KieContainer; deletion stays
in `DeleteInitiativeServiceImpl`. No calculator code is touched by this task.

**Verified finding (follow-up, out of scope):** the calculator still needs DISCOUNT initiatives in
its KieContainer — `BaseTrxSynchronousOp.checkInitiative` (synchronous evaluation used by the
channels that still call the calculator, e.g. QR and IDPay Code preview/authorization) requires
the initiative to be `DISCOUNT` **and** present in the KieContainer, and `buildAll()` builds from
all `reward_rule` documents. Excluding DISCOUNT initiatives from the calculator's build is only
possible after verifying that no non-barcode channel serves DISCOUNT initiatives; barcode DISCOUNT
evaluation itself is fully Payment-local and no longer depends on the calculator.

## Deployment configuration

`idpay-deploy-aks/helm/_global/idpay-payment.yaml`:

- `KAFKA_RULE_UPDATE_GROUP_ID=idpay-rule-update-payment-consumer-group` (new consumer group);
- `KAFKA_RULE_UPDATE_BROKER`/`KAFKA_RULE_UPDATE_TOPIC` from `idpay-eventhub-01`
  (`idpay_rule_update_topic`), same Event Hub namespace as the other rule-update consumers;
- `KAFKA_RULE_UPDATE_SASL_JAAS_CONFIG=evh-idpay-rule-update-idpay-rule-update-consumer-jaas-config-idpay-01`
  (same consumer policy as merchant/admissibility-assessor).

## Assumptions worth reviewing

- `enabled: false` is treated as "remove the policy" — **confirmed with the domain owner (2026-12-26):** initiatives have no pause state, the flag always means "gone", removal is correct. The event `status` is ignored.
- `REJECTED` removes the existing policy document (fail loudly at spend time, matching today's
  503 semantics, with the alert moved to publish time). `MALFORMED` keeps the last good
  projection. If a portal contract change makes many events invalid at once, expect document
  removals plus a burst of alerts — investigate before republishing.
- Backfill timestamps (`reward_rule.updateDate`, calculator save time) and live-projection
  timestamps (portal event `updateDate`) are different clocks; the ordering guard compares them
  as instants; the quiet-window rule in the deployment ordering is the mitigation.
- `trxCount.from` does not affect `maxAuthorizations` (unchanged from the previous reward_rule-based reader).
- Physical deletion drops the ordering information: after `enabled=false`/`REFUND`/`REJECTED`/
  `DELETE_INITIATIVE` removed the document, a replayed older event (offset reset) or a backfill
  over a deactivated initiative whose shared document still exists can re-insert the policy.
  Mitigations: the topic is keyed per initiative, the consumer group commits offsets and starts
  at `latest`, and any subsequent portal edit re-projects and self-heals. If stronger guarantees
  are ever needed, the design option is a versioned tombstone instead of physical deletion.
- The voucher-settings readers were migrated to `payment_initiative_rule` in the same release
  (see *Voucher-settings readers* above): the behavior deltas are listed there. When
  `reward_rule` is dismissed, only the backfill trio (`RewardRuleDocumentReader`,
  `RewardRuleDocument2InitiativeRuleMapper`, the backfill route) needs removal.

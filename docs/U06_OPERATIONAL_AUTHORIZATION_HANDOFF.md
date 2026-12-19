# U06 operational authorization handoff

Status: **evidence foundations qualified; operational activation blocked**.
Baseline backend 6875ce732b2a8d3fadb224cde30d0460fd4d8313;
Android 25b67924f39e4317a8c8c6005606e895b68fb936. Their six workflows passed.
The new offline possession preflight requires exact-commit qualification.

## Owner-controlled requirements

1. Name the responsible data controller, independent consent verifier, security owner
   and custody operator. Verify lawful purpose, subject-specific consent or other
   applicable legal authority, scope, expiry, withdrawal and retention rules.
2. Choose the approved isolated signing provider (HSM or managed signing service)
   with Ed25519 capability, non-exportable key, access policy and auditable operations.
   Never place private keys, access credentials or respondent answers in GitHub or chat.
3. Use the existing untrusted proposal, independent review and third-witness ceremony.
   The external reviewer must independently verify the actual custody evidence bundle,
   organizational identities and proposed public key; a hash alone is not attestation.
4. Use ExplicitMappingCustodyPreflight to issue a fresh challenge bound to exact project,
   enrollment request, key fingerprint, ceremony commitment and external bundle.
   The custody operator signs the canonical challenge; the independent verifier verifies
   the signature against the proposal's public SPKI. The challenge expires after 300s.
   A positive proof establishes possession only, not non-exportability or legal consent.
5. Implement a separately approved activation transaction with durable nonce consumption,
   independent attestation validation, role and key checks, immutable audit, rotation,
   compromise revocation, expiry, and rollback qualification. Do not insert trust keys
   manually or treat a proposal/ceremony/proof as activation.

## Integration and promotion gates

- A: provider-specific custody adapter and transactional activation, fail-closed configuration,
  actual revocation and rotation tests; no production credentials in tests.
- B: restricted delivery with current assignment, scope, exact committed receipt, independently
  verified consent, server-derived value commitment and serialized vetoes; no-store response,
  bounded payload, no data in logs; synthetic end-to-end qualification before enabling.
- C: explicit import editor admission, encrypted baseline and working revision, native
  constraints, user-edit recovery, attachment and unsupported-type boundaries. Preserve
  previous drafts and original historical records. Current text/integer working-copy
  serialization is internal rehearsal, not editor admission.
- D: exact receipt and attempt provenance, authenticated package transmission, transactional
  acceptance, replay and interrupted-upload/recovery tests. The existing evidence method
  does not independently establish the provenance of enumerator edits.
- E: paired exact-SHA H2/PostgreSQL/Android qualification, security and negative tests,
  operator runbook, physical-device tests (deferred, not waived), owner release approval.

No historical answer endpoint, trusted key activation, or production submission authority is
enabled by this change. Never relax prior gates to promote an incomplete feature.

## Lock-ordered restricted delivery rehearsal candidate

The public internal rehearsal uses a fresh read-committed transaction, authenticates
before acquiring the work/key locks in the existing writer order, checks the exact
committed V2 receipt and live evidence after lock acquisition, and repeats the live
checks after native projection. The existing submission-provenance rehearsal remains
read-only. The rehearsal returns evidence state only; no answer endpoint is added.
Exact-commit H2/PostgreSQL qualification is pending. Work/key locking does not by
itself establish serialization against all assignment, form, or reviewer changes.
Operational authorization and owner custody gates remain blocked.


## Application mutation serialization boundary

Restricted evidence rehearsal now acquires locks in this order: project parent,
READY work item, assigned mobile actor, both independent web reviewer identities,
their current project-role rows, then the signing-key row. The project parent lock
is shared by application writers that can invalidate this evidence: mobile form
assignment changes, project membership/role changes, XForm changes and form-version
changes. User and app-user status/identity updates serialize on their own rows.
The rehearsal rechecks the committed receipt, current consent, reviewer eligibility,
native schema and key state after acquiring locks and after projection.

This is application-level serialization, not a claim that arbitrary database
administrators or direct SQL writers are coordinated. Production must deny
uncontrolled write access to these tables and retain a separately reviewed
activation/attestation process. No historical-answer endpoint or editor permission
is enabled by this batch.

Form publish/republish/deprecate/archive/validation actions also acquire the same
project parent lock before updating persisted form-version state. This closes the
separate lifecycle writer path that bypasses FormVersionService. Existing test-only
repository fixtures remain outside the production mutation contract.

## V2 receipt creation serialization

V2 mobile receipt rehearsal now uses the same project/work/actor/reviewer/role/key lock order as restricted delivery, with fresh evidence checked after acquisition. A rollback-only authenticated integration probe holds the project lock and requires receipt creation to wait, then checks that the request claim does not survive rollback. The existing V1/V2 competing-consumption test remains intact. Exact-commit hosted qualification is pending; no operational permission or answer endpoint is introduced.

## Restricted delivery commitment parity

The internal candidate now shares a bounded pure framing helper with the backend synthetic test. The fixed non-ASCII Android delivery vector is asserted directly on the backend; missing/extra paths, malformed Unicode, blank and oversized values fail closed. This is digest parity, not authentication, confidentiality or a delivery endpoint. Operational custody and independent commitment distribution remain blocked. Exact-commit qualification pending.

## Amendment provenance and source serialization

The read-only-in-effect V2 submission rehearsal now acquires the project parent, exact form, and original submission locks before the existing READY work/actor/reviewer/role/key locks. This follows protected intake's form/source/work order and rechecks the server-owned source/target relationship after locking. The attempt query also rejects an original with a persisted submission-version archive, matching ordinary protected amendment admission. The authenticated synthetic regression checks waiting on the original row and rejects an archived original even when the receipt, source XML and wire commitment otherwise match. No submission authority, write endpoint or acceptance transition is enabled. Exact-commit qualification pending; production lock-order and operational custody gates remain mandatory.

## Non-operational V2 receipt intake veto

Until a qualified operational acceptance transaction exists, a committed V2 evidence receipt on READY amendment work prevents ordinary OpenRosa replacement and protected attempt admission for the same project, assigned actor and original, including omitted work headers and alternate target versions. This conservative quarantine policy does not prevent unrelated originals or independent follow-up observations. The ordinary intake checks under the form/original locks; V2 receipt creation and delivery now use the shared project/form/original/work/actor/reviewer/role/key order and reject archived originals. HTTP regressions exercise unreserved headerless and linked amendments and an exact bound attempt; no new child, archive or completion may result. This is a veto, not an operational acceptance path. A future approved recovery/release policy for quarantined work must be explicit; do not delete immutable receipts or silently bypass the gate. Exact-commit CI pending.

## Interrupted receipt response recovery

A standalone internal read-committed recovery transaction authenticates the assigned mobile actor, acquires the shared project/form/original/work/actor/reviewer/role/key locks, and retrieves the exact committed V2 receipt using the original request ID and its shared claim and registry scope. It revalidates the signed envelope, current consent, vetoes, live schema, reviewer eligibility and unamended source. Recovery performs no inserts, does not recreate a rolled-back receipt, and does not grant access to historical answers or release the ordinary intake quarantine. Exact retries return the same receipt; V1, mismatched, rolled-back, revoked and archived-source cases must fail closed. Call outside an existing writer transaction. No HTTP endpoint or operational release policy is installed. Hosted qualification pending.

Qualified predecessor: backend afd58a76a194192935cfa3b153c97b2a661570c6 (four successful workflows); Android 3e33f480dd3c00eb356243eaf9f5e1816bad98f0 (three successful workflows against backend 5c0feafec1e6681554eaf80e78b22b69f13bb3a8). These results do not qualify production activation.

## Durable custody possession evidence

V22 installs empty append-only challenge and possession ledgers, with H2 schema parity. The internal ledger binds the 300-second challenge to the persisted untrusted enrollment, review and third-witness ceremony, derives the public key from the proposal, serializes issuance and consumption on the enrollment row, rejects a second active challenge and consumes at most one successful possession per enrollment. The signature digest and nonce are durable evidence; no private keys or respondent data are persisted. The synthetic tests cover mismatched ceremony, nonce, invalid signature, concurrent consumption and absence of trust activation. PostgreSQL migration checks assert the constraints and triggers. No endpoint, production provider, independent attestation, operator authorization or trusted-key activation is established; those remain separate owner-approved gates. Internal methods must not be exposed directly. Exact-commit qualification pending.

## Signed independent custody attestation evidence

V23 installs an empty append-only attestation ledger tied to the durable possession record. An internal verifier checks a separate Ed25519 signer against an independently supplied verifier SPKI pin, provider reference and policy digest. The signed domain binds project/enrollment/key/ceremony/external bundle and the exact consumed challenge and possession signature digests, verification evidence, and validity window (maximum 24 hours for this conservative evidence rehearsal). A finding must follow possession, be current, and use a different key from the enrollment key. No provider or verifier trust configuration is installed. The caller must obtain these pins from approved server-side custody; they must never be accepted from an HTTP body. The ledger serializes on the enrollment row and rejects replay or replacement; evidence is not key activation or proof that the external verifier actually inspected a non-exportable key. No historical-data endpoint or signing authority is enabled. Synthetic H2 integration and PostgreSQL schema checks are added; exact-commit qualification pending. Actual provider attestation, revocation/rotation, current operator eligibility, and approved activation transaction remain mandatory.

## Rollback-only rotation transaction rehearsal

The internal rotation rehearsal is default-disabled and enabled only in the disposable HTTP integration test. It rejects invocation within an existing transaction, authenticates the expected ceremony witness, locks the project, enrollment, participants and roles, revalidates the actual signed attestation against current supplied independent pins and the persisted exact statement/signature fingerprints, and checks participant eligibility and distinct identities. It accepts only ROTATION_REVIEW with a currently valid exact predecessor key and independent replacement/verifier fingerprints. It exercises actual insertion of the replacement key and revocation of that predecessor, then resolves the new key and confirms the predecessor is unavailable within the same transaction. The transaction is marked rollback-only before any writes and cannot activate either change. Tests verify rollback, wrong actor, mobile identity, wrong predecessor pin and stale witness membership. The provisional key expiry is bounded by the attestation expiry. No real provider, independently authorized operational operator, initial-pilot activation, compromise replacement, persistent activation audit or operational activation endpoint is installed. Do not enable this rehearsal with real keys or treat a positive result as approval. Hosted qualification pending.

## Activation transaction correction and lifecycle coverage

On 581c6bc both PostgreSQL jobs failed at the rehearsal's default-disabled guard: the PostgreSQL HTTP subclass overrides SpringBootTest properties and did not carry the H2 rehearsal flag. The fix explicitly enables the rehearsal in that disposable subclass; the production default remains disabled. The same batch extends the rollback-only boundary to NEW_PROJECT_PILOT (no prior project trust key) and COMPROMISE_REPLACEMENT (exact predecessor must already have a KEY_COMPROMISE revocation, which must survive rollback). V24 adds an empty append-only activation audit structure with exact project, enrollment, attestation and signing-key foreign keys. All three rehearsal paths insert and verify an audit record inside the same forced-rollback transaction. Synthetic isolated project tests exercise initial activation, an existing-key denial, compromise replacement before/after revocation, and absence of persisted new keys/audit records. PostgreSQL schema tests assert audit constraints and triggers. These policies are conservative rehearsal defaults, not authorization for actual activation. No operational endpoint, actual provider or real independent operator approval is installed; exact-commit qualification is pending.

## V24 qualification correction and final native value retention

Both PostgreSQL runs on 6bf82b5 completed all 43 HTTP integration tests successfully, including all three rollback-only activation lifecycle paths. The only failing test in each 124-test run was the V23 attestation constraint count, which must include V24's intentionally added composite unique constraint. The corrected assertion additionally checks the named constraint. Restricted-delivery candidate rehearsal now snapshots parsed native scalar values and verifies that each exact, unique native path still holds its expected value after all question events, rather than relying only on per-question success. Added synthetic mutation and missing-path regressions. No operational delivery or activation enabled. Exact-commit qualification pending.

## Bounded restricted delivery wire contract

The candidate's existing canonical commitment framing is now reusable as an internal binary wire-frame helper, capped at 2 MiB. The existing cross-platform commitment vector is unchanged; tests assert the complete frame, exact envelope, receipt/request, ordered mapped fields and absence of trailing bytes. No endpoint or authorization is added. The bytes contain historical values and must never be logged or exposed without operational approval. Exact-commit CI pending.

## Explicit V2 attempt reservation and binding rehearsal

The paired binary delivery backend 6d6e9ee and Android editor admission 972c21f completed all hosted workflows. The internal V2 attempt rehearsal is default-disabled, explicitly enabled only in disposable H2 and PostgreSQL integration suites. It uses a fresh rollback-only transaction, authenticates the mobile scope, locks project/form/source/work/participants/key, independently rechecks the committed receipt and native delivery commitment, rejects existing work or instance reservations and source-instance reuse, creates a temporary reservation, binds the actual multipart commitment, and reuses exact bound-package provenance verification under the same locks. No attempt identifier, answer, submission permission or durable reservation leaves the boundary. The ordinary OpenRosa V2 receipt veto remains unchanged. Regression checks cover repeat rehearsal, fabricated receipt, invalid native package, original-instance reuse, empty attempt registry and READY work after rollback. Actual operational attempt reservation, acceptance, committed completion recovery, provider approval and real editor admission remain outstanding. Exact-commit hosted qualification pending.

## Explicit amendment persistence and acknowledgement rehearsal

Backend 5f6b83c passed all four hosted workflows. The new internal acceptance method is default-disabled, explicitly enabled only in the disposable H2 and PostgreSQL HTTP suites. It marks a fresh transaction rollback-only before any work, retains the exact receipt and ordered scope locks through persistence, rehashes immutable XML bytes against the bound attempt, and uses the existing validation, normalization, replacement archive, record-link, work completion and protected completion byte-oracle services. Within the same transaction it checks the original XML remains unchanged and verifies exact replay acknowledgement without a second write. The external audit dispatcher and attachment storage are intentionally not invoked by this XML-only rehearsal; normal submission admission and its V2 receipt veto are unchanged. Tests exercise repeat rehearsal, rejection of altered packages and rollback of child, archive, link and acceptance, with original XML, READY work and original bound attempt preserved. No endpoint or operational acceptance authority is installed; committed explicit completion recovery and operational audit dispatch remain to be qualified. Exact-commit hosted qualification pending.

## Explicit V2 completion evidence and acknowledgement recovery

Backend 0626423 passed all four hosted workflows. V25 adds an initially empty, append-only receipt-to-attempt/work/child evidence ledger with an exact V2 claim foreign key. The rollback-only acceptance path inserts evidence in the same transaction as replacement, archive, link, work completion and accepted attempt. The internal recovery method matches the authenticated intended actor, exact signed envelope and signature digests, original receipt/request/grant/recommendation, project/work/source/target, accepted child and bound wire digest; it reuses the owner/assignment and persisted completion oracle. It deliberately distinguishes historical acceptance evidence from fresh authorization: expiry of the original grant is not in itself a reason to erase evidence of completion. This is a proposed recovery policy, subject to operational privacy approval. No answers, child ID, wire digest or fresh authority are returned. Regression checks verify recovery within the temporary acceptance transaction and denial for fabricated receipt and after rollback; migration checks assert empty schema and append-only triggers. Positive recovery across a genuinely committed explicit acceptance has NOT yet been demonstrated; the acceptance path still cannot commit. No HTTP endpoint, audit dispatcher, provider approval or operational acceptance enabled. Exact-commit CI pending.

## Committed synthetic acceptance qualification

Backend 012cd84 passed all four hosted workflows. A separate synthetic HTTP integration test now runs the private acceptance persistence core in a fresh committing transaction using test-only reflection; the only production-source entry point still unconditionally marks its transaction rollback-only, and no commit switch or controller is added. The test discards the acceptance return value, recovers completion in separate authenticated transactions, verifies exactly one child/archive/link/ledger row, checks original XML, exercises identical HTTP replay and rejects modified replay, fabricated receipts, wrong attempt and substituted signature. PostgreSQL additionally attempts UPDATE/DELETE/TRUNCATE of the immutable completion ledger. The committed synthetic records are retained until disposal of the integration database; the existing rollback and withdrawal tests still run independently. This simulates lost acknowledgement at the service boundary, not actual network interruption or Android recovery. No operational provider, audit dispatch, attachments or production acceptance enabled. Exact-commit CI pending.

## Synthetic authenticated completion HTTP contract

The committed synthetic baseline c4117b8 passed all four workflows. A test-classpath-only controller is explicitly imported into the disposable HTTP integration suite, with exact registered synthetic request metadata, real mobile Basic authentication, no-store response, and three answer-free evidence fields. The tests cover repeated completion recovery, changed wire commitment and missing authentication. No production route, live consent provider or acceptance switch is added. This is loopback HTTP contract coverage, not connected Android HTTPS or real interruption qualification. Exact-commit CI pending.

## Connected synthetic completion fixture bridge

The disposable committed acceptance test optionally publishes an atomic fixture JSON file to a test-runner-selected private directory and waits for a bounded device-pass marker. The file contains synthetic Basic credentials and receipt/attempt/hash metadata only, never source or corrected answers or signing private keys. The existing test-only HTTP controller remains registered while the device test runs. This path is test classpath only and opt-in via the JVM property u06.synthetic.device.bridge; ordinary CI tests do not wait. The file is not a release artifact. No production endpoint or acceptance switch added. Connected qualification pending.

## Connected response interruption

Backend 98437a9 and Android 4355e86 passed all seven workflows. Connected job 153435021456 explicitly recorded fixture readiness, real Android HTTPS recovery PASS and backend postcondition PASS. The test-only controller now supports one verified response delay of 25 seconds, only with the disposable bridge enabled and the exact synthetic request authenticated. Recovery has completed before the delay; the Android read timeout must interrupt the response and a new request must recover the same completion. The backend fixture requires evidence of the delay before accepting device completion. No production route or configuration switch added. This is interrupted completion-query acknowledgement, not an interrupted explicit amendment upload. Exact-commit CI pending.

## Synthetic multipart acceptance over real HTTP

The connected response-interruption baseline 4e1d098 / 6df3148 passed its required workflows after the Android rerun. The next backend candidate moves the committed synthetic acceptance fixture from direct test-method reflection into a test-classpath-only multipart HTTP controller. It resolves the receipt, attempt, signed envelope and delivery commitment exclusively from the disposable registered fixture, uses the real mobile Basic authentication and multipart parsing, and commits the existing private core in a fresh transaction only on positive no-authority evidence. Anonymous, wrong-attempt and altered-content requests must not complete the work. The valid request discards its response body and then recovers the same committed completion using the existing independent oracle. This is actual loopback multipart transport, not interrupted Android upload, attachment acceptance or a production controller. Ordinary OpenRosa intake remains vetoed, and the production-source acceptance wrapper remains rollback-only. Exact-commit H2/PostgreSQL qualification pending.

## Multipart test compile correction and post-commit response loss

The backend candidate 97138eb passed both security workflows and frontend qualification but failed H2 test compilation because the new multipart lambda parameter shadowed an existing local named body; PostgreSQL was consequently skipped. Rename that parameter without removing any assertion. The disposable acceptance controller additionally delays one successful acknowledgement for 25 seconds only after TransactionTemplate has returned and committed. The real loopback HTTP client's 20-second request timeout must expire; the test requires the post-commit delay marker, COMPLETED work and exactly one evidence row before separate authenticated recovery, without repeating the upload. Existing ordinary intake veto, rollback, replay and immutable-history assertions remain. This exercises a real loopback response timeout, not an interrupted request body, Android transport or attachment acceptance. No production code or authority changed. Exact-commit qualification pending.

## Fresh pending fixture for Android-originated synthetic upload

The backend 08cdc89 passed the PR H2, PostgreSQL, frontend and both security workflows. An opt-in test-JVM property u06.synthetic.device.upload now leaves the registered synthetic work READY and publishes the bridge metadata before acceptance; the existing 120-second signing lifetime is unchanged. The device must actually submit the exact multipart package, interrupt the post-commit acknowledgement, recover completion and interrupt one verified recovery response before signalling success. The backend independently checks the delayed acceptance marker, the existing completion marker and exact durable postconditions. No XML answers or signing private keys are exported; a synthetic XML digest is added so the device can independently reconstruct and verify the fixed test payload. Normal CI retains the loopback upload test, and the old committed bridge mode is retained for compatibility. This new mode is not qualified until the paired Android workflow runs. No production source or authorization change.


### U06-1D.5 / 1D.6 — Interrupted explicit ingress and exact retry candidate

Android c7504ba with backend 01499ec passed all three Android workflows, all 14 connected PostgreSQL/HTTPS profiles, and all three backend PR workflows. Connected job 153993668988 confirmed the pending fixture, an actual Android HTTPS acceptance timeout and independent completion recovery, and successful committed fixture postconditions. The next disposable bridge requires two separate instrumentation invocations: first, an incomplete length-declared TLS multipart request, independently observed at the buffering ingress without upstream forwarding; second, only after the fixture JVM verifies the exact reserved attempt remains unaccepted, work READY, source XML unchanged, and zero child/archive/link/completion rows, the same actor/receipt/attempt/wire/package is retried. The synthetic consumed receipt remains unique. The bridge writes a private retry marker only after these checks; the existing short signing lifetime and post-commit timeout/recovery/duplicate checks are unchanged. Ordinary loopback qualification also executes the pending database oracle before acceptance. This is synthetic, test-classpath-only evidence, not live editor/working-copy integration, an operational grant, or production admission. Exact paired CI qualification pending.

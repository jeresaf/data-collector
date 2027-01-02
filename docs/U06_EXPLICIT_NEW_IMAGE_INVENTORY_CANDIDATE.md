# U06 explicit amendment new-image inventory candidate

This candidate does not change the XML-only explicit-amendment acceptance
path. It defines a deterministic, cross-platform digest for one direct newly
selected image candidate to be used in subsequent native package qualification.

## Initial narrow profile

- One non-repeating target image field, with a simple two- or three-segment
  absolute path. Protocol metadata paths are rejected.
- JPEG or PNG only (the existing protected transport's intersection); 12 bytes
  through 1,500,000 bytes; MIME signature and actual byte digest checked.
- No original attachment reads, copy, transfer rule, file path or URI in the
  inventory contract. A digest cannot prove that the user captured the image,
  that it decodes safely, or that a native field is eligible. Those are further
  independent controls, not implied by same-content names or hashes.
- Deterministic filename compatible with the existing direct-slot protected
  native package builder, never a caller-supplied filename.
- Four-byte big-endian length framing of UTF-8 fields in the exact order in
  `ExplicitNewImageInventory`. The separate domain binds project, actor, work,
  original, target, receipt, attempt, old/new instance IDs, exact target schema,
  signed-envelope fingerprint, signature fingerprint, working revision and
  image path/name/MIME/length/digest.
- Byte hashing uses a bounded private snapshot which is wiped on exit. Return
  metadata only; no raw image, XML, persist, dispatch or authorization.

The independent synthetic PNG-header vector (not a decodable image fixture) has
12 bytes and inventory SHA-256
`f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89`.
Java and Kotlin tests assert identical inventory, deterministic naming, content
mutation, receipt/attempt/revision mutation and profile denial.

## Remaining gates

1. New local intake provenance and validated content decoding. Qualify the new
   exact target native image prompt and combined signature-evidence candidate. Wire the new image signature
   verifier to independently authenticated current parent V2 scope, committed
   receipt, approval evidence and key registry/vetoes; no such provider is
   installed by this candidate.
2. Encrypted exact-revision freeze of verified XML and one verified media
   payload, including exact filename references, multipart commitment, package
   authentication and process restart; retain existing XML-only format and rules.
3. Separate default-disabled synthetic backend native reconstruction,
   transaction/attachment-journal rollback, committed completion evidence,
   interrupt/recovery/replay and exact-byte verification.
4. Exact hosted Java 17/Android qualification and a connected PostgreSQL
   device acceptance run. Existing XML-only qualification is not evidence for
   media acceptance. No production permission is introduced.

## Qualified predecessor and signature-evidence batch

The XML-only predecessor backend b808082ec818bdfb57a775740d4e91a96ff00517
and Android 04c55e6c8ed662ff064cf82a3ea8ee8d987c200d passed all six PR
workflows. Android run 50064441150 passed all 14 connected PostgreSQL HTTPS
profiles. Job 154349743212 recorded each of the four independent process
phases, exact independent wire binding, connected native encrypted package
completion and the backend PostgreSQL exact-package completion oracle.
This qualifies the disposable XML-only native package, not production or media.

The inventory predecessor passed backend push quality run 50073073838.
A new separately domain-separated Ed25519 statement
`DC_EXPLICIT_NEW_IMAGE_APPROVAL_V1` binds the exact inventory commitment,
independent approval ID, approval evidence, policy, independent signer SPKI
fingerprint and issued/expiry times (at most 120 seconds). The inventory
commitment already binds the parent envelope and receipt, attempt, working
revision and actual image bytes. Verification checks independent expected
statement and key pins, disallows reuse of the parent signer fingerprint,
requires validity wholly within the independently supplied parent time window,
checks live vetoes before and after recomputing the actual inventory, and
returns no operational permission. No client-supplied expected state may be
trusted. Callback-based synthetic verification is evidence only, not a
production approval, native field or current custody admission.

The independent non-secret fixed public test vector has statement SHA-256
`a99ec31f711d1981c2df67fe261fb374ae2d763041a76d240b229e7e42007415`.
Java, Kotlin, and Android device tests verify it and exercise byte mutation,
parent/receipt/attempt/revision substitution, expiry, invalid signature/key
and vetoes. The Java local source-mode harness passed vector, mutation, expiry
and double veto. Exact Java 17/Android hosted qualification is pending.
The original scalar manifest and XML-only intake stay unchanged.

## Exact new-image target schema candidate

Paired backend 4fd7867b2a9dc4ecca8816bfb670d561a9030369 / Android
2a330d18cdb1d93ebe6b82b697c590aed2a3c6a2 passed all six hosted workflows,
including all 14 connected PostgreSQL/HTTPS profiles (Android run 50276951156).
Job 155078215788 retained the exact encrypted XML completion oracles.
The independent new-image signature device vector ran in the real API 35
instrumentation suite. These results do not qualify attachment persistence.

This batch adds an identical Java static target profile on both platforms,
plus independent JavaRosa form entry probes. Require exact trusted target
SHA, one inline model and instance, a single direct non-repeating explicitly
typed binary image upload with exact image/* mediatype and blank instance
leaf, and the expected authenticated scalar target paths as ordinary native
input prompts. The initial narrow subset permits only label/hint text,
static scalar binds, groups and one image upload; reject secondary/external
instances, actions, calculation/relevance/constraint/read-only attributes,
repeat/selection controls, ambiguous paths, default image names, namespaces
that cannot be unambiguously interpreted, other media and metadata targets.
The static cap is 512 KiB, 10,000 elements and bounded path/nesting depth;
actual native evaluation must independently agree, with no retained model.

The parent scalar V2 authorization remains globally upload-denying. A new
package-private *candidate* schema entry point independently verifies exact
source and target hashes, requires a genuinely new image path (no exact,
ancestor or descendant collision in the historical instance), and admits
only the qualified single upload into the distinct static/native evidence
states. It never modifies the existing scalar manifest or operational
authorization paths. The source variant remains scalar-only.

A combined evidence method verifies the independent signature and exact image
inventory, checks the native target against the target SHA, version ID and
path from the independently expected binding, then repeats signature,
inventory and live-veto checks. Mapped scalar paths must be derived by a
trusted caller from the authenticated parent manifest. Four veto checks for
the positive candidate are tested, including withdrawal after native
validation. No current production veto/approval provider is installed.
The fixed independent combined synthetic statement hash is
`efcdf5db714395ca91497758820074fe55c64133bb628d14a80e60137f498ec7`.
Static profile positive and ten negative local source-mode checks passed.
Java 17 and real Android/JavaRosa qualification pending.

The image bytes in fixed framing vectors are non-decodable synthetic header
fixtures, not proof of valid image content. Remaining gates include bounded
actual PNG/JPEG decoding, new-image local provenance, immutable encrypted
attachment package and XML reference/byte binding, rollback-safe attachment
journal and committed synthetic connected acceptance/recovery. Historical
media copying and production admission remain explicitly disabled.

### Separate bounded decoded-content evidence (U06-1C follow-up)

Predecessor native target qualification: backend `1729c113ba9b945c2b859512986814f54cbd5250`
(workflows 50287406415, 50287406531, 50287406637); Android
`e3cfb819f929a7586d203d60dc76aef028e6427a` (workflows 50287412881,
50287413520, 50287412877; connected 14/14). All six passed.

The new paired, identical Java content profile bounds input to 1,500,000
bytes, each dimension to 4,096, and total area to 4,194,304 pixels.
PNG must be RGB/RGBA, 8-bit, non-interlaced, with only IHDR, IDAT and
IEND, valid CRCs, exactly one complete bounded zlib row stream and valid
row filters. JPEG must be 8-bit baseline, grayscale or three-component,
single complete sequential scan with bounded distinct quantization and
Huffman tables, exact MCU/block entropy framing, terminal padding and EOI;
only an optional thumbnail-free JFIF APP0 header is allowed. Reject
metadata-bearing, animated, progressive, interlaced, restart-interval,
truncated, mismatched MIME, and trailing-data variants. This restrictive
initial profile does not normalize or silently re-encode media.

Backend full decode uses the known JDK ImageIO readers with an in-memory
stream, rejects reader warnings, and verifies dimensions. Android uses
ImageDecoder (API 28+, otherwise fail closed), software pixels, sRGB,
partial-image rejection and verified dimensions/allocation. Returned
evidence consists only of exact original snapshot MIME, dimensions, byte
length and SHA-256. Temporary byte snapshots are wiped and native image
buffers released, not a claim of guaranteed runtime/native memory erasure.
No plaintext temporary file, retained bitmap or upload is added.

A distinct `inspectDecodedTarget` candidate validates the signed exact
snapshot and native target, requires actual decoding, and repeats the
signature, inventory and current-veto checks after decoding (six live
checks on success). The earlier synthetic header-only vector still tests
signature/target framing but fails the decoded-content gate. The independent
real PNG signed vector binds scope SHA
`091ae3e012ba5f0c1f5eca8ead30d641439c63dc360a2459eabbae3fc8dde3f3`.
A late veto or content mutation blocks the candidate. All operation rights
remain false. No authority, endpoint, production registry, or historical
media transfer was added.

Local source-mode JDK 21 actual decode/framing: three positive and eleven
negative cases passed; independent signed PNG/inventory/actual decode and
late-veto check also passed with the native schema probe stubbed only
(the unchanged real probe passed the predecessor CI). Java 17 hosted and
actual Android qualification of the new code remain pending. Added JVM
and real device regression tests, including a signed combined native
image target, content, and approval recheck. Remaining gates: provenance,
encrypted immutable attachment package and exact XML/media binding,
rollback-safe attachment journal, committed connected acceptance/recovery.

## U06-1D-R / U06-1E: exact XML reference reconstruction

The decoded-content predecessor (backend 09f4588cccf9db97a0db1c9e6c8fb7715ee59e9a,
Android 4c3fc82550490a6bf666293eb4880a3f94cc94d5) passed all six workflows.
The next Android staging commit acbfca7e455a3ea85bc17900fb5694d13e91d45e
passed contract/security, but all 14 connected profiles failed at the
new staging device fixture: run 50382213954/job 155444510865 reported
AccessDeniedException for Files.createLink in the no-backup vault.
The Android correction uses a stable work-scoped exclusive file lock,
authenticated/fsynced encrypted temp, absence check and same-directory
atomic move with no fallback. Only cooperating publishers are covered;
hostile filesystem writers and directory power-loss/rollback are excluded.

The next paired candidate reconciles one actual serialized instance against
the independently hash-pinned exact XForm, the deterministic signed image
inventory and independently expected scalar values. Strict complete
instance shape, exact form ID/version, exact new/old metadata IDs, blank
template leaves, one exact image filename and exact scalar leaves are
required. This narrower initial serialization subset accepts only text and
canonical signed-32-bit integer mapped answers, no historic content, no
extra metadata, default values, repeated/missing/extra fields or replacement
references. The XML parser is bounded and rejects external entities,
DTDs and unsupported structure. The backend independently builds a new
JavaRosa form, applies the expected scalar values and one binary-prompt
filename with native answer APIs, serializes and checks the result.
The Android candidate uses the actual staged ciphertext, a disposable
JavaRosa model and real XForm serialization, followed by exact XML
reconciliation and a second authenticated recovery/veto check.

The identical shared reference profile derives a domain-separated
length-framed SHA-256 commitment to exact XML length/hash and the existing
signed inventory commitment. This is not the multipart wire contract or
a grant. Backend recomputes actual image decode/signature/target evidence
before and after XML reconstruction and returns metadata only.
Independent synthetic canonical reference vector: XML length 310,
SHA-256 645a44df5269f92052faffcf7cfbbb0168c0a73171d5cfaa7b7f8824bd96806a,
joint reference SHA-256 ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5.
Local JDK21 shared static profile: 1 positive + 11 negative PASS.
Real JavaRosa reconstruction, Android filesystem correction and device
serialization pending hosted CI. The synthetic independently expected
scalar map is not a production current-revision provider. Frozen encrypted
multipart package, actual backend acceptance/journal and recovery remain
blocked; no operational permission is added.


### Frozen native package qualification (next U06 implementation slice)

The preceding hosted H2 result exposed a real defect: JavaRosa 4.3.2 creates a fresh instance ID during native instance construction. The probe now independently proves the target metadata slot blank, checks the generated ID, replaces only that freshly generated identifier with the reserved ID, and requires exact native readback. Deprecated metadata remains blank before assignment.

The frozen frame is a deterministic bounded binary representation of the exact native XML and the one authenticated new image, with ordered length-prefixed scope, inventory, path, filename, MIME and SHA-256 bindings. The server-side probe independently parses the frame against an externally pinned digest, recomputes the image inventory, repeats signature, target, native XML and current authorization qualification, and returns evidence only. It is not an HTTP multipart format or an accepted submission. The independent fixture vector is 886 bytes, SHA-256 `622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957`. A focused signed-native reconstruction and frame test passed against the pinned predecessor build and its JavaRosa dependencies locally (JDK 21, source/target 17; not a complete Java 17 or hosted suite run). Negative cases include wrong pin, mutated frame, altered payload with recomputed outer digest, stale XML and late veto.

The prior Android connected run passed 13 of 14 profile jobs; the remaining interrupted-upstream profile stopped in Gradle before instrumentation. Both new revisions require fresh hosted qualification. There is no production upload, receipt, database/attachment transaction, release authorization, or power-loss durability claim in this slice.


### Protected multipart wire reconciliation and attachment rollback coverage

Hosted backend qualification at `d768a922272085cdb8e949a5deac496cbce39fc6` passed all three workflows (quality, dependency assessment, resolved Maven security). Android `38ae87bd4b256cd96618c51e11aef47e632eb1c6` passed dependency assessment; contract and connected setup failed before instrumentation because Kotlin rejected the forward constant initializer. The paired Android correction orders the envelope overhead constant before its dependent constant.

A separate evidence-only multipart candidate reads each of exactly two bounded parts once, rejects duplicate/extra fields, wrong XML or image names/MIME and inconsistent byte counts, recomputes the actual inventory and frozen frame from that private snapshot, checks the independently supplied package pin and protected U08 wire pin, and repeats the full signed/decoded native XML qualification and current veto. Independently computed wire SHA-256 for the 310-byte XML and 77-byte PNG fixture is `7a08bfc6efdb991eade8a244aa8b657b43db9b8abd7b158d81c4cbbd83d310ec`. Existing protected XML-only intake and explicit acceptance rules remain unchanged. The Android candidate computes the same existing protected wire contract against actual native bytes and signed inventory, including the exact server attempt binding, on freeze and recovery; this is not a transport or attempt admission decision.

Focused local harness passed with the exact hosted pinned backend artifact (17286769837; SHA-256 fba83f6bda593f87b96440eb265489f10ef6cd4ecd11880db751d77d43782afb; JDK21 source/target 17, local counting MultipartFile fixture instead of Mockito). Hosted JUnit/Android and database qualification are pending. The disposable integration fixture additionally performs actual managed AttachmentService storage of the 77-byte PNG in an outer rollback-only transaction and verifies exact file/hash/row before rollback, no row/file afterward, and preservation of the earlier committed file. This is storage rollback coverage, not acceptance of an explicit image amendment: actual submission/attachment/receipt atomicity, trusted current scope provider, connected upload and restart/replay are still outstanding. No production grant or switched intake path is added.


### Owned multipart and synthetic protected transaction/recovery qualification

At backend `fb2c509f721a31832b7340b786805b3101808d6f`, all three hosted workflows passed, including the earlier real attachment-store rollback fixture. Android `18af51eea5fe54d4210da3bad3f6308feb66b954` passed security and client contract. Connected run 50439668358 passed 13/14 profiles and both preparation jobs. The only failed job (155635583031, bound-amendment) reached the older graphical finalization phase; the initial 23 tests including new-image device tests passed. No root-cause inference from the missing detailed graphical assertion is made.

The wire probe now transfers ownership of the exact authenticated bounded XML/image snapshot to a scoped immutable multipart adapter. It never re-reads the mutable input files, cannot export the snapshot to a local file through MultipartFile, rejects access after close, and wipes its owned arrays on close. JVM copies obtained by consumers are not promised to be wiped. The existing digest-only interface keeps returning evidence, not authorization. Tests exercise attempted replacement of the original multipart and attempted mutation of adapter-returned byte copies and lists.

A new disposable test-classpath fixture creates a real source and exact published image-target version, reserves and binds a protected U08 amendment via authenticated loopback HTTP, independently signs synthetic image evidence, and passes the qualified private snapshot into the existing generic protected intake under real mobile authentication. The outer transaction is first forced to roll back and checked for absence of child submission, archive, link, attachment row and payload, while READY work and original source remain. The second transaction commits, checks digest-only completion via the real status route, repeats the same exact submission without another write, and tests refusal to acknowledge deliberately corrupted synthetic committed media. All tests are pending on this new commit. This is generic protected-intake transaction qualification, NOT operational explicit V2 media acceptance or a server approval registry. The production explicit XML-only guard stays unchanged; no route, issuer, trusted capture/revision provider or real committed V2 image receipt is added. Actual connected media transmission, separate authority qualification, restart and interrupted-media recovery remain open.


### Generic completed-media reconciliation candidate (U06-1E follow-up)

The dependency-remediation predecessor backend `1c55f1903c8d993b4593e58f5a6d27a14ef82c2a`
and Android `c2ce68a86a7a9fa197c57ac1501bfa8ea8786365` passed all six
exact-head workflows, including H2, PostgreSQL, frontend unit/build/E2E,
both backend security gates, Android contract/security and all 14 connected
profiles (run 52753544020). The predecessor qualifies the disposable generic
protected media transaction, not explicit V2 media acceptance.

An identical Java completion profile on both platforms now reconciles
independently pre-dispatch pinned approval scope, inventory, target, parent
envelope/signature, revision, receipt, form, client request and exact
frozen package metadata with the generic authenticated attempt status.
It independently recomputes deterministic image naming, inventory,
reference and existing protected wire commitments, requires exact completed
attempt/child/source/version/actor/instance identity, null amendment visit,
exact XML length/digest and exactly one matching media name, MIME, length
and hash. No answers, source media or raw bytes are returned. The candidate
commitment is separately domain-framed and binds the resulting child ID;
it is NOT a verified V2 receipt, signature, grant, acknowledgement,
permission to delete a frozen package, or retry/send permission. Expected
pins must be independently authenticated before dispatch. The generic
status itself does not attest receipt consumption or capture provenance.

Independent fixed candidate vector: SHA-256
`7db7e551d693b00585477e97794b4e40868eb13e0ada28c37234d5296dbf1a39`.
Local JDK 21 source-mode execution of the exact shared profile and its
test assertions passed 15 checks (not hosted Java 17). The disposable
backend test separates its pin from closed snapshot bytes, verifies the
actual authenticated loopback status is not reconcilable while READY or
after rollback, reconciles after commit, and checks equality on replay
and synthetic corruption restoration. Android device tests use the real
encrypted frozen package, reopen the package and compare against a
strict synthetic status, test the fixed vector and reject mismatched or
malformed evidence. Actual connected image send, current independent V2
image approval/receipt authority and a durable explicitly receipt-bound
completion protocol are still outstanding. No production route, grant,
issuer, authority, recovery marker, authentication relaxation or schema
change is added. Exact hosted qualification pending.

### Real binary HTTP ingress and lost-acknowledgement transaction rehearsal

Predecessors qualified: backend `01a3e5281cd57fbf2de92ae66201f5a66ddda325`
passed all three hosted workflows. Android `514302a58ae1c72c69fa2ae092e60629a56b8123`
passed client contract, dependency security, both connected preparation jobs
and all 14 PostgreSQL HTTPS emulator profiles (run 53264913180).
Job 164954879543 emitted both independent image pin instrumentation PASS
markers and `U06_EXPLICIT_NEW_IMAGE_COMPLETION_PIN_PROCESS_RESTART_PASS`.
This is actual app force-stop recovery of a synthetic generic completion
candidate; no connected image upload was claimed there.

The disposable H2/PostgreSQL new-image transaction test retains the existing
real outer-transaction rollback check. It now sends the binary multipart
body over a real loopback HTTP connection to a test-classpath-only synthetic
image acceptance adapter. The private registry holds server-generated
synthetic approval, exact receipt/work/attempt and pinned package/wire
identity. The adapter feeds actual parsed multipart bytes to the signed
new-image wire probe, persists only its immutable qualified snapshot via
the real authenticated generic protected intake and never exports a grant.
Wrong image bytes, changed XML, MIME, duplicate media, work/attempt/receipt,
current synthetic veto and a different authenticated account deny; generic
wrong-wire ingress also denies. The test proves no child, archive or link
before dispatch and continued admissible attempt status.

The accepting transaction commits before the test-only response barrier.
The real HTTP client cancels the unacknowledged request while the success
response is withheld, then uses authenticated generic GET to reconcile the
pre-dispatch candidate. The test independently checks exact committed XML,
managed media bytes, hash, answer linkage, source preservation, one archive,
link and accepted attempt. Exact replay via the real generic OpenRosa
HTTP endpoint must not add rows; altered or corrupted media must deny
without repair. The original test-only closed snapshot and rollback
oracle remain. No HTTP request body, image, credentials or answers are
exported as qualification evidence.

Scope remains synthetic. The test-only route is registered by the existing
test configuration, with fixture-supplied approval and deterministic
test clock; production routes/services, parent V2 receipt consumption
and authority are unchanged. Real Android-to-server media transfer and
actual independent current V2 receipt/revision/capture authorization
remain open. Exact-head backend H2/PostgreSQL/security qualification is
pending; Android remains on the last fully passing backend pin until it is
safe to advance.

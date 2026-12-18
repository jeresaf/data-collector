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

1. Independently qualified target native image prompt, new local intake
   provenance and validated content decoding. Wire the new image signature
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

# U06 explicit amendment new-image inventory candidate

This isolated candidate does not change the XML-only explicit-amendment acceptance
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

1. Independent signed or server-owned new-image scope that does not enlarge
   the existing signed historical scalar manifest, live authorization checks,
   independently qualified target native image prompt, new local intake
   provenance and validated content decoding.
2. Encrypted exact-revision freeze of verified XML and one verified media
   payload, including exact filename references, multipart commitment, package
   authentication and process restart; retain existing XML-only format and rules.
3. Separate default-disabled synthetic backend native reconstruction,
   transaction/attachment-journal rollback, committed completion evidence,
   interrupt/recovery/replay and exact-byte verification.
4. Exact hosted Java 17/Android qualification and a connected PostgreSQL
   device acceptance run. Existing XML-only qualification is not evidence for
   media acceptance. No production permission is introduced.

This candidate is prepared independently of the XML-only connected workflow,
and should not be integrated until that predecessor is qualified.

# Post-U08 dependency qualification

## Retained functional checkpoint

Backend/frontend `9901008733cae2ee416a59ef42a01367b31843db` and Android
`75b8f684ccec7c0caffc23f33c3a2587c67e4cf1` passed backend CI #1031,
Android contract #43, and connected #147 (14/14 profiles).
Backend production datasource changes `0b2c367ec09036308a8640cbbca02749ce42190c`
passed CI #1033 independently. These are functional checkpoints, not security clearance.

## Security baseline

CI #1033 frontend installation reported 18 vulnerabilities: 5 moderate,
10 high, 3 critical. Individual advisory IDs, reachability, runtime versus
development scope, and available fixes require the retained audit reports.
Do not infer exploitable production vulnerabilities from installation totals alone.

The dependency security workflow audits the full npm lockfile and production-only
graph; either scan fails on high or critical findings or incomplete evidence.
The Maven OSV scan uses the POM and transitive resolution, failing on reported
findings. It does not fully cover Maven test-scoped dependencies or container
OS/Python packages. A passing scan is not a complete security audit.
The Android repository has its own locked Gradle dependency assessment.

Review findings by affected component, advisory, resolved version, scope,
and compatible upgrade path. Preserve evidence; do not force upgrades, suppress
advisories, or change lockfiles without regression qualification. Release closure
requires documented triage of unresolved findings and the exact paired functional
gate. Physical-device and production deployment approval remain deferred.

## First advisory-driven remediation candidate

Baseline security run 47701901574: full npm graph 18 findings (3 critical,
10 high, 5 moderate); production graph 5 high (axios, vue,
@vue/server-renderer, follow-redirects, source-map-js). Critical dev
findings include vitest, tinypool and cross-spawn. Candidate preparation
uses npm itself to generate manifests for axios 1.20.0, Vue 3.5.42,
Playwright 1.65.2 and compatible transitive updates. It does not change the
authoritative frontend manifests until generated evidence is reviewed.
Vite/Vitest major-line migration remains a separate compatibility task.

Maven scan found vulnerable Spring, Tomcat, logging, Jackson, PostgreSQL,
Bouncy Castle and POI components among others. The first upgrade moves to
Spring Boot 3.5.16 (Java 17), aligns Flyway core/module/plugin at 11.7.2,
uses BOM-managed test versions, updates POI/Commons IO and applies
family-aligned overrides for reported Tomcat, Bouncy Castle and logging
findings. This is an intermediate compatibility candidate, not a claim
of ongoing OSS support or clearance. Spring 7/Boot 4 migration or supported
maintenance needs separate evaluation for remaining advisories. Full
H2/PostgreSQL/HTTP and frontend gates plus a new scan must pass before
updating the Android backend pin. Do not change migrations to conceal
upgrade incompatibilities.

Android connected #148 passed 12/14; both remaining failures were first-launch
Espresso focus exceptions. Exact unchanged-run rerun requested. Android
OSV scan reported findings in multiple module lockfiles; scope-aware
triage and native build qualification remain open.

## R1 qualification and R2 tooling candidate

Backend CI #1037: 812/814 H2 tests passed; reference-item deletion and
web-session deletion failed on managed references under upgraded Hibernate.
Commit de4c31556a2f719860afbf4a2d39c046f377588a deletes dependent entities in foreign-key order and expands
the existing web-session test to check attachments. PostgreSQL was skipped
and must be run. The Maven scan narrowed to Jackson, Commons Lang,
PostgreSQL JDBC and Spring Web/MVC advisories. This follow-up aligns
Jackson at 2.21.7 and pins JDBC 42.7.12 and Commons Lang 3.18.0.
Spring Web/MVC findings list 7.0.9 as a fixed version; Boot 4/Framework 7
compatibility is a separate unresolved gate, not an isolated Spring jar override.

Frontend candidate #1 generated manifests (artifact 16139811614), passed
unit/build and all 20 browser tests, and produced zero production findings.
Full audit still reported 3 critical, 3 high and 5 moderate findings
(artifact 16138914312). The second candidate uses Node 22, Vite 6.4.6,
Vitest 4.1.12, plugin-vue 5.2.4 and compatible targeted transitive updates.
Authoritative manifests remain unchanged until reviewed and imported.
No force upgrade or vulnerability suppression.

Android connected #148 passed all 14 profiles on rerun against
backend 6b6c91b772f3646c4c3a956a6f07c5367ac5b869 and Android
261e3f58aa142d09a7f7b5e17428946a5ecbe5d7. Security scans remain failing.

## Follow-up qualification

CI #1041: 813/814 H2 tests passed; the web form session/attachment deletion
fix passed. Reference item audit flush and parent list deletion still
reported transient ReferenceItem references. The new candidate removes
owning-side properties and relationships explicitly before deleting items,
uses the same deletion helper for list deletion, and checks remaining
cross-list items, properties and links in the original integration test.
PostgreSQL is still pending.

Maven security assessment #4 lists three remaining Spring Web/MVC advisories
(GHSA-549f-4rpc-3rw9, GHSA-j9f9-w8pj-32f8, GHSA-pc63-qcmh-9cmg).
The previously reported non-Spring components no longer appear in that scan.
No advisory exceptions have been introduced.

Frontend candidate #3 failed npm resolution with edgesOut before manifest
retention. Its incomplete candidate audit is not comparable with candidate
#1. The replacement generates one fresh lockfile in disposable CI from
explicitly selected direct versions. This can change more transitive
versions than the first candidate; inspect the resulting lockfile, run
all regressions and audit before promoting. No authoritative lockfile change
is included in this commit.

## Functionally qualified Boot 3.5 checkpoint and next candidate

Backend 0a610bccc5e8fcd308e3d9533e0c5ee6f5f4111b passed CI #1043: 814 H2, 115 PostgreSQL, zero failures/errors/skips,
and existing frontend unit/build/browser gates. Retain this exact checkpoint.
Security #5 still reports the three Spring Web/MVC findings. Frontend candidate
#4 failed npm 10 resolution with edgesOut before lockfile generation; its
ENOLOCK audit is not valid evidence. Pin npm 11.21.3 on Node 22 for the
disposable candidate; do not disable peer dependency validation. See npm/cli
issue #9787 and npm v11 changelog. Run the audit only after successful generation.
Candidate #1 reports remain valid for its own generated lockfile only.

Boot 4 assessment: use an isolated compatibility probe, retain Java 17 and
the Boot 3.5 candidate. Framework 7, Security 7, Hibernate 7, Servlet 6.1,
Flyway integration, modular test starters and Jackson 2/3 are migration
boundaries; compile success alone will not qualify the system. Prefer the
Boot 4 Jackson 2 compatibility module initially, then assess Jackson 3
separately. No standalone override to Spring Framework 7 in Boot 3.
Official guide: https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide

## C06-R2 exact frontend candidate import (2026-12-11)

Candidate #5 (run 48244161060, source bdce947a6afaa00b94a24c41b25de7bdb7ebd52c)
passed installation, unit tests, build, browser regression and both high/critical
audit gates. Artifact 16255957048 contains the exact generated manifests;
artifact 16256279267 contains full and production audit evidence.
The full graph has five moderate findings (@vue/test-utils, editorconfig,
glob, js-beautify, minimatch), zero high/critical; production has zero findings.
These are scan results, not a guarantee of absence of vulnerabilities.

The isolated promotion branch imports those bytes without re-resolving:
- package.json SHA-256 aa875947f219ac74844422ff6820277c1c8c4363693e717fdcb550a5ce4a578e
- package-lock.json SHA-256 e1e498987f9812f93c3ad974b8e3f464a7abd4286342a08fca12e9b6deba2df4

One-shot import run 48738821762 succeeded; manifest commit
b66fec622f80f22fe1a750540b2492d733431330. The importer was removed in
99da6c2aab96f0a701de556110e06a00d9a9f848. Fresh branch regression and audit
evidence are required before promotion into the consolidation branch.
No dependency advisory exclusions were added.

Backend quality gate #1045 passed on the previous consolidation head;
security #6 still reports three Spring Web/MVC findings (two critical,
one medium). Android contract #45 passed; connected #149 passed 13/14
profiles and both preparation jobs. The bound-amendment-lost-response
job (148102595946) failed at the first-launch setup of
historicalRecordOffersIndependentVisitButNeverAmendment with Espresso
RootViewWithoutFocusException, before the test body; tracked task count was
zero. This is not evidence of a failed amendment assertion, nor is the
profile qualified. Android security #2 remains failed. C06-R3, C06-R4 and
C09 remain open; no physical-device or production acceptance is asserted.

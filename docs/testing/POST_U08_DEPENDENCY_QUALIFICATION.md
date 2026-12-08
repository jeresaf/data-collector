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

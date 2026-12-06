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

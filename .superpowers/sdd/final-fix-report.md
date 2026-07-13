# Final Review Fix Report

## Status

Complete. All final-review findings were addressed with regression coverage.

## Changes

- Added `VlmProviderResolver`, which resolves providers from Spring's provider map by the configured stable bean id. `vlm.locator.provider` now controls selection, multiple providers no longer create single-bean ambiguity, and an unknown id returns `UNKNOWN_PROVIDER` without invoking a provider.
- Named the mock provider bean `mock`, matching the approved YAML value.
- Preserved provider results in rejected `LocateDecision` values when a provider returned a candidate. Replay rejection debug output now includes the rejection reason and available provider, confidence, bbox, and click point, while never including screenshot/Base64 data.
- Added a Spring `ApplicationContextRunner` integration test proving property binding (including the nested mock response map), multi-provider bean resolution, configured provider selection, and startup rejection of invalid safety configuration.
- Added startup validation for provider and all externally configurable numeric safety values. Defaults remain unchanged: `0.85`, `0.35`, `0.35`, `0.03`, and `0.04`.
- Changed the VLM instruction to the exact approved text: `点击文字为「{targetText}」的可交互控件`.

## TDD evidence

The first focused test run failed at test compilation because `VlmProviderResolver` did not yet exist. After the production changes, the focused tests passed, including the new Spring binding/wiring test and rejected-metadata test.

## Verification

Java environment for all Maven runs:

```text
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
```

- Focused suite: `VlmLocatorTest,VlmLocatorSpringIntegrationTest,ReplayServiceVlmFallbackTest,ReplayServiceTapRetryTest,DiagnosisServiceTest` — PASS (39 tests, 0 failures, 0 errors, 0 skipped).
- Full `sync-api` suite: PASS (16 test classes, 83 tests, 0 failures, 0 errors, 0 skipped).
- `git diff --check`: PASS.

The warning emitted during `VlmLocatorSpringIntegrationTest` is expected: the negative startup-validation test deliberately supplies `confidence-threshold=1.01` and asserts that context creation fails.

## Concerns

None for the requested `sync-api` scope. Provider ids are Spring bean names by design; future providers must declare a stable explicit bean name that matches their configuration value.

# OCR VLM Fallback Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a configurable, mock-backed VLM semantic locator that safely auto-clicks a `TAP_TEXT` target only after all three OCR strategies fail.

**Architecture:** `sync-core` owns provider-neutral request/result contracts. `sync-api` owns configuration, the Mock provider, safety validation, and the `ReplayService` integration; only `ReplayService` may execute ADB clicks.

**Tech Stack:** Java 17, Spring Boot, Lombok, JUnit 5, Mockito, Maven.

## Global Constraints

- Scope is `TAP_TEXT` only.
- VLM is called at most once and only after all three OCR attempts fail.
- Default `vlm.locator.enabled=false`; unconfigured Mock targets return `notFound`.
- Automatic click requires confidence `>=0.85`, hint distance `<=0.35`, bbox area `<=0.35`, and all coordinate safety checks.
- Provider failures preserve `OcrTextNotFoundException` and the existing diagnosis flow.
- Never log screenshot Base64, API keys, or complete multimodal requests.
- Do not modify the replay-step database schema.

---

### Task 1: Provider-neutral VLM contracts

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/vlm/VlmProvider.java`
- Create: `sync-core/src/main/java/com/sync/core/vlm/VlmLocateRequest.java`
- Create: `sync-core/src/main/java/com/sync/core/vlm/VlmLocateResult.java`
- Create: `sync-core/src/test/java/com/sync/core/vlm/VlmLocateResultTest.java`

**Interfaces:**
- Produces: `VlmLocateResult VlmProvider.locate(VlmLocateRequest request)`.
- Produces nested immutable records `Point`, `BoundingBox`, `ScreenInfo`, plus reserved `OcrCandidate`, `StepContext`, and `PageKnowledge` fields in the request.

- [ ] Write tests proving `VlmLocateResult.notFound(provider, reason)` returns `found=false`, null geometry, confidence zero, and stable provider/reason values.
- [ ] Run `mvn -q -pl sync-core -Dtest=VlmLocateResultTest test`; expect compilation failure because contracts do not exist.
- [ ] Implement immutable records and the `notFound` factory. Keep reserved fields nullable/empty and coordinates normalized by contract documentation.
- [ ] Re-run the focused test; expect PASS.
- [ ] Commit only Task 1 files with `feat(vlm): add provider-neutral locator contracts`.

### Task 2: Configuration, Mock provider, and safety validator

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/config/VlmLocatorProperties.java`
- Create: `sync-api/src/main/java/com/sync/api/service/MockVlmProvider.java`
- Create: `sync-api/src/main/java/com/sync/api/service/VlmLocator.java`
- Create: `sync-api/src/test/java/com/sync/api/service/VlmLocatorTest.java`
- Modify: `sync-api/src/main/resources/application.yml`

**Interfaces:**
- Consumes: `VlmProvider.locate(VlmLocateRequest)` and VLM contract records from Task 1.
- Produces: `VlmLocator.LocateDecision locate(VlmLocateRequest request)`, where decision contains `accepted`, optional result, and stable rejection reason.

- [ ] Write parameterized/unit tests for accepted valid result and rejection of disabled, not-found, low-confidence, non-finite/out-of-range coordinates, invalid bbox, point outside bbox, oversized bbox, unsafe top/bottom area, excessive hint distance, mismatched text, and Provider exception.
- [ ] Run `mvn -q -pl sync-api -Dtest=VlmLocatorTest test`; expect compilation failure.
- [ ] Implement `@ConfigurationProperties(prefix="vlm.locator")` defaults exactly matching the spec and enable property scanning using the project's existing Spring Boot configuration mechanism.
- [ ] Implement `MockVlmProvider`: configured response by exact target text; missing response returns `notFound("mock", "MOCK_NOT_CONFIGURED")`.
- [ ] Implement `VlmLocator` validation in deterministic order; catch Provider exceptions and return `PROVIDER_ERROR` without logging request image data.
- [ ] Add disabled-by-default YAML configuration with empty Mock response map.
- [ ] Re-run focused tests; expect PASS.
- [ ] Commit Task 2 files with `feat(vlm): add mock locator and click safety gate`.

### Task 3: TDD integration into TAP_TEXT replay

**Files:**
- Create: `sync-api/src/test/java/com/sync/api/service/ReplayServiceVlmFallbackTest.java`
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

**Interfaces:**
- Consumes: `VlmLocator.locate(VlmLocateRequest)`.
- Preserves: existing `executeStep(ReplayStep, String, int, int, String, List<String>)` signature for current callers.

- [ ] Write tests: OCR first/second/third success never invokes VLM; all OCR failures plus accepted VLM clicks normalized VLM coordinates; disabled/rejected/error decisions never click and throw `OcrTextNotFoundException`; debug logs contain VLM provider/confidence/reason but never the screenshot payload.
- [ ] Run `mvn -q -pl sync-api -Dtest=ReplayServiceVlmFallbackTest test`; expect failure because `ReplayService` has no VLM dependency/fallback.
- [ ] Inject `VlmLocator` into `ReplayService`.
- [ ] After the OCR loop fails, acquire a fresh full-resolution screenshot if the latest attempt image is unavailable, build the request with action type, target, instruction, screen dimensions, recorded hint, and empty reserved fields, then invoke VLM exactly once.
- [ ] On accepted result, add concise debug entries, call existing `adb.tap`, and return VLM coordinates. On rejection, add the stable reason and throw the existing OCR exception text.
- [ ] Re-run focused integration tests and existing `ReplayServiceTapRetryTest`; expect PASS.
- [ ] Commit Task 3 files with `feat(replay): fall back to VLM after OCR exhaustion`.

### Task 4: Regression verification and documentation alignment

**Files:**
- Modify only if required by verified failures: tests/configuration touched in Tasks 1–3.

**Interfaces:**
- Verifies the complete feature; introduces no new production interface.

- [ ] Run `mvn -q -pl sync-core test`; expect PASS.
- [ ] Run `mvn -q -pl sync-api -Dtest=VlmLocatorTest,ReplayServiceVlmFallbackTest,ReplayServiceTapRetryTest,DiagnosisServiceTest test`; expect PASS.
- [ ] Run `mvn -q -pl sync-common,sync-gateway,sync-core,sync-api -am test`; expect PASS, or record an environment-only dependency/repository blocker with exact output.
- [ ] Inspect `git diff --check`; expect no whitespace errors.
- [ ] Inspect `git status --short`; verify pre-existing user changes remain untouched and only intended feature files/commits were added.
- [ ] Commit any necessary verification-only correction with a narrowly scoped message; otherwise do not create an empty commit.


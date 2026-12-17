# Inheritance Tax on Pensions – Dependencies

All outbound HTTP goes through the platform `HttpClientV2`, which is enabled by `uk.gov.hmrc.play.bootstrap.HttpClientV2Module` in `application.conf`. `AppConfig` resolves the base URLs with `ServicesConfig.baseUrl(<name>)`, which reads `microservice.services.<name>.{protocol,host,port}`. Path templates come from either `microservice.services.ihtp-report.url.*` or `serviceUrls.*`. Every URL is built once, at start-up, as a plain string. The query strings for ETMP are put together by hand, and each value is passed through `URLEncoder.encode(…, UTF-8)`.

## Overview

| # | Dependency | Type | Config key | Accessed via |
|---|---|---|---|---|
| 1 | auth | MDTP auth service (HTTP) | `microservice.services.auth` | `DefaultAuthConnector`, `IhtpAuth` / `IhtpAuthWithSessionCache` |
| 2 | pensions-scheme | MDTP backend (HTTP) | `microservice.services.pensionsScheme`, `serviceUrls.is-psa-associated` | `SchemeDetailsConnector` |
| 3 | HIP → ETMP "IHTP payment notice" API (EPID1767) | Integration gateway (HTTP, Basic auth) | `microservice.services.ihtp-report` | `IhtpReportConnector`, `HIPHeaders` |
| 4 | MongoDB | Datastore | `mongodb.uri` | `UserAnswersRepository`, `SessionSchemeDetailsRepository` |
| 5 | Datastream audit | Platform audit (HTTP) | bootstrap `auditing.*` | `AuditService` → `AuditConnector` |

---

## 1. auth

- **Base URL:** `microservice.services.auth`. Local default `localhost:8500`.
- **Headers and auth:** the caller's `Authorization` bearer token, taken from the incoming request by the bootstrap `HeaderCarrier`.

| Operation | Call | Code | Notes |
|---|---|---|---|
| Authorise and retrieve | `POST /auth/authorise` | `IhtpAuth.authorisedUser` / `IhtpAuthWithSessionCache.authorisedUser` | Predicate: `Enrolment("HMRC-PODS-ORG") or Enrolment("HMRC-PODSPP-ORG")`. Retrievals: `externalId`, `allEnrolments`. |

**Usage notes**
- The PSA id is the `PSAID` identifier of `HMRC-PODS-ORG`. The PSP id is the `PSPID` identifier of `HMRC-PODSPP-ORG`.
- Which of the two is used depends on the `requestRole` request header (`PSA`/`PSP`, case-insensitive). It does not depend on which enrolments the user actually holds.
- A missing session, or neither enrolment, raises an `AuthorisationException`, which the bootstrap `JsonErrorHandler` turns into **401**.
- A missing `externalId` raises `UnauthorizedException`, giving **401**.

## 2. pensions-scheme (association check)

- **Base URL:** `microservice.services.pensionsScheme`. Local default `localhost:8203`.
- **Path:** `serviceUrls.is-psa-associated`, which is `/pensions-scheme/is-psa-associated`.
- **Headers:**
  - `psaId: <id>` or `pspId: <id>`. The header name is the id type.
  - `schemeReferenceNumber: <srn>`
  - `Content-Type: application/json`
  - the platform headers forwarded from the caller (including `Authorization`).
- **Timeout:** `ifs.timeout`, 40 s.
- **Retries:** none.

| Operation | Method & path | Code | Notes / validation |
|---|---|---|---|
| Is PSA/PSP associated with scheme | `GET /pensions-scheme/is-psa-associated` | `SchemeDetailsConnector.checkAssociation` | `200` → body is read with `.as[Boolean]`. Any other status goes to `HttpResponseHelper.handleErrorResponse`. |

**Usage notes**
- Every business endpoint calls this check, through `SessionService.checkAssociation`.
- Results are cached in Mongo `scheme-details` under the key `<id>-<psaId|pspId>-<srn>` for `mongodb.authSessionTtl` (900 s). Each read refreshes `lastUpdated`, so the TTL slides. Negative results (`false`) are cached too.
- `false` → `UnauthorizedException` → **401**.
- Error mapping from `handleErrorResponse`:
  - 400 → `BadRequestException` → **400**
  - 404 → `NotFoundException` → **404**
  - other 4xx and 5xx → `UpstreamErrorResponse(reportAs = status)` → **the same status** to the caller.
- ⚠️ **Observation:** the class is named `SchemeDetailsConnector` but makes only the association call. It also uses the `is-psa-associated` endpoint for PSPs, with a `pspId` header.
- ⚠️ **Observation:** because the TTL slides, a revoked association can stay cached for as long as the user keeps making requests at least every 15 minutes.

## 3. HIP → ETMP IHTP payment notice API

- **Base URL:** `microservice.services.ihtp-report` (`protocol`, `host`, `port`). Local default `http://localhost:10712`.
- **Paths** (under `microservice.services.ihtp-report.url`):

| Key | Path |
|---|---|
| `submitReport` | `/etmp/RESTAdapter/pods/reports/ihtp-payment-notice` |
| `getReport` | `/etmp/RESTAdapter/pods/reports/ihtp-payment-notice` |
| `getOverview` | `/etmp/RESTAdapter/pods/reports/ihtp-payment-notice-overview` |

- **Headers:** `HIPHeaders.ihtpReportHeaders()` builds a fresh set on each call:

| Header | Value |
|---|---|
| `Authorization` | `Basic base64(clientId:secret)`, from the config keys `microservice.services.ihtp-report.clientId` and `.secret` |
| `correlationId` | random UUID |
| `X-Message-Type` | `SubmitIHTPNotice` |
| `X-Originating-System` | `MDTP` |
| `X-Receipt-Date` | now, ISO instant truncated to seconds |
| `X-Regime-Type` | `PODS` |
| `X-Transmitting-System` | `HIP` |

- **Retries:** bootstrap `Retries.retryFor`, using the intervals in `http-verbs.retries.intervals` (500 ms, 1 s, 2 s, 4 s, 8 s, so up to 6 attempts). A call is retried only when ETMP returns a status in `Constants.TransientErrorStatusCodes` (500, 502, 503, 504).

| Operation | Method & path | Code | Notes / validation |
|---|---|---|---|
| Overview (submission list) | `GET …/ihtp-payment-notice-overview?pstr&dateFrom&dateTo[&ihtPaymentReference][&ihtReference][&nino]` | `IhtpReportConnector.getOverview` | `200` → `.as[IhtpOverviewResponse]` (throws if invalid). `400`/`401`/`404` → `ErrorCodes`. `422` whose body contains `"code":"087"` → empty list. Other `422` → `unprocessableEntity`. Transient errors are retried and then mapped to `unexpectedResponse` (500). Any other status → `unexpectedResponse`. A new correlation id is used on each attempt. |
| Retrieve report | `GET …/ihtp-payment-notice?pstr[&fbNumber][&ihtPaymentReference][&versionNumber]` | `IhtpReportConnector.getReport` | Returns the raw `HttpResponse`. `200` is checked to parse as `IhtpPaymentNoticeRetrievalResponse`; if it doesn't, it becomes a synthetic 500 with a HIP-style `{"origin":"HIP","response":[…]}` body. 400/401/403/404/415/500/503 and 422 are passed through. Any other status → the same synthetic 500. The `correlationid` header is added when ETMP doesn't send one. One correlation id is used for every attempt. |
| Submit notice | `POST …/ihtp-payment-notice` | `IhtpReportConnector.submitReport` | Body: `IhtpPaymentNoticeSubmission`, already checked against `epid1767_Schema_v1.2.0.json` by the caller. `201` → `.as[IhtpPaymentNoticeResponse]`; if that fails → `unexpectedResponse`. `400`/`401`/`404` → `ErrorCodes`. `422` with `"code":"004"` → `duplicateSubmission`. Other `422` → `unprocessableEntity`. Transient errors are retried and then become `unexpectedResponse`. |

**Usage notes**
- Callers:
  - `ReportRetrievalService.getOverview`
  - `ReportRetrievalService.getReport`
  - `AmendmentService.fetchPreviousVersion`, which calls `getReport` with `ihtPaymentReference` and `versionNumber = version-1`, zero-padded to 3 digits
  - `ReportSubmissionService.submitReport`
- For a 422, the logs record only the ETMP error `code`, never the body.
- ⚠️ **Observation:** the `submitReport` response match has no catch-all case. A non-transient status that isn't listed (e.g. 403, 409, 415) throws a `MatchError`, which becomes **500**. The draft's submission lock is then left in place for 5 minutes.
- ⚠️ **Observation:** `X-Message-Type: SubmitIHTPNotice` is also sent on the two GET operations.
- ⚠️ **Observation:** a POST that timed out or returned a 5xx is retried automatically, so ETMP may receive the same submission twice. Only ETMP's duplicate check (code `004`) protects against this.
- ⚠️ **Observation:** in `submitReport`, the transient-error log line computes the elapsed time with `toSeconds` but labels it "milliseconds".

## 4. MongoDB

`hmrc-mongo` `PlayMongoRepository`, with database URI `mongodb.uri` (local default `mongodb://localhost:27017/inheritance-tax-on-pensions`).

| Collection | Repository | Key | Expiry | Purpose |
|---|---|---|---|---|
| `user-answers` | `UserAnswersRepository` | `_id` = `<srn>-<uuid>`. Indexes on `srn`, `uuid` and `data.ihtPaymentReference` | TTL index on `lastUpdated`: `mongodb.userAnswersTtl` = 2 592 000 s (30 days) | Draft journey answers, plus `data.submissionLock` while a submission is in progress |
| `scheme-details` | `SessionSchemeDetailsRepository` | `_id` = `<psaOrPspId>-<psaId\|pspId>-<srn>` | TTL index on `lastUpdated`: `mongodb.authSessionTtl` = 900 s | Cached result of the association check |

- `get()` in both repositories first runs `keepAlive`, which bumps `lastUpdated`, so the TTLs slide.
- `UserAnswersRepository.set` stamps both `lastUpdated` and `lastSet`. `create` stamps only `lastUpdated`, and is used when a report is retrieved from ETMP.
- `lastSet` is compared with the ETMP submission date to decide whether a draft has been superseded.
- `findBySrn` reads every draft for a scheme. `getByPaymentReference` matches `data.ihtPaymentReference` across **all** schemes.

**Encryption at rest**
- Controlled by `mongodb.encryption.enabled` (default `false`).
- `Module` binds `Crypto` either to `CryptoImpl` or to a no-op. `CryptoImpl` uses AES-GCM via `SymmetricCryptoFactory.aesGcmCryptoFromConfig("mongodb.encryption")`, with the key in config key `mongodb.encryption.key`.
- `UserAnswers.encryptedFormat` walks `data` recursively. It encrypts string values whose dotted path, with array indices ignored, is listed in `PiiFields`: deceased and personal representative names and addresses, NINOs, dates of birth and death, and beneficiary names, addresses and NINOs.
- Decryption that fails returns the stored value unchanged (fail-open). Data stored before encryption was switched on can therefore still be read.
- ⚠️ **Observation:** `application.conf` contains a literal value for `mongodb.encryption.key`. This should be overridden per environment.
- ⚠️ **Observation:** `reasonNoNino`, `title` and beneficiary `reasonNoNino` are not in `PiiFields`. `nameOfDeceased.dateOfBirth`/`dateOfDeath` are listed but never written at those paths.

## 5. Audit

`AuditService.audit` sends an `ExtendedDataEvent` with these properties:
- `auditSource = appName`
- `auditType = "SuccessfulSubmission"`
- `detail` = `ReportSubmittedAuditModel`. This is the submitted payload re-expressed with business names: `pensionSchemeTaxReference`, `haveDeceasedDetailsChanged`, `forename`/`middleName`, `countryCode`, `authorisingSchemeAdministratorID`, and so on. It also carries `submissionVersion` when the draft has an `ihtVersion`.

It is sent fire-and-forget after ETMP accepts a submission. The bootstrap backend filters also audit inbound requests implicitly, and `JsonErrorHandler` audits errors.

⚠️ **Observation:** the audit address contains a hard-coded `uprn: "UPRN"` placeholder (marked TODO).

## Auth actions

| Guard | Requires | Retrieves / produces |
|---|---|---|
| `IhtpAuthWithSessionCache.authorisedAsIhtpUser(srn)`, used by all controllers | Valid `srn` (`^S[0-9]{10}$`), otherwise 400 *Invalid scheme reference number*. Active session with `HMRC-PODS-ORG` or `HMRC-PODSPP-ORG`. `requestRole` header `PSA`/`PSP`. The enrolment identifier for that role. Association `true`, from the cache or from pensions-scheme | `IhtpAuthContext(externalId, psaPspId, credentialRole = psaId\|pspId, request)` |
| `IhtpAuth.authorisedAsIhtpUser(srn)` | The same checks, without the cache | Same. Not mixed into any controller; covered only by tests |

## Inbound callers and callbacks

- **Caller:** the IHTP frontend (the README calls it `INHERITANCE_TAX_ON_PENSIONS` in service manager). It forwards the user's bearer token and sends `srn`, `requestRole`, `userName` and `schemeName` headers.
- **Test repositories:** `inheritance-tax-on-pensions-ui-tests` and `inheritance-tax-on-pensions-performance-tests` (from `repository.yaml`).
- **Callbacks:** none. The service registers no webhooks.

## Libraries

| Library | Version | Used for |
|---|---|---|
| `bootstrap-backend-play-30` | 10.10.0 | HttpClientV2, auth client, auditing, `Retries`, `JsonErrorHandler`, health routes |
| `hmrc-mongo-play-30` | 2.14.0 | Repositories, TTL indexes, `MongoJavatimeFormats` |
| `crypto-json-play-30` | 8.4.0 | AES-GCM field encryption |
| `com.networknt:json-schema-validator` | 2.0.1 (with Jackson databind excluded) | Draft-4 validation of the outbound ETMP payload |
| Play / sbt-plugin | 3.0.12 | Framework |
| Scala | 3.5.2 | Language |

The build excludes `io.jsonwebtoken:jjwt-impl`, which is a CVE exclusion.

## Local development

- The service listens on port `10710`.
- `sm2 --start IHTP_ALL` starts the dependencies.
- Local defaults:

| Dependency | Local default |
|---|---|
| auth | `localhost:8500` |
| pensions-scheme | `localhost:8203` |
| HIP/ETMP | `http://localhost:10712` (a stub) |
| MongoDB | `localhost:27017` |

- The HIP client id and secret default to placeholder values.
- `testOnlyDoNotUseInAppConf.routes` only includes `prod.Routes`; there are no test-only endpoints.
- Bruno request collections live in `test/resources/IHTP`.

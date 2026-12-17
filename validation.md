# Inheritance Tax on Pensions – Data Validation

The service validates **structurally, not semantically**, at its inbound boundary.
- **Inbound requests:** the code checks that the required headers and query parameters are present, checks the format of the SRN and the draft key, and checks that a draft has the fields a submission needs. It does not check the format of identifiers (PSTR, NINO, IHT references), dates or amounts.
- **Outbound submissions:** the one real format check is the **outbound** JSON Schema check. The ETMP submission payload is validated against `epid1767_Schema_v1.2.0.json` *before* it is sent.
- **Upstream responses:** ETMP responses are parsed into typed models. A response that cannot be parsed is turned into a 500.

Many failures are not mapped to a specific error. The exceptions reach the bootstrap `JsonErrorHandler`, which sends `HttpException`s back with their own status and every other exception back as 500.

## Validation layers at a glance

| # | Layer | Mechanism | Where | On failure |
|---|---|---|---|---|
| 1 | Routing | Play `String` path params | `app.routes` | Unmatched path → 404 (bootstrap `onClientError`) |
| 2 | Context headers | `requiredHeaders(userName, schemeName, srn, requestRole)` | `BaseController` | `BadRequestException` → **400** `Bad Request with missing parameters: …` |
| 3 | SRN format | `Srn.apply`, regex `^S[0-9]{10}$` | `IhtpAuth*`, `CacheKeyService` | **400** text `Invalid scheme reference number`; for draft-key endpoints, **404** |
| 4 | Authentication / enrolment | `authorised(Enrolment(PODS) or Enrolment(PODSPP))` | `IhtpAuthWithSessionCache` | **401** |
| 5 | Role header value | match on `PSA`/`PSP` (upper-cased) | `IhtpAuthWithSessionCache` | **400** `Bad Request invalid requestRole header value` |
| 6 | Enrolment identifier | `PSAID` / `PSPID` present | `getPsaId` / `getPspId` | **400** `Bad Request - no PsaId/PspId in the enrolment` |
| 7 | Scheme association | pensions-scheme `is-psa-associated` (cached) | `SessionService`, `SchemeDetailsConnector` | `false` → **401**; upstream 400/404/4xx/5xx passed through |
| 8 | Draft key | `<srn>-<uuid>`, SRN regex + UUID regex, SRN must match header | `CacheKeyService`, `UserAnswersController` | fetch/delete → **404**; set → silently re-keyed |
| 9 | Required query params | `getQueryString(...).getOrElse(throw BadRequestException)` | `GetSubmissionListController`, `GetReportController` | **400** `Bad Request with missing query parameter: <name>` |
| 10 | Request body | `request.body.asJson` + `.as[UserAnswers]` | `UserAnswersController.set` | Not JSON → **400**; wrong shape → **500** |
| 11 | Draft completeness | `UserAnswersHelper.getMandatory*`, `.as[...]` | `ReportSubmissionService.buildSubmissionPayload` | `IllegalArgumentException` / `JsResultException` / `MatchError` → **500**, and the lock stays in place |
| 12 | Submission lock | `data.submissionLock` younger than 5 min | `ReportSubmissionService.isSubmissionLocked` | **422** duplicate submission |
| 13 | Outbound payload | networknt JSON Schema draft-4, `epid1767_Schema_v1.2.0.json` | `JSONSchemaValidator`, `ReportSubmissionService` | `SchemaValidationFailureException` (a `BadRequestException`) → **400** with the validation errors |
| 14 | Upstream responses | Play JSON `.as[...]` | `IhtpReportConnector`, services | Mapped to 500, or thrown and turned into 500 |

## Route and path parameters

| Parameter | Rule | Code |
|---|---|---|
| `pstr` (path, submission list and submit) | Any string. No format check, and not checked against the `srn` | `app.routes` → controllers |
| `id` (path, user answers) | Must parse as `<srn>-<uuid>`. It is split on the first `-`: the first part must match `^S[0-9]{10}$` and the remainder must be a canonical UUID. The SRN part must equal the `srn` header. Otherwise **404**, returned before the auth check | `CacheKeyService.parseCacheKey`, `UserAnswersController.fetch/delete` |
| `userAnswersId` (path, submit) | **Not validated** and **not checked against the `srn` header**. It is used directly as the Mongo `_id` | `ReportSubmissionController.submitReport` |

## Request headers

| Endpoint | Headers | Validation |
|---|---|---|
| All business endpoints | `userName`, `schemeName`, `srn`, `requestRole` | All four must be present (400). Only `srn` and `requestRole` are used: `srn` must match the SRN regex, and `requestRole` must be `PSA`/`PSP` in any case. `userName` and `schemeName` are never read after the presence check |
| All business endpoints | `Authorization` | Bearer session, checked by auth |

Because the header check runs synchronously at the top of each action, a request with a missing header gets 400 even when it is not authenticated.

## Request bodies

### PUT `/user-answers`

- **Reader:** `UserAnswers.format`. Errors returned:
  - non-JSON body → 400 `Request does not contain Json body`
  - JSON with the wrong shape → a `JsResultException`, which the error handler returns as **500**. The body is parsed *before* the auth check.
- **What is checked:**
  - `_id`, `srn` and `uuid` are strings, and `data` is an object;
  - `lastUpdated` is a Mongo extended-JSON instant (`{"$date":{"$numberLong":"<millis>"}}`);
  - `lastSet` is optional and in the same format.
  - If `$numberLong` is not numeric, `toLong` throws, which also gives 500.
- **What is not checked:** anything inside `data`, the length or count of anything, and whether `uuid` matches the UUID part of `_id`.
- **Normalisation:**

| Condition | Result |
|---|---|
| `_id` is a valid key **and** its SRN equals the `srn` header **and** `srn` equals the header | Saved as sent |
| Anything else | A new key `<header srn>-<random uuid>` is generated. `srn` is set to the header value and `uuid` to the new UUID. `data` is kept. The response body carries the new `_id` |
| Every save | `lastUpdated` and `lastSet` are set to now |

### POST `/{pstr}/submit-report/{userAnswersId}`

There is no request body; anything sent is ignored. The stored draft acts as the input, and `buildSubmissionPayload` reads it.

**What *is* checked** (each check throws if the field is missing or has the wrong type, giving **500**):

| Draft path | Requirement |
|---|---|
| `inheritanceTaxReference` | string, mandatory |
| `nameOfDeceased.firstForename`, `nameOfDeceased.surname` | string, mandatory. `title` and `secondForename` are optional |
| `hasNino` | boolean, mandatory. If true, `nino` (string) is mandatory. If false, `reasonNoNino` (string) is mandatory |
| `birthDeathDates` | object with string `dateOfBirth` and `dateOfDeath` |
| `estateRepresentative` | string, mandatory |
| `didPrSubmit` | boolean, mandatory |
| `prType` | `"individual"` or `"organisation"`. Any other value causes a `MatchError` |
| `prDetails.individual` / `prDetails.organisation` | name fields (`firstForename`, `surname`, and `organisationName` for organisations) and an address with `addressLine1`, `addressLine4` and `country` |
| `ihtTaxInformation.dateThePensionSchemeReceivedNoticeToPay` | string, mandatory |
| `beneficiaries[]` (optional) | each has `beneficiaryType`, a name block, `beneficiaryAddress`, and numeric `beneficiaryIhtPayable` and `beneficiaryInterestPayable`. Individuals also need `hasNino` and either `nino` or `reasonNoNino`. Trusts need `beneficiaryTrustName` |
| `declarations.pspDeclaration.psaId` | string, mandatory when the caller acts as PSP |

**What is *not* checked locally** (most of it is caught later by the outbound schema):
- the formats of the NINO, IHT reference, PSTR, postcode, country code and dates;
- string lengths;
- whether amounts are negative;
- whether `estateRepresentative` is one of the allowed codes;
- whether `areBeneficiariesKnown` agrees with the presence of `beneficiaries`;
- whether the PSA id in a PSP declaration exists or has authorised the PSP.

**Normalisation and derivation:**

| Rule | Code |
|---|---|
| `hasNino` / `ninoExist` boolean → `"Yes"`/`"No"` | `YesNo.apply(Boolean)` |
| `didPrSubmit` → `noticeSubmittedBy` `01` (PR or PPR) / `02` (beneficiary) | `NoticeSubmittedBy.apply` |
| `prType` → `typeOfPr` `01` (individual) / `02` (anything else) | `IndividualOrOrg.apply` |
| `beneficiaryType` `individual` → `01`, anything else → `02`. Types other than `individual` and `trust` are **silently dropped** | `buildBeneficiaryList`, `IndividualOrTrust.apply` |
| `beneficiaryTotal` = IHT + interest | `buildBeneficiaryDetails` |
| If beneficiaries are present, `totalIhtPayable`, `totalInterestPayable` and `total` are the **sums over the beneficiaries**, and the draft's totals are ignored | `totalOrBeneficiarySum` |
| `declarations.submittedBy` = `PSA`/`PSP` and `submitterId` = the PSA/PSP id from the **auth enrolment**. Declaration flags are always `true` | `buildDeclarations` |
| Amendment (`ihtVersion` > 1 and `ihtPaymentReference` present): fetch version `n-1` (`%03d`) and set `deceasedChangeFlag`, `prChangeFlag`, `ihTaxChangeFlag` and `beneficiariesChangeFlag` to `Yes` where the section differs | `AmendmentService` |

⚠️ **Observation:** every completeness failure above happens *after* `data.submissionLock` has been saved, and that code path has no `recover`. The caller gets a 500, and any retry within the next 5 minutes is rejected with 422 *duplicate submission*. Only the handled `Left` paths and schema failures release the lock.

⚠️ **Observation:** the lock is a read-then-write and is not atomic. Two concurrent submits of the same draft can both pass `isSubmissionLocked`.

## External validation services

| Service | Request | Decision | Fail mode |
|---|---|---|---|
| pensions-scheme `is-psa-associated` | `GET` with `psaId`/`pspId` and `schemeReferenceNumber` headers | `200` + `true` → allowed. `200` + `false` → 401 | **Fail closed**: error statuses are passed through, and a non-boolean body throws, giving 500. Cached results (true *and* false) are reused for up to 15 minutes, sliding |

## Outbound payload validation

- **When:** before sending. It runs in `ReportSubmissionService`, after the change flags are applied and before `IhtpReportConnector.submitReport` is called.
- **Schema:** `SchemaPaths.EPID1767_v1_2_0` → `conf/resources/schemas/epid1767_Schema_v1.2.0.json`, validated as JSON Schema draft-4. The schema file is loaded and parsed again **on every call**.
- **Constraints the schema enforces:**

| Field | Constraint |
|---|---|
| PSTR | `^[0-9]{8}[A-Z]{2}$` |
| IHT reference | `^[AF][0-9]{6}/[0-9]{2}[A-Z]$` |
| Payment reference | `^[AF][0-9]{6}/[0-9]{2}[A-Z][0-9]{6}$` |
| NINO | `^([A-Z]{2}[0-9]{6}[A-Z]{1})$` |
| Postcode | UK pattern or BFPO |
| Country | enum of country codes |
| Dates | `format: date` |
| Names | 1–35 characters |
| Reasons | 1–160 characters |
| `submitterId`, `psaid` | exactly 8 characters |
| Codes | enums (`01`/`02`, `Yes`/`No`, `PSA`/`PSP`) |

- **On failure:** `SchemaValidationFailureException("Invalid payload - validationErrors: <instance path>: <message> …")` → **400**, with the message in the body. The error handler also logs it. Messages give JSON paths and the rule broken; they do not contain field values. The lock is released first.
- **Unused schema files:**
  - `epid1767_Schema_v0.1_adjusted.json`
  - `epid1767_Schema_v0.2_adjusted.json`
  - `epid1767_Schema_v1.0.0.json`
  - `internalApiSchema_v0.16.json`

  These are referenced only from `SchemaPaths` and from tests.

## Upstream response validation

| Response | Validation | Failure result |
|---|---|---|
| ETMP overview `200` | `.as[IhtpOverviewResponse]`. `ihtVersion` and `ihtStatus` are required. `inheritanceTaxReference` is derived as the first 11 characters of `ihtPaymentReference`, with a warning logged if it is shorter | Throws → **500** (bootstrap body) |
| ETMP overview, version selection | `ihtVersion.toInt` | A non-numeric version throws `NumberFormatException` → **500** |
| ETMP overview `422` | Body substring `"code":"087"` | Becomes an empty list (200) |
| ETMP get report `200` | `Try(.as[IhtpPaymentNoticeRetrievalResponse])` in the connector | Synthetic **500** with a HIP-style body |
| ETMP get report → draft | `personalRep.prContactDetails.orgName.get` when the PR is an organisation | Missing `orgName` → `NoSuchElementException` → **500** |
| ETMP previous version (amendment) | `(json \ "ihtNoticeResponse").asOpt[IhtNoticeResponse]` | `Left(unexpectedResponse)` → **500** |
| ETMP submit `201` | `Try(.as[IhtpPaymentNoticeResponse])` | `unexpectedResponse` → **500** |
| ETMP `422` bodies | `IhtpErrorsResponse`, read for logging only | Logs "invalid JSON" |
| pensions-scheme `200` | `.as[Boolean]` | Throws → **500** |

## Inbound callbacks and opaque stores

- **Callbacks:** none.
- **Draft store:** `data` is opaque JSON, stored as given. Optional field-level encryption is driven by `PiiFields`. Only the submission step and the overview step read specific paths from it.
- ⚠️ **Observation:** the overview reads `inheritanceTaxReference` with `getMandatoryAs`. A single draft for the scheme that lacks this field makes the **whole submission list** return 500.

## Error mapping summary

| Source | Exception / value | HTTP to caller |
|---|---|---|
| Header, query or body presence | `BadRequestException` | 400 `{"statusCode":400,"message":…}` |
| Invalid SRN | `BadRequest("Invalid scheme reference number")` | 400 (text) |
| Invalid or mismatched draft key (fetch/delete) | `NotFound` | 404 (empty) |
| Auth: no session or enrolment | `AuthorisationException` | 401 |
| Auth: no externalId, or not associated | `UnauthorizedException` | 401 |
| Auth: bad role or missing id | `BadRequestException` | 400 |
| pensions-scheme 400 / 404 / other | `BadRequestException` / `NotFoundException` / `UpstreamErrorResponse` | 400 / 404 / same status |
| Body shape (PUT user-answers) | `JsResultException` | 500 |
| Draft incomplete (submit) | `IllegalArgumentException`, `JsResultException`, `MatchError` | 500 |
| Schema failure (submit) | `SchemaValidationFailureException` | 400 |
| Submission lock / ETMP 004 | `ErrorCodes.duplicateSubmission` | 422 |
| ETMP 400/401/404/422 (overview, submit) | `ErrorCodes.*` | same status. The overview body is `{"message"}`; the submit body is `{"statusCode","message"}` |
| ETMP 5xx after retries, or other statuses (overview, submit) | `ErrorCodes.unexpectedResponse` | 500 |
| ETMP unlisted status (submit, non-transient) | `MatchError` | 500 |
| ETMP any error (get report) | raw response passed through | same status; body passed through except for 401/403/404/415 |
| Mongo delete not acknowledged | `InternalServerError(text)` | 500. Only possible in theory: `set` always yields true, and `clear` returns false only for unacknowledged writes |
| Mongo error (any) | exception | 500 |

## Recommendations

1. Check `userAnswersId` on submit with `CacheKeyService`, and require its SRN to equal the `srn` header, as fetch and delete already do.
2. Release the submission lock on *every* failure, using `recoverWith` or `andThen`. Check that the draft is complete *before* taking the lock. Make the lock atomic with a conditional `findOneAndUpdate`.
3. Return 400 rather than 500 for malformed request bodies, using `validate`. Run the auth check before parsing the body.
4. Add a catch-all case to the `submitReport` status match.
5. Validate the formats of `pstr`, `dateFrom`/`dateTo`, `nino`, `fbNumber`, `ihtPaymentReference` and `versionNumber` locally, using the patterns in the v1.2.0 schema. Do not depend only on ETMP.
6. Read draft fields defensively in the overview, so that one incomplete draft cannot break the list.
7. Load the JSON Schema once and cache it. Remove the unused schema files.

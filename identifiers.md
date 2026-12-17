# Inheritance Tax on Pensions – Business Identifiers

This document lists every identifier the service receives, creates or sends on. For each one it compares the validation rules from three sources:

- **Local**: checks in this repository's code, such as regexes, binders and parsers.
- **Library**: checks built into domain wrapper types from shared libraries. **None are used.** `uk.gov.hmrc.domain` (`Nino`, `PsaId`, …) is only a test dependency (`domain-test-play-30`), and the application code treats every identifier as a plain `String`. The one wrapper type, `Srn`, is local.
- **Contract**: patterns in the bundled JSON Schemas. `epid1767_Schema_v1.2.0.json` is the one actually used to validate outbound submissions. `internalApiSchema_v0.16.json` is bundled but not used, and is shown for comparison.

**Terminology.** The codebase uses several names for some identifiers:

| Identifier | Names used |
|---|---|
| IHT reference | `inheritanceTaxReference` (draft), `ihtRefNumber` (ETMP), `ihtReference` (query) |
| Form bundle number | `fbNumber` (query and overview), `formBundleNo` (submit response) |
| PSA id in a PSP's declaration | `psaId` (draft), `psaid` (ETMP), `authorisingSchemeAdministratorID` (audit) |
| Draft key | "cache key", "user answers id" and "id" all refer to the same thing |

## Summary

| Identifier | Identifies | Format (contract) | Local validation | Enters via | Main uses |
|---|---|---|---|---|---|
| SRN | Pension scheme (MDTP) | — (not in the ETMP contract) | `^S[0-9]{10}$` (`Srn`) | Header `srn` (untrusted) | Association check, draft key prefix, `srn` index, session cache key |
| PSTR | Pension scheme (tax) | `^[0-9]{8}[A-Z]{2}$` | none | Path `pstr` / query `pstr` (untrusted) | ETMP query param, `reportDetails.pstr`, audit |
| PSA ID | Scheme administrator | `submitterId` and `psaid`: exactly 8 characters | none (presence only) | Auth enrolment `HMRC-PODS-ORG`/`PSAID` (trusted); draft `declarations.pspDeclaration.psaId` (untrusted) | Association header, session key, `declarations.submitterId`, `pspDeclaration.psaid` |
| PSP ID | Scheme practitioner | `submitterId`: exactly 8 characters | none (presence only) | Auth enrolment `HMRC-PODSPP-ORG`/`PSPID` (trusted) | Association header, session key, `declarations.submitterId` |
| externalId | Auth user | — | must be present | Auth retrieval (trusted) | Kept in the auth context only; not used |
| IHT reference | Deceased's IHT case | `^[AF][0-9]{6}/[0-9]{2}[A-Z]$` (11 characters) | none | Draft `inheritanceTaxReference`; query `ihtReference` | `deceasedDetails.ihtRefNumber`, overview filter |
| IHT payment reference | One IHT payment notice (all its versions) | `^[AF][0-9]{6}/[0-9]{2}[A-Z][0-9]{6}$` (17 characters) | none | ETMP responses; draft `ihtPaymentReference`; query `ihtPaymentReference` | Amendment lookup, Mongo index, matching drafts to submissions, overview filter |
| IHT version | Version of a notice | `ihtVersion`: 1–3 characters (v1.2.0); `^[0-9]{3}$` (v0.16) | `toIntOption > 1` (amendment); `toInt` (overview, throws) | ETMP; draft `ihtVersion`; query `versionNumber` | Previous-version fetch (`%03d`), picking the latest version |
| Form bundle number | One ETMP submission | 12 characters | none | ETMP; query `fbNumber` | Report retrieval; decides whether the draft is persisted |
| NINO | Deceased / beneficiary | `^([A-Z]{2}[0-9]{6}[A-Z]{1})$` (v1.2.0) | none | Draft; query `nino` | Payload, audit, overview filter |
| Draft key | One draft | — | `<srn>-<uuid>` (`CacheKeyService`) | Body `_id`, path `id`, path `userAnswersId` | Mongo `_id` |
| Draft uuid | One draft | — | canonical UUID regex (as part of the key) | Generated | Mongo `uuid` index, response header `uuid`, overview `uuid` |
| Association cache key | Cached auth decision | — | — | Derived | Mongo `scheme-details._id` |
| Correlation ID | One HIP call | — | — | Generated (UUID) | HIP header `correlationId`, response header `correlationid` |

## Scheme identifiers: SRN and PSTR

**Lifecycle.** Both identifiers come from the pension scheme registration. The frontend sends the SRN as the `srn` header. The PSTR comes as a path segment for the submission list and for submit, and as a query parameter for report retrieval.

**Trusted or not.** Both are client-supplied, but the service then treats them very differently:
- The SRN is **authorised**. It is checked against the regex, then sent to pensions-scheme `is-psa-associated` together with the PSA or PSP id taken from the auth enrolment.
- The PSTR is **never authorised**. Nothing checks that it belongs to the authorised SRN.

**Uses of the SRN:**
- pensions-scheme header `schemeReferenceNumber`
- the first part of the draft key `<srn>-<uuid>`
- the `user-answers.srn` field and its index, used by `findBySrn` for the dashboard
- the last part of the session cache key

**Uses of the PSTR:**
- the ETMP overview and get-report query `pstr`, URL-encoded
- the submission payload field `ihtNoticeRequest.reportDetails.pstr`
- the audit field `reportDetails.pensionSchemeTaxReference`

ETMP's get-report response includes `schemeDetails.pstr`, but the service never compares it with anything.

**Validation compared:**

| | SRN | PSTR |
|---|---|---|
| Local | `^S[0-9]{10}$`. Failure → 400 on auth endpoints, 404 on draft-key endpoints | none |
| Library | — | — |
| Contract | not present | `^[0-9]{8}[A-Z]{2}$` in `reportDetails` and `schemeDetailsGet` (v1.2.0, enforced on submit only); `^([0-9]{8}[A-Z]{2})$` (v0.16) |

⚠️ **Observation (authorisation gap):** authorisation uses the `srn` header, but data access uses the `pstr`.
- A PSA or PSP associated with scheme A can send `srn=A` together with the PSTR of scheme B.
- That lets them list scheme B's notices (`/{pstr}/submission-list`) and retrieve its reports (`/ihtp?pstr=`). Retrieval also persists scheme B's report as a draft under SRN A.
- They can also submit with scheme B's PSTR in the payload.

ETMP sees only the HIP service credentials, so it cannot catch this. Unless the frontend derives the PSTR from the SRN on its own side, the backend should resolve or verify the SRN-to-PSTR pairing itself.

## User and enrolment identifiers: PSA ID, PSP ID, externalId

**Lifecycle.** These are issued by the PODS enrolment process (`HMRC-PODS-ORG` for administrators, `HMRC-PODSPP-ORG` for practitioners). The service reads them from `auth.allEnrolments`.

**Trusted or not.** The id of the signed-in user comes from auth and is trusted. However, the client header `requestRole` decides *which* enrolment is used. The id of the *authorising PSA* in a PSP submission comes from the draft (`declarations.pspDeclaration.psaId`), which the client wrote through `PUT /user-answers`, so it is untrusted.

**Uses:**
- the pensions-scheme header named `psaId` or `pspId`;
- the session cache key `<id>-<psaId|pspId>-<srn>`;
- the payload fields `declarations.submittedBy` (`PSA`/`PSP`) and `declarations.submitterId`;
- for PSPs, `pspDeclaration.psaid`, taken from the draft;
- the audit fields `declaration.submitterId` and `pspDeclaration.authorisingSchemeAdministratorID`.

`externalId` must be present (otherwise 401) but is not used after that.

**Validation compared:**

| | PSA ID / PSP ID |
|---|---|
| Local | presence of the enrolment identifier only (otherwise 400) |
| Library | — (`uk.gov.hmrc.domain.PsaId` is not used) |
| Contract | `submitterId` and `psaid`: `minLength 8`, `maxLength 8` (v1.2.0). `submitterIDType`: 1–8 characters (v0.16) |

⚠️ **Observation:** the authorising PSA id in a PSP submission is read from client-written draft data with `.as[String]`, so a missing value gives 500. It is not checked against the scheme's administrators. Only its length is validated, by the schema.

## Tax and party identifiers: NINO

**Lifecycle.** NINOs come from the user, for the deceased and for individual beneficiaries, or from ETMP when a report is retrieved. They are encrypted at rest when encryption is enabled (`nino`, `beneficiaries.nino` in `PiiFields`).

| Identifier | Frontend key(s) | Upstream key (per flow) | Local rule | Contract rule |
|---|---|---|---|---|
| Deceased NINO | `data.nino`, plus `data.hasNino` | Submit and get: `deceased.deceasedPersonalDetails.nino` + `ninoExist`. Audit: `deceased.deceasedPersonalDetails.nino` | must be a string when `hasNino` is true | v1.2.0 `ninoType` `^([A-Z]{2}[0-9]{6}[A-Z]{1})$`; v0.16 `^(?!BG\|GB\|KN\|NK\|NT\|TN\|ZZ)[ABCEGHJKLMNOPRSTWXYZ][ABCEGHJKLMNPRSTWXYZ][0-9]{6}[ABCD]$` |
| Beneficiary NINO | `data.beneficiaries[].nino`, plus `hasNino` | `beneficiary.beneficiaryDetails[].beneficiaryPersonalDetails.nino` + `ninoExist` | as above | as above |
| NINO filter | query `nino` | overview query `nino` | none | — (ETMP query parameter) |
| Overview NINO | — | `ihtNoticeDetails[].nino` | none | `ninoType` |

**Normalisation:**
- There is none: no upper-casing and no space stripping.
- In both directions the NINO is kept only when `ninoExist`/`hasNino` is Yes; otherwise `reasonNoNino` is used.
- The overview filter compares strings exactly.

⚠️ **Observation:** the active contract (v1.2.0) is much looser than the internal v0.16 pattern. It accepts invalid prefixes and any final letter.

## Financial and policy identifiers: IHT reference, payment reference, version, form bundle

**Lifecycle:**
- The **IHT reference** (11 characters) is issued by HMRC's IHT process. The user enters it as `data.inheritanceTaxReference`, and it is sent as `deceasedDetails.ihtRefNumber`.
- The **IHT payment reference** (17 characters) is issued by ETMP on the first submission (`success.ihtResponse.ihtPaymentReference`). It is the IHT reference followed by 6 digits.
- Each amendment sends the payment reference in `reportDetails.ihtPaymentReference` and gets a new **version**.
- Every submission gets a **form bundle number** (`formBundleNo`, 12 characters).

**Derivations:**

| Rule | Code |
|---|---|
| Overview `inheritanceTaxReference` = first 11 characters of `ihtPaymentReference` (a warning is logged if it is shorter; empty if absent) | `IhtpOverviewReport.reads` |
| Previous version = `ihtVersion.toInt - 1`, formatted `%03d`. Used only when `ihtVersion` is greater than 1 and `ihtPaymentReference` is in the draft | `AmendmentService` |
| Latest version per payment reference, picked by numeric `ihtVersion` | `IhtpOverviewSuccess.filterForHighestVersion` |
| A draft with no `ihtVersion` is shown as version `000` | `ReportRetrievalService.getOverview` |
| A draft is matched to a submitted report by `ihtPaymentReference`. Missing values are replaced with the non-matching sentinels `fail`, `test`, `submittedFail` and `nomatch` | `ReportRetrievalService.getOverview` |

**Uses:**
- `data.ihtPaymentReference` is indexed (`ihtPaymentReferenceIdx`) and is **not** encrypted.
- `getByPaymentReference` looks up a draft by this field when a report is retrieved. The lookup is **not scoped by SRN**.
- All four identifiers appear as ETMP query parameters (URL-encoded, so the `/` in references is escaped) and in the payload and audit.

**Validation compared:**

| Identifier | Local | Contract v1.2.0 (enforced on submit) | Contract v0.16 (unused) |
|---|---|---|---|
| IHT reference | none | `^[AF][0-9]{6}/[0-9]{2}[A-Z]$`, length 11 | `^[AF][0-9]{6}/[0-9]{2}[A-Z]$` |
| Payment reference | none | `^[AF][0-9]{6}/[0-9]{2}[A-Z][0-9]{6}$`, length 17 | `^([A,F]{1}[0-9]{6}/[0-9]{2}[A-Z]{1}[0-9]{3}[0-9,A-Z]{3})$` |
| Version | numeric parse (amendment, overview) | 1–3 characters | `^[0-9]{3}$` |
| Form bundle number | none | 12 characters | — |

⚠️ **Observations:**
- The v0.16 payment-reference pattern has commas inside character classes (`[A,F]`, `[0-9,A-Z]`), so it would also accept `,`. The v1.2.0 pattern contradicts it about the last 3 characters: digits only in v1.2.0, letters allowed in v0.16.
- The query values `ihtPaymentReference`, `ihtReference`, `fbNumber` and `versionNumber` are sent to ETMP without any local format check.
- The cross-scheme `getByPaymentReference` lookup can return, and when `fbNumber` is given overwrite, a draft that belongs to **another SRN**. The response then carries that draft's `_id`, `srn` and `uuid`.

## Technical identifiers

| Identifier | Format | Generated by | Uses | Notes |
|---|---|---|---|---|
| Draft key `_id` | `<srn>-<uuid>` | `CacheKeyService.generateCacheKey` (`RandomUUIDGenerator`) or `ReportRetrievalService` (`java.util.UUID`) | Mongo `_id`; path `id` and `userAnswersId`; body `_id` | Parsed by splitting on the first `-`. The SRN part is checked with the SRN regex and the rest with the UUID regex `^[0-9a-fA-F]{8}-…-[0-9a-fA-F]{12}$` |
| Draft `uuid` | UUID | as above | `uuidIdx`; GET `/ihtp` response header `uuid`; overview `uuid` for in-progress items | `PUT` does not check that it matches the key's UUID part unless it regenerates both |
| Association cache key | `<psaOrPspId>-<psaId\|pspId>-<srn>` | `SessionService` | `scheme-details._id` | Built from trusted parts only |
| Correlation ID | UUID | `HIPHeaders` per call. `getReport` reuses one across retries; overview and submit make a new one on each attempt | HIP `correlationId`; returned to the caller as `correlationid` on GET `/ihtp` (success and error) | Not propagated from the inbound `X-Request-ID` |

## Validation coverage matrix

| Identifier | Format checked locally? | Checked against the authenticated user? | Encoded when put in a URL? |
|---|---|---|---|
| SRN | ✅ regex | ✅ association check | n/a (header only) |
| PSTR | ❌ (schema on submit only ⚠️) | ❌ not tied to the SRN | ✅ `URLEncoder` (query) |
| PSA/PSP ID (submitter) | ❌ (schema length on submit) | ✅ comes from the enrolment | n/a (header) |
| PSA ID (PSP's authoriser) | ❌ (schema length on submit) | ❌ taken from the draft | n/a |
| IHT reference | ❌ (schema on submit) | ❌ | ✅ (query `ihtReference`) |
| IHT payment reference | ❌ (schema on submit) | ❌ (cross-scheme draft lookup) | ✅ |
| IHT version | ⚠️ numeric parse only; non-numeric → 500 in the overview | ❌ | ✅ |
| Form bundle number | ❌ | ❌ | ✅ |
| NINO | ❌ (loose schema on submit) | n/a (third party) | ✅ (query `nino`) |
| Draft key (fetch/delete) | ✅ | ✅ SRN part = header SRN | n/a (Mongo filter) |
| Draft key (submit `userAnswersId`) | ❌ | ❌ | n/a |
| Correlation ID | n/a (generated) | n/a | n/a |

## Recommendations

1. Bind the PSTR to the authorised SRN. Either resolve the PSTR from scheme details for the SRN, or check that the path or query PSTR matches it on every endpoint.
2. On submit, apply the same key validation and SRN-prefix check that fetch and delete use.
3. Scope `getByPaymentReference` by SRN, for example with a compound filter `srn` + `data.ihtPaymentReference`.
4. Validate references, versions, form bundle numbers and NINOs locally against the v1.2.0 patterns, ideally with the stricter HMRC NINO rule, so that callers get 400s before any ETMP call is made.
5. Check the authorising PSA id given in PSP declarations, or at least check its format before the payload is built.
6. Replace the sentinel strings used for matching with `Option` comparisons, so that a real value can never collide with a sentinel.

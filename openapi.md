# Inheritance Tax on Pensions – HTTP API

[`openapi.json`](openapi.json) is an OpenAPI 3.0.3 description of the HTTP API the service exposes. It was derived from:
- `conf/prod.routes` and `conf/app.routes`
- the four controllers
- the auth traits (`IhtpAuthWithSessionCache`)
- the services and `IhtpReportConnector`
- the bootstrap `JsonErrorHandler`

It covers **7 operations on 6 paths**: 6 application routes under `/inheritance-tax-on-pensions`, plus the bootstrap `/ping/ping`. The spec is generated from an endpoint table and checked against the Play routes files.

## Conventions that apply to every endpoint

| Concern | Behaviour |
|---|---|
| Authentication | Every business endpoint needs the user's MDTP bearer token, which the frontend forwards. auth must find `HMRC-PODS-ORG` (PSA) or `HMRC-PODSPP-ORG` (PSP). With no session or no enrolment the response is **401**. `/ping/ping` is open. |
| Context headers | `userName`, `schemeName`, `srn` and `requestRole` must all be present, otherwise **400**. Only `srn` and `requestRole` are used. |
| Authorisation | `srn` must match `^S[0-9]{10}$`, otherwise **400** with the text `Invalid scheme reference number`. `requestRole` must be `PSA` or `PSP`, otherwise **400**. The enrolment for that role must carry `PSAID`/`PSPID`, otherwise **400**. pensions-scheme must report the id as associated with the SRN; `false` gives **401**. The answer is cached for 15 minutes. |
| Request body parsing | Play `AnyContent`, Play's default memory limits, no explicit size limit configured. Only `PUT /user-answers` reads a body. A body that is not JSON gives **400**; JSON of the wrong shape gives **500**. |
| Parameter binding | All route parameters are `String`, so binding never fails. Required query parameters (`dateFrom`, `dateTo`, `pstr`) are checked in the controller *after* auth and give **400** if missing. Identifier formats are not checked. |
| Responses | JSON. Error bodies follow the bootstrap shape `{"statusCode","message"}`. Exceptions: the submission list uses `{"message"}` for ETMP-derived errors, `GET /ihtp` passes ETMP error bodies through unchanged, and some empty-body 404s and text-body 400s/500s exist. |
| Error status mapping | Errors are mapped in this order: `HttpException` keeps its own status (400/401/404); auth exceptions give 401; `UpstreamErrorResponse` from pensions-scheme keeps the upstream status; any other exception gives **500**. ETMP status mapping is described per endpoint. |
| Retries | ETMP calls are retried on 500, 502, 503 and 504, up to 5 times with back-off from 0.5 s to 8 s. A caller can therefore wait about 15 s plus the time of each attempt before getting an error. |
| Auditing | Bootstrap implicit request auditing. A `SuccessfulSubmission` extended event is sent on each successful submit. |

## Access-controlled endpoints

| Endpoint | Check | Failure (status and body) |
|---|---|---|
| All 6 business endpoints | Header presence | 400 `{"statusCode":400,"message":"Bad Request with missing parameters: …"}` |
| All 6 | SRN regex | 400 text `Invalid scheme reference number` |
| All 6 | Session plus PSA/PSP enrolment | 401 bootstrap body |
| All 6 | `requestRole` value; enrolment id present | 400 bootstrap body |
| All 6 | Association of the PSA/PSP with the SRN | 401 `Not Authorised - scheme is not associated with the PSA/PSP`. A pensions-scheme error status is passed through |
| `GET` and `DELETE /user-answers/{id}` | Key is `<srn>-<uuid>` and its SRN equals the header SRN. Checked **before** auth | 404, empty body |
| `PUT /user-answers` | Key/SRN mismatch | No failure: the document is re-keyed under the header SRN |
| `POST /{pstr}/submit-report/{userAnswersId}` | ⚠️ none on `userAnswersId` or `pstr` | — |
| `GET /{pstr}/submission-list`, `GET /ihtp` | ⚠️ none on `pstr` | — |

## Back-end services

- **auth**: the enrolment check, on every business endpoint.
- **pensions-scheme**: `GET /pensions-scheme/is-psa-associated`, the association check, on every business endpoint unless the answer is cached.
- **HIP → ETMP**, under `/etmp/RESTAdapter/pods/reports/`:
  - `ihtp-payment-notice-overview` (GET), used by the submission list;
  - `ihtp-payment-notice` (GET), used by report retrieval and by submit for amendments;
  - `ihtp-payment-notice` (POST), used by submit.
- **MongoDB**: collections `user-answers` and `scheme-details`.

## Endpoints with non-standard behaviour

- **`GET /inheritance-tax-on-pensions/{pstr}/submission-list`**
  - The response is a *merge* of ETMP data, looked up by `pstr`, and local drafts, looked up by the `srn` header.
  - ETMP returning 422 with code `087` gives 200 with an empty list.
  - Error bodies are `{"message": …}` rather than the bootstrap shape.
  - One stored draft without `inheritanceTaxReference`, or an ETMP item with a non-numeric `ihtVersion`, makes the whole call return 500.
- **`GET /inheritance-tax-on-pensions/ihtp`**
  - On success the response body is a *UserAnswers document*, not the ETMP report. The response headers `uuid` and `correlationid` are added.
  - ETMP error responses are passed back with their status, body and content type, plus `correlationid`. For 401, 403, 404 and 415 the body is dropped.
  - A 200 that cannot be parsed, or any status ETMP did not document, becomes a synthetic 500 with the body `{"origin":"HIP","response":[{"type":"Unexpected response",…}]}`.
  - Side effect on a GET: when `fbNumber` is supplied, the draft is written to Mongo, creating it or overwriting the data of an existing draft that has the same payment reference.
  - When `fbNumber` is absent and no matching draft exists, a new draft is still created and persisted. When `fbNumber` is absent and a draft exists, the response shows the ETMP data but nothing is saved.
- **`PUT /inheritance-tax-on-pensions/user-answers`**
  - The body is parsed before auth, so a malformed body gives 500 even when the caller is not authenticated.
  - An invalid or foreign `_id` is silently replaced. The `lastUpdated` and `lastSet` timestamps use Mongo extended JSON (`{"$date":{"$numberLong":"…"}}`), in the request and in the response.
- **`GET /inheritance-tax-on-pensions/user-answers/{id}`**: reading refreshes the 30-day TTL.
- **`DELETE /inheritance-tax-on-pensions/user-answers/{id}`**: returns 204 even when no document matched.
- **`POST /inheritance-tax-on-pensions/{pstr}/submit-report/{userAnswersId}`**
  - It has no request body.
  - Duplicates are reported as **422**, not 409. This covers both the local 5-minute lock and ETMP code `004`.
  - Schema-validation failures give **400** with the list of failing JSON paths.
  - Several failures give **500** *and leave the draft locked for 5 minutes*: a missing draft field, an unknown `prType`, or a non-transient ETMP status that isn't mapped, such as 403 or 409.
  - On success the draft is deleted fire-and-forget, after the response has been decided.

## Endpoint catalogue


### Submission list

| Method | Path | Purpose | Auth | Back end |
|---|---|---|---|---|
| GET | `/inheritance-tax-on-pensions/{pstr}/submission-list` | List submitted and in-progress reports for a scheme | PSA/PSP enrolment + association with `srn` (cached 15 min) | `HIP/ETMP (ihtp-report)` → `GET /etmp/RESTAdapter/pods/reports/ihtp-payment-notice-overview?pstr&dateFrom&dateTo[&ihtPaymentReference][&ihtReference][&nino]` |

### Report retrieval

| Method | Path | Purpose | Auth | Back end |
|---|---|---|---|---|
| GET | `/inheritance-tax-on-pensions/ihtp` | Retrieve a submitted report and return it as user answers | PSA/PSP enrolment + association with `srn` (cached 15 min) | `HIP/ETMP (ihtp-report)` → `GET /etmp/RESTAdapter/pods/reports/ihtp-payment-notice?pstr[&fbNumber][&ihtPaymentReference][&versionNumber]` |

### User answers

| Method | Path | Purpose | Auth | Back end |
|---|---|---|---|---|
| PUT | `/inheritance-tax-on-pensions/user-answers` | Create or replace draft user answers | PSA/PSP enrolment + association with `srn` (cached 15 min) | — (served locally) |
| GET | `/inheritance-tax-on-pensions/user-answers/{id}` | Fetch draft user answers | Key/SRN check first (404 before auth), then PSA/PSP enrolment + association with `srn` | — (served locally) |
| DELETE | `/inheritance-tax-on-pensions/user-answers/{id}` | Delete draft user answers | Key/SRN check first (404 before auth), then PSA/PSP enrolment + association with `srn` | — (served locally) |

### Report submission

| Method | Path | Purpose | Auth | Back end |
|---|---|---|---|---|
| POST | `/inheritance-tax-on-pensions/{pstr}/submit-report/{userAnswersId}` | Submit a draft as an IHT payment notice to ETMP | PSA/PSP enrolment + association with `srn` (cached 15 min) | `HIP/ETMP (ihtp-report)` → `POST /etmp/RESTAdapter/pods/reports/ihtp-payment-notice` |

### Platform

| Method | Path | Purpose | Auth | Back end |
|---|---|---|---|---|
| GET | `/ping/ping` | Health check (bootstrap health.Routes) | — | — (served locally) |

# Inheritance Tax on Pensions – Summary

## Purpose

Inheritance Tax on Pensions (IHTP) is the backend for a feature of the *Manage your pension schemes* service. When a pension scheme member dies, HMRC can send the pension scheme a notice to pay the inheritance tax due on unused pension funds. This service lets the people who run the scheme report that notice to HMRC: a **Pension Scheme Administrator (PSA)** or a **Pension Scheme Practitioner (PSP)** records the deceased's details, the personal representative, the tax and interest payable and, optionally, the beneficiaries. They then submit the report and get back an **IHT payment reference**.

The service has no UI. Its only caller is the IHTP frontend, which forwards the signed-in user's session together with a few context headers (the scheme reference number and whether the user is acting as PSA or PSP). The service keeps the drafts of the journey itself, and it talks to HMRC's tax platform (ETMP, reached through the HIP integration gateway) to submit, list and retrieve reports.

## Main Capabilities

### 1. Draft report storage (journey state)

- Stores the frontend's answers as a free-form JSON draft. Each draft is keyed by the scheme it belongs to plus a random identifier, so every draft is tied to one scheme.
- Saving a draft whose key is missing, malformed or belongs to another scheme does not fail. The service gives the draft a fresh key under the caller's scheme, and the frontend must use the key it gets back.
- A draft can only be read or deleted through a key that belongs to the scheme the caller is acting for.
- Drafts expire after 30 days without activity. Reading a draft resets the clock.
- Personal data in drafts (names, NINOs, dates of birth and death, addresses) can be encrypted at rest. This is switched off by default.

### 2. Submission list (dashboard)

- Lists the scheme's IHT payment notices for a date range, with optional filters on payment reference, IHT reference and NINO.
- Combines two sources:
  - **submitted reports from ETMP**, reduced to the latest version of each payment reference;
  - **drafts in progress** that are stored for the scheme.
- Leaves out a draft when ETMP holds a later submission for the same payment reference, or when that report has already been *Allocated*. If a draft exists for a submitted report, the draft is listed instead of the submitted entry.
- Works out a payment due date as 35 days after the scheme received the notice to pay. Drafts without that date use today's date.
- Drafts appear with the status *In progress*. A draft with no surname yet shows the placeholder "Enter name".
- When ETMP reports that there are no records, the service returns an empty list instead of an error.

### 3. Report retrieval (view or amend)

- Fetches one submitted report from ETMP, identified by form bundle number, or by payment reference and version.
- Converts the report into the frontend's draft format and returns it with a draft identifier. This lets the user view the report or start an amendment.
- Reuses an existing draft for the same payment reference if there is one. Otherwise it creates and saves a new draft. An existing draft is overwritten with the ETMP data only when the report was looked up by form bundle number.
- Passes ETMP errors back to the caller, together with the correlation id of the ETMP call.

### 4. Report submission

- Turns a stored draft into an ETMP IHT payment notice, which contains:
  - report details: the scheme tax reference, plus the payment reference when amending;
  - the deceased: name, NINO or the reason there is none, dates, IHT reference, who submitted the notice and the estate representative;
  - the personal representative, either an individual or an organisation, with an address;
  - tax information: date of the notice, IHT and interest payable, and totals;
  - beneficiaries, if known: individuals or trusts, with addresses and amounts;
  - declarations made by the PSA, or by a PSP on behalf of a named authorising PSA.
- When beneficiaries are given, the total tax, interest and amount payable are recalculated as the sums of the beneficiary amounts.
- **Amendments** are drafts with a version above 1. For these, the service fetches the previous version from ETMP and marks the sections that changed (deceased, personal representative, tax information and beneficiaries).
- Checks the payload against ETMP's published JSON schema before sending it, and rejects invalid payloads with the list of validation errors.
- **Duplicate protection.** A draft is locked for 5 minutes while it is being submitted, and repeat attempts in that window are rejected. ETMP's own duplicate-submission error is reported the same way. The lock is released when a handled failure occurs.
- After a successful submission, the service records an audit event, deletes the draft and returns ETMP's form bundle number and payment reference.

## Cross-cutting Concerns

- **Authentication and authorisation.** Every business endpoint needs a signed-in user with a PSA enrolment or a PSP enrolment. The role header chooses which one is used. The service then checks with the pensions-scheme service that this PSA or PSP is associated with the scheme. The answer is cached for 15 minutes, and the cache period restarts each time the entry is used.
- **Auditing.** A *SuccessfulSubmission* event holds the full submitted report in business-friendly field names. The platform's standard request auditing and error auditing also apply.
- **Validation and transformation.**
  - Inbound checks are mostly about presence: required headers, query parameters and draft fields.
  - Formats are left to ETMP's schema, which runs on the outbound submission payload.
  - Codes are mapped in both directions between the frontend's terms and ETMP's codes: yes/no flags, individual or organisation, individual or trust, and who submitted the notice.
- **Resilience.** Calls to ETMP are retried with back-off when ETMP returns 500, 502, 503 or 504.
- **Data protection.** Draft PII can be encrypted with AES-GCM (switched by a config flag). Drafts expire after 30 days, and cached association answers expire after 15 minutes.
- **Feature toggles.** The only toggle is encryption at rest for drafts.

## Dependencies (generic)

| Kind | Role |
|---|---|
| Identity / auth service | Checks the session and the PSA or PSP enrolment, and supplies the user's PSA or PSP id |
| Pension scheme registry (pensions-scheme) | Confirms that the PSA or PSP is associated with the scheme |
| Tax platform (ETMP via HIP) | Takes IHT payment notices and returns the list of submitted reports and individual reports |
| Document database (MongoDB) | Stores draft reports and cached association answers |
| Audit platform | Receives the event for each successful submission |

## In One Sentence

A backend that lets pension scheme administrators and practitioners save, submit, amend and track the inheritance tax due on a deceased member's unused pension funds, by keeping their drafts and talking to HMRC's ETMP on their behalf.

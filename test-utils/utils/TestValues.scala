/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package utils

import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.NoticeSubmittedBy.PrOrPPR
import play.api.mvc.Request
import uk.gov.hmrc.inheritancetaxonpensions.config.Constants
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.IndividualOrOrg.{Individual => IorOIndividual, Organisation}
import generators.Generators
import uk.gov.hmrc.auth.core.{Enrolment, EnrolmentIdentifier, Enrolments}
import play.api.libs.json.{JsArray, JsObject, Json}
import com.networknt.schema
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.YesNo.{No, Yes}
import uk.gov.hmrc.inheritancetaxonpensions.config.Constants.psaEnrolmentKey
import uk.gov.hmrc.inheritancetaxonpensions.models._
import com.networknt.schema.path.{NodePath, PathType}
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.YesNo
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.IndividualOrTrust.{Individual => IorTIndividual}
import uk.gov.hmrc.inheritancetaxonpensions.auth.IhtpAuthContext

import java.time._

trait TestValues extends Generators {
  val clockMillis: Long = 1718118467838L
  val clock: Clock = Clock.fixed(Instant.ofEpochMilli(clockMillis), ZoneId.of("UTC"))

  val externalId: String = "externalId"
  val psaId: String = psaIdGen.sample.get
  val pspId: String = pspIdGen.sample.get
  val testIhtReference: String = ihtReferenceGen.sample.get
  val secondIhtReference: String = ihtReferenceGen.suchThat(_ != testIhtReference).sample.get
  val testFormBundleNumber: String = formBundleNumberGen.sample.get
  val secondFormBundleNumber: String = formBundleNumberGen.suchThat(_ != testFormBundleNumber).sample.get
  val enrolments: Enrolments = Enrolments(
    Set(
      Enrolment(
        psaEnrolmentKey,
        Seq(
          EnrolmentIdentifier("PSAID", psaId)
        ),
        "Activated",
        None
      )
    )
  )
  val pstr = "24000001IN"
  val srn = "S2400000001"
  val uuid = "ed350bdc-4010-406c-9ca0-8faaf5f93cbc"
  val psrVersion = "001"
  val psrFormBundleNumber = "1234567890"
  val schemeName = "SchemeName"
  val userName = "userName"
  val psaPspId = "psaPspId"
  val credentialRole = "credentialRole"
  val sampleToday: LocalDate = LocalDate.of(2023, 10, 19)
  val testNino: String = ninoGen.sample.get
  val testDateOfBirth = "1950-01-01"
  val testDateOfDeath = "2026-01-01"
  val testDateFrom = "2025-01-01"
  val testDateTo = "2026-01-01"
  val testPaymentNoticeDate = "2026-03-27"
  val testProcessingDate: Instant = Instant.parse("2026-08-31T09:26:17Z")
  val testAddressLine1 = "1 ABCDE Street"
  val testAddressLine2 = "Other place"
  val testAddressLine4 = "Anytown"
  val testUkPostcode = "ZZ99 1AA"
  val testCountry = "GB"
  val testUserAnswersId = "testUserAnswersId"
  val testPstr = "12345678"
  val emptyUserAnswers: UserAnswers = UserAnswers(s"$srn-$uuid", srn, uuid)
  val testIhtPaymentReference: String = testIhtReference + numericStringLength(6).sample.get
  val secondIhtPaymentReference: String = secondIhtReference + numericStringLength(6).sample.get
  val trustName: String = "Testdata Trust"
  val testMonetaryValue: BigDecimal = BigDecimal("1234.56")

  val testSubmissionResponse: IhtpPaymentNoticeResponse = IhtpPaymentNoticeResponse(
    SuccessResponse(
      IhtResponse(
        formBundleNo = testFormBundleNumber,
        ihtPaymentReference = testIhtPaymentReference,
        processingDate = testProcessingDate
      )
    )
  )

  private val deceasedPersonalDetailsPayloadSection = DeceasedPersonalDetails(
    title = Some("Mr"),
    firstForename = "Firstname",
    secondForename = Some("Middlenametwo"),
    surname = "Surname",
    ninoExist = Yes,
    nino = Some(testNino),
    reasonNoNino = None
  )

  private val deceasedDetailsPayloadSection = DeceasedDetails(
    deceasedsDob = testDateOfBirth,
    deceasedsDod = testDateOfDeath,
    ihtRefNumber = testIhtReference,
    noticeSubmittedBy = PrOrPPR,
    estateRepresentative = "02"
  )

  val deceasedPayloadSection: Deceased = Deceased(
    deceasedPersonalDetails = deceasedPersonalDetailsPayloadSection,
    deceasedDetails = deceasedDetailsPayloadSection
  )

  private val prContactDetailsIndividualPayloadSection = PrContactDetails(
    title = Some("Mr"),
    firstForename = "Firstname",
    secondForename = Some("Middlenametwo"),
    surname = "Surname",
    prAddress = AddressDetails(
      addressLine1 = testAddressLine1,
      addressLine2 = Some(testAddressLine2),
      addressLine4 = testAddressLine4,
      postCode = Some(testUkPostcode),
      country = testCountry
    )
  )

  private val prContactDetailsOrganisationPayloadSection = PrContactDetails(
    orgName = Some("Test Organisation"),
    title = Some("Ms"),
    firstForename = "Firstnametwo",
    secondForename = Some("Middlenametwo"),
    surname = "Surname",
    prAddress = AddressDetails(
      addressLine1 = testAddressLine1,
      addressLine2 = Some(testAddressLine2),
      addressLine4 = testAddressLine4,
      postCode = Some(testUkPostcode),
      country = testCountry
    )
  )

  val prDetailsIndividualPayloadSection: PrDetails = PrDetails(
    prChangeFlag = None,
    typeOfPr = IorOIndividual,
    prContactDetails = prContactDetailsIndividualPayloadSection
  )

  val prDetailsOrganisationPayloadSection: PrDetails = PrDetails(
    prChangeFlag = None,
    typeOfPr = Organisation,
    prContactDetails = prContactDetailsOrganisationPayloadSection
  )

  val beneficiaryPersonalDetailsPayloadSection: BeneficiaryPersonalDetails = BeneficiaryPersonalDetails(
    title = Some("Mr"),
    firstForename = "Firstnamethree",
    secondForename = Some("Middlenametwo"),
    surname = "Surname",
    ninoExist = Some(No),
    nino = None,
    reasonNoNino = Some("Beneficiary does not have a NINO")
  )

  val beneficiaryAddressPayloadSection: AddressDetails = AddressDetails(
    addressLine1 = testAddressLine1,
    addressLine2 = Some(testAddressLine2),
    addressLine4 = testAddressLine4,
    postCode = Some(testUkPostcode),
    country = testCountry
  )

  val beneficiaryPaymentDetailsPayloadSection: BeneficiaryPaymentDetails = BeneficiaryPaymentDetails(
    beneficiaryIhtPayable = 99.99,
    beneficiaryInterestPayable = 99.99,
    beneficiaryTotal = 99.99
  )

  val declarationsPayloadSection: Declarations = Declarations(
    submittedBy = "PSA",
    submitterId = psaId,
    psaDeclaration = Some(PsaDeclaration(true, true)),
    pspDeclaration = None
  )

  val declarationsPspPayloadSection: Declarations = Declarations(
    submittedBy = "PSP",
    submitterId = pspId,
    psaDeclaration = None,
    pspDeclaration = Some(PspDeclaration(true, true, psaId))
  )

  val testReportSubmissionRequestBody: IhtpPaymentNoticeSubmission = IhtpPaymentNoticeSubmission(
    IhtNoticeRequest(
      ReportDetails(
        pstr = "24000001IN",
        ihtPaymentReference = Some(testIhtPaymentReference)
      ),
      deceasedPayloadSection,
      prDetailsIndividualPayloadSection,
      IhTaxInformation(
        ihTaxChangeFlag = None,
        dateNoticeReceived = testPaymentNoticeDate,
        knownBeneficiaries = Some(No),
        totalIhtPayable = Some(1000.00),
        totalInterestPayable = Some(50.00),
        total = Some(1050.00)
      ),
      beneficiary = None,
      declarations = declarationsPayloadSection
    )
  )

  val testReportSubmissionRequestBodyOrganisation: IhtpPaymentNoticeSubmission = IhtpPaymentNoticeSubmission(
    IhtNoticeRequest(
      ReportDetails(
        pstr = "24000001IN",
        ihtPaymentReference = None
      ),
      deceasedPayloadSection,
      prDetailsOrganisationPayloadSection,
      IhTaxInformation(
        ihTaxChangeFlag = None,
        dateNoticeReceived = testPaymentNoticeDate,
        knownBeneficiaries = Some(No),
        totalIhtPayable = Some(1000.00),
        totalInterestPayable = Some(50.00),
        total = Some(1050.00)
      ),
      Some(
        Beneficiaries(
          Seq(
            BeneficiaryDetails(
              beneficiaryType = IorTIndividual,
              beneficiaryPersonalDetails = beneficiaryPersonalDetailsPayloadSection,
              beneficiaryAddress = beneficiaryAddressPayloadSection,
              beneficiaryPaymentDetails = beneficiaryPaymentDetailsPayloadSection
            )
          )
        )
      ),
      declarations = declarationsPayloadSection
    )
  )

  val testReportSubmissionResponse: IhtpPaymentNoticeResponse = IhtpPaymentNoticeResponse(
    SuccessResponse(IhtResponse(testFormBundleNumber, "123456789", testProcessingDate))
  )

  val testSchemaValidationError: schema.Error = schema.Error
    .builder()
    .instanceLocation(NodePath(PathType.JSON_PATH).append("testPath"))
    .message("customMessage")
    .build()

  def testIhtpAuthContext[A](req: Request[A]): IhtpAuthContext[A] = IhtpAuthContext[A](
    externalId = externalId,
    psaPspId = psaId,
    credentialRole = Constants.psaId,
    request = req
  )

  def testPspIhtpAuthContext[A](req: Request[A]): IhtpAuthContext[A] = IhtpAuthContext[A](
    externalId = externalId,
    psaPspId = pspId,
    credentialRole = Constants.pspId,
    request = req
  )

  val testUserAnswerJson: JsObject = Json.obj(
    "inheritanceTaxReference" -> testIhtReference,
    "nameOfDeceased" -> Json.obj(
      "title" -> "Mr",
      "firstForename" -> "Firstname",
      "secondForename" -> "Middlenametwo",
      "surname" -> "Surname"
    ),
    "hasNino" -> true,
    "nino" -> testNino,
    "birthDeathDates" -> Json.obj(
      "dateOfBirth" -> "1950-01-01",
      "dateOfDeath" -> "2026-01-01"
    ),
    "estateRepresentative" -> "02",
    "prType" -> "individual",
    "prDetails" -> Json.obj(
      "individual" -> Json.obj(
        "title" -> "Mr",
        "firstForename" -> "Firstname",
        "secondForename" -> "Middlenametwo",
        "surname" -> "Surname",
        "addressLine1" -> "1 ABCDE Street",
        "addressLine2" -> "Other place",
        "addressLine4" -> "Anytown",
        "postCode" -> "ZZ99 1AA",
        "country" -> "GB"
      )
    ),
    "didPrSubmit" -> true,
    "ihtTaxInformation" -> Json.obj(
      "dateThePensionSchemeReceivedNoticeToPay" -> "2026-03-27",
      "totalIhtPayable" -> 100,
      "totalInterestPayable" -> 10
    ),
    "areBeneficiariesKnown" -> false,
    "ihtPaymentReference" -> testIhtPaymentReference,
    "submissionDate" -> "2026-07-14T16:42:20Z"
  )

  val testOverviewResponse: JsArray = Json.arr(
    Json.obj(
      "fbNumber" -> testFormBundleNumber,
      "submissionDate" -> "2026-04-10T16:12:49Z",
      "dateNoticeReceived" -> "2026-10-10",
      "ihtVersion" -> "001",
      "inheritanceTaxReference" -> testIhtReference,
      "ihtPaymentReference" -> testIhtPaymentReference,
      "title" -> "Dr",
      "firstForename" -> "Firstname",
      "secondForename" -> "E",
      "surname" -> "Surname",
      "ihtStatus" -> "Allocated"
    ),
    Json.obj(
      "fbNumber" -> testFormBundleNumber,
      "submissionDate" -> "2026-04-10T16:12:49Z",
      "dateNoticeReceived" -> "2026-10-10",
      "ihtVersion" -> "002",
      "inheritanceTaxReference" -> testIhtReference,
      "ihtPaymentReference" -> testIhtPaymentReference,
      "title" -> "Dr",
      "firstForename" -> "Firstname",
      "secondForename" -> "E",
      "surname" -> "Surname",
      "ihtStatus" -> "Submitted"
    ),
    Json.obj(
      "fbNumber" -> secondFormBundleNumber,
      "submissionDate" -> "2026-04-10T16:12:49Z",
      "dateNoticeReceived" -> "2026-10-10",
      "ihtVersion" -> "001",
      "inheritanceTaxReference" -> secondIhtReference,
      "ihtPaymentReference" -> secondIhtPaymentReference,
      "title" -> "Ms",
      "firstForename" -> "Firstnametwo",
      "secondForename" -> "E",
      "surname" -> "Surname",
      "ihtStatus" -> "Submitted"
    )
  )

  val testIhtNoticeResponse = Json.obj(
    "ihtNoticeResponse" -> Json.obj(
      "schemeDetails" -> Json.obj(
        "pstr" -> "24000001IN",
        "schemeName" -> "Test Scheme",
        "schemeStartDate" -> "1980-01-01",
        "schemeEndDate" -> "2030-01-01"
      ),
      "reportDetails" -> Json.obj(
        "submissionDate" -> "2026-07-14T16:42:20Z",
        "ihtPaymentReference" -> testIhtPaymentReference,
        "ihtVersion" -> "001",
        "ihtPaid" -> false
      ),
      "deceased" -> Json.obj(
        "deceasedPersonalDetails" -> Json.obj(
          "title" -> "Mr",
          "firstForename" -> "Firstname",
          "secondForename" -> "Middlenametwo",
          "surname" -> "Surname",
          "ninoExist" -> "Yes",
          "nino" -> testNino
        ),
        "deceasedDetails" -> Json.obj(
          "deceasedsDob" -> "1950-01-01",
          "deceasedsDod" -> "2026-01-01",
          "ihtRefNumber" -> testIhtReference,
          "noticeSubmittedBy" -> "01",
          "estateRepresentative" -> "02"
        )
      ),
      "personalRep" -> Json.obj(
        "typeOfPr" -> "01",
        "prContactDetails" -> Json.obj(
          "title" -> "Mr",
          "firstForename" -> "Firstname",
          "secondForename" -> "Middlenametwo",
          "surname" -> "Surname",
          "prAddress" -> Json.obj(
            "addressLine1" -> "1 ABCDE Street",
            "addressLine2" -> "Other place",
            "addressLine4" -> "Anytown",
            "postCode" -> "ZZ99 1AA",
            "country" -> "GB"
          )
        )
      ),
      "ihTaxInformation" -> Json.obj(
        "dateNoticeReceived" -> "2026-03-27",
        "knownBeneficiaries" -> "No",
        "totalIhtPayable" -> 100,
        "totalInterestPayable" -> 10,
        "total" -> 110
      ),
      "declarations" -> Json.obj(
        "submittedBy" -> "PSA",
        "submitterId" -> psaId,
        "submitterName" -> "PSA Name",
        "psaDeclaration" -> Json.obj(
          "psaDeclaration1" -> true,
          "psaDeclaration2" -> true
        )
      )
    )
  )
}

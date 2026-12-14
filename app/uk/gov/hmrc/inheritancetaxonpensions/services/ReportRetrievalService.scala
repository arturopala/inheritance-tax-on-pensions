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

package uk.gov.hmrc.inheritancetaxonpensions.services

import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.NoticeSubmittedBy.PrOrPPR
import uk.gov.hmrc.inheritancetaxonpensions.connectors.IhtpReportConnector
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.IndividualOrOrg.{Individual, Organisation}
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}
import models.{IhtpOverviewReport, IhtpOverviewResponse, IhtpOverviewSuccess}
import uk.gov.hmrc.play.bootstrap.http.ErrorResponse
import uk.gov.hmrc.inheritancetaxonpensions.repositories.UserAnswersRepository
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.YesNo.{No, Yes}
import uk.gov.hmrc.inheritancetaxonpensions.models._
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp.{IndividualOrOrg, IndividualOrTrust, YesNo}
import uk.gov.hmrc.inheritancetaxonpensions.config.Constants
import com.google.inject.{Inject, Singleton}
import play.api.Logging
import play.api.libs.json._
import uk.gov.hmrc.inheritancetaxonpensions.config.Constants._
import uk.gov.hmrc.inheritancetaxonpensions.utils.UserAnswersHelper

import scala.concurrent.{ExecutionContext, Future}
import scala.Right

import java.time._

@Singleton
class ReportRetrievalService @Inject() (
  userAnswersRepository: UserAnswersRepository,
  ihtpReportConnector: IhtpReportConnector,
  clock: Clock
) extends Logging {

  def getOverview(
    pstr: String,
    srn: String,
    dateFrom: String,
    dateTo: String,
    optionalIhtPaymentReference: Option[String],
    optionalIhtReference: Option[String],
    optionalNino: Option[String]
  )(implicit
    hc: HeaderCarrier,
    ec: ExecutionContext
  ): Future[Either[ErrorResponse, IhtpOverviewResponse]] =
    val downstreamEitherF: Future[Either[ErrorResponse, IhtpOverviewResponse]] =
      ihtpReportConnector.getOverview(
        pstr,
        dateFrom,
        dateTo,
        optionalIhtPaymentReference,
        optionalIhtReference,
        optionalNino
      )

    val inProgressF: Future[Seq[UserAnswers]] =
      userAnswersRepository.findBySrn(srn).recover { case e =>
        Seq.empty
      }

    for {
      dsEither <- downstreamEitherF
      inProgress <- inProgressF
    } yield dsEither match {
      case Right(ds) =>
        val latestSubmittedReports =
          IhtpOverviewSuccess
            .filterForHighestVersion(ds.ihtNoticeOverviewResponse.ihtNoticeDetails.toList, Nil)
            .ihtNoticeDetails
            .map(item =>
              item.copy(paymentDueDate =
                Some(item.dateNoticeReceived.getOrElse(LocalDate.now()).plusDays(dueDateDifferenceInDays))
              )
            )
        val filtered = inProgress
          .filter(ua =>
            val draftPaymentReference = UserAnswersHelper.getOptional(ua, "ihtPaymentReference").getOrElse("fail")
            val draftLastSet = ua.lastSet
            !latestSubmittedReports.exists(item =>
              (item.ihtPaymentReference.getOrElse("test") == draftPaymentReference) &&
                (item.submissionDate
                  .getOrElse(Instant.EPOCH)
                  .isAfter(
                    draftLastSet.getOrElse(Instant.EPOCH)
                  ) || item.ihtStatus == "Allocated")
            )
          )
        val mappedInProgress = filtered
          .map(ua =>
            IhtpOverviewReport(
              uuid = Some(ua.uuid),
              fbNumber = None,
              submissionDate = None, // TODO get submissionDate from ua reportDetails.submissionDate if present
              dateNoticeReceived = Some(
                UserAnswersHelper
                  .getOptionalAs[LocalDate](ua, s"${ihtTaxInformationPath}.${noticeToPayDatePath}")
                  .getOrElse(LocalDate.now())
              ),
              paymentDueDate = Some(
                UserAnswersHelper
                  .getOptionalAs[LocalDate](ua, s"${ihtTaxInformationPath}.${noticeToPayDatePath}")
                  .getOrElse(LocalDate.now())
                  .plusDays(dueDateDifferenceInDays)
              ),
              ihtVersion = UserAnswersHelper
                .getOptional(ua, s"${ihtVersionPath}")
                .getOrElse("000"), // default value
              inheritanceTaxReference = UserAnswersHelper.getMandatoryAs[String](ua, inheritanceTaxReferenceNumberPath),
              ihtPaymentReference = UserAnswersHelper.getOptionalAs[String](ua, inheritanceTaxPaymentReferencePath),
              firstForename = UserAnswersHelper.getOptional(ua, s"${nameOfDeceasedPath}.${deceasedFirstForename}"),
              surname = Some(
                UserAnswersHelper
                  .getOptional(ua, s"${nameOfDeceasedPath}.${deceasedSurname}")
                  .getOrElse("Enter name") // fallback if only the first page of the journey was saved
              ),
              nino = UserAnswersHelper.getOptionalAs[String](ua, ninoPath),
              ihtStatus = "In progress", // fixed value
              allocatedDate = None
            )
          )
        val latestSubmittedReportsFiltered = latestSubmittedReports.filter { submitted =>
          val submittedihtPaymentReference = submitted.ihtPaymentReference.getOrElse("submittedFail")
          !mappedInProgress.exists(_.ihtPaymentReference.contains(submittedihtPaymentReference))
        }
        val all = mappedInProgress ++ latestSubmittedReportsFiltered
        val allFiltered = all
          .filter(item =>
            if (optionalIhtPaymentReference.isEmpty) true
            else optionalIhtPaymentReference.contains(item.ihtPaymentReference.getOrElse("nomatch"))
          )
          .filter(item =>
            if (optionalIhtReference.isEmpty) true else optionalIhtReference.contains(item.inheritanceTaxReference)
          )
          .filter(item => if (optionalNino.isEmpty) true else optionalNino.contains(item.nino.getOrElse("nomatch")))
        Right(IhtpOverviewResponse(IhtpOverviewSuccess(allFiltered)))
      case Left(e) =>
        Left(e)
    }

  def getReport(
    pstr: String,
    srn: String,
    fbNumber: Option[String],
    ihtPaymentReference: Option[String],
    versionNumber: Option[String]
  )(implicit
    hc: HeaderCarrier,
    ec: ExecutionContext
  ): Future[Either[HttpResponse, (String, String, JsValue)]] =
    ihtpReportConnector
      .getReport(pstr, fbNumber, ihtPaymentReference, versionNumber)
      .flatMap { response =>
        if (response.status >= 400) {
          Future.successful(Left(response))
        } else {
          val ihtNoticeResponse =
            response.json.as[IhtpPaymentNoticeRetrievalResponse]

          createUserAnswers(ihtNoticeResponse.ihtNoticeResponse, srn, fbNumber).map { case (uuid, userAnswersJson) =>
            Right(
              uuid,
              response.header("correlationid").getOrElse(""),
              userAnswersJson
            )
          }
        }
      }

  private def createUserAnswers(response: IhtNoticeResponse, srn: String, fbNumber: Option[String])(implicit
    ec: ExecutionContext
  ): Future[(String, JsValue)] =
    val paymentReference = response.reportDetails.ihtPaymentReference

    val data = buildData(response)

    userAnswersRepository
      .getByPaymentReference(paymentReference)
      .flatMap {
        case Some(existingUserAnswers) =>
          logger.info(s"UserAnswers already exist for payment reference: $paymentReference, srn: $srn")
          val userAnswers = existingUserAnswers.copy(
            data = data,
            lastUpdated = Instant.now(clock)
          )
          if (fbNumber.isDefined) {
            userAnswersRepository.create(userAnswers).map(_ => (userAnswers.uuid, Json.toJson(userAnswers)))
          } else {
            Future.successful((userAnswers.uuid, Json.toJson(userAnswers)))
          }
        case None =>
          val uuid = java.util.UUID.randomUUID().toString
          logger.info(s"Creating new UserAnswers for payment reference: $paymentReference, srn: $srn, uuid: $uuid")
          val userAnswers =
            UserAnswers(
              id = s"$srn-$uuid",
              uuid = uuid,
              srn = srn,
              lastUpdated = Instant.now(clock),
              data = data
            )
          userAnswersRepository.create(userAnswers).map(_ => (uuid, Json.toJson(userAnswers)))
      }

  private def buildData(response: IhtNoticeResponse): JsObject =
    Json
      .toJson(
        UserAnswersModel(
          inheritanceTaxReference = Some(response.deceased.deceasedDetails.ihtRefNumber),
          nameOfDeceased = Some(
            NameOfDeceased(
              title = response.deceased.deceasedPersonalDetails.title,
              firstForename = response.deceased.deceasedPersonalDetails.firstForename,
              secondForename = response.deceased.deceasedPersonalDetails.secondForename,
              surname = response.deceased.deceasedPersonalDetails.surname
            )
          ),
          hasNino = Some(response.deceased.deceasedPersonalDetails.ninoExist == YesNo.Yes),
          nino = response.deceased.deceasedPersonalDetails.nino
            .filter(_ => response.deceased.deceasedPersonalDetails.ninoExist == YesNo.Yes),
          reasonNoNino = response.deceased.deceasedPersonalDetails.reasonNoNino
            .filter(_ => response.deceased.deceasedPersonalDetails.ninoExist != YesNo.Yes),
          birthDeathDates = Some(
            BirthDeathDatesAnswers(
              dateOfBirth = response.deceased.deceasedDetails.deceasedsDob,
              dateOfDeath = response.deceased.deceasedDetails.deceasedsDod
            )
          ),
          estateRepresentative = Some(response.deceased.deceasedDetails.estateRepresentative),
          didPrSubmit = Some(response.deceased.deceasedDetails.noticeSubmittedBy == PrOrPPR),
          ihtTaxInformation = Some(
            IhTaxInformationAnswers(
              dateThePensionSchemeReceivedNoticeToPay = response.ihTaxInformation.dateNoticeReceived,
              totalIhtPayable = response.ihTaxInformation.totalIhtPayable,
              totalInterestPayable = response.ihTaxInformation.totalInterestPayable
            )
          ),
          areBeneficiariesKnown = response.ihTaxInformation.knownBeneficiaries.map(_ == Yes),
          prType = Some(response.personalRep.typeOfPr.name),
          prDetails = Some(buildPrDetails(response)),
          ihtPaymentReference = Some(response.reportDetails.ihtPaymentReference),
          ihtVersion = Some(response.reportDetails.ihtVersion),
          submissionDate = Some(response.reportDetails.submissionDate)
        )
      )
      .as[JsObject] ++ buildBeneficiaries(response)

  private def buildBeneficiaries(response: IhtNoticeResponse): JsObject =
    response.beneficiary match {
      case Some(beneficiaries) =>
        Json.obj(
          "beneficiaries" -> beneficiaries.beneficiaryDetails.map(buildBeneficiaryElement)
        )
      case None => Json.obj()
    }

  private def buildBeneficiaryElement(details: BeneficiaryDetails): JsObject = {
    val personalDetails = details.beneficiaryPersonalDetails
    details.beneficiaryType match {
      case IndividualOrTrust.Individual =>
        Json.obj(
          "beneficiaryType" -> "individual",
          "beneficiaryDetails" -> Json.obj(
            "individual" -> Json.obj(
              "title" -> personalDetails.title,
              "firstForename" -> personalDetails.firstForename,
              "secondForename" -> personalDetails.secondForename,
              "surname" -> personalDetails.surname
            )
          ),
          "hasNino" -> personalDetails.ninoExist.map(_ == Yes),
          "nino" -> personalDetails.nino.filter(_ => personalDetails.ninoExist.getOrElse(No) == Yes),
          "reasonNoNino" -> personalDetails.reasonNoNino.filter(_ => personalDetails.ninoExist.getOrElse(Yes) != Yes),
          "beneficiaryAddress" -> details.beneficiaryAddress,
          "beneficiaryIhtPayable" -> details.beneficiaryPaymentDetails.beneficiaryIhtPayable,
          "beneficiaryInterestPayable" -> details.beneficiaryPaymentDetails.beneficiaryInterestPayable
        )
      case IndividualOrTrust.Trust =>
        Json.obj(
          "beneficiaryType" -> "trust",
          "beneficiaryDetails" -> Json.obj(
            "trust" -> Json.obj(
              "beneficiaryTrustName" -> details.beneficiaryTrustName,
              "title" -> personalDetails.title,
              "firstForename" -> personalDetails.firstForename,
              "secondForename" -> personalDetails.secondForename,
              "surname" -> personalDetails.surname
            )
          ),
          "beneficiaryAddress" -> details.beneficiaryAddress,
          "beneficiaryIhtPayable" -> details.beneficiaryPaymentDetails.beneficiaryIhtPayable,
          "beneficiaryInterestPayable" -> details.beneficiaryPaymentDetails.beneficiaryInterestPayable
        )
    }
  }

  private def buildPrDetails(response: IhtNoticeResponse): PrDetailsAnswers =
    response.personalRep.typeOfPr match {
      case Individual =>
        PrDetailsAnswers(
          individual = Some(
            IndividualDetailsAnswers(
              title = response.personalRep.prContactDetails.title,
              firstForename = response.personalRep.prContactDetails.firstForename,
              secondForename = response.personalRep.prContactDetails.secondForename,
              surname = response.personalRep.prContactDetails.surname,
              addressLine1 = Some(response.personalRep.prContactDetails.prAddress.addressLine1),
              addressLine2 = response.personalRep.prContactDetails.prAddress.addressLine2,
              addressLine3 = response.personalRep.prContactDetails.prAddress.addressLine3,
              addressLine4 = Some(response.personalRep.prContactDetails.prAddress.addressLine4),
              postCode = response.personalRep.prContactDetails.prAddress.postCode,
              country = Some(response.personalRep.prContactDetails.prAddress.country)
            )
          ),
          organisation = None
        )
      case Organisation =>
        PrDetailsAnswers(
          individual = None,
          organisation = Some(
            OrganisationDetailsAnswers(
              organisationName = response.personalRep.prContactDetails.orgName.get,
              title = response.personalRep.prContactDetails.title,
              firstForename = response.personalRep.prContactDetails.firstForename,
              secondForename = response.personalRep.prContactDetails.secondForename,
              surname = response.personalRep.prContactDetails.surname,
              addressLine1 = Some(response.personalRep.prContactDetails.prAddress.addressLine1),
              addressLine2 = response.personalRep.prContactDetails.prAddress.addressLine2,
              addressLine3 = response.personalRep.prContactDetails.prAddress.addressLine3,
              addressLine4 = Some(response.personalRep.prContactDetails.prAddress.addressLine4),
              postCode = response.personalRep.prContactDetails.prAddress.postCode,
              country = Some(response.personalRep.prContactDetails.prAddress.country)
            )
          )
        )
    }
}

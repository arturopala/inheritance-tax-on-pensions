import sbt.*

object AppDependencies {

  private val bootstrapVersion = "10.10.0"
  private val hmrcMongoVersion = "2.14.0"

  val compile = Seq(
    "uk.gov.hmrc"                   %% "bootstrap-backend-play-30"  % bootstrapVersion,
    "uk.gov.hmrc.mongo"             %% "hmrc-mongo-play-30"         % hmrcMongoVersion,
    "uk.gov.hmrc"                   %% "crypto-json-play-30"        % "8.4.0",
    "com.networknt"                 %  "json-schema-validator"      % "2.0.1" exclude ("com.fasterxml.jackson.core", "jackson-databind")
  )

  val test = Seq(
    "uk.gov.hmrc"             %% "domain-test-play-30"        % "13.0.0"                    % Test,
    "uk.gov.hmrc"             %% "bootstrap-test-play-30"     % bootstrapVersion            % Test,
    "uk.gov.hmrc.mongo"       %% "hmrc-mongo-test-play-30"    % hmrcMongoVersion            % Test,
    "org.scalatestplus"       %% "scalacheck-1-18"            % "3.2.19.0"                  % Test,
    "com.softwaremill.diffx"  %% "diffx-scalatest-should"     % "0.9.0"                     % Test
  )

  val it = Seq.empty
}

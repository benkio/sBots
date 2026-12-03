package com.benkio.main

import cats.effect.Async
import cats.effect.Resource
import com.benkio.chatcore.llm.LlmDependencies
import com.benkio.chatcore.repository.db.DBLayer
import com.benkio.chatdiscordadapter.gateway.DiscordGatewayConfig
import com.benkio.chatircadapter.connection.IrcConfig
import com.benkio.chatllm.LlmEngine
import cron4s.CronExpr
import doobie.Transactor
import fs2.io.net.Network
import log.effect.LogWriter
import org.http4s.client.Client
import org.http4s.ember.client.*
import org.http4s.Uri

import java.nio.file.Path
import java.nio.file.Paths

/** What the Telegram bots need from the main setup. */
final case class TelegramSetup(
    webhookBaseUrl: String,
    webhookCertificate: Option[Path],
    opsChatId: Long
)

final case class MainSetup[F[_]](
    httpClient: Client[F],
    dbLayer: DBLayer[F],
    http: HttpServerConfig,
    telegram: TelegramSetup,
    discord: DiscordGatewayConfig,
    irc: IrcConfig,
    healthcheckEndpoint: Uri,
    healthcheckCron: CronExpr,
    mainDBName: String,
    llmDependencies: LlmDependencies[F]
)

object MainSetup {

  def apply[F[_]: Async: Network](
      llmDependencies: Option[Resource[F, LlmDependencies[F]]] = None
  )(using log: LogWriter[F]): Resource[F, MainSetup[F]] = for {
    config     <- Resource.eval(Config.loadConfig[F])
    _          <- Resource.eval(log.info(s"[Main] Configuration: $config"))
    httpClient <- EmberClientBuilder.default[F].withMaxResponseHeaderSize(8192).build
    _          <- Resource.eval(log.info("[Main] httpClient"))
    llm        <- llmDependencies.getOrElse(LlmEngine.dependencies[F]())
    transactor = Transactor.fromDriverManager[F](
      config.mainDB.driver,
      config.mainDB.url,
      "",
      "",
      None
    )
    dbLayer <- Resource.eval(
      DBLayer.make[F](
        transactor,
        botId = com.benkio.chatcore.model.SBotInfo.SBotId("main")
      )
    )
    // CRITICAL marker: do not reword without updating its consumers: the restart panel of
    // docs/grafana/sbots-overview-dashboard.json and the boot check of scripts/dockerSmokeTest.sh match this text
    _           <- Resource.eval(log.info("[Main] [CRITICAL] dbLayer ready"))
    certificate <- Resource.eval(
      Async[F].pure(config.telegram.webhookCertificate.map(fp => Paths.get(fp)))
    )
    _ <- Resource.eval(log.info("[Main] webhook certificate"))
  } yield MainSetup(
    httpClient = httpClient,
    dbLayer = dbLayer,
    http = config.http,
    telegram = TelegramSetup(
      webhookBaseUrl = config.telegram.webhookBaseUrl,
      webhookCertificate = certificate,
      opsChatId = config.telegram.opsChatId
    ),
    discord = config.discord,
    irc = config.irc,
    healthcheckEndpoint = config.healthcheckPing.endpoint,
    healthcheckCron = config.healthcheckPing.cron,
    mainDBName = config.mainDB.dbName,
    llmDependencies = llm
  )
}

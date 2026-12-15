package com.benkio.chatcore.initialization

import cats.effect.Async
import cats.effect.Resource
import com.benkio.chatcore.config.SBotConfig
import com.benkio.chatcore.http.DropboxClient
import com.benkio.chatcore.http.HttpClients
import com.benkio.chatcore.http.MegaClient
import com.benkio.chatcore.llm.LlmDependencies
import com.benkio.chatcore.llm.Persona
import com.benkio.chatcore.repository.db.DBLayer
import com.benkio.chatcore.repository.db.DBRepository
import com.benkio.chatcore.repository.JsonDataRepository
import com.benkio.chatcore.repository.Repository
import com.benkio.chatcore.LlmEngine
import doobie.util.transactor.Transactor
import log.effect.LogWriter
import org.http4s.client.Client

/** What a bot needs whatever the platform it runs on: its configuration, the DB with the data of its replies and the
  * repository of its media.
  */
final case class BotCoreSetup[F[_]](
    jsonDataRepository: JsonDataRepository[F],
    dbLayer: DBLayer[F],
    repository: Repository[F],
    sBotConfig: SBotConfig,
    llmEngine: LlmEngine[F]
)

object BotCoreSetup {

  def loadDB[F[_]: Async](
      config: DBConfig,
      botId: com.benkio.chatcore.model.SBotInfo.SBotId,
      subscriptionDraftExpiry: scala.concurrent.duration.FiniteDuration =
        com.benkio.chatcore.SubscriptionDraftStore.defaultExpiry,
      subscriptionDraftMaxDrafts: Int = com.benkio.chatcore.SubscriptionDraftStore.defaultMaxDrafts,
      pagedListTextModeExpiry: scala.concurrent.duration.FiniteDuration =
        com.benkio.chatcore.PagedListTextStore.defaultExpiry,
      pagedListTextModeMaxChats: Int = com.benkio.chatcore.PagedListTextStore.defaultMaxChats,
      llmContext: com.benkio.chatcore.config.LlmContextConfig = com.benkio.chatcore.config.LlmContextConfig()
  )(using log: LogWriter[F]): Resource[F, DBLayer[F]] =
    Resource.eval(
      DBLayer.make[F](
        transactor = Transactor.fromDriverManager[F](
          config.driver,
          config.url,
          "",
          "",
          None
        ),
        botId = botId,
        subscriptionDraftExpiry = subscriptionDraftExpiry,
        subscriptionDraftMaxDrafts = subscriptionDraftMaxDrafts,
        pagedListTextModeExpiry = pagedListTextModeExpiry,
        pagedListTextModeMaxChats = pagedListTextModeMaxChats,
        llmContext = llmContext
      )
    )

  def apply[F[_]: Async](
      httpClient: Client[F],
      sBotConfig: SBotConfig,
      llmDependencies: Option[LlmDependencies[F]] = None
  )(using log: LogWriter[F]): Resource[F, BotCoreSetup[F]] =
    for {
      config <- Resource.eval(Config.loadConfig[F](sBotConfig.sBotInfo.botId.value))
      _      <- Resource.eval(log.info(s"[${sBotConfig.sBotInfo.botId}] Configuration: $config"))
      effectiveSBotConfig = sBotConfig.copy(
        requestProcessingTimeout = config.requestProcessingTimeout,
        startupCheck = config.startupCheck,
        pagedListTextModeExpiry = config.pagedListTextModeExpiry,
        pagedListTextModeMaxChats = config.pagedListTextModeMaxChats,
        subscriptionDraftExpiry = config.subscriptionDraftExpiry,
        subscriptionDraftMaxDrafts = config.subscriptionDraftMaxDrafts,
        llmContext = config.llmContext
      )
      dropboxClient <- Resource.eval(DropboxClient[F](httpClient, config.httpCache.dropbox))
      megaClient    <- Resource.eval(MegaClient[F](httpClient))
      clients            = HttpClients(dropboxClient = dropboxClient, megaClient = megaClient)
      jsonDataRepository = JsonDataRepository[F]()
      dbLayer <- loadDB[F](
        config = config.db,
        botId = effectiveSBotConfig.sBotInfo.botId,
        subscriptionDraftExpiry = effectiveSBotConfig.subscriptionDraftExpiry,
        subscriptionDraftMaxDrafts = effectiveSBotConfig.subscriptionDraftMaxDrafts,
        pagedListTextModeExpiry = effectiveSBotConfig.pagedListTextModeExpiry,
        pagedListTextModeMaxChats = effectiveSBotConfig.pagedListTextModeMaxChats,
        llmContext = effectiveSBotConfig.llmContext
      ).evalMap(DBLayer.loadReplies[F](_, jsonDataRepository, effectiveSBotConfig))
      llmEngine <- llmDependencies.fold(Resource.pure[F, LlmEngine[F]](LlmEngine.noop[F]))(dependencies =>
        Resource
          .eval(Persona.load[F](effectiveSBotConfig.personaFilename))
          .flatMap(dependencies.build)
      )
    } yield BotCoreSetup(
      jsonDataRepository = jsonDataRepository,
      dbLayer = dbLayer,
      repository = DBRepository.dbResources[F](dbLayer.dbMedia, clients),
      sBotConfig = effectiveSBotConfig,
      llmEngine = llmEngine
    )
}

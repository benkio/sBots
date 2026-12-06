package com.benkio.botDB.show

import cats.effect.implicits.*
import cats.effect.kernel.Async
import cats.effect.Resource
import cats.implicits.*
import cats.Semigroup
import com.benkio.botDB.config.Config
import com.benkio.chatcore.conversions.JsonConversions.SrtDecoder.given
import com.benkio.chatcore.model.reply.MediaFile
import com.benkio.chatcore.model.SBotInfo.SBotId
import com.benkio.chatcore.repository.db.DBLayer
import com.benkio.chatcore.repository.db.DBShowData
import com.google.api.services.youtube.model.Video
import io.circe.*
import io.circe.parser.*
import io.circe.syntax.*
import log.effect.LogWriter

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

trait ShowUpdater[F[_]] {
  def updateShow: Resource[F, Unit]
}

object ShowUpdater {

  final case class FailedToOpenFile(mediaFile: MediaFile)
      extends Throwable(s"[ShowUpdater] Unable to open file $mediaFile")

  def apply[
      F[_]: Async: LogWriter
  ](
      config: Config,
      dbLayer: DBLayer[F],
      youTubeService: YouTubeService[F],
      captionParser: CaptionParser[F]
  ): ShowUpdater[F] = ShowUpdaterImpl[F](
    config = config,
    dbLayer = dbLayer,
    youTubeService = youTubeService,
    captionParser = captionParser
  )

  /** Captions are fetched with one yt-dlp call per chunk of this many videos. */
  private[show] val captionBatchSize: Int = 50

  private[show] def mergeShowDatas(
      storedDbShowDatas: List[YouTubeBotDBShowDatas],
      youTubeDbShowDatas: List[YouTubeBotDBShowDatas]
  ): List[YouTubeBotDBShowDatas] = {
    storedDbShowDatas
      .groupMapReduce(_.outputFilePath)(identity)(Semigroup[YouTubeBotDBShowDatas].combine)
      .combine(
        youTubeDbShowDatas.groupMapReduce(_.outputFilePath)(identity)(Semigroup[YouTubeBotDBShowDatas].combine)
      )
      .values
      .toList
  }

  private[show] def filterCandidateIds(
      candidateIds: List[YouTubeBotIds],
      storedIds: List[String]
  ): List[YouTubeBotIds] = {
    candidateIds.mapFilter(youTubeBotIds => {
      val result = youTubeBotIds.copy(videoIds = youTubeBotIds.videoIds.filterNot(id => storedIds.contains(id)))
      if result.videoIds.isEmpty then None else Some(result)
    })
  }

  private[show] class ShowUpdaterImpl[
      F[_]: Async: LogWriter
  ](
      config: Config,
      dbLayer: DBLayer[F],
      youTubeService: YouTubeService[F],
      captionParser: CaptionParser[F]
  ) extends ShowUpdater[F] {

    private[show] def youTubeBotIdsToVideos(
        youTubeBotIds: List[YouTubeBotIds]
    ): F[List[YouTubeBotVideos]] = {
      youTubeBotIds
        .traverse(youTubeBotIds =>
          youTubeService
            .getYouTubeVideos(youTubeBotIds.videoIds)
            .map(youTubeBotVideos =>
              YouTubeBotVideos(
                botId = youTubeBotIds.botId,
                outputFilePath = youTubeBotIds.outputFilePath,
                captionLanguage = youTubeBotIds.captionLanguage,
                captionFolderPath = youTubeBotIds.captionFolderPath,
                videos = youTubeBotVideos
              )
            )
        )
    }

    def youTubeBotVideosToDbShowDatas(youTubeBotVideos: List[YouTubeBotVideos]): F[List[YouTubeBotDBShowDatas]] = {
      youTubeBotVideos.traverse(youTubeBotVideos =>
        youTubeBotVideos.videos
          .traverse(videoToDBShowData(_, youTubeBotVideos.botId))
          .map((dBShowDatas: List[Option[DBShowData]]) =>
            YouTubeBotDBShowDatas(
              botId = youTubeBotVideos.botId,
              outputFilePath = youTubeBotVideos.outputFilePath,
              captionFolderPath = youTubeBotVideos.captionFolderPath,
              captionLanguage = youTubeBotVideos.captionLanguage,
              dbShowDatas = dBShowDatas.flatMap(_.toList)
            )
          )
      )
    }

    private[show] def insertDBShowDatas(
        youTubeBotdbShowDatas: List[YouTubeBotDBShowDatas]
    ): F[Unit] = {
      youTubeBotdbShowDatas
        .traverse_ { youTubeBotDbShowData =>
          youTubeBotDbShowData.dbShowDatas.traverse_(show => {
            for {
              _ <- LogWriter.debug(s"[ShowUpdater] Fetch Caption for ${show.show_title}")
              captionFilePath = youTubeBotDbShowData.captionFilePath(show)
              maybePlainCaption <- captionParser.parsePlainCaptionSrt(captionFilePath)
              maybeSrtCaption   <- captionParser.parseCaptionSrt(captionFilePath)
              showWithCaption = show.copy(
                show_origin_automatic_caption = maybePlainCaption,
                show_origin_automatic_caption_srt = maybeSrtCaption.asJson.noSpaces
              )
              _ <- LogWriter.info(s"[ShowUpdater] ✓💾 ${showWithCaption.show_title}")
              _ <- dbLayer.dbShow.insertShow(showWithCaption)
            } yield ()
          })

        }
    }

    override def updateShow: Resource[F, Unit] = {
      val updateShowFromJsons: F[Unit] = for {
        _ <- LogWriter.info(
          s"[ShowUpdater] Option runShowFetching = ${config.showConfig.runShowFetching}. Update Shows from Jsons"
        )
        storedDbShowDatas <- getStoredDbShowDatas
        _                 <- LogWriter.info(s"[ShowUpdater] Insert ${storedDbShowDatas.length} DBShowDatas to DB")
        _                 <- insertDBShowDatas(storedDbShowDatas)
      } yield ()

      val updateShowFromYoutube: F[Unit] = for {
        _            <- LogWriter.info("[ShowUpdater] Fetching online show Ids")
        candidateIds <- youTubeService.getAllBotNameIds.handleErrorWith(e =>
          LogWriter.error(
            s"[ShowUpdater] Error when fetching online show Ids. Continue with just stared data: ${e.getMessage}"
          ) >> List.empty.pure
        )
        _ <- LogWriter.info(
          s"[ShowUpdater] Fetched ${candidateIds.flatMap(_.videoIds).length} Ids. Fetching stored DbShowData"
        )
        runCaptionFetching = config.showConfig.runShowCaptionFetching
        _                 <- checkDependencies(shellDependencies).whenA(runCaptionFetching)
        storedDbShowDatas <- getStoredDbShowDatas.flatMap(removeUnavailableShows)
        youTubeBotIds = filterCandidateIds(candidateIds, storedDbShowDatas.flatMap(_.dbShowDatas.map(_.show_id)))
        _                <- LogWriter.info(s"[ShowUpdater] ${youTubeBotIds.flatMap(_.videoIds).length} Ids to be added")
        _                <- LogWriter.debug(s"[ShowUpdater] Data to be added: ${youTubeBotIds}")
        _                <- LogWriter.info("[ShowUpdater] Fetching data from Ids")
        youTubeBotVideos <- youTubeBotIdsToVideos(youTubeBotIds)
        _ <- LogWriter.info(s"[ShowUpdater] ${youTubeBotVideos.length} Converting YouTube data to DBShowData")
        _ <- LogWriter.debug(s"[ShowUpdater] Data to be converted: ${youTubeBotVideos}")
        youTubeBotdbShowDatas <- youTubeBotVideosToDbShowDatas(youTubeBotVideos)
        totalShowsNoCaption   = mergeShowDatas(storedDbShowDatas, youTubeBotdbShowDatas)
        captionFetchingString = if runCaptionFetching then "✓" else "❌"
        _ <- LogWriter.info(s"[ShowUpdater] $captionFetchingString run show caption fetching is $runCaptionFetching")
        _ <- saveAndFetchCaptions(totalShowsNoCaption).whenA(runCaptionFetching)
        _ <- LogWriter.info(s"[ShowUpdater] Insert ${totalShowsNoCaption.length} DBShowDatas to DB")
        _ <- LogWriter.debug(s"[ShowUpdater] Data to be intserted: $youTubeBotdbShowDatas")
        _ <- insertDBShowDatas(totalShowsNoCaption)
        _ <- LogWriter.info("[ShowUpdater] Save DBShowDatas to project Jsons")
        _ <- totalShowsNoCaption.traverse_(youTubeBotdbShowData =>
          LogWriter.info(
            s"[ShowUpdater] Save ${youTubeBotdbShowData.dbShowDatas.length} in ${youTubeBotdbShowData.outputFilePath}"
          ) >>
            updateStoredJsons(youTubeBotdbShowData.outputFilePath, youTubeBotdbShowData.dbShowDatas)
        )
      } yield ()
      if config.showConfig.runShowFetching
      then Resource.eval(updateShowFromYoutube)
      else Resource.eval(updateShowFromJsons)
    }

    /** Checks the stored shows against YouTube: the ones no longer available (deleted/private) are dropped from the
      * result (so they get removed from the shows json when it is rewritten), their srt caption file is deleted, and
      * their DB row is deleted. If the check fails nothing is removed.
      */
    private[show] def removeUnavailableShows(
        stored: List[YouTubeBotDBShowDatas]
    ): F[List[YouTubeBotDBShowDatas]] = {
      val storedIds = stored.flatMap(_.dbShowDatas.map(_.show_id)).distinct
      for {
        _              <- LogWriter.info(s"[ShowUpdater] Checking availability of ${storedIds.length} stored shows")
        maybeAvailable <- youTubeService
          .getAvailableVideoIds(storedIds)
          .map(_.some)
          .handleErrorWith(e =>
            LogWriter.error(s"[ShowUpdater] Availability check failed, no show removed: ${e.getMessage}").as(None)
          )
        result <- maybeAvailable.fold(stored.pure[F])(available =>
          stored.traverse { youTubeBotDBShowDatas =>
            val (kept, removed) = youTubeBotDBShowDatas.dbShowDatas.partition(s => available.contains(s.show_id))
            removed
              .traverse_(show =>
                LogWriter.info(s"[ShowUpdater] ❌ Unavailable show removed: ${show.show_id} ${show.show_title}") >>
                  dbLayer.dbShow.deleteShow(show) >>
                  Async[F].blocking(Files.deleteIfExists(youTubeBotDBShowDatas.captionFilePath(show)))
              )
              .as(youTubeBotDBShowDatas.copy(dbShowDatas = kept))
          }
        )
      } yield result
    }

    private[show] def getStoredDbShowDatas: F[List[YouTubeBotDBShowDatas]] = {
      val showFilesResource: Resource[F, List[YouTubeBotFile]] =
        config.showConfig.showSources
          .traverse(showSource =>
            Resource
              .make(Async[F].delay(Path.of(showSource.outputFilePath)))(f =>
                LogWriter.info(s"[ShowUpdater] Closing file $f")
              )
              .map(file =>
                YouTubeBotFile(
                  botId = SBotId(showSource.botId),
                  captionLanguage = showSource.captionLanguage,
                  captionFolderPath = showSource.captionFolderPath,
                  file = file
                )
              )
          )
      showFilesResource.use(showFiles =>
        LogWriter.info(s"[ShowUpdater] Read show files: ${showFiles.map(_.file)}") >>
          showFiles.traverse(showFile =>
            for {
              _                   <- LogWriter.info(s"[ShowUpdater] Parse show file content: ${showFile.file}")
              showFileContentJson <- Async[F]
                .blocking(Files.readString(showFile.file))
                .flatMap(content => Async[F].fromEither(parse(content)))
                .onError(e => LogWriter.error(s"[ShowUpdater] Error Reading File $showFile: $e"))
              dbShowDatas <- Async[F]
                .fromEither(showFileContentJson.as[List[DBShowData]])
                .onError(e => LogWriter.error(s"[ShowUpdater] Error Parsing file $showFile: $e"))
            } yield YouTubeBotDBShowDatas(
              botId = showFile.botId,
              outputFilePath = showFile.file.toString,
              captionFolderPath = showFile.captionFolderPath,
              captionLanguage = showFile.captionLanguage,
              dbShowDatas = dbShowDatas.distinctBy(_.show_id)
            )
          )
      )
    }

    private[show] def videoToDBShowData(video: Video, botId: SBotId): F[Option[DBShowData]] = {
      def durationISO8601ToSeconds(isoDuration: String): Int = {
        val duration = java.time.Duration.parse(isoDuration)
        duration.getSeconds.toInt
      }
      val maybeDBShowData = for {
        id         <- Option(video.getId())
        title      <- Option(video.getSnippet().getTitle())
        uploadDate <- Option(video.getSnippet().getPublishedAt().toStringRfc3339())
        duration   <- Option(video.getContentDetails().getDuration())
      } yield DBShowData(
        show_id = id,
        bot_id = botId.value,
        show_title = title,
        show_upload_date = uploadDate,
        show_duration = durationISO8601ToSeconds(duration),
        show_description = Option(video.getSnippet().getDescription()).map(_.replace("\n", " ")),
        show_is_live = Option(video.getLiveStreamingDetails()).isDefined,
        show_origin_automatic_caption = None,    // Added in a followup step. need yt-dlp
        show_origin_automatic_caption_srt = "[]" // Added in a followup step. need yt-dlp
      )
      maybeDBShowData.fold(
        LogWriter.error(s"[PlaygroundMain] ERROR: $botId Video conversion problem for $video") *> None.pure[F]
      )(
        _.some.pure[F]
      )
    }

    private[show] def updateStoredJsons(outputFilePath: String, dbShowDatas: List[DBShowData]): F[Unit] = {
      Async[F]
        .blocking(
          Files.write(
            Paths.get(outputFilePath),
            dbShowDatas.sortBy(_.show_id).asJson.spaces2.getBytes(StandardCharsets.UTF_8)
          )
        )
        .void
    }

    val shellDependencies: List[String]                                = List("yt-dlp")
    private def checkDependencies(dependencies: List[String]): F[Unit] = {
      dependencies
        .traverse_(program =>
          Async[F]
            .blocking(s"which $program".!)
            .flatMap(result =>
              Async[F].raiseUnless(result == 0)(
                Throwable(s"[ShowUpdater] error checking dependencies: $program is missing")
              )
            )
        )
    }

    private[show] def saveAndFetchCaptions(
        youTubeBotDBShowDatass: List[YouTubeBotDBShowDatas],
        dependencies: List[String] = shellDependencies
    ): F[Unit] = for {
      _ <- LogWriter.info(s"[ShowUpdater] Check Dependencies: ${dependencies.mkString}")
      _ <- checkDependencies(dependencies)
      _ <- youTubeBotDBShowDatass.zipWithIndex.traverse { case (youTubeBotDBShowDatas, index) =>
        saveAndFetchCaption(
          youTubeBotDBShowDatas = youTubeBotDBShowDatas,
          index = index
        )
      }
    } yield ()

    /** The captions that are not stored yet are fetched in chunks, one yt-dlp call each (it throttles itself between
      * downloads). There is no separate "has caption" check: it is a full yt-dlp extraction too, so it doubles the
      * requests to YouTube; the fetch itself tells whether the caption exists (it writes the file).
      */
    private[show] def saveAndFetchCaption(
        youTubeBotDBShowDatas: YouTubeBotDBShowDatas,
        index: Int
    ): F[Unit] = for {
      _          <- LogWriter.info(s"[ShowUpdater - $index] 🚀 Start fetching and saving captions")
      noCaptions <- readNoCaptionIds(youTubeBotDBShowDatas)
      withoutKnownNoCaption = youTubeBotDBShowDatas.dbShowDatas.filterNot(d => noCaptions.contains(d.show_id))
      _ <- LogWriter.info(
        s"[ShowUpdater - $index] ${youTubeBotDBShowDatas.dbShowDatas.length - withoutKnownNoCaption.length} shows skipped: known to have no caption"
      )
      missing <- withoutKnownNoCaption.parFilterA(dbShowData =>
        captionAlreadyExists(dbShowData, youTubeBotDBShowDatas).map(!_)
      )
      _ <- missing.grouped(captionBatchSize).toList.traverse_(saveCaptions(_, youTubeBotDBShowDatas))
      _ <- LogWriter.info(s"[ShowUpdater - $index] 🏁 Finish saving captions")
    } yield ()

    /** The ids that yt-dlp reported without a caption in the bot language, remembered across runs so they are not
      * requested again. One id per line, in `noCaptions.<language>.txt` next to the caption folder.
      */
    private def noCaptionFile(youTubeBotDBShowDatas: YouTubeBotDBShowDatas): Path =
      Path
        .of(youTubeBotDBShowDatas.captionFolderPath)
        .resolveSibling(s"noCaptions.${youTubeBotDBShowDatas.captionLanguage}.txt")

    private[show] def readNoCaptionIds(youTubeBotDBShowDatas: YouTubeBotDBShowDatas): F[Set[String]] =
      Async[F].blocking {
        val file = noCaptionFile(youTubeBotDBShowDatas)
        if Files.exists(file) then Files.readAllLines(file).asScala.map(_.trim).filter(_.nonEmpty).toSet
        else Set.empty[String]
      }

    private def addNoCaptionIds(youTubeBotDBShowDatas: YouTubeBotDBShowDatas, newIds: Set[String]): F[Unit] =
      if newIds.isEmpty then Async[F].unit
      else
        for {
          known <- readNoCaptionIds(youTubeBotDBShowDatas)
          _     <- LogWriter.info(s"[ShowUpdater] ${(newIds -- known).size} new shows remembered as without caption")
          _     <- Async[F].blocking(
            Files.write(
              noCaptionFile(youTubeBotDBShowDatas),
              (known ++ newIds).toList.sorted.mkString("", "\n", "\n").getBytes(StandardCharsets.UTF_8)
            )
          )
        } yield ()

    private def captionAlreadyExists(
        dbShowData: DBShowData,
        youTubeBotDBShowDatas: YouTubeBotDBShowDatas
    ): F[Boolean] = for {
      _ <- LogWriter.info(s"[ShowUpdater - ${dbShowData.show_id}] Check caption file existance")
      captionFolderPath = youTubeBotDBShowDatas.captionFilePath(dbShowData)
      exists <- Async[F].blocking(Files.exists(captionFolderPath))
      existsString = if exists then "✅" else "❌"
      _ <- LogWriter.info(s"[ShowUpdater - ${dbShowData.show_id}] Caption exists: " + existsString)
    } yield exists

    private def saveCaptions(dbShowDatas: List[DBShowData], youTubeBotDBShowDatas: YouTubeBotDBShowDatas): F[Unit] =
      for {
        _             <- LogWriter.info(s"[ShowUpdater] 💾 Saving ${dbShowDatas.length} captions")
        newNoCaptions <- youTubeService.saveCaptions(
          videoIds = dbShowDatas.map(_.show_id),
          captionFolderPath = Path.of(youTubeBotDBShowDatas.captionFolderPath),
          captionLanguage = youTubeBotDBShowDatas.captionLanguage
        )
        _     <- addNoCaptionIds(youTubeBotDBShowDatas, newNoCaptions)
        saved <- dbShowDatas.traverse(d =>
          Async[F].blocking(Files.exists(youTubeBotDBShowDatas.captionFilePath(d))).map(d.show_id -> _)
        )
        _ <- saved.traverse_ { case (id, ok) =>
          LogWriter.info(s"[ShowUpdater - $id] ${if ok then "✅ Caption saved" else "❌ No caption saved"}")
        }
      } yield ()
  }
}

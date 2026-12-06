package com.benkio.botDB.show

import cats.effect.kernel.Async
import cats.effect.kernel.Resource
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import cats.Semigroup
import com.benkio.botDB.config.Config
import com.benkio.botDB.config.ShowSourceConfig
import com.benkio.chatcore.model.SBotInfo.SBotId
import com.benkio.chatcore.repository.db.DBShowData
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport
import com.google.api.client.http.HttpRequest
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.youtube.model.*
import com.google.api.services.youtube.YouTube
import log.effect.LogWriter

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

final case class YouTubeBotFile(botId: SBotId, captionLanguage: String, captionFolderPath: String, file: Path)
final case class YouTubeBotIds(
    botId: SBotId,
    outputFilePath: String,
    captionFolderPath: String,
    captionLanguage: String,
    videoIds: List[String]
)
final case class YouTubeBotVideos(
    botId: SBotId,
    outputFilePath: String,
    captionFolderPath: String,
    captionLanguage: String,
    videos: List[Video]
)
final case class YouTubeBotDBShowDatas(
    botId: SBotId,
    outputFilePath: String,
    captionFolderPath: String,
    captionLanguage: String,
    dbShowDatas: List[DBShowData]
)

extension (youTubeBotDBShowDatas: YouTubeBotDBShowDatas) {
  def captionFilePath(show: DBShowData): Path =
    Path.of(youTubeBotDBShowDatas.captionFolderPath, s"${show.show_id}.${youTubeBotDBShowDatas.captionLanguage}.srt")
}

object YouTubeBotDBShowDatas {
  given Semigroup[YouTubeBotDBShowDatas] with {
    def combine(d1: YouTubeBotDBShowDatas, d2: YouTubeBotDBShowDatas): YouTubeBotDBShowDatas =
      YouTubeBotDBShowDatas(
        botId = d1.botId,
        outputFilePath = d1.outputFilePath,
        captionFolderPath = d1.captionFolderPath,
        captionLanguage = d1.captionLanguage,
        dbShowDatas = d1.dbShowDatas ++ d2.dbShowDatas
      )
  }
}

trait YouTubeService[F[_]] {
  def getAllBotNameIds: F[List[YouTubeBotIds]]
  def getYouTubeVideos(
      videoIds: List[String]
  ): F[List[Video]]

  /** Downloads the auto captions of all the given videos with a single yt-dlp call (`--batch-file`), as
    * `<videoId>.<language>.srt` in the folder. A failure is logged, not raised. Returns the ids that yt-dlp reported as
    * having no subtitles in the language (a failure like a 429 is not reported, so those ids can be retried).
    */
  def saveCaptions(videoIds: List[String], captionFolderPath: Path, captionLanguage: String): F[Set[String]]

  /** The subset of the given ids that are still available on YouTube (not deleted nor private). */
  def getAvailableVideoIds(videoIds: List[String]): F[Set[String]]
}

object YouTubeService {

  private val maxResults: Int = 50

  private val videoIdLine: scala.util.matching.Regex = """^\[(?:youtube|info)\] ([\w-]{11}): .*""".r
  private val noSubtitlesLine: String                = "[info] There are no subtitles for the requested languages"

  /** From the yt-dlp output, the ids of the videos without subtitles in the requested language. yt-dlp prints that
    * message without the video id, so it is attributed to the last video id printed before it.
    */
  private[show] def noSubtitleIds(outputLines: List[String]): Set[String] =
    outputLines
      .foldLeft((Option.empty[String], Set.empty[String])) { case ((currentId, found), line) =>
        line match {
          case videoIdLine(id)                => (Some(id), found)
          case l if l.trim == noSubtitlesLine => (currentId, found ++ currentId)
          case _                              => (currentId, found)
        }
      }
      ._2

  /** Seconds yt-dlp sleeps before each subtitle download: YouTube answers a burst of requests with 429 and bot checks.
    */
  private val captionSleepSeconds: Int = 7

  def apply[F[_]: LogWriter: Async](
      config: Config,
      youTubeApiKey: String,
      cookiesFile: Option[Path] = None
  ): F[YouTubeService[F]] =
    for {
      _                      <- LogWriter.info("[YouTubeService] Create NetHttpTransport and jsonFactory for YouTube")
      googleNetHttpTransport <- Async[F].delay(GoogleNetHttpTransport.newTrustedTransport())
      jsonFactory = GsonFactory.getDefaultInstance()
      _              <- LogWriter.info("[YouTubeService] Create youtube")
      youTubeService <- Async[F].delay(
        YouTube
          .Builder(
            googleNetHttpTransport,
            jsonFactory,
            new HttpRequestInitializer() {
              override def initialize(request: HttpRequest): Unit = ()
            }
          )
          .setApplicationName(config.showConfig.applicationName)
          .build()
      )
    } yield YouTubeServiceImpl(
      youTubeService = youTubeService,
      config = config,
      youTubeApiKey = youTubeApiKey,
      cookiesFile = cookiesFile
    )

  private class YouTubeServiceImpl[F[_]: Async: LogWriter](
      youTubeService: YouTube,
      config: Config,
      youTubeApiKey: String,
      cookiesFile: Option[Path]
  ) extends YouTubeService[F] {
    // Optional yt-dlp cookies (Netscape format, `cookiesFile`), it helps avoiding YouTube bot checks

    override def getAllBotNameIds: F[List[YouTubeBotIds]] = {
      val source = config.showConfig.showSources
      for {
        _              <- LogWriter.info("[YouTubeService] Get Youtube playlist Ids from sources")
        botPlaylistIds <- source.traverse {
          case ShowSourceConfig(youTubeSources, botId, captionLanguage, outputFilePath, captionFolderPath) =>
            youTubeSources
              .map(YouTubeSource(_))
              .traverse {
                case YouTubeSource.Playlist(id)           => id.pure[F]
                case YouTubeSource.Channel(channelHandle) =>
                  getYouTubeChannelUploadsPlaylistId(
                    youTubeService = youTubeService,
                    channelHandle = channelHandle,
                    youTubeApiKey = youTubeApiKey
                  )
              }
              .map((videoIds: List[String]) =>
                YouTubeBotIds(
                  botId = SBotId(botId),
                  outputFilePath = outputFilePath,
                  captionFolderPath = captionFolderPath,
                  captionLanguage = captionLanguage,
                  videoIds = videoIds
                )
              )
        }
        _           <- LogWriter.info("[YouTubeService] Get Youtube videos Ids from sources")
        botVideoIds <- botPlaylistIds.traverse {
          case YouTubeBotIds(botId, outputFilePath, captionFolderPath, captionLanguage, playlistIds) =>
            getYouTubePlaylistsIds(
              youTubeService = youTubeService,
              playlistIds = playlistIds,
              youTubeApiKey = youTubeApiKey
            )
              .map(videoIds =>
                YouTubeBotIds(
                  botId = botId,
                  outputFilePath = outputFilePath,
                  captionFolderPath = captionFolderPath,
                  captionLanguage = captionLanguage,
                  videoIds = videoIds
                )
              )
        }
      } yield botVideoIds
    }

    override def getYouTubeVideos(
        videoIds: List[String]
    ): F[List[Video]] = {
      val videoIdsChucks = videoIds.grouped(maxResults).toList
      for {
        _ <- LogWriter.info(
          s"[YouTubeService] getYouTubeVideos ${videoIdsChucks.length} requests for ${videoIds.length}"
        )
        requests <- videoIdsChucks.traverse(YouTubeRequests.createYouTubeVideoRequest(youTubeService, _, youTubeApiKey))
        _        <- LogWriter.debug(s"[YoutubeService] ${requests.length} YouTube requests")
        videos   <- requests.flatTraverse(executeVideosRequest)
        _        <- LogWriter.debug(s"[YoutubeService] request results ${videos.length}")
      } yield videos
    }

    override def getAvailableVideoIds(videoIds: List[String]): F[Set[String]] =
      videoIds
        .grouped(maxResults)
        .toList
        .flatTraverse(chunk =>
          for {
            request  <- YouTubeRequests.createYouTubeVideoAvailabilityRequest(youTubeService, chunk, youTubeApiKey)
            response <- Async[F].blocking(request.execute())
          } yield response.getItems().asScala.toList.map(_.getId())
        )
        .map(_.toSet)

    private def executeVideosRequest(request: YouTube#Videos#List): F[List[Video]] = for {
      _        <- LogWriter.debug(s"[YoutubeService] Execute request $request")
      response <- Async[F].blocking(request.execute())
      _        <- LogWriter.debug(s"[YoutubeService] request response $response")
      videos = response.getItems().asScala.toList
      _ <- LogWriter.debug(s"[YoutubeService] request response items $videos")
    } yield videos

    override def saveCaptions(
        videoIds: List[String],
        captionFolderPath: Path,
        captionLanguage: String
    ): F[Set[String]] =
      if videoIds.isEmpty then Set.empty[String].pure[F]
      else {
        val batchFile: Resource[F, Path] =
          Resource.make(
            Async[F].blocking(
              Files.write(
                Files.createTempFile("yt-dlp-batch", ".txt"),
                videoIds.map(id => s"https://www.youtube.com/watch?v=$id").asJava
              )
            )
          )(file => Async[F].blocking(Files.deleteIfExists(file)).void)
        val captionDownloadLogic: F[Set[String]] = batchFile.use { file =>
          val command: Seq[String] =
            Seq("yt-dlp") ++ cookiesFile.toSeq.flatMap(p => Seq("--cookies", p.toString)) ++ Seq(
              "--ignore-errors",
              "--skip-download",
              "--write-auto-subs",
              "--sub-langs",
              captionLanguage,
              "--sub-format",
              "srt",
              "--sleep-requests",
              "1",
              "--sleep-subtitles",
              captionSleepSeconds.toString,
              "-o",
              "%(id)s",
              "-P",
              captionFolderPath.toString,
              "--batch-file",
              file.toString
            )
          for {
            _ <- LogWriter.info(
              s"[YouTubeService - $captionLanguage] Fetch ${videoIds.length} captions into ${captionFolderPath.getName(captionFolderPath.getNameCount() - 1)}"
            )
            // every yt-dlp line is logged as soon as it is printed, to follow the progress of a long batch
            outputLines = new java.util.concurrent.ConcurrentLinkedQueue[String]()
            exitCode <- Dispatcher
              .sequential[F]
              .use(dispatcher =>
                Async[F].blocking(
                  Process(command).!(
                    ProcessLogger(
                      out => {
                        outputLines.add(out)
                        dispatcher.unsafeRunAndForget(LogWriter.info(s"[yt-dlp - $captionLanguage] $out"))
                      },
                      err => dispatcher.unsafeRunAndForget(LogWriter.warn(s"[yt-dlp - $captionLanguage] $err"))
                    )
                  )
                )
              )
            _ <- LogWriter.info(s"[YouTubeService - $captionLanguage] yt-dlp finished with exit code $exitCode")
          } yield noSubtitleIds(outputLines.asScala.toList)
        }
        captionDownloadLogic
          .handleErrorWith(e =>
            LogWriter.error(s"[YouTubeService - $captionLanguage] ❌ Downloading Captions: $e").as(Set.empty[String])
          )
      }
  }

  private def getYouTubePlaylistIds[F[_]: LogWriter: Async](
      youTubeService: YouTube,
      playlistId: String,
      youTubeApiKey: String
  ): F[List[String]] = {
    def extractPlaylistIds(response: PlaylistItemListResponse): List[String] =
      response.getItems().asScala.toList.map(_.getContentDetails().getVideoId())
    def collectAllIds(
        response: PlaylistItemListResponse,
        visitedNextPageTokens: Set[String] = Set.empty
    ): F[List[String]] =
      Option(response.getNextPageToken())
        .filter(!visitedNextPageTokens.contains(_))
        .fold(List.empty.pure[F])(nextPageToken =>
          for {
            _           <- LogWriter.info(s"[YouTubeService] $playlistId Request for next Page Token: $nextPageToken")
            nextRequest <- YouTubeRequests
              .createYouTubePlaylistRequest(youTubeService, playlistId, nextPageToken.some, youTubeApiKey)
            nextResponse <- Async[F].blocking(nextRequest.execute())
            nextIds      <- collectAllIds(
              response = nextResponse,
              visitedNextPageTokens = visitedNextPageTokens + nextPageToken
            )
            _ <- LogWriter.info(s"[YouTubeService] $playlistId - ${nextIds.size} new Ids collected")
          } yield nextIds
        )
        .map(nextIds => extractPlaylistIds(response) ++ nextIds)
    for {
      _               <- LogWriter.info(s"[YouTubeService] $playlistId Ids fetching")
      initialRequest  <- YouTubeRequests.createYouTubePlaylistRequest(youTubeService, playlistId, None, youTubeApiKey)
      _               <- LogWriter.info(s"[YouTubeService] $playlistId Initial Request execution")
      initialResponse <- Async[F].blocking(initialRequest.execute())
      _               <- LogWriter.info(s"[YouTubeService] $playlistId Computing video ids")
      ids             <- collectAllIds(initialResponse)
    } yield ids
  }

  private def getYouTubePlaylistsIds[F[_]: Async: LogWriter](
      youTubeService: YouTube,
      playlistIds: List[String],
      youTubeApiKey: String
  ): F[List[String]] =
    playlistIds.foldMapM(pId =>
      getYouTubePlaylistIds(youTubeService = youTubeService, playlistId = pId, youTubeApiKey = youTubeApiKey)
    )

  private def getYouTubeChannelUploadsPlaylistId[F[_]: Async: LogWriter](
      youTubeService: YouTube,
      channelHandle: String,
      youTubeApiKey: String
  ): F[String] =
    for {
      request <- YouTubeRequests.createYouTubeChannelUploadPlaylistRequest(youTubeService, channelHandle, youTubeApiKey)
      response  <- Async[F].blocking(request.execute())
      firstItem <- Async[F].fromOption(
        response.getItems().asScala.toList.headOption,
        Throwable(s"[YouTubeService] $channelHandle can't find the upload youtube playlist")
      )
      uploadPlaylistId = firstItem.getContentDetails().getRelatedPlaylists().getUploads()
    } yield uploadPlaylistId
}

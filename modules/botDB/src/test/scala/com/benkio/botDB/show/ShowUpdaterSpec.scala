package com.benkio.botDB.show

import cats.effect.kernel.Ref
import cats.effect.IO
import cats.implicits.*
import com.benkio.botDB.mocks.YouTubeServiceMock
import com.benkio.botDB.show.ShowUpdater.ShowUpdaterImpl
import com.benkio.chatcore.mocks.DBLayerMock
import com.benkio.chatcore.model.SBotInfo.SBotId
import com.benkio.chatcore.repository.db.DBShowData
import com.benkio.chatcore.Logger.given
import com.google.api.services.youtube.model.*
import munit.*

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import scala.jdk.CollectionConverters.*

class ShowUpdaterSpec extends CatsEffectSuite {

  import com.benkio.botDB.TestData.*

  // Input Data
  val botId: SBotId          = SBotId("testbot")
  val outputFilePath         = "./src/test/resources/testdata/test_shows.json"
  val captionFolderPath      = "./src/test/resources/testdata/captions"
  val captionLanguage        = "it"
  val testCaption            = "Test Caption"
  val videoId                = "6Tw1z"
  val videoIds: List[String] = List(videoId, "vo0fM")
  val video: Video           =
    Video()
      .setId(videoId)
      .setSnippet(
        VideoSnippet()
          .setTitle("videoTitle")
          .setPublishedAt(
            com.google.api.client.util.DateTime.parseRfc3339("2023-05-17T10:24:55.000Z")
          )
          .setDescription("videoDescription")
      )
      .setContentDetails(
        VideoContentDetails().setDuration("PT10M50S")
      )
  val videos: List[Video] = List(video)
  val youTubeBotIds       = List(
    YouTubeBotIds(
      botId = botId,
      outputFilePath = outputFilePath,
      captionFolderPath = captionFolderPath,
      captionLanguage = captionLanguage,
      videoIds = videoIds
    )
  )
  val expectedDBShowData = DBShowData(
    show_id = videoId,
    bot_id = "testbot",
    show_title = "videoTitle",
    show_upload_date = "2023-05-17T10:24:55.000Z",
    show_duration = 650,
    show_description = Some(
      value = "videoDescription"
    ),
    show_is_live = false,
    show_origin_automatic_caption = None,
    show_origin_automatic_caption_srt = "[]"
  )
  val expectedYouTubeBotDBShowDatas = List(
    YouTubeBotDBShowDatas(
      botId = botId,
      outputFilePath = outputFilePath,
      captionFolderPath = captionFolderPath,
      captionLanguage = captionLanguage,
      dbShowDatas = List(expectedDBShowData)
    )
  )
  val storedYouTubeBotDBShowDatas = List(
    YouTubeBotDBShowDatas(
      botId = botId,
      outputFilePath = outputFilePath,
      captionFolderPath = captionFolderPath,
      captionLanguage = captionLanguage,
      dbShowDatas = List(
        DBShowData(
          show_id = "ADACFpS1qJo",
          bot_id = "abar",
          show_title = "Chiedilo a Barbero - Trailer - Intesa Sanpaolo On Air",
          show_upload_date = "2023-05-17T10:24:55.000Z",
          show_duration = 69,
          show_description = Some(
            value =
              """Iscriviti al canale per non perderti nessun aggiornamento su “Chiedilo a Barbero” e seguici su:
                |Spotify: https://open.spotify.com/show/7JLDPffy6du4rAy8xW3hTT
                |Apple Podcast: https://podcasts.apple.com/it/podcast/chiedilo-a-barbero-intesa-sanpaolo-on-air/id1688392438
                |Google Podcast: https://podcasts.google.com/feed/aHR0cHM6Ly9kMTcycTN0b2o3dzFtZC5jbG91ZGZyb250Lm5ldC9yc3MteG1sLWZpbGVzLzhmYjliOGYyLTU5MGItNDhmOS1hNTY2LWE5NWI3OTUwYWY2OC54bWw
                |Intesa Sanpaolo Group: https://group.intesasanpaolo.com/it/sezione-editoriale/intesa-sanpaolo-on-air""".stripMargin
          ),
          show_is_live = false,
          show_origin_automatic_caption = None,
          show_origin_automatic_caption_srt = "{}"
        )
      )
    )
  )

  // Mocks
  val dbLayerMock = DBLayerMock.mock(
    botId = botId
  )
  val youTubeServiceMock = YouTubeServiceMock(
    onGetAllBotNameIds = youTubeBotIds.pure[IO],
    onGetYouTubeVideos = inputVideoIds =>
      if inputVideoIds == videoIds
      then videos.pure[IO]
      else IO.raiseError(Throwable(s"[ShowUpdaterSpec] Unexpected input video ids: $inputVideoIds")),
    onSaveCaptions = (inputVideoIds, tempDir, inputCaptionLanguage) =>
      if inputVideoIds.forall(
        videoIds.contains
      ) && captionLanguage == inputCaptionLanguage && tempDir.toString == captionFolderPath
      then IO.pure(Set.empty)
      else
        IO.raiseError(
          Throwable(
            s"[ShowUpdaterSpec] Unexpected input for saveCaptions. ($inputVideoIds, $tempDir, $inputCaptionLanguage) ≠ (subset of `$videoIds`, $captionFolderPath, $captionLanguage)"
          )
        )
  )

  val showUpdater: ShowUpdaterImpl[IO] = ShowUpdaterImpl(
    config = config,
    dbLayer = dbLayerMock,
    youTubeService = youTubeServiceMock,
    captionParser = CaptionParser[IO]()
  )

  test("ShowUpdater.filterCandidateIds should leave the input unchanged if the stored Ids are empty") {
    assertEquals(ShowUpdater.filterCandidateIds(youTubeBotIds, List.empty), youTubeBotIds)
  }
  test("ShowUpdater.filterCandidateIds should filter out from the input the stored Ids") {
    val otherVideoId1: String = "rTU6G"
    val otherVideoId2: String = "yHLzy"
    val otherIds              = List(
      YouTubeBotIds(
        botId = SBotId("testBot2"),
        outputFilePath = "i8EWm",
        captionFolderPath = "test/captions/2",
        captionLanguage = captionLanguage,
        videoIds = List(otherVideoId1)
      ),
      YouTubeBotIds(
        botId = SBotId("testBot3"),
        outputFilePath = "cYVdV",
        captionFolderPath = "test/captions/3",
        captionLanguage = captionLanguage,
        videoIds = List(otherVideoId2)
      )
    )
    assertEquals(
      ShowUpdater.filterCandidateIds(youTubeBotIds ++ otherIds, List(otherVideoId1, otherVideoId2)),
      youTubeBotIds
    )
  }
  test("ShowUpdater.youTubeBotIdsToVideos should convert the expected video ids to videos") {
    assertIO(
      showUpdater.youTubeBotIdsToVideos(youTubeBotIds),
      List(YouTubeBotVideos(botId, outputFilePath, captionFolderPath, captionLanguage, videos))
    )
  }
  test("ShowUpdater.videoToDBShowData should convert the input video without data to None if missing data") {
    assertIO(
      showUpdater.videoToDBShowData(Video(), botId),
      None
    )
  }
  test("ShowUpdater.videoToDBShowData should convert the input video with data to expected DBShowData") {
    assertIO(
      showUpdater.videoToDBShowData(video, botId),
      Some(
        value = expectedDBShowData
      )
    )
  }
  test("ShowUpdater.youTubeBotVideosToDbShowDatas should convert multiple youtube videos to expected DBShowData") {
    assertIO(
      showUpdater.youTubeBotVideosToDbShowDatas(
        List(YouTubeBotVideos(botId, outputFilePath, captionFolderPath, captionLanguage, videos))
      ),
      expectedYouTubeBotDBShowDatas
    )
  }
  test("ShowUpdater.insertDBShowDatas should insert the expected DBMediaData into the DB") {
    val input: List[YouTubeBotDBShowDatas] = List(
      YouTubeBotDBShowDatas(
        botId = botId,
        outputFilePath = outputFilePath,
        captionFolderPath = captionFolderPath,
        captionLanguage = captionLanguage,
        dbShowDatas = List(expectedDBShowData)
      )
    )
    val expected: List[DBShowData] = List(expectedDBShowData)
    assertIO_(showUpdater.insertDBShowDatas(input)) >>
      assertIO(dbLayerMock.dbShow.getShows(botId), expected)
  }
  test("ShowUpdater.getStoredDbShowDatas should retrieve the ids from the show file") {
    assertIO(
      showUpdater.getStoredDbShowDatas,
      storedYouTubeBotDBShowDatas
    )
  }
  test("ShowUpdater.updateStoredJsons should correctly update the output json with the input") {

    val showFileContent =
      Files.readAllBytes(Paths.get(outputFilePath))

    val assertTest = for {
      _ <- showUpdater.updateStoredJsons(outputFilePath, List(expectedDBShowData))
      afterContent: String = Files.readAllLines(Paths.get(outputFilePath)).asScala.reduce(_ + "\n" + _)
    } yield {
      assert(afterContent.contains(videoId))
      assert(afterContent.contains("videoTitle"))
      assert(afterContent.contains("videoDescription"))
    }

    assertTest >> IO(
      Files.write(Paths.get(outputFilePath), showFileContent)
    )
  }
  test("ShowUpdater.updateShow should run without throwing exceptions") {
    assertIO_(showUpdater.updateShow.use_)
  }
  test("ShowUpdater.mergeShowDatas should successfully merge two db show data lists") {
    val secondDBShowData = DBShowData(
      show_id = "ADACFpS1qJo",
      bot_id = "abar",
      show_title = "mergeShowDatas test",
      show_upload_date = "2023-05-17T10:24:55.000Z",
      show_duration = 69,
      show_description = Some(value = """mergeShowDatas description""".stripMargin),
      show_is_live = false,
      show_origin_automatic_caption = None,
      show_origin_automatic_caption_srt = "{}"
    )
    val secondDBShowDatas = List(
      YouTubeBotDBShowDatas(
        botId = botId,
        outputFilePath = outputFilePath,
        captionFolderPath = captionFolderPath,
        captionLanguage = captionLanguage,
        dbShowDatas = List(secondDBShowData)
      )
    )

    assertEquals(
      ShowUpdater.mergeShowDatas(
        storedYouTubeBotDBShowDatas,
        secondDBShowDatas
      ),
      List(
        storedYouTubeBotDBShowDatas.head.copy(dbShowDatas =
          storedYouTubeBotDBShowDatas.head.dbShowDatas :+ secondDBShowData
        )
      )
    )
  }
  test("ShowUpdater.saveAndFetchCaptions doesn't fail while running") {
    assertIO_(showUpdater.saveAndFetchCaptions(expectedYouTubeBotDBShowDatas, List("java")))
  }

  private def showData(id: String): DBShowData = expectedDBShowData.copy(show_id = id)

  private def availabilityDatas(folder: Path): YouTubeBotDBShowDatas =
    YouTubeBotDBShowDatas(
      botId = botId,
      outputFilePath = outputFilePath,
      captionFolderPath = folder.toString,
      captionLanguage = captionLanguage,
      dbShowDatas = List(showData("alive"), showData("gone"))
    )

  test("ShowUpdater.removeUnavailableShows removes the unavailable shows, their db row and their srt file") {
    for {
      folder <- IO.blocking(Files.createTempDirectory("captions"))
      _      <- IO.blocking(Files.writeString(folder.resolve("alive.it.srt"), "alive"))
      _      <- IO.blocking(Files.writeString(folder.resolve("gone.it.srt"), "gone"))
      dbLayer = DBLayerMock.mock(
        botId = botId,
        shows = List(showData("alive"), showData("gone"))
      )
      updater = ShowUpdaterImpl(
        config = config,
        dbLayer = dbLayer,
        youTubeService = YouTubeServiceMock(onGetAvailableVideoIds = _ => IO.pure(Set("alive"))),
        captionParser = CaptionParser[IO]()
      )
      result  <- updater.removeUnavailableShows(List(availabilityDatas(folder)))
      dbShows <- dbLayer.dbShow.getShows(botId)
    } yield {
      assertEquals(result.flatMap(_.dbShowDatas.map(_.show_id)), List("alive"))
      assertEquals(dbShows.map(_.show_id), List("alive"))
      assert(Files.exists(folder.resolve("alive.it.srt")))
      assert(!Files.exists(folder.resolve("gone.it.srt")))
    }
  }

  test("ShowUpdater.removeUnavailableShows removes nothing when the availability check fails") {
    for {
      folder <- IO.blocking(Files.createTempDirectory("captions"))
      _      <- IO.blocking(Files.writeString(folder.resolve("gone.it.srt"), "gone"))
      updater = ShowUpdaterImpl(
        config = config,
        dbLayer = dbLayerMock,
        youTubeService = YouTubeServiceMock(onGetAvailableVideoIds = _ => IO.raiseError(Throwable("boom"))),
        captionParser = CaptionParser[IO]()
      )
      result <- updater.removeUnavailableShows(List(availabilityDatas(folder)))
    } yield {
      assertEquals(result.flatMap(_.dbShowDatas.map(_.show_id)), List("alive", "gone"))
      assert(Files.exists(folder.resolve("gone.it.srt")))
    }
  }

  test("ShowUpdater.saveAndFetchCaption fetches the missing captions in chunks and skips the stored ones") {
    val ids = "stored" :: (1 to ShowUpdater.captionBatchSize + 1).map(i => s"v$i").toList
    for {
      folder  <- IO.blocking(Files.createTempDirectory("captions"))
      _       <- IO.blocking(Files.writeString(folder.resolve("stored.it.srt"), "stored"))
      fetched <- Ref.of[IO, List[List[String]]](List.empty)
      service = YouTubeServiceMock(
        onSaveCaptions = (videoIds, _, _) => fetched.update(_ :+ videoIds).as(Set.empty)
      )
      updater = ShowUpdaterImpl(
        config = config,
        dbLayer = dbLayerMock,
        youTubeService = service,
        captionParser = CaptionParser[IO]()
      )
      datas = YouTubeBotDBShowDatas(
        botId = botId,
        outputFilePath = outputFilePath,
        captionFolderPath = folder.toString,
        captionLanguage = captionLanguage,
        dbShowDatas = ids.map(showData)
      )
      _      <- updater.saveAndFetchCaption(datas, index = 0)
      chunks <- fetched.get
    } yield {
      assertEquals(chunks.map(_.length), List(ShowUpdater.captionBatchSize, 1))
      assertEquals(chunks.flatten, ids.filterNot(_ == "stored"))
    }
  }

  test("ShowUpdater.saveAndFetchCaption remembers the shows without caption and does not request them again") {
    for {
      root    <- IO.blocking(Files.createTempDirectory("bot"))
      folder  <- IO.blocking(Files.createDirectory(root.resolve("showCaptions")))
      _       <- IO.blocking(Files.writeString(root.resolve("noCaptions.it.txt"), "old\n"))
      fetched <- Ref.of[IO, List[List[String]]](List.empty)
      service = YouTubeServiceMock(
        onSaveCaptions = (ids, _, _) => fetched.update(_ :+ ids).as(ids.filter(_ == "nocap").toSet)
      )
      updater = ShowUpdaterImpl(
        config = config,
        dbLayer = dbLayerMock,
        youTubeService = service,
        captionParser = CaptionParser[IO]()
      )
      datas = YouTubeBotDBShowDatas(
        botId = botId,
        outputFilePath = outputFilePath,
        captionFolderPath = folder.toString,
        captionLanguage = captionLanguage,
        dbShowDatas = List("old", "nocap", "other").map(showData)
      )
      _     <- updater.saveAndFetchCaption(datas, index = 0)
      _     <- updater.saveAndFetchCaption(datas, index = 1)
      calls <- fetched.get
      file  <- IO.blocking(Files.readString(root.resolve("noCaptions.it.txt")))
    } yield {
      assertEquals(calls, List(List("nocap", "other"), List("other")))
      assertEquals(file, "nocap\nold\n")
    }
  }
}

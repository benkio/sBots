package com.benkio.botDB.mocks

import cats.effect.IO
import com.benkio.botDB.show.YouTubeBotIds
import com.benkio.botDB.show.YouTubeService
import com.google.api.services.youtube.model.Video

import java.nio.file.Path

class YouTubeServiceMock(
    onGetAllBotNameIds: IO[List[YouTubeBotIds]] = IO.raiseError(Throwable(YouTubeServiceMock.unexpectedCall)),
    onGetYouTubeVideos: List[String] => IO[List[Video]] = _ =>
      IO.raiseError(Throwable(YouTubeServiceMock.unexpectedCall)),
    onSaveCaptions: (List[String], Path, String) => IO[Set[String]] = (_, _, _) =>
      IO.raiseError(Throwable(YouTubeServiceMock.unexpectedCall)),
    onGetAvailableVideoIds: List[String] => IO[Set[String]] = ids => IO.pure(ids.toSet)
) extends YouTubeService[IO] {
  override def getAvailableVideoIds(videoIds: List[String]): IO[Set[String]] = onGetAvailableVideoIds(videoIds)

  override def getAllBotNameIds: IO[List[YouTubeBotIds]] = onGetAllBotNameIds
  override def getYouTubeVideos(
      videoIds: List[String]
  ): IO[List[Video]] = onGetYouTubeVideos(videoIds)

  override def saveCaptions(videoIds: List[String], captionFolderPath: Path, captionLanguage: String): IO[Set[String]] =
    onSaveCaptions(videoIds, captionFolderPath, captionLanguage)
}

object YouTubeServiceMock {
  private val unexpectedCall = "[YouTubeServiceMock] Unexpected Call"
}

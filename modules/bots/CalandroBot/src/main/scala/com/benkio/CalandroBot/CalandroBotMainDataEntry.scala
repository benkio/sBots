package com.benkio.CalandroBot

import cats.effect.*
import com.benkio.chatcore.config.SBotConfig
import com.benkio.chatcore.SBotDataEntry

object CalandroBotMainDataEntry extends IOApp {

  def run(args: List[String]): IO[ExitCode] =
    SBotDataEntry
      .run(args, SBotConfig.fromSBotInfo(CalandroBot.sBotInfo))
      .flatMap(IO.println(_))
      .as(ExitCode.Success)
}

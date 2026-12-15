package com.benkio.chatcore.mocks

import cats.effect.kernel.Ref
import cats.effect.std.Random
import cats.effect.IO
import cats.syntax.all.*
import com.benkio.chatcore.llm.LlmSettings
import com.benkio.chatcore.model.reply.PagedItem
import com.benkio.chatcore.model.reply.ReplyBundleCommand
import com.benkio.chatcore.model.reply.ReplyBundleMessage
import com.benkio.chatcore.model.show.RandomQuery
import com.benkio.chatcore.model.show.ShowQuery
import com.benkio.chatcore.model.show.ShowQueryKeyword
import com.benkio.chatcore.model.show.SimpleShowQuery
import com.benkio.chatcore.model.ChatId
import com.benkio.chatcore.model.CommandKey
import com.benkio.chatcore.model.Message
import com.benkio.chatcore.model.MessageId
import com.benkio.chatcore.model.Platform
import com.benkio.chatcore.model.SBotInfo.SBotId
import com.benkio.chatcore.model.SubscriptionDraft
import com.benkio.chatcore.model.SubscriptionFlowKey
import com.benkio.chatcore.model.SubscriptionType
import com.benkio.chatcore.model.Timeout
import com.benkio.chatcore.repository.db.DBCommandReplies
import com.benkio.chatcore.repository.db.DBLayer
import com.benkio.chatcore.repository.db.DBLlmContext
import com.benkio.chatcore.repository.db.DBMedia
import com.benkio.chatcore.repository.db.DBMediaData
import com.benkio.chatcore.repository.db.DBMessageReplies
import com.benkio.chatcore.repository.db.DBPagedListText
import com.benkio.chatcore.repository.db.DBProcessedMessage
import com.benkio.chatcore.repository.db.DBShow
import com.benkio.chatcore.repository.db.DBShowData
import com.benkio.chatcore.repository.db.DBSubscription
import com.benkio.chatcore.repository.db.DBSubscriptionData
import com.benkio.chatcore.repository.db.DBSubscriptionDraft
import com.benkio.chatcore.repository.db.DBSubscriptionFlowPrompt
import com.benkio.chatcore.repository.db.DBTimeout
import com.benkio.chatcore.repository.db.DBTimeoutData
import com.benkio.chatcore.PagedListTextStore
import com.benkio.chatcore.SubscriptionDraftPutResult
import com.benkio.chatcore.SubscriptionDraftStartResult
import com.benkio.chatcore.SubscriptionFlowPromptHandle

import java.time.Instant
import java.util.UUID

object DBLayerMock {
  def mock(
      botId: SBotId,
      timeouts: List[DBTimeoutData] = List.empty,
      medias: List[DBMediaData] = List.empty,
      subscriptions: List[DBSubscriptionData] = List.empty,
      shows: List[DBShowData] = List.empty,
      processedMessages: DBProcessedMessage[IO] = DBProcessedMessageMock(Ref.unsafe(Set.empty)),
      messageReplies: List[ReplyBundleMessage] = List.empty,
      commandReplies: List[ReplyBundleCommand] = List.empty,
      dbSubscriptionDraft: DBSubscriptionDraft[IO] = DBSubscriptionDraftMock(Ref.unsafe(Map.empty)),
      dbSubscriptionFlowPrompt: DBSubscriptionFlowPrompt[IO] = DBSubscriptionFlowPromptMock(Ref.unsafe(Map.empty)),
      dbPagedListText: DBPagedListText[IO] = DBPagedListTextMock(Ref.unsafe(Map.empty)),
      llmSettings: LlmSettings[IO] = LlmSettings.noop[IO],
      dbLlmContext: DBLlmContext[IO] = DBLlmContext.noop[IO]
  ): DBLayer[IO] =
    DBLayer(
      dbTimeout = DBTimeoutMock(Ref.unsafe(timeouts), botId),
      dbMedia = DBMediaMock(Ref.unsafe(medias)),
      dbSubscription = DBSubscriptionMock(Ref.unsafe(subscriptions)),
      dbShow = DBShowMock(Ref.unsafe(shows)),
      dbProcessedMessage = processedMessages,
      dbSubscriptionDraft = dbSubscriptionDraft,
      dbSubscriptionFlowPrompt = dbSubscriptionFlowPrompt,
      dbPagedListText = dbPagedListText,
      llmSettings = llmSettings,
      dbLlmContext = dbLlmContext,
      dbMessageReplies = DBMessageReplies(messageReplies),
      dbCommandReplies = DBCommandReplies(commandReplies)
    )

  final class DBProcessedMessageMock(db: Ref[IO, Set[(ChatId, SBotId, MessageId)]]) extends DBProcessedMessage[IO] {
    override def markIfNew(chatId: ChatId, botId: SBotId, messageId: MessageId): IO[Boolean] =
      db.modify(seen =>
        if seen.contains((chatId, botId, messageId)) then (seen, false) else (seen + ((chatId, botId, messageId)), true)
      )

    override def deleteOlderThan(epochSeconds: Long): IO[Int] = IO.pure(0)
  }

  final class DBTimeoutMock(db: Ref[IO, List[DBTimeoutData]], botIdI: SBotId) extends DBTimeout[IO] {
    override def getOrDefault(chatId: ChatId, botId: SBotId): IO[DBTimeoutData] =
      if botId == botIdI then db.get.map(
        _.find(t => t.platform == chatId.platform.id && t.chat_id == chatId.id)
          .getOrElse(DBTimeoutData(Timeout(chatId, botId)))
      )
      else IO.raiseError(new Throwable(s"Unexpected botId, actual: $botId - expected: $botIdI"))

    override def setTimeout(timeout: DBTimeoutData): IO[Unit] =
      db.update(ts => ts.filterNot(t => t.platform == timeout.platform && t.chat_id == timeout.chat_id) :+ timeout)

    override def removeTimeout(chatId: ChatId, botId: SBotId): IO[Unit] =
      db.update(ts =>
        ts.filterNot(t => t.platform == chatId.platform.id && t.chat_id == chatId.id && t.bot_id == botId.value)
      )

    override def logLastInteraction(chatId: ChatId, botId: SBotId): IO[Unit] =
      if botId == botIdI then db.update(ts =>
        ts.find(t => t.platform == chatId.platform.id && t.chat_id == chatId.id)
          .fold(ts)(oldValue =>
            ts.filterNot(_ == oldValue) :+ oldValue.copy(last_interaction = Instant.now().getEpochSecond.toString)
          )
      )
      else IO.raiseError(new Throwable(s"Unexpected botId, actual: $botId - expected: $botIdI"))
  }

  final class DBMediaMock(db: Ref[IO, List[DBMediaData]]) extends DBMedia[IO] {
    override def registerFileId(
        _filename: String,
        _platform: Platform,
        _fileId: String
    )(using cats.Applicative[IO]): IO[Unit] =
      IO.unit

    override def replaceFileId(
        _filename: String,
        _platform: Platform,
        _failedId: String,
        _newId: String
    )(using cats.Applicative[IO]): IO[Unit] =
      IO.unit

    override def getMedia(filename: String, cache: Boolean = true): IO[Option[DBMediaData]] =
      db.get.flatMap(_.find(m => m.media_name == filename).fold[IO[Option[DBMediaData]]](None.pure)(_.some.pure))

    override def getRandomMedia(botId: SBotId): IO[Option[DBMediaData]] =
      for {
        ls         <- db.get
        rnd        <- Random.scalaUtilRandom[IO]
        lsShuffled <- rnd.shuffleList(ls.filter(_.media_name.startsWith(botId.value)))
      } yield lsShuffled.headOption

    override def getMediaByKind(kind: String, botId: SBotId, cache: Boolean = true): IO[List[DBMediaData]] =
      db.get.map(_.filter(m => m.kinds.contains(kind) && m.bot_id == botId.value))

    override def getMediaByMediaCount(limit: Int = 20, botId: Option[SBotId] = None): IO[List[DBMediaData]] =
      db.get.map(
        _.filter(m => botId.fold(true)(b => m.media_name.startsWith(b.value)))
          .sortBy(_.media_count)(using Ordering.Int.reverse)
          .take(limit)
      )
    override def getAllMedia(botId: Option[SBotId] = None): IO[List[DBMediaData]] =
      db.get.map(_.filter(m => botId.fold(true)(b => m.bot_id == b.value)))

    override def incrementMediaCount(filename: String): IO[Unit] =
      db.update(ms =>
        ms.find(_.media_name == filename)
          .fold(ms)(oldValue => ms.filterNot(_ == oldValue) :+ oldValue.copy(media_count = oldValue.media_count + 1))
      )

    override def decrementMediaCount(filename: String): IO[Unit] =
      db.update(ms =>
        ms.find(_.media_name == filename)
          .fold(ms)(oldValue => ms.filterNot(_ == oldValue) :+ oldValue.copy(media_count = oldValue.media_count + 1))
      )

    override def insertMedia(dbMediaData: DBMediaData): IO[Unit] =
      db.flatModify(ms =>
        ms.find(_.media_name == dbMediaData.media_name)
          .fold((dbMediaData :: ms, IO.unit))(oldValue =>
            (
              ms,
              IO.raiseError(
                Throwable(
                  s"[DBLayerMock] trying to insert $dbMediaData, but another one with the same media name exists: $oldValue"
                )
              )
            )
          )
      )
  }

  final class DBSubscriptionMock(db: Ref[IO, List[DBSubscriptionData]]) extends DBSubscription[IO] {
    override def getSubscriptions(
        botId: SBotId,
        chatId: Option[ChatId] = None,
        platform: Option[Platform] = None
    ): IO[List[DBSubscriptionData]] =
      db.get.map(
        _.filter(subs =>
          subs.bot_id == botId.value &&
            chatId.fold(true)(c => c.platform.id == subs.platform && c.id == subs.chat_id) &&
            platform.fold(true)(_.id == subs.platform)
        )
      )

    override def insertSubscription(subscription: DBSubscriptionData): IO[Unit] =
      db.update(subs =>
        if subs.exists(_.id == subscription.id) then throw new Throwable(
          "[DBLayerMock] Subscription id already present when inserting"
        )
        else subs :+ subscription
      )

    override def deleteSubscription(subscriptionId: UUID): IO[Unit] =
      db.update(_.filterNot(_.id == subscriptionId.toString))

    override def deleteSubscriptions(chatId: ChatId, botId: SBotId): IO[Unit] =
      db.update(_.filterNot(s => s.platform == chatId.platform.id && s.chat_id == chatId.id && s.bot_id == botId.value))

    override def deleteSubscriptionsByType(
        chatId: ChatId,
        botId: SBotId,
        subscriptionType: SubscriptionType
    ): IO[Unit] =
      db.update(
        _.filterNot(s =>
          s.platform == chatId.platform.id && s.chat_id == chatId.id && s.bot_id == botId.value && s.subscription_type == subscriptionType.asString
        )
      )

    override def getSubscription(id: String): IO[Option[DBSubscriptionData]] =
      db.get.map(_.find(_.id.toString == id))

    override def getRandomSubscription(): IO[Option[DBSubscriptionData]] =
      for {
        rnd  <- Random.scalaUtilRandom[IO]
        subs <- db.get
        elem <- rnd.elementOf(subs).map(Some(_)).handleError(_ => None)
      } yield elem
  }

  final class DBShowMock(db: Ref[IO, List[DBShowData]]) extends DBShow[IO] {

    // SQL `lower(column) LIKE %keyword%` is null for a null column, so a null field matches no keyword.
    private def contains(value: Option[String], keyword: String): Boolean =
      value.exists(_.toLowerCase.contains(keyword.toLowerCase))

    private def matchesSimpleShowQuery(show: DBShowData, query: SimpleShowQuery): Boolean =
      contains(Some(show.show_title), query.titleKeyword) ||
        contains(show.show_description, query.descriptionKeyword) ||
        contains(show.show_origin_automatic_caption, query.captionKeyword)

    private def matchesShowQuery(show: DBShowData, query: ShowQuery): Boolean = query match {
      case RandomQuery        => true
      case q: SimpleShowQuery =>
        contains(Some(show.show_title), q.titleKeyword) &&
        contains(show.show_description, q.descriptionKeyword) &&
        contains(show.show_origin_automatic_caption, q.captionKeyword)
      case ShowQueryKeyword(titles, descriptions, captions, minDuration, maxDuration, minDate, maxDate) =>
        titles.toList.flatten.forall(k => contains(Some(show.show_title), k)) &&
        descriptions.toList.flatten.forall(k => contains(show.show_description, k)) &&
        captions.toList.flatten.forall(k => contains(show.show_origin_automatic_caption, k)) &&
        minDuration.forall(show.show_duration > _) &&
        maxDuration.forall(show.show_duration < _) &&
        minDate.forall(d => show.show_upload_date > d.atStartOfDay().format(DBShowData.dateTimeFormatter)) &&
        maxDate.forall(d => show.show_upload_date < d.atStartOfDay().format(DBShowData.dateTimeFormatter))
    }

    override def getShows(botId: SBotId): IO[List[DBShowData]] =
      db.get.map(_.filter(_.bot_id == botId.value))

    override def getShowById(showId: String): IO[Option[DBShowData]] =
      db.get.flatMap(_.find(_.show_id == showId).fold[IO[Option[DBShowData]]](None.pure)(_.some.pure))

    override def getRandomShow(botId: SBotId): IO[Option[DBShowData]] =
      for {
        rnd  <- Random.scalaUtilRandom[IO]
        subs <- db.get
        elem <- rnd.elementOf(subs.filter(_.bot_id == botId.value)).map(Some(_)).handleError(_ => None)
      } yield elem

    // Mirrors DBShow.getShowByShowQueryQuery: the bot filter and every keyword fragment are ANDed.
    override def getShowByShowQuery(query: ShowQuery, botId: SBotId): IO[List[DBShowData]] =
      db.get.map(_.filter(show => show.bot_id == botId.value && matchesShowQuery(show, query)))

    // Mirrors DBShow.getShowBySimpleShowQueryQuery: the three keyword fragments are ORed.
    override def getShowBySimpleShowQuery(query: SimpleShowQuery, botId: SBotId): IO[List[DBShowData]] =
      db.get.map(_.filter(show => show.bot_id == botId.value && matchesSimpleShowQuery(show, query)))

    override def insertShow(dbShowData: DBShowData): IO[Unit] =
      for {
        shows <- db.get
        _     <- IO.raiseWhen(shows.exists(_.show_id == dbShowData.show_id))(
          Throwable(s"[DBShowMock] a show with id: ${dbShowData.show_id} already exists!")
        )
        _ <- db.update(_ :+ dbShowData)
      } yield ()

    override def deleteShow(dbShowData: DBShowData): IO[Unit] =
      db.update(_.filterNot(_.show_id == dbShowData.show_id))
  }

  final class DBSubscriptionDraftMock(db: Ref[IO, Map[SubscriptionFlowKey, SubscriptionDraft]])
      extends DBSubscriptionDraft[IO] {
    override def start(draft: SubscriptionDraft): IO[SubscriptionDraftStartResult] =
      db.modify { current =>
        if current.contains(draft.key) || current.size < 1000 then (
          current.updated(draft.key, draft),
          SubscriptionDraftStartResult.Started
        )
        else (current, SubscriptionDraftStartResult.Full)
      }
    override def get(key: SubscriptionFlowKey): IO[Option[SubscriptionDraft]]  = db.get.map(_.get(key))
    override def put(draft: SubscriptionDraft): IO[SubscriptionDraftPutResult] =
      start(draft).map {
        case SubscriptionDraftStartResult.Started => SubscriptionDraftPutResult.Saved
        case SubscriptionDraftStartResult.Full    => SubscriptionDraftPutResult.Full
      }
    override def remove(key: SubscriptionFlowKey): IO[Unit] = db.update(_ - key)
    override def size: IO[Int]                              = db.get.map(_.size)
  }

  final class DBSubscriptionFlowPromptMock(db: Ref[IO, Map[SubscriptionFlowKey, SubscriptionFlowPromptHandle]])
      extends DBSubscriptionFlowPrompt[IO] {
    override def put(key: SubscriptionFlowKey, messageId: String, owner: String): IO[Unit] =
      IO.realTime.flatMap(now => db.update(_.updated(key, SubscriptionFlowPromptHandle(key, messageId, owner, now))))
    override def touch(key: SubscriptionFlowKey): IO[Unit] =
      IO.realTime.flatMap(now => db.update(m => m.get(key).fold(m)(h => m.updated(key, h.copy(savedAt = now)))))
    override def byKey(key: SubscriptionFlowKey): IO[Option[SubscriptionFlowPromptHandle]] =
      db.get.map(_.get(key))
    override def byMessageId(chatId: ChatId, messageId: String): IO[Option[SubscriptionFlowPromptHandle]] =
      db.get.map(_.values.find(h => h.key.chatId == chatId && h.messageId == messageId))
    override def remove(key: SubscriptionFlowKey): IO[Unit] = db.update(_ - key)
  }

  final class DBPagedListTextMock(db: Ref[IO, Map[ChatId, PagedListTextStore.Entry]]) extends DBPagedListText[IO] {
    override def save(
        chatId: ChatId,
        commandKey: CommandKey,
        page: Int,
        pageItems: List[PagedItem],
        request: Message,
        now: scala.concurrent.duration.FiniteDuration
    ): IO[Unit] =
      db.update(_.updated(chatId, PagedListTextStore.Entry(commandKey, page, pageItems, request, now)))
    override def get(
        chatId: ChatId,
        now: scala.concurrent.duration.FiniteDuration
    ): IO[Option[PagedListTextStore.Entry]] =
      db.get.map(_.get(chatId).filterNot(e => now - e.savedAt > scala.concurrent.duration.DurationInt(10).minutes))
    override def isExpired(chatId: ChatId, now: scala.concurrent.duration.FiniteDuration): IO[Boolean] =
      db.get.map(_.get(chatId).exists(e => now - e.savedAt > scala.concurrent.duration.DurationInt(10).minutes))
    override def size: IO[Int] = db.get.map(_.size)
  }
}

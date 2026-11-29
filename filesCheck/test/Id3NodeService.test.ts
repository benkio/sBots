import * as assert from 'node:assert';
import * as os from 'node:os';
import { test } from 'node:test';
import * as path from 'node:path';
import { Effect, FileSystem, Layer, Logger } from 'effect';
import * as NodeID3 from 'node-id3';
import { NodePath } from '@effect/platform-node';
import { FileService, fileService, fileServiceLayer } from '../src/FileService';
import {
  Id3NodeService,
  Id3TagService,
  id3TagService,
} from '../src/Id3NodeService';

const collectLogMessages = async <A, E>(
  effect: Effect.Effect<A, E, never>
): Promise<string[]> => {
  const messages: string[] = [];
  const logger = Logger.make((options: { message: unknown }) => {
    messages.push(String(options.message));
  });
  const withLogger: Effect.Effect<A, E, never> = effect.pipe(
    Effect.provide(Logger.layer([logger]))
  );
  await Effect.runPromise(withLogger);
  return messages;
};

void test('getFilePaths maps filesystem entries with mocked FileSystem', async () => {
  const mockFileSystemLayer = FileSystem.layerNoop({
    readDirectory: (directoryPath) =>
      Effect.succeed(
        directoryPath === '/resource' ? ['song.mp3', 'meta.txt'] : []
      ),
  });

  const mockedFileServiceLayer = Layer.effect(FileService, fileService).pipe(
    Layer.provide(mockFileSystemLayer),
    Layer.provide(NodePath.layer)
  );

  const getFilePaths = Effect.gen(function* () {
    const fileService = yield* FileService;
    return yield* fileService.getFilePaths('/resource');
  }).pipe(Effect.provide(mockedFileServiceLayer));

  const files = await Effect.runPromise(getFilePaths);
  assert.deepStrictEqual(files, ['/resource/song.mp3', '/resource/meta.txt']);
});

void test('buildFromHomeDirectory uses mocked path operations', async () => {
  const mockFileSystemLayer = FileSystem.layerNoop({
    readDirectory: () => Effect.succeed([]),
  });
  const mockedFileServiceLayer = Layer.effect(FileService, fileService).pipe(
    Layer.provide(mockFileSystemLayer),
    Layer.provide(NodePath.layer)
  );

  const buildFromHomeDirectory = Effect.gen(function* () {
    const fileService = yield* FileService;
    return yield* fileService.buildFromHomeDirectory('/base/bot');
  }).pipe(Effect.provide(mockedFileServiceLayer));

  const directory = await Effect.runPromise(buildFromHomeDirectory);
  assert.strictEqual(directory, path.join(os.homedir(), 'base', 'bot'));
});

void test('fixMp3ArtistId3Tag updates artist when different and keeps title when present', async () => {
  let written = 0;
  let writtenArtist = '';
  const mockId3NodeLayer = Layer.succeed(Id3NodeService, {
    read: () =>
      Effect.succeed({ artist: 'Wrong', title: 'Song Title' } as NodeID3.Tags),
    write: (tags, _file) => {
      written += 1;
      writtenArtist = String(tags.artist);
      return Effect.void;
    },
  });

  const mockTagServiceLayer = Layer.effect(Id3TagService, id3TagService).pipe(
    Layer.provide(mockId3NodeLayer),
    Layer.provide(fileServiceLayer)
  );

  await Effect.runPromise(
    Effect.gen(function* () {
      const service = yield* Id3TagService;
      yield* service.fixMp3ArtistId3Tag(
        '/resource/song.mp3',
        'Expected Artist'
      );
    }).pipe(Effect.provide(mockTagServiceLayer))
  );

  assert.strictEqual(written, 1);
  assert.strictEqual(writtenArtist, 'Expected Artist');
});

void test('fixMp3ArtistId3Tag does not call write when artist already matches', async () => {
  let written = 0;
  const mockId3NodeLayer = Layer.succeed(Id3NodeService, {
    read: () =>
      Effect.succeed({
        artist: 'Expected Artist',
        title: 'Song Title',
      } as NodeID3.Tags),
    write: () => {
      written += 1;
      return Effect.void;
    },
  });

  const mockTagServiceLayer = Layer.effect(Id3TagService, id3TagService).pipe(
    Layer.provide(mockId3NodeLayer),
    Layer.provide(fileServiceLayer)
  );

  await Effect.runPromise(
    Effect.gen(function* () {
      const service = yield* Id3TagService;
      yield* service.fixMp3ArtistId3Tag(
        '/resource/song.mp3',
        'Expected Artist'
      );
    }).pipe(Effect.provide(mockTagServiceLayer))
  );

  assert.strictEqual(written, 0);
});

void test('fixMp3ArtistId3Tag works when title is missing', async () => {
  const mockId3NodeLayer = Layer.succeed(Id3NodeService, {
    read: () => Effect.succeed({ artist: 'Expected Artist' } as NodeID3.Tags),
    write: () => Effect.void,
  });

  const mockTagServiceLayer = Layer.effect(Id3TagService, id3TagService).pipe(
    Layer.provide(mockId3NodeLayer),
    Layer.provide(fileServiceLayer)
  );

  await Effect.runPromise(
    Effect.gen(function* () {
      const service = yield* Id3TagService;
      yield* service.fixMp3ArtistId3Tag(
        '/resource/song.mp3',
        'Expected Artist'
      );
    }).pipe(Effect.provide(mockTagServiceLayer))
  );
});

void test('fixMp3ArtistId3Tag reports a missing picture', async () => {
  const mockId3NodeLayer = Layer.succeed(Id3NodeService, {
    read: () =>
      Effect.succeed({
        artist: 'Expected Artist',
        title: 'Song Title',
      } as NodeID3.Tags),
    write: () => Effect.void,
  });

  const mockTagServiceLayer = Layer.effect(Id3TagService, id3TagService).pipe(
    Layer.provide(mockId3NodeLayer),
    Layer.provide(fileServiceLayer)
  );

  const messages = await collectLogMessages(
    Effect.gen(function* () {
      const service = yield* Id3TagService;
      yield* service.fixMp3ArtistId3Tag(
        '/resource/song.mp3',
        'Expected Artist'
      );
    }).pipe(Effect.provide(mockTagServiceLayer))
  );

  assert.ok(
    messages.some((message) =>
      message.includes("song.mp3 doesn't contain a picture")
    ),
    `expected a missing-picture error, got: ${JSON.stringify(messages)}`
  );
});

void test('fixMp3ArtistId3Tag accepts a picture in the tags', async () => {
  const mockId3NodeLayer = Layer.succeed(Id3NodeService, {
    read: () =>
      Effect.succeed({
        artist: 'Expected Artist',
        title: 'Song Title',
        image: {
          mime: 'image/jpeg',
          description: 'Front Cover',
          imageBuffer: Buffer.from('cover'),
        },
      } as unknown as NodeID3.Tags),
    write: () => Effect.void,
  });

  const mockTagServiceLayer = Layer.effect(Id3TagService, id3TagService).pipe(
    Layer.provide(mockId3NodeLayer),
    Layer.provide(fileServiceLayer)
  );

  const messages = await collectLogMessages(
    Effect.gen(function* () {
      const service = yield* Id3TagService;
      yield* service.fixMp3ArtistId3Tag(
        '/resource/song.mp3',
        'Expected Artist'
      );
    }).pipe(Effect.provide(mockTagServiceLayer))
  );

  assert.ok(
    !messages.some((message) => message.includes("doesn't contain a picture")),
    `unexpected missing-picture error: ${JSON.stringify(messages)}`
  );
});

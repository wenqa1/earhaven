import 'package:drift/drift.dart';
import 'package:drift_flutter/drift_flutter.dart';
import 'package:path_provider/path_provider.dart';

part 'app_database.g.dart';

class Creators extends Table {
  TextColumn get id => text()();

  TextColumn get name => text()();

  TextColumn get normalizedName => text()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};
}

class MediaSeries extends Table {
  TextColumn get id => text()();

  TextColumn get creatorId => text().nullable().references(
    Creators,
    #id,
    onDelete: KeyAction.setNull,
  )();

  TextColumn get name => text()();

  TextColumn get normalizedName => text()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};
}

class MediaSources extends Table {
  TextColumn get id => text()();

  TextColumn get kind => text()();

  TextColumn get name => text()();

  TextColumn get rootUri => text()();

  TextColumn get credentialRef => text().nullable()();

  BoolColumn get isEnabled => boolean().withDefault(const Constant(true))();

  DateTimeColumn get lastScannedAt => dateTime().nullable()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};
}

class Tracks extends Table {
  TextColumn get id => text()();

  TextColumn get title => text()();

  TextColumn get creatorId => text().nullable().references(
    Creators,
    #id,
    onDelete: KeyAction.setNull,
  )();

  TextColumn get seriesId => text().nullable().references(
    MediaSeries,
    #id,
    onDelete: KeyAction.setNull,
  )();

  IntColumn get durationMs => integer().nullable()();

  BoolColumn get isFavorite => boolean().withDefault(const Constant(false))();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};

  @override
  List<String> get customConstraints => [
    'CHECK (duration_ms IS NULL OR duration_ms >= 0)',
  ];
}

@TableIndex(name: 'track_locations_track_idx', columns: {#trackId})
class TrackLocations extends Table {
  TextColumn get id => text()();

  TextColumn get trackId =>
      text().references(Tracks, #id, onDelete: KeyAction.cascade)();

  TextColumn get sourceId =>
      text().references(MediaSources, #id, onDelete: KeyAction.cascade)();

  TextColumn get locator => text()();

  TextColumn get folderPath => text().withDefault(const Constant(''))();

  TextColumn get mimeType => text().nullable()();

  IntColumn get sizeBytes => integer().nullable()();

  DateTimeColumn get lastSeenAt => dateTime().nullable()();

  BoolColumn get isAvailable => boolean().withDefault(const Constant(true))();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};

  @override
  List<Set<Column<Object>>> get uniqueKeys => [
    {sourceId, locator},
  ];

  @override
  List<String> get customConstraints => [
    'CHECK (size_bytes IS NULL OR size_bytes >= 0)',
  ];
}

class Tags extends Table {
  TextColumn get id => text()();

  TextColumn get name => text()();

  TextColumn get normalizedName => text()();

  IntColumn get colorArgb => integer().nullable()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};

  @override
  List<Set<Column<Object>>> get uniqueKeys => [
    {normalizedName},
  ];
}

class TrackTags extends Table {
  TextColumn get trackId =>
      text().references(Tracks, #id, onDelete: KeyAction.cascade)();

  TextColumn get tagId =>
      text().references(Tags, #id, onDelete: KeyAction.cascade)();

  @override
  Set<Column<Object>> get primaryKey => {trackId, tagId};
}

class Playlists extends Table {
  TextColumn get id => text()();

  TextColumn get name => text()();

  TextColumn get description => text().nullable()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};
}

@TableIndex(
  name: 'playlist_entries_order_idx',
  columns: {#playlistId, #position},
  unique: true,
)
class PlaylistEntries extends Table {
  TextColumn get playlistId =>
      text().references(Playlists, #id, onDelete: KeyAction.cascade)();

  TextColumn get trackId =>
      text().references(Tracks, #id, onDelete: KeyAction.cascade)();

  IntColumn get position => integer()();

  DateTimeColumn get addedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {playlistId, trackId};

  @override
  List<String> get customConstraints => ['CHECK (position >= 0)'];
}

class PlaybackProgress extends Table {
  TextColumn get trackLocationId =>
      text().references(TrackLocations, #id, onDelete: KeyAction.cascade)();

  IntColumn get positionMs => integer()();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {trackLocationId};

  @override
  List<String> get customConstraints => ['CHECK (position_ms >= 0)'];
}

class ImportJobs extends Table {
  TextColumn get id => text()();

  TextColumn get kind => text()();

  TextColumn get inputUri => text()();

  TextColumn get outputUri => text().nullable()();

  TextColumn get status => text()();

  IntColumn get progressPercent => integer().withDefault(const Constant(0))();

  TextColumn get errorCode => text().nullable()();

  TextColumn get errorMessage => text().nullable()();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  DateTimeColumn get updatedAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};

  @override
  List<String> get customConstraints => [
    'CHECK (progress_percent BETWEEN 0 AND 100)',
  ];
}

@TableIndex.sql(
  'CREATE UNIQUE INDEX track_selected_cover_idx '
  'ON track_covers (track_id) WHERE is_selected = 1',
)
class TrackCovers extends Table {
  TextColumn get id => text()();

  TextColumn get trackId =>
      text().references(Tracks, #id, onDelete: KeyAction.cascade)();

  TextColumn get kind => text()();

  TextColumn get uri => text()();

  IntColumn get framePositionMs => integer().nullable()();

  BoolColumn get isSelected => boolean().withDefault(const Constant(false))();

  DateTimeColumn get createdAt => dateTime().withDefault(currentDateAndTime)();

  @override
  Set<Column<Object>> get primaryKey => {id};

  @override
  List<String> get customConstraints => [
    'CHECK (frame_position_ms IS NULL OR frame_position_ms >= 0)',
  ];
}

@DriftDatabase(
  tables: [
    Creators,
    MediaSeries,
    MediaSources,
    Tracks,
    TrackLocations,
    Tags,
    TrackTags,
    Playlists,
    PlaylistEntries,
    PlaybackProgress,
    ImportJobs,
    TrackCovers,
  ],
)
class AppDatabase extends _$AppDatabase {
  AppDatabase()
    : super(
        driftDatabase(
          name: 'earhaven',
          native: const DriftNativeOptions(
            databaseDirectory: getApplicationSupportDirectory,
          ),
        ),
      );

  AppDatabase.forTesting(super.executor);

  @override
  int get schemaVersion => 2;

  @override
  MigrationStrategy get migration => MigrationStrategy(
    onCreate: (migrator) async {
      await transaction(() async {
        await migrator.createAll();
        // Commit the version with the tables, including on process interruption.
        await customStatement('PRAGMA user_version = $schemaVersion');
      });
    },
    onUpgrade: (migrator, from, to) async {
      if (from == 1 && to == 2) {
        await transaction(() async {
          await migrator.addColumn(mediaSources, mediaSources.credentialRef);
          await customStatement('PRAGMA user_version = 2');
        });
        return;
      }
      // Keep unsupported schemas intact until an explicit migration exists.
      throw StateError(
        'Unsupported library schema migration from $from to $to',
      );
    },
    beforeOpen: (details) async {
      await customStatement('PRAGMA foreign_keys = ON');
    },
  );
}

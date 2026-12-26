package com.packagedock.app.data.download

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationInstrumentedTest {
    @Test
    fun migrate1To2PreservesTasksAndRemovesLegacySignedCloudUrl() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "packagedock-migration-test.db"
        context.deleteDatabase(dbName)
        val file = context.getDatabasePath(dbName).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `download_tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`sourceKey` TEXT NOT NULL, `sourceKind` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                    "`displayName` TEXT NOT NULL, `expectedSizeBytes` INTEGER, `expectedSha256Hex` TEXT, " +
                    "`totalBytes` INTEGER, `downloadedBytes` INTEGER NOT NULL, `phase` TEXT NOT NULL, " +
                    "`actualSha256Hex` TEXT, `artifactId` TEXT, `errorCode` TEXT, `errorMessage` TEXT, " +
                    "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "INSERT INTO download_tasks (id, sourceKey, sourceKind, url, displayName, expectedSizeBytes, " +
                    "expectedSha256Hex, totalBytes, downloadedBytes, phase, createdAt, updatedAt) " +
                    "VALUES (1, 'github:1', 'github', 'https://api.github.com/repos/a/b/releases/assets/1', " +
                    "'app.apk', 100, NULL, 100, 0, 'COMPLETED', 1, 1)",
            )
            db.execSQL(
                "INSERT INTO download_tasks (id, sourceKey, sourceKind, url, displayName, expectedSizeBytes, " +
                    "expectedSha256Hex, totalBytes, downloadedBytes, phase, createdAt, updatedAt) " +
                    "VALUES (2, 'cloud:PAN115:1', 'cloud:PAN115', 'https://cdn.example/file?token=secret', " +
                    "'cloud.apk', 200, NULL, 200, 0, 'PAUSED', 2, 2)",
            )
            db.version = 1
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            val github = database.downloadTaskDao().getById(1)
            val cloud = database.downloadTaskDao().getById(2)
            assertEquals("app.apk", github?.displayName)
            assertNull(github?.cloudReferenceJson)
            assertEquals("cloud.apk", cloud?.displayName)
            assertEquals("https://cloud.invalid/pending", cloud?.url)
            assertNull(cloud?.cloudReferenceJson)
        } finally {
            database.close()
            context.deleteDatabase(dbName)
        }
    }
}
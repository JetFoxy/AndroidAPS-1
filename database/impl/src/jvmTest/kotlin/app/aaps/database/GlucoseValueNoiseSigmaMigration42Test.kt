package app.aaps.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.databaseMigrations
import app.aaps.database.entities.TABLE_GLUCOSE_VALUES
import com.google.common.truth.Truth.assertThat
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

class GlucoseValueNoiseSigmaMigration42Test {

    private val directory = createTempDirectory("aaps-noise-sigma-migration-test")
    private val connection: SQLiteConnection = BundledSQLiteDriver().open("$directory/aaps.db")

    @AfterTest
    fun tearDown() {
        connection.close()
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `migration adds a nullable noiseSigma and keeps existing rows`() {
        connection.execSQL(
            "CREATE TABLE `$TABLE_GLUCOSE_VALUES` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `noise` REAL)"
        )
        connection.execSQL("INSERT INTO `$TABLE_GLUCOSE_VALUES` (`timestamp`, `noise`) VALUES (1700000000000, 3.0)")

        databaseMigrations.single { it.startVersion == 42 && it.endVersion == 43 }.migrate(connection)

        connection.prepare("SELECT COUNT(*) FROM `$TABLE_GLUCOSE_VALUES` WHERE `noiseSigma` IS NULL").use { statement ->
            assertThat(statement.step()).isTrue()
            assertThat(statement.getLong(0)).isEqualTo(1)
        }
        connection.prepare("SELECT `noise` FROM `$TABLE_GLUCOSE_VALUES`").use { statement ->
            assertThat(statement.step()).isTrue()
            assertThat(statement.getDouble(0)).isEqualTo(3.0)
        }
    }

    @Test
    fun `noiseSigma can be written after the migration`() {
        connection.execSQL(
            "CREATE TABLE `$TABLE_GLUCOSE_VALUES` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `noise` REAL)"
        )

        databaseMigrations.single { it.startVersion == 42 && it.endVersion == 43 }.migrate(connection)
        connection.execSQL("INSERT INTO `$TABLE_GLUCOSE_VALUES` (`timestamp`, `noiseSigma`) VALUES (1700000000000, 5.5)")

        connection.prepare("SELECT `noiseSigma` FROM `$TABLE_GLUCOSE_VALUES`").use { statement ->
            assertThat(statement.step()).isTrue()
            assertThat(statement.getDouble(0)).isEqualTo(5.5)
        }
    }
}

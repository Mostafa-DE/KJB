package app.lyrify.stats

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/** The bundled SQLite built for the laptop: SqlRowsTest runs the iPhone's DriverSql on it here. */
internal actual fun testSqlDriver(): SQLiteDriver = BundledSQLiteDriver()

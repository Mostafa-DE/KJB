package app.lyrify.stats

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

internal actual fun testSqlDriver(): SQLiteDriver = BundledSQLiteDriver()

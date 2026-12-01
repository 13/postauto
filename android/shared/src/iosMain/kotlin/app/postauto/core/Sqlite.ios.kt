package app.postauto.core

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

actual fun defaultSqliteDriver(): SQLiteDriver = BundledSQLiteDriver()

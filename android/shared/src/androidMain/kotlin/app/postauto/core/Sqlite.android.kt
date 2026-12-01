package app.postauto.core

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.AndroidSQLiteDriver

/** The system SQLite: no native library in the APK. */
actual fun defaultSqliteDriver(): SQLiteDriver = AndroidSQLiteDriver()

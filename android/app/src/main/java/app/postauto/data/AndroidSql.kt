package app.postauto.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import app.postauto.core.Row
import app.postauto.core.Sql
import app.postauto.core.Stmt

class AndroidSql(private val db: SQLiteDatabase) : Sql {
    override fun execute(sql: String) = db.execSQL(sql)

    override fun <T> query(sql: String, args: List<String>, row: (Row) -> T): List<T> =
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            val r = CursorRow(c)
            buildList(c.count) { while (c.moveToNext()) add(row(r)) }
        }

    override fun prepare(sql: String): Stmt = object : Stmt {
        val st: SQLiteStatement = db.compileStatement(sql)
        override fun exec(vararg args: Any?) {
            st.clearBindings()
            args.forEachIndexed { i, a ->
                when (a) {
                    null -> st.bindNull(i + 1)
                    is Int -> st.bindLong(i + 1, a.toLong())
                    is Long -> st.bindLong(i + 1, a)
                    is Double -> st.bindDouble(i + 1, a)
                    else -> st.bindString(i + 1, a.toString())
                }
            }
            st.executeInsert()
        }
        override fun close() = st.close()
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val r = block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()

    private class CursorRow(val c: Cursor) : Row {
        override fun int(i: Int) = c.getInt(i)
        override fun long(i: Int) = c.getLong(i)
        override fun double(i: Int) = c.getDouble(i)
        override fun str(i: Int): String? = c.getString(i)
        override fun isNull(i: Int) = c.isNull(i)
    }
}

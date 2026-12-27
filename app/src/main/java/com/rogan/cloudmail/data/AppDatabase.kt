package com.rogan.cloudmail.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Account::class, MailMessage::class, Contact::class, OutboxItem::class,
                Label::class, MailLabel::class, SentSms::class],
    version = 11,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun messages(): MessageDao
    abstract fun contacts(): ContactDao
    abstract fun outbox(): OutboxDao
    abstract fun labels(): LabelDao
    abstract fun mailLabels(): MailLabelDao
    abstract fun smsOut(): SmsOutDao

    companion object {
        @Volatile private var inst: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN size INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE outbox ADD COLUMN error TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN oauthToken TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN oauthRefresh TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN oauthExpire INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS labels (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "name TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS mail_labels (" +
                        "labelId INTEGER NOT NULL, messageId INTEGER NOT NULL, " +
                        "PRIMARY KEY(labelId, messageId))")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN pinnedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        // 6：给邮件加「密送地址」与「删进回收站前所在文件夹」两列
        /** 7：记录对方是否要求已读回执（详情页只在真的要求时才提示，不再靠点菜单才知道） */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN mdnAddr TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 3.9.9/3.9.10 因为版本号漏改，装过这两版的机器可能已经是「版本 7 但表里已有 mdnSent」。
                // 先查列再决定加不加，否则这些用户升级会直接 duplicate column 崩溃。
                if (!hasColumn(db, "messages", "mdnSent")) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN mdnSent INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        /** 9：加「已回复」标记（与服务器 \\Answered 双向同步）和草稿的服务器 Message-ID */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!hasColumn(db, "messages", "answered")) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN answered INTEGER NOT NULL DEFAULT 0")
                }
                if (!hasColumn(db, "outbox", "serverMid")) {
                    db.execSQL("ALTER TABLE outbox ADD COLUMN serverMid TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        /** 11：outbox 加 kind（空/回复/转发），只用来让系统通知说清「正在回复」还是「正在转发」 */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!hasColumn(db, "outbox", "kind")) {
                    db.execSQL("ALTER TABLE outbox ADD COLUMN kind TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        /** 10：本机发出短信的独立记录（系统 /sent 写不进去时也要能显示） */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS sms_out (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "address TEXT NOT NULL, body TEXT NOT NULL, date INTEGER NOT NULL)"
                )
            }
        }

        private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
            var found = false
            db.query("PRAGMA table_info($table)").use { c ->
                while (c.moveToNext()) {
                    if (c.getString(c.getColumnIndexOrThrow("name")) == column) { found = true; break }
                }
            }
            return found
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN bccAddr TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN originalFolder TEXT NOT NULL DEFAULT ''")
                // 老库里的回收站邮件没有原文件夹记录：留空，还原时统一回收到收件箱（与旧行为一致）
            }
        }

        fun get(ctx: Context): AppDatabase = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "cloudmail.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                // 加固：万一装了更高数据库版本的版本再装回低版本(降级)，默认会直接崩溃且每次打开都崩，
                // 用户只能卸载重装导致邮件/标签全部丢失。改为降级时才重建数据库，其余正常升级路径不受影响
                .fallbackToDestructiveMigrationOnDowngrade()
                .build().also { inst = it }
        }
    }
}

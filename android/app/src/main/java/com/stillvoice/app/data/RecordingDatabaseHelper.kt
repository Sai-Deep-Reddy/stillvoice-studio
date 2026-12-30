package com.stillvoice.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Lightweight, zero-annotation-processor SQLite schema with WAL mode and strict foreign keys.
 * Avoids KSP/kapt fragility while remaining blazing fast and fully ACID-compliant.
 */
class RecordingDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE folders (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                color_hex INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE recordings (
                id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                source TEXT NOT NULL,
                original_file_path TEXT NOT NULL,
                original_file_name TEXT NOT NULL,
                format TEXT NOT NULL,
                sample_rate_hz INTEGER NOT NULL,
                channels INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                file_size_bytes INTEGER NOT NULL,
                folder_id TEXT REFERENCES folders(id) ON DELETE SET NULL,
                tags_csv TEXT NOT NULL DEFAULT '',
                is_starred INTEGER NOT NULL DEFAULT 0,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                deleted_at_ms INTEGER,
                notes TEXT NOT NULL DEFAULT '',
                peaks_blob BLOB,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE processed_variants (
                id TEXT PRIMARY KEY NOT NULL,
                recording_id TEXT NOT NULL REFERENCES recordings(id) ON DELETE CASCADE,
                preset TEXT NOT NULL,
                file_path TEXT NOT NULL,
                format TEXT NOT NULL,
                sample_rate_hz INTEGER NOT NULL,
                channels INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                file_size_bytes INTEGER NOT NULL,
                engine_name TEXT NOT NULL,
                wet_dry_mix REAL NOT NULL DEFAULT 1.0,
                lufs_integrated REAL,
                noise_reduction_db REAL,
                processing_time_ms INTEGER,
                peaks_blob BLOB,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE markers (
                id TEXT PRIMARY KEY NOT NULL,
                recording_id TEXT NOT NULL REFERENCES recordings(id) ON DELETE CASCADE,
                timestamp_ms INTEGER NOT NULL,
                label TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX idx_recordings_deleted ON recordings(is_deleted)")
        db.execSQL("CREATE INDEX idx_recordings_folder ON recordings(folder_id)")
        db.execSQL("CREATE INDEX idx_variants_recording ON processed_variants(recording_id)")
        db.execSQL("CREATE INDEX idx_markers_recording ON markers(recording_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE processed_variants ADD COLUMN noise_reduction_db REAL")
            }
        }
        if (oldVersion < 3) {
            runCatching {
                db.execSQL("ALTER TABLE processed_variants ADD COLUMN processing_time_ms INTEGER")
            }
        }
    }

    companion object {
        const val DB_NAME = "stillvoice.db"
        const val DB_VERSION = 3
    }
}

/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026
 Modifications Copyright @VibeGram, 2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.vibegram.messenger.api.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.vibegram.messenger.api.ApiController
import com.vibegram.messenger.api.dto.AddedRegDateDTO
import com.vibegram.messenger.api.dto.BoostySubscriberDTO
import com.vibegram.messenger.api.dto.ProfileDTO
import org.telegram.messenger.ApplicationLoader

@Database(entities = [ProfileDTO::class, AddedRegDateDTO::class, BoostySubscriberDTO::class], version = 6)
@TypeConverters(Converters::class)
abstract class VibeDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun addedRegDateDao(): AddedRegDateDao
    abstract fun boostySubscriberDao(): BoostySubscriberDao

    companion object {
        @Volatile
        private var INSTANCE: VibeDatabase? = null

        private class Callback : RoomDatabase.Callback() {
            override fun onDestructiveMigration(db: SupportSQLiteDatabase) {
                super.onDestructiveMigration(db)
                ApiController.resetSyncState()
            }
        }

        fun getInstance(): VibeDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    ApplicationLoader.applicationContext,
                    VibeDatabase::class.java,
                    "vibe-database"
                ).fallbackToDestructiveMigration(true)
                    .addCallback(Callback())
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
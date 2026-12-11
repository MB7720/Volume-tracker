package com.floatcalc.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "saved_calculations")
data class SavedCalculationEntity(
    @PrimaryKey val id: String,
    val startRaw: String,
    val endRaw: String,
    val formattedResult: String,
    val createdAtMs: Long
)

@Dao
interface CalculationDao {
    @Query("SELECT * FROM saved_calculations ORDER BY createdAtMs DESC LIMIT 50")
    fun observeRecent(): Flow<List<SavedCalculationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SavedCalculationEntity)

    @Query("DELETE FROM saved_calculations")
    suspend fun clearAll()
}

@Database(entities = [SavedCalculationEntity::class], version = 1, exportSchema = false)
abstract class FloatCalcDatabase : RoomDatabase() {
    abstract fun calculationDao(): CalculationDao

    companion object {
        @Volatile private var instance: FloatCalcDatabase? = null

        fun getInstance(context: Context): FloatCalcDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FloatCalcDatabase::class.java,
                    "floatcalc.db"
                ).build().also { instance = it }
            }
        }
    }
}

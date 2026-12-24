package edu.saihs.touchsense.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import kotlinx.coroutines.flow.Flow
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Entity(tableName = "alerts")
data class AlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Not used any more, always 0: the glove does not number its alerts. */
    @ColumnInfo(name = "device_alert_id") val deviceAlertId: Long = 0,
    val severity: Int,
    val side: Int,
    @ColumnInfo(name = "max_temp_centi") val maxTempCenti: Int,
    @ColumnInfo(name = "timestamp_ms") val timestampMillis: Long,
    /** The thermal image of that moment, 32x24 int16 little-endian; null for sharp objects and in [AlertDao.observeAll]. */
    val snapshot: ByteArray? = null,
    /** Only for sharp objects. */
    val hazard: Int? = null,
    @ColumnInfo(name = "distance_mm") val distanceMm: Int? = null,
) {
    fun toAlert() = Alert(
        id = id,
        severity = Severity.fromCode(severity) ?: Severity.CAUTION,
        side = Side.fromBits(side),
        maxTempC = maxTempCenti / 100f,
        timestampMillis = timestampMillis,
        snapshot = snapshot?.let { bytes ->
            val shorts = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            shorts
        },
        hazard = hazard?.let(Hazard::fromCode),
        distanceMm = distanceMm,
    )

    override fun equals(other: Any?) = other is AlertEntity && other.id == id
    override fun hashCode() = id.hashCode()
}

@Dao
interface AlertDao {
    /** Without the thermal images: 1.5 KB for each alert that no list shows. */
    @Query(
        "SELECT id, device_alert_id, severity, side, max_temp_centi, timestamp_ms, NULL AS snapshot, hazard, distance_mm " +
            "FROM alerts ORDER BY timestamp_ms DESC",
    )
    fun observeAll(): Flow<List<AlertEntity>>

    @Query("SELECT * FROM alerts WHERE id = :id")
    fun observe(id: Long): Flow<AlertEntity?>

    @Insert
    suspend fun insert(alert: AlertEntity): Long

    @Query("DELETE FROM alerts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM alerts WHERE id = :id")
    suspend fun get(id: Long): AlertEntity?

    @Query("DELETE FROM alerts")
    suspend fun clear()
}

@Database(entities = [AlertEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun alertDao(): AlertDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "touchsense.db").addMigrations(ADD_SHARP).build()

        private val ADD_SHARP = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE alerts ADD COLUMN hazard INTEGER")
                db.execSQL("ALTER TABLE alerts ADD COLUMN distance_mm INTEGER")
            }
        }
    }
}

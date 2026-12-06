package com.sebas.acompanante.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Sitios y tareas. Lo del bot llega en sync_snapshot (origen "bot"). v2: la app también crea sitios (mapa / ubicación actual)
 * y tareas (chat con el asistente), con origen "local"/"chat"; un sync_snapshot ya NO borra esas filas.
 * duenyo = id_cuenta: cada miembro de la familia ve lo común ("") y lo suyo.
 */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey val id: String,
    val nombre: String,
    val alias: String = "",          // separados por '|'
    val persona: String = "",
    val idPersona: String = "",
    val telefono: String = "",       // E.164
    val lat: Double,
    val lon: Double,
    val radioM: Int = 1000,
    val activo: Boolean = true,
    val tipo: String = "otro",       // super | casa | otro
    val avisaPareja: Boolean = false,
    val origen: String = "bot",      // v2: bot (sync_snapshot) | local (añadido en el móvil)
    val duenyo: String = "",         // v2: id_cuenta de la persona que lo creó ("" = común, del bot)
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val texto: String,
    val estado: String = "pendiente",
    val idSitio: String = "",
    val idPersona: String = "",
    val resumenDisparo: String = "",
    val origen: String = "bot",      // v2: bot | local | chat (propuesta del asistente aceptada)
    val duenyo: String = "",         // v2: id_cuenta ("" = común)
    val creada: Long = 0,
    val detalle: String = "",        // v3: «Para Ana», «Compartida con Familia · hecha por Luis»… (de mis_tareas)
) { val pendiente get() = estado == "pendiente" || estado == "disparada" }

@Entity(tableName = "visits", indices = [Index("sitioId")])
data class VisitEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sitioId: String, val ts: Long)

@Entity(tableName = "lists")
data class ListEntity(@PrimaryKey val id: String, val sitioId: String, val titulo: String, val itemsJson: String)

@Dao
interface VisitDao {
    @Query("SELECT * FROM visits WHERE ts>=:desde ORDER BY ts") suspend fun desde(desde: Long): List<VisitEntity>
    @Query("SELECT * FROM visits WHERE sitioId=:s AND ts>=:desde LIMIT 1") suspend fun reciente(s: String, desde: Long): VisitEntity?
    @Insert suspend fun insert(v: VisitEntity)
    @Query("DELETE FROM visits WHERE ts<:antes") suspend fun purgar(antes: Long)
    @Query("DELETE FROM visits") suspend fun borrarTodo()
}

@Dao
interface ListDao {
    @Query("SELECT * FROM lists ORDER BY titulo") fun observe(): Flow<List<ListEntity>>
    @Query("SELECT * FROM lists") suspend fun all(): List<ListEntity>
    @Query("DELETE FROM lists") suspend fun clear()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(l: List<ListEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(l: ListEntity)
}

@Dao
interface PlaceDao {
    @Query("SELECT * FROM places WHERE activo=1 AND (duenyo='' OR duenyo=:yo) ORDER BY nombre") fun observe(yo: String): Flow<List<PlaceEntity>>
    @Query("SELECT * FROM places WHERE activo=1 AND (duenyo='' OR duenyo=:yo)") suspend fun all(yo: String): List<PlaceEntity>
    @Query("SELECT * FROM places WHERE activo=1") suspend fun allSinFiltro(): List<PlaceEntity>
    @Query("DELETE FROM places") suspend fun clear()
    @Query("DELETE FROM places WHERE origen='bot'") suspend fun clearBot()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: PlaceEntity)
    @Query("DELETE FROM places WHERE id=:id AND origen='local'") suspend fun borrarLocal(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(l: List<PlaceEntity>)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE duenyo='' OR duenyo=:yo ORDER BY creada DESC, texto") fun observe(yo: String): Flow<List<TaskEntity>>
    @Query("SELECT * FROM tasks WHERE duenyo='' OR duenyo=:yo") suspend fun all(yo: String): List<TaskEntity>
    @Query("SELECT * FROM tasks") suspend fun allSinFiltro(): List<TaskEntity>
    @Query("DELETE FROM tasks") suspend fun clear()
    @Query("DELETE FROM tasks WHERE origen='bot'") suspend fun clearBot()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(t: TaskEntity)
    @Query("DELETE FROM tasks WHERE id=:id") suspend fun borrar(id: String)
    @Query("UPDATE tasks SET idSitio=:sitio WHERE id=:id") suspend fun asignar(id: String, sitio: String)
    @Query("UPDATE tasks SET estado=:estado WHERE id=:id") suspend fun estado(id: String, estado: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(l: List<TaskEntity>)
    /** v3: tras sincronizar mis_tareas, quita las del servidor que ya no existen (nunca las locales loc_* ni las del bot). */
    @Query("DELETE FROM tasks WHERE origen IN ('app','chat','grupo') AND id NOT LIKE 'loc_%' AND id NOT IN (:ids)") suspend fun borrarRemotasQueFaltan(ids: List<String>)
}

/** v2: mensajes del chat de Tareas con el bot Acompañante (copia local cifrada con SQLCipher). */
@Entity(tableName = "chat", indices = [Index("duenyo")])
data class ChatEntity(
    @PrimaryKey val id: String,          // "srv_<seq>" del relé, o "loc_<uuid>" si aún no se envió
    val duenyo: String,
    val seq: Long = 0,
    val origen: String,                  // app | bot
    val tipo: String = "mensaje",        // mensaje | respuesta | decision
    val texto: String,
    val propuestasJson: String = "[]",
    val ts: Long,
    val enviado: Boolean = true,
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat WHERE duenyo=:yo ORDER BY ts, seq") fun observe(yo: String): Flow<List<ChatEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(m: ChatEntity)
    @Query("SELECT COALESCE(MAX(seq),0) FROM chat WHERE duenyo=:yo") suspend fun ultimoSeq(yo: String): Long
    @Query("SELECT * FROM chat WHERE duenyo=:yo AND enviado=0") suspend fun pendientes(yo: String): List<ChatEntity>
    @Query("DELETE FROM chat WHERE id=:id") suspend fun borrar(id: String)
    @Query("DELETE FROM chat WHERE duenyo=:yo") suspend fun borrarDe(yo: String)
}

@Database(entities = [PlaceEntity::class, TaskEntity::class, VisitEntity::class, ListEntity::class, ChatEntity::class], version = 5, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun places(): PlaceDao
    abstract fun tasks(): TaskDao
    abstract fun visits(): VisitDao
    abstract fun lists(): ListDao
    abstract fun chat(): ChatDao

    /** sync_snapshot: sustituye SOLO lo que vino del bot; conserva sitios y tareas creados en el móvil (v2). */
    suspend fun replaceAll(p: List<PlaceEntity>, t: List<TaskEntity>, l: List<ListEntity>) = withTransaction {
        places().clearBot(); tasks().clearBot(); lists().clear(); places().insertAll(p); tasks().insertAll(t); lists().insertAll(l)
    }

    companion object {
        val MIGRACION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE places ADD COLUMN origen TEXT NOT NULL DEFAULT 'bot'")
                db.execSQL("ALTER TABLE places ADD COLUMN duenyo TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN origen TEXT NOT NULL DEFAULT 'bot'")
                db.execSQL("ALTER TABLE tasks ADD COLUMN duenyo TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN creada INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS chat (id TEXT NOT NULL PRIMARY KEY, duenyo TEXT NOT NULL, seq INTEGER NOT NULL, origen TEXT NOT NULL, tipo TEXT NOT NULL, texto TEXT NOT NULL, propuestasJson TEXT NOT NULL, ts INTEGER NOT NULL, enviado INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_duenyo ON chat (duenyo)")
            }
        }

        val MIGRACION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { db.execSQL("ALTER TABLE tasks ADD COLUMN detalle TEXT NOT NULL DEFAULT ''") }
        }

        @Volatile private var inst: AppDb? = null
        fun get(c: Context): AppDb = inst ?: synchronized(this) {
            inst ?: run {
                System.loadLibrary("sqlcipher")
                // SQLCipher: la base está cifrada con una clave guardada en EncryptedSharedPreferences (Keystore).
                Room.databaseBuilder(c.applicationContext, AppDb::class.java, "acompanante_enc.db")
                    .openHelperFactory(SupportOpenHelperFactory(Secure.dbKey(c.applicationContext)))
                    .addMigrations(MIGRACION_3_4, MIGRACION_4_5)
                    .fallbackToDestructiveMigration()
                    .build()
            }.also { inst = it }
        }
    }
}


package com.sebas.acompanante

import android.content.Context
import com.sebas.acompanante.data.*

/** Solo debug (adb: --ez seed true): datos ficticios para capturas. */
object DebugSeed {
    suspend fun run(c: Context) {
        val db = AppDb.get(c)
        db.replaceAll(
            listOf(PlaceEntity("s1", "Casa de papá", "casa de papá|casa papa", "Papá", "p1", "+34600000001", 40.4168, -3.7038, tipo = "otro"),
                PlaceEntity("s2", "Mercadona", "super", "", "", "", 40.4200, -3.7000, tipo = "super"),
                PlaceEntity("s3", "Casa", "", "", "", "", 40.4300, -3.6900, tipo = "casa", avisaPareja = true)),
            listOf(TaskEntity("t1", "Llevar a papá las gafas", idSitio = "s1"), TaskEntity("t2", "Comprar leche y pan", idSitio = "s2")),
            listOf(ListEntity("l1", "s2", "Compra", """[{"id":"a","texto":"Leche","hecho":false},{"id":"b","texto":"Pan","hecho":true}]""")))
        val v = db.visits(); val now = System.currentTimeMillis()
        for (w in 1..3) v.insert(VisitEntity(sitioId = "s1", ts = now - w * 7L * 86400_000L))
    }
}

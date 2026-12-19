package com.example.scanner.data.source

import android.util.Log
import com.example.scanner.BuildConfig
import com.example.scanner.data.model.Article
import com.example.scanner.data.model.BookingReason
import com.example.scanner.data.model.Employee
import com.example.scanner.data.model.Material
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.model.Warehouse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Timestamp
import javax.inject.Inject

class DatabaseConnectorImpl @Inject constructor() : DatabaseConnector {

    // jtds is very old, but works. the modern jdbc driver for mssql doesn't work
    private val dbUrl = BuildConfig.DB_URL
    private val user = BuildConfig.DB_USER
    private val password = BuildConfig.DB_PASSWORD

    init {        // Explicitly load the driver
        try {
            Class.forName("net.sourceforge.jtds.jdbc.Driver")
        } catch (e: Exception) {
            Log.e("DatabaseConnector", "Error loading JDBC driver: ${e.message}")
        }
    }

    private suspend fun <T> executeSelect(query: String, mapper: (ResultSet) -> T): List<T> = withContext(Dispatchers.IO) {
        val resultList = mutableListOf<T>()
        try {
            DriverManager.getConnection(dbUrl, user, password).use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(query).use { resultSet ->
                        while (resultSet.next()) {
                            resultList.add(mapper(resultSet))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("DatabaseConnector", "Error executing query: $query", e)
            // Rethrow so the sync fails and the existing cache is kept,
            // instead of replacing it with an empty result.
            throw e
        }
        return@withContext resultList
    }

    /**
     * Legacy path: inserts straight into ERP_WaWi_Scans_New, same columns and values as
     * before. All items of a process go in one transaction (no partial submissions).
     * [submissionId] is not used here - the table has no column for it.
     */
    override suspend fun submitScans(
        submissionId: String,
        items: List<ScannedItem>,
        employeeId: String
    ): SubmitResult = withContext(Dispatchers.IO) {
        val sql = """
            INSERT INTO ERP_WaWi_Scans_New (
                ArtikelNr, MaterialNr, Typ, PersonalNr, LagerID, BuchungsgrundID,
                Charge, MHD, Menge, Inhaltsmenge, GebuchtAm, Timestamp, SyncTimestamp
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?)
        """.trimIndent()

        try {
            DriverManager.getConnection(dbUrl, user, password).use { connection ->
                connection.autoCommit = false
                try {
                    val now = Timestamp(System.currentTimeMillis())
                    connection.prepareStatement(sql).use { statement ->
                        for (item in items) {
                            statement.setString(1, item.articleId)
                            statement.setString(2, item.materialId)
                            statement.setString(3, if (item.articleId != null) "Article" else "Material")
                            statement.setString(4, employeeId)
                            statement.setString(5, item.warehouseId)
                            statement.setString(6, item.bookingReasonId)
                            statement.setString(7, item.batchNumber)
                            statement.setTimestamp(8, item.bestBeforeDate?.let { Timestamp(it.time) })
                            statement.setInt(9, item.quantity)
                            statement.setTimestamp(10, Timestamp(item.scannedAt.time))
                            statement.setTimestamp(11, now)
                            statement.addBatch()
                        }
                        statement.executeBatch()
                    }
                    connection.commit()
                } catch (e: Exception) {
                    connection.rollback()
                    throw e
                }
            }
        } catch (e: Exception) {
            Log.e("DatabaseConnector", "Error inserting ${items.size} scans", e)
            throw Exception("Fehler beim Einfügen in Datenbank: ${e.message}", e)
        }
        SubmitResult(count = items.size, alreadyAccepted = false)
    }

    override suspend fun fetchWarehouses(): List<Warehouse> {
        val query = "SELECT LagerId, Lagerbezeichnung FROM WarenwirtschaftLagerstammdaten where Aktiv = 1"
        return executeSelect(query) { rs ->
            Warehouse(
                warehouseId = rs.getString("LagerId") ?: "",
                name = rs.getString("Lagerbezeichnung") ?: ""
            )
        }
    }

    override suspend fun fetchBookingReasons(): List<BookingReason> {
        val query = "SELECT ERP_WaWi_Buchungsgrund.id, ERP_WaWi_Buchungsgrund.Name, ERP_WaWi_Typ.Name AS Typ, ERP_WaWi_Bewegungsart.Name AS Bewegung " +
                "FROM ERP_WaWi_Buchungsgrund " +
                "JOIN ERP_WaWi_Typ ON ERP_WaWi_Buchungsgrund.TypId = ERP_WaWi_Typ.Id " +
                "JOIN ERP_WaWi_Bewegungsart ON ERP_WaWi_Bewegungsart.Id = ERP_WaWi_Buchungsgrund.BewegungsartId"

        return executeSelect(query) { rs ->
            BookingReason(
                bookingReasonId = rs.getString("id") ?: "",
                reason = rs.getString("Name") ?: "",
                type = rs.getString("Typ") ?: "Unknown",
                movementType = rs.getString("Bewegung") ?: "Unknown"
            )
        }
    }

    override suspend fun fetchArticles(): List<Article> {
        val query = "SELECT ArtikelNr, Artikel, EAN FROM Artikel WHERE vorhanden = 1"
        return executeSelect(query) { rs ->
            Article(
                articleId = rs.getString("ArtikelNr") ?: "",
                name = rs.getString("Artikel") ?: "",
                ean = rs.getString("EAN")
            )
        }
    }

    override suspend fun fetchMaterials(): List<Material> {
        val query = "SELECT MaterialNr, Materialbezeichnung, EAN FROM Materialtabelle"
        return executeSelect(query) { rs ->
            Material(
                materialId = rs.getString("MaterialNr") ?: "",
                name = rs.getString("Materialbezeichnung") ?: "",
                ean = rs.getString("EAN")
            )
        }
    }

    override suspend fun fetchEmployees(): List<Employee> {
        val query = "SELECT PersonalNr, HemmePersonalNr, (Vorname + ' ' + Nachname) AS Name FROM Personal WHERE HemmePersonalNr IS NOT NULL"
        return executeSelect(query) { rs ->
            Employee(
                employeeId = rs.getString("PersonalNr") ?: "",
                employeeLoginNumber = rs.getString("HemmePersonalNr") ?: "",
                name = rs.getString("Name") ?: ""
            )
        }
    }
}

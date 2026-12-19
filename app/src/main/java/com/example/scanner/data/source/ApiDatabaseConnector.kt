package com.example.scanner.data.source

import android.util.Log
import com.example.scanner.data.model.Article
import com.example.scanner.data.model.BookingReason
import com.example.scanner.data.model.Employee
import com.example.scanner.data.model.Material
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.model.Warehouse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Talks to the online ERP (`api/scanner` in acontus-web-erp), authenticated with the
 * device key from [ConnectionSettings] in the `X-Scanner-Schluessel` header.
 *
 * - `GET  api/scanner/stammdaten` - all master data in one response
 * - `POST api/scanner/scans`      - one scan process, all or nothing, idempotent per `lieferungId`
 */
@Singleton
class ApiDatabaseConnector @Inject constructor(
    private val settings: ConnectionSettings
) : DatabaseConnector {

    override suspend fun fetchMasterData(): MasterData = withContext(Dispatchers.IO) {
        val json = JSONObject(request("GET", "api/scanner/stammdaten"))

        MasterData(
            warehouses = json.getJSONArray("lager").map {
                Warehouse(warehouseId = it.getInt("id").toString(), name = it.optString("name"))
            },
            bookingReasons = json.getJSONArray("buchungsgruende").map {
                BookingReason(
                    bookingReasonId = it.getInt("id").toString(),
                    reason = it.optString("name"),
                    type = it.optString("typ", "Unknown"),
                    movementType = it.optString("bewegungsart", "Unknown")
                )
            },
            articles = json.getJSONArray("artikel").map {
                Article(articleId = it.getInt("nr").toString(), name = it.optString("name"), ean = it.optStringOrNull("ean"))
            },
            materials = json.getJSONArray("materialien").map {
                Material(materialId = it.getInt("nr").toString(), name = it.optString("name"), ean = it.optStringOrNull("ean"))
            },
            employees = json.getJSONArray("mitarbeiter").map {
                Employee(
                    employeeId = it.getInt("personalNr").toString(),
                    employeeLoginNumber = it.optString("loginNr"),
                    name = it.optString("name")
                )
            }
        )
    }

    override suspend fun fetchWarehouses(): List<Warehouse> = fetchMasterData().warehouses
    override suspend fun fetchBookingReasons(): List<BookingReason> = fetchMasterData().bookingReasons
    override suspend fun fetchArticles(): List<Article> = fetchMasterData().articles
    override suspend fun fetchMaterials(): List<Material> = fetchMasterData().materials
    override suspend fun fetchEmployees(): List<Employee> = fetchMasterData().employees

    override suspend fun submitScans(
        submissionId: String,
        items: List<ScannedItem>,
        employeeId: String
    ): SubmitResult = withContext(Dispatchers.IO) {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT)
        val scans = JSONArray()

        for (item in items) {
            scans.put(JSONObject().apply {
                put("artikelNr", item.articleId?.toIntOrThrow("Artikel") ?: JSONObject.NULL)
                put("materialNr", item.materialId?.toIntOrThrow("Material") ?: JSONObject.NULL)
                put("personalNr", employeeId.toIntOrThrow("Personal"))
                put("lagerId", item.warehouseId.toIntOrThrow("Lager"))
                put("buchungsgrundId", item.bookingReasonId.toIntOrThrow("Buchungsgrund"))
                put("charge", item.batchNumber ?: JSONObject.NULL)
                put("mhd", item.bestBeforeDate?.let { dateFormat.format(it) } ?: JSONObject.NULL)
                put("menge", item.quantity)
                put("inhaltsmenge", JSONObject.NULL)
                put("gescanntAm", dateFormat.format(item.scannedAt))
            })
        }

        val body = JSONObject()
            .put("lieferungId", submissionId)
            .put("scans", scans)

        val response = JSONObject(request("POST", "api/scanner/scans", body.toString()))
        SubmitResult(
            count = response.optInt("anzahl", items.size),
            alreadyAccepted = response.optBoolean("bereitsAngenommen", false)
        )
    }

    /** Executes a request and returns the response body, or throws with a German message for the UI. */
    private fun request(method: String, path: String, body: String? = null): String {
        val config = settings.current
        if (!config.isApiConfigured) {
            throw IOException("ERP-API ist nicht eingerichtet (Server-Adresse und Geräteschlüssel in den Einstellungen).")
        }

        val connection = URL("${config.apiBaseUrl}/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty(DEVICE_KEY_HEADER, config.deviceKey)

            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val status = connection.responseCode
            if (status in 200..299) {
                return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }

            val errorBody = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            val serverMessage = errorBody
                ?.let { runCatching { JSONObject(it).optString("error") }.getOrNull() }
                ?.takeIf { it.isNotBlank() }

            Log.e(TAG, "$method $path failed with HTTP $status: $errorBody")

            throw IOException(
                when {
                    status == 401 -> "Geräteschlüssel ungültig oder widerrufen."
                    serverMessage != null -> serverMessage
                    else -> "ERP-Server antwortet mit Fehler $status."
                }
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun String.toIntOrThrow(what: String): Int =
        toIntOrNull() ?: throw IOException("$what-Nummer \"$this\" ist keine Zahl.")

    private fun <T> JSONArray.map(transform: (JSONObject) -> T): List<T> =
        (0 until length()).map { transform(getJSONObject(it)) }

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

    private companion object {
        const val TAG = "ApiDatabaseConnector"
        const val DEVICE_KEY_HEADER = "X-Scanner-Schluessel"
    }
}

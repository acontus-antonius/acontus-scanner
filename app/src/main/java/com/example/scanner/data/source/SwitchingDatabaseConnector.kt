package com.example.scanner.data.source

import com.example.scanner.data.model.Article
import com.example.scanner.data.model.BookingReason
import com.example.scanner.data.model.Employee
import com.example.scanner.data.model.Material
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.model.Warehouse
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [DatabaseConnector] the app uses. Delegates every call to the legacy JDBC path or
 * to the ERP API, depending on the current [ConnectionSettings]. Switching takes effect
 * on the next call - no restart needed.
 */
@Singleton
class SwitchingDatabaseConnector @Inject constructor(
    private val settings: ConnectionSettings,
    private val direct: DatabaseConnectorImpl,
    private val api: ApiDatabaseConnector
) : DatabaseConnector {

    private val active: DatabaseConnector
        get() = when (settings.current.mode) {
            ConnectionMode.DIRECT_DB -> direct
            ConnectionMode.API -> api
        }

    override suspend fun fetchWarehouses(): List<Warehouse> = active.fetchWarehouses()
    override suspend fun fetchBookingReasons(): List<BookingReason> = active.fetchBookingReasons()
    override suspend fun fetchArticles(): List<Article> = active.fetchArticles()
    override suspend fun fetchMaterials(): List<Material> = active.fetchMaterials()
    override suspend fun fetchEmployees(): List<Employee> = active.fetchEmployees()
    override suspend fun fetchMasterData(): MasterData = active.fetchMasterData()

    override suspend fun submitScans(
        submissionId: String,
        items: List<ScannedItem>,
        employeeId: String
    ): SubmitResult = active.submitScans(submissionId, items, employeeId)
}

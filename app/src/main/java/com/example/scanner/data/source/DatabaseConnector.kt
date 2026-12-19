package com.example.scanner.data.source

import com.example.scanner.data.model.Article
import com.example.scanner.data.model.BookingReason
import com.example.scanner.data.model.Employee
import com.example.scanner.data.model.Material
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.model.Warehouse

/**
 * Access to the ERP - either directly via JDBC ([DatabaseConnectorImpl]) or via the
 * ERP API ([ApiDatabaseConnector]). [SwitchingDatabaseConnector] picks one per call
 * based on [ConnectionSettings].
 */
interface DatabaseConnector {
    suspend fun fetchWarehouses(): List<Warehouse>
    suspend fun fetchBookingReasons(): List<BookingReason>
    suspend fun fetchArticles(): List<Article>
    suspend fun fetchMaterials(): List<Material>
    suspend fun fetchEmployees(): List<Employee>

    /** All master data at once. The API overrides this to fetch it in a single request. */
    suspend fun fetchMasterData(): MasterData = MasterData(
        warehouses = fetchWarehouses(),
        bookingReasons = fetchBookingReasons(),
        articles = fetchArticles(),
        materials = fetchMaterials(),
        employees = fetchEmployees()
    )

    /**
     * Submits all items of one scan process at once - all or nothing.
     *
     * @param submissionId stable per process, reused on retries, so the API can
     *   recognise a repeated delivery and not book it twice.
     * @throws Exception if nothing was stored.
     */
    suspend fun submitScans(
        submissionId: String,
        items: List<ScannedItem>,
        employeeId: String
    ): SubmitResult
}

data class MasterData(
    val warehouses: List<Warehouse>,
    val bookingReasons: List<BookingReason>,
    val articles: List<Article>,
    val materials: List<Material>,
    val employees: List<Employee>
)

/**
 * @param count number of scans the ERP holds for this submission.
 * @param alreadyAccepted the ERP had received this submission before (a retry).
 */
data class SubmitResult(val count: Int, val alreadyAccepted: Boolean)

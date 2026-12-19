package com.example.scanner.data.repository

import android.content.Context
import androidx.core.content.edit
import com.example.scanner.data.model.ScanProcess
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.source.DatabaseConnector
import com.example.scanner.data.source.SubmitResult
import java.util.UUID

/**
 * Repository for submitting scan processes to the ERP.
 */
class SyncRepository(
    private val databaseConnector: DatabaseConnector,
    context: Context
) {
    /**
     * Submission ids per local process. Kept in SharedPreferences rather than in Room:
     * the Room database uses destructive migrations, and a schema change would wipe
     * unsent scans.
     */
    private val submissionIds = context.getSharedPreferences("scan_submissions", Context.MODE_PRIVATE)

    /**
     * Submits all items of a process at once - all or nothing.
     *
     * The same submission id is reused until the process was accepted, so a retry after a
     * lost response is recognised by the ERP API and not booked twice.
     *
     * @throws Exception if the ERP did not store the process.
     */
    suspend fun submitProcess(
        process: ScanProcess,
        items: List<ScannedItem>
    ): SubmitResult {
        val submissionId = submissionIdFor(process)
        val result = databaseConnector.submitScans(submissionId, items, process.employeeId)

        // A retry of a submission the ERP already has, but with a different number of
        // entries: the process was changed after the first attempt. Don't drop the local
        // data silently - the user has to check what is in the ERP.
        if (result.alreadyAccepted && result.count != items.size) {
            throw Exception(
                "Dieser Vorgang wurde bereits mit ${result.count} Einträgen übertragen, " +
                    "lokal sind es jetzt ${items.size}. Bitte in der Scanliste im ERP prüfen."
            )
        }

        return result
    }

    /** Call whenever the process is deleted locally (submitted or discarded). */
    fun forgetSubmission(process: ScanProcess) {
        submissionIds.edit { remove(keyFor(process)) }
    }

    /**
     * Keyed by id AND creation time: local ids start again at 1 after the Room database
     * was recreated, and a new process must never inherit an old submission id.
     */
    private fun keyFor(process: ScanProcess) = "${process.id}_${process.createdAt.time}"

    private fun submissionIdFor(process: ScanProcess): String {
        val key = keyFor(process)
        submissionIds.getString(key, null)?.let { return it }

        val id = UUID.randomUUID().toString()
        submissionIds.edit(commit = true) { putString(key, id) }
        return id
    }

    /**
     * Kept for the settings screen; there are no offline logs anymore.
     */
    suspend fun uploadOfflineLogs(): Int {
        return 0
    }
}

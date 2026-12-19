package com.example.scanner.ui.scanning

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.scanner.data.local.dao.ArticleDao
import com.example.scanner.data.local.dao.BookingReasonDao
import com.example.scanner.data.local.dao.MaterialDao
import com.example.scanner.data.local.dao.WarehouseDao
import com.example.scanner.data.model.BookingReason
import com.example.scanner.data.model.ScanProcess
import com.example.scanner.data.model.ScannedItem
import com.example.scanner.data.model.SearchResult
import com.example.scanner.data.model.Warehouse
import com.example.scanner.data.repository.ScanRepository
import com.example.scanner.data.repository.SyncRepository
import com.example.scanner.domain.SearchItemsUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ScanningViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val scanRepository: ScanRepository,
    private val syncRepository: SyncRepository,
    private val warehouseDao: WarehouseDao,
    private val bookingReasonDao: BookingReasonDao,
    private val articleDao: ArticleDao,
    private val materialDao: MaterialDao,
    private val searchItemsUseCase: SearchItemsUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<ScanningUiState>(ScanningUiState.Loading)
    val uiState: StateFlow<ScanningUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var lastUpdatedItemId: Long? = null
    private var lastProcessedItemId: Long? = null
    private val mhdFormatter = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY)

    var isSearchFieldFocused: Boolean = false

    init {
        savedStateHandle.getStateFlow("processId", 0L)
            .onEach { processId ->
                loadActiveProcess(processId)
            }
            .launchIn(viewModelScope)
    }

    fun onSearchQueryChanged(query: String) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(searchQuery = query)
            
            searchJob?.cancel()
            searchJob = viewModelScope.launch {
                delay(300) // Debounce
                
                val typeFilter = currentState.activeBookingReason?.type ?: currentState.processBookingReason.type
                val results = searchItemsUseCase(query, typeFilter)
                
                val newState = _uiState.value
                if (newState is ScanningUiState.Success) {
                    _uiState.value = newState.copy(searchResults = results)
                }
            }
        }
    }

    fun onSearchResultSelected(result: SearchResult) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(
                showQuantityDialog = true,
                selectedSearchResult = result,
                editingItem = null
            )
        }
    }

    fun onEditItemClicked(item: ScannedItemUi) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            if (currentState.isMultiSelectMode) {
                toggleSelection(item.id)
            } else {
                _uiState.value = currentState.copy(
                    showQuantityDialog = true,
                    editingItem = item,
                    selectedSearchResult = null
                )
            }
        }
    }

    fun onItemLongClicked(item: ScannedItemUi) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            if (!currentState.isMultiSelectMode) {
                _uiState.value = currentState.copy(
                    isMultiSelectMode = true,
                    selectedItemIds = setOf(item.id)
                )
            } else {
                toggleSelection(item.id)
            }
        }
    }

    fun onExternalBarcodeScanned(barcode: String) {
        if (isSearchFieldFocused) {
            onSearchQueryChanged(barcode)
        } else {
            processDirectScan(barcode)
        }
    }

    private fun processDirectScan(barcode: String) {
        viewModelScope.launch {
            val currentState = _uiState.value as? ScanningUiState.Success ?: return@launch

            val article = articleDao.getArticleByEan(barcode)
            val material = materialDao.getMaterialByEan(barcode)

            if (article == null && material == null) {
                Log.w("Scanner", "Kein Artikel oder Material gefunden für EAN: $barcode")
                _uiState.value = currentState.copy(scanError = "Kein Artikel oder Material gefunden für EAN: $barcode")
                return@launch
            }

            if (material != null) {
                val materialId = material.materialId
                val finalMhd = currentState.activeBestBeforeDate

                val existingItem = currentState.rawScannedItems.find {
                    it.materialId == materialId &&
                    it.warehouseId == (currentState.activeWarehouse?.warehouseId ?: currentState.processWarehouse.warehouseId) &&
                    it.bookingReasonId == (currentState.activeBookingReason?.bookingReasonId ?: currentState.processBookingReason.bookingReasonId) &&
                    it.batchNumber == currentState.activeBatchNumber &&
                    it.bestBeforeDate == finalMhd
                }

                if (existingItem != null) {
                    val updatedItem = existingItem.copy(quantity = existingItem.quantity + 1)
                    scanRepository.updateScannedItem(updatedItem)
                    lastUpdatedItemId = updatedItem.id
                    lastProcessedItemId = updatedItem.id
                } else {
                    val newItem = ScannedItem(
                        id = 0,
                        scanProcessId = currentState.process.id,
                        articleId = null,
                        materialId = materialId,
                        quantity = 1,
                        warehouseId = currentState.activeWarehouse?.warehouseId ?: currentState.processWarehouse.warehouseId,
                        bookingReasonId = currentState.activeBookingReason?.bookingReasonId ?: currentState.processBookingReason.bookingReasonId,
                        batchNumber = currentState.activeBatchNumber,
                        bestBeforeDate = finalMhd,
                        scannedAt = Date()
                    )
                    val newId = scanRepository.addScannedItem(newItem)
                    lastUpdatedItemId = newId
                    lastProcessedItemId = newId
                }
                loadActiveProcess(currentState.process.id)
            } else if (article != null) {
                val articleId = article.articleId
                val lastItem = currentState.rawScannedItems.find { it.id == lastProcessedItemId }

                if (lastItem != null && lastItem.articleId == articleId) {
                    // Same article as before, just increment
                    val updatedItem = lastItem.copy(quantity = lastItem.quantity + 1)
                    scanRepository.updateScannedItem(updatedItem)
                    lastUpdatedItemId = updatedItem.id
                    lastProcessedItemId = updatedItem.id
                    loadActiveProcess(currentState.process.id)
                } else {
                    // Different article, show dialog
                    _uiState.value = currentState.copy(
                        showQuantityDialog = true,
                        selectedSearchResult = SearchResult.ArticleResult(article),
                        editingItem = null
                    )
                }
            }
        }
    }

    private fun toggleSelection(itemId: Long) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            val newSelection = currentState.selectedItemIds.toMutableSet()
            if (newSelection.contains(itemId)) {
                newSelection.remove(itemId)
            } else {
                newSelection.add(itemId)
            }
            
            if (newSelection.isEmpty()) {
                _uiState.value = currentState.copy(
                    isMultiSelectMode = false,
                    selectedItemIds = emptySet()
                )
            } else {
                _uiState.value = currentState.copy(selectedItemIds = newSelection)
            }
        }
    }

    fun onClearSelection() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(
                isMultiSelectMode = false,
                selectedItemIds = emptySet()
            )
        }
    }

    fun onDeleteSelectedItems() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            viewModelScope.launch {
                val itemsToDelete = currentState.rawScannedItems.filter { currentState.selectedItemIds.contains(it.id) }
                scanRepository.deleteScannedItems(itemsToDelete)
                onClearSelection()
                loadActiveProcess(currentState.process.id)
            }
        }
    }

    fun onBulkEditItemsClicked() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(showBulkEditDialog = true)
        }
    }

    fun onBulkEditDialogDismissed() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(showBulkEditDialog = false)
        }
    }

    fun onBulkEditConfirmed(
        warehouse: Warehouse?,
        bookingReason: BookingReason?,
        batchNumber: String?,
        bestBeforeDate: Date?
    ) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            viewModelScope.launch {
                val itemsToUpdate = currentState.rawScannedItems.filter { currentState.selectedItemIds.contains(it.id) }
                
                val updatedItems = itemsToUpdate.map { item ->
                    item.copy(
                        warehouseId = warehouse?.warehouseId ?: item.warehouseId,
                        bookingReasonId = bookingReason?.bookingReasonId ?: item.bookingReasonId,
                        batchNumber = batchNumber, 
                        bestBeforeDate = bestBeforeDate 
                    )
                }
                
                // Batch update
                for (item in updatedItems) {
                    scanRepository.updateScannedItem(item)
                }
                
                onClearSelection()
                onBulkEditDialogDismissed()
                loadActiveProcess(currentState.process.id)
            }
        }
    }

    fun onDeleteItemClicked(item: ScannedItemUi) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            viewModelScope.launch {
                val itemToDelete = currentState.rawScannedItems.find { it.id == item.id }
                if (itemToDelete != null) {
                    scanRepository.deleteScannedItems(listOf(itemToDelete))
                    loadActiveProcess(currentState.process.id)
                }
            }
        }
    }

    fun onQuantityDialogDismissed() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(
                showQuantityDialog = false,
                selectedSearchResult = null,
                editingItem = null
            )
        }
    }

    fun onQuantityConfirmed(quantity: Int, mhd: Date?) {
        val currentState = _uiState.value as? ScanningUiState.Success ?: return

        viewModelScope.launch {
            if (currentState.editingItem != null) {
                // Editing existing item
                val isMaterial = currentState.editingItem.itemType == "Material"
                val finalMhd = if (isMaterial) currentState.editingItem.bestBeforeDateObj else mhd

                val existingItem = currentState.rawScannedItems.find { it.id == currentState.editingItem.id }
                if (existingItem != null) {
                    val updatedItem = existingItem.copy(
                        quantity = quantity,
                        bestBeforeDate = finalMhd
                    )
                    scanRepository.updateScannedItem(updatedItem)
                    lastUpdatedItemId = updatedItem.id
                    lastProcessedItemId = updatedItem.id
                }

                if (!isMaterial) {
                    setActiveBestBeforeDate(finalMhd)
                }
            } else if (currentState.selectedSearchResult != null) {
                val result = currentState.selectedSearchResult
                val (articleId, materialId) = when(result) {
                    is SearchResult.ArticleResult -> result.article.articleId to null
                    is SearchResult.MaterialResult -> null to result.material.materialId
                }

                val isMaterial = materialId != null
                val finalMhd = if (isMaterial) currentState.activeBestBeforeDate else mhd

                val existingItem = currentState.rawScannedItems.find { 
                    it.articleId == articleId &&
                    it.materialId == materialId &&
                    it.warehouseId == (currentState.activeWarehouse?.warehouseId ?: currentState.processWarehouse.warehouseId) &&
                    it.bookingReasonId == (currentState.activeBookingReason?.bookingReasonId ?: currentState.processBookingReason.bookingReasonId) &&
                    it.batchNumber == currentState.activeBatchNumber &&
                    it.bestBeforeDate == finalMhd
                }

                if (existingItem != null) {
                    val updatedItem = existingItem.copy(quantity = existingItem.quantity + quantity)
                    scanRepository.updateScannedItem(updatedItem)
                    lastUpdatedItemId = updatedItem.id
                    lastProcessedItemId = updatedItem.id
                } else {
                    val newItem = ScannedItem(
                        id = 0,
                        scanProcessId = currentState.process.id,
                        articleId = articleId,
                        materialId = materialId,
                        quantity = quantity,
                        warehouseId = currentState.activeWarehouse?.warehouseId ?: currentState.processWarehouse.warehouseId,
                        bookingReasonId = currentState.activeBookingReason?.bookingReasonId ?: currentState.processBookingReason.bookingReasonId,
                        batchNumber = currentState.activeBatchNumber,
                        bestBeforeDate = finalMhd,
                        scannedAt = Date()
                    )
                    val newId = scanRepository.addScannedItem(newItem)
                    lastUpdatedItemId = newId
                    lastProcessedItemId = newId
                }

                if (!isMaterial) {
                    setActiveBestBeforeDate(finalMhd)
                }
            }
            
            loadActiveProcess(currentState.process.id)
        }
        
        _uiState.value = currentState.copy(
            showQuantityDialog = false,
            selectedSearchResult = null,
            editingItem = null,
            searchQuery = "",
            searchResults = emptyList()
        )
    }

    fun loadActiveProcess(processId: Long) {
        viewModelScope.launch {
            _uiState.value = ScanningUiState.Loading
            try {
                if (processId == 0L) {
                    _uiState.value = ScanningUiState.NoProcess()
                    return@launch
                }
                val process = scanRepository.getProcessById(processId)
                if (process == null) {
                    _uiState.value = ScanningUiState.NoProcess()
                    return@launch
                }
                loadScanData(process)
            } catch (e: Exception) {
                Log.e("ScanningViewModel", "Failed to load active process", e)
                _uiState.value = ScanningUiState.Error("Fehler beim Laden des Prozesses: ${e.message}")
            }
        }
    }

    private suspend fun loadScanData(process: ScanProcess) {
        val warehouse = warehouseDao.getById(process.warehouseId)
        val bookingReason = bookingReasonDao.getById(process.bookingReasonId)

        if (warehouse == null || bookingReason == null) {
            _uiState.value = ScanningUiState.NoProcess()
            return
        }

        val allWarehouses = warehouseDao.getAll()
        val allBookingReasons = bookingReasonDao.getAll()
        val rawScannedItems = scanRepository.getScannedItemsForProcess(process.id)
        val uiItems = mapToUiModels(rawScannedItems, allWarehouses, allBookingReasons)

        val previousState = _uiState.value as? ScanningUiState.Success

        _uiState.value = ScanningUiState.Success(
            process = process,
            processWarehouse = warehouse,
            processBookingReason = bookingReason,
            rawScannedItems = rawScannedItems,
            scannedItemsUi = uiItems,
            allWarehouses = allWarehouses,
            allBookingReasons = allBookingReasons,
            activeWarehouse = previousState?.activeWarehouse ?: warehouse,
            activeBookingReason = previousState?.activeBookingReason ?: bookingReason,
            activeBestBeforeDate = previousState?.activeBestBeforeDate ?: process.bestBeforeDate,
            activeBatchNumber = previousState?.activeBatchNumber ?: process.batchNumber,
            searchQuery = "",
            searchResults = emptyList(),
            showQuantityDialog = false,
            selectedSearchResult = null,
            editingItem = null,
            lastScannedItemId = lastUpdatedItemId,
            isMultiSelectMode = previousState?.isMultiSelectMode ?: false,
            selectedItemIds = previousState?.selectedItemIds ?: emptySet(),
            isSubmitting = false,
            submitError = null,
            scanError = null,
            showBulkEditDialog = false
        )
        
        if (lastUpdatedItemId != null) {
            delay(2000)
            val currentState = _uiState.value
            if (currentState is ScanningUiState.Success) {
                _uiState.value = currentState.copy(lastScannedItemId = null)
            }
            lastUpdatedItemId = null
        }
    }

    private suspend fun mapToUiModels(
        items: List<ScannedItem>,
        warehouses: List<Warehouse>,
        bookingReasons: List<BookingReason>
    ): List<ScannedItemUi> {
        val warehouseMap = warehouses.associateBy { it.warehouseId }
        val reasonMap = bookingReasons.associateBy { it.bookingReasonId }

        return items.map { item ->
            val (name, type, idString) = if (item.articleId != null) {
                val article = articleDao.getArticleById(item.articleId)
                Triple(article?.name ?: "Unbekannter Artikel", "Artikel", item.articleId)
            } else if (item.materialId != null) {
                val material = materialDao.getMaterialById(item.materialId)
                Triple(material?.name ?: "Unbekannter Material", "Material", item.materialId)
            } else {
                Triple("Unbekannt", "Unbekannt", "")
            }
            
            val whName = warehouseMap[item.warehouseId]?.name ?: item.warehouseId
            val reason = reasonMap[item.bookingReasonId]
            val reasonName = reason?.reason ?: item.bookingReasonId
            val movementType = reason?.movementType ?: "Unbekannt"
            val mhd = item.bestBeforeDate?.let { mhdFormatter.format(it) }

            ScannedItemUi(
                id = item.id,
                itemId = idString,
                itemName = name,
                itemType = type,
                quantity = item.quantity,
                scannedAt = item.scannedAt,
                warehouseName = whName,
                bookingReasonName = reasonName,
                movementType = movementType,
                batchNumber = item.batchNumber,
                bestBeforeDate = mhd,
                bestBeforeDateObj = item.bestBeforeDate
            )
        }
    }

    fun cancelProcess() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            viewModelScope.launch {
                scanRepository.deleteProcess(currentState.process)
                syncRepository.forgetSubmission(currentState.process)
                _uiState.value = ScanningUiState.NoProcess()
            }
        }
    }

    fun clearSubmitError() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(submitError = null)
        }
    }

    fun clearScanError() {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(scanError = null)
        }
    }

    fun submitProcess() {
        val currentState = _uiState.value as? ScanningUiState.Success ?: return

        viewModelScope.launch {
            _uiState.value = currentState.copy(isSubmitting = true, submitError = null)
            
            try {
                // Submit the whole process at once - all or nothing. On failure nothing is
                // deleted locally and the user can simply retry.
                val itemsToSubmit = currentState.rawScannedItems.toList()
                val result = syncRepository.submitProcess(currentState.process, itemsToSubmit)

                scanRepository.deleteProcess(currentState.process)
                syncRepository.forgetSubmission(currentState.process)
                _uiState.value = ScanningUiState.NoProcess(
                    if (result.alreadyAccepted) "Daten waren bereits übertragen."
                    else "Daten erfolgreich gesendet!"
                )
                
            } catch (e: Exception) {
                Log.e("ScanningViewModel", "Error submitting process", e)
                
                // Reload remaining items
                val process = scanRepository.getProcessById(currentState.process.id)
                if (process != null) {
                    loadScanData(process)
                    
                    // Restore error message
                    val refreshedState = _uiState.value
                    if (refreshedState is ScanningUiState.Success) {
                        _uiState.value = refreshedState.copy(
                            isSubmitting = false,
                            submitError = "Fehler beim Senden: ${e.localizedMessage ?: e.message}"
                        )
                    }
                } else {
                    _uiState.value = ScanningUiState.Error("Prozess nicht mehr gefunden: ${e.message}")
                }
            }
        }
    }

    private fun saveConfigurationChanges() {
        viewModelScope.launch {
            val currentState = _uiState.value
            if (currentState is ScanningUiState.Success) {
                val updatedProcess = currentState.process.copy(
                    warehouseId = currentState.activeWarehouse?.warehouseId ?: currentState.process.warehouseId,
                    bookingReasonId = currentState.activeBookingReason?.bookingReasonId ?: currentState.process.bookingReasonId,
                    batchNumber = currentState.activeBatchNumber,
                    bestBeforeDate = currentState.activeBestBeforeDate
                )
                scanRepository.updateProcess(updatedProcess)
            }
        }
    }

    fun setActiveWarehouse(warehouse: Warehouse?) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(activeWarehouse = warehouse)
            saveConfigurationChanges()
        }
    }

    fun setActiveBookingReason(bookingReason: BookingReason?) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(activeBookingReason = bookingReason)
            saveConfigurationChanges()
        }
    }

    fun setActiveBestBeforeDate(date: Date?) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            _uiState.value = currentState.copy(activeBestBeforeDate = date)
            saveConfigurationChanges()
        }
    }

    fun setActiveBatchNumber(batchNumber: String?) {
        val currentState = _uiState.value
        if (currentState is ScanningUiState.Success) {
            val finalBatchNumber = batchNumber?.takeIf { it.isNotBlank() }
            _uiState.value = currentState.copy(activeBatchNumber = finalBatchNumber)
            saveConfigurationChanges()
        }
    }
}

sealed interface ScanningUiState {
    object Loading : ScanningUiState
    data class NoProcess(val successMessage: String? = null) : ScanningUiState
    data class Success(
        val process: ScanProcess,
        val processWarehouse: Warehouse,
        val processBookingReason: BookingReason,
        val rawScannedItems: List<ScannedItem>,
        val scannedItemsUi: List<ScannedItemUi>,
        val allWarehouses: List<Warehouse>,
        val allBookingReasons: List<BookingReason>,
        val activeWarehouse: Warehouse?,
        val activeBookingReason: BookingReason?,
        val activeBestBeforeDate: Date?,
        val activeBatchNumber: String?,
        val searchQuery: String = "",
        val searchResults: List<SearchResult> = emptyList(),
        val showQuantityDialog: Boolean = false,
        val selectedSearchResult: SearchResult? = null,
        val editingItem: ScannedItemUi? = null,
        val lastScannedItemId: Long? = null,
        // Multi-select state
        val isMultiSelectMode: Boolean = false,
        val selectedItemIds: Set<Long> = emptySet(),
        val showBulkEditDialog: Boolean = false,
        // Submission state
        val isSubmitting: Boolean = false,
        val submitError: String? = null,
        val scanError: String? = null
    ) : ScanningUiState

    data class Error(val message: String) : ScanningUiState
}

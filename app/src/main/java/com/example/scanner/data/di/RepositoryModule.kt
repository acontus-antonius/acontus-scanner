package com.example.scanner.data.di

import com.example.scanner.data.local.dao.ScanProcessDao
import com.example.scanner.data.local.dao.ScannedItemDao
import com.example.scanner.data.repository.ScanRepository
import com.example.scanner.data.repository.SyncRepository
import com.example.scanner.data.source.DatabaseConnector
import android.content.Context
import com.example.scanner.data.source.SwitchingDatabaseConnector
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RepositoryModule {

    /** Direct DB or ERP API, depending on the connection settings. */
    @Provides
    @Singleton
    fun provideDatabaseConnector(switching: SwitchingDatabaseConnector): DatabaseConnector {
        return switching
    }

    @Provides
    @Singleton
    fun provideScanRepository(
        scanProcessDao: ScanProcessDao,
        scannedItemDao: ScannedItemDao
    ): ScanRepository {
        return ScanRepository(scanProcessDao, scannedItemDao)
    }

    @Provides
    @Singleton
    fun provideSyncRepository(
        databaseConnector: DatabaseConnector,
        @ApplicationContext context: Context
    ): SyncRepository {
        return SyncRepository(databaseConnector, context)
    }
}

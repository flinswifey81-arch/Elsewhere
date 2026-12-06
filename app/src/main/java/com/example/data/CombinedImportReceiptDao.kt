package com.example.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "combined_import_receipts")
data class CombinedImportReceipt(@PrimaryKey val id: String)

@Dao
interface CombinedImportReceiptDao {
    @Insert suspend fun commit(receipt: CombinedImportReceipt)
    @Query("SELECT EXISTS(SELECT 1 FROM combined_import_receipts WHERE id = :id)")
    suspend fun committed(id: String): Boolean
    @Query("DELETE FROM combined_import_receipts WHERE id = :id")
    suspend fun clear(id: String)
}

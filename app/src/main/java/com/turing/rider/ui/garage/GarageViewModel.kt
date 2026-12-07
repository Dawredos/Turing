package com.turing.rider.ui.garage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.turing.rider.data.MotorcycleEntity
import com.turing.rider.data.TuringDatabase
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GarageViewModel(app: Application) : AndroidViewModel(app) {

    private val dao = TuringDatabase.get(app).maintenanceDao()

    /** null = belum selesai dimuat (mencegah kilasan "kosong" saat awal). */
    val motorcycles: StateFlow<List<MotorcycleEntity>?> =
        dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun save(motorcycle: MotorcycleEntity) = viewModelScope.launch {
        if (motorcycle.id == 0L) dao.insert(motorcycle) else dao.update(motorcycle)
        com.turing.rider.account.AccountManager.markDirty()
    }

    fun delete(motorcycle: MotorcycleEntity) = viewModelScope.launch { dao.delete(motorcycle); com.turing.rider.account.AccountManager.markDirty() }

    fun updateOdometer(id: Long, km: Int) = viewModelScope.launch { dao.updateOdometer(id, km); com.turing.rider.account.AccountManager.markDirty() }

    fun markOilChanged(id: Long) = viewModelScope.launch { dao.markOilChanged(id); com.turing.rider.account.AccountManager.markDirty() }

    fun markAirFilterChanged(id: Long) = viewModelScope.launch { dao.markAirFilterChanged(id); com.turing.rider.account.AccountManager.markDirty() }
}

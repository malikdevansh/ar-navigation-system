package com.navigationapp.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ar.core.ArCoreApk
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainViewModel : ViewModel() {
    
    private val _arStatus = MutableLiveData<String>("Checking device...")
    val arStatus: LiveData<String> = _arStatus
    
    private val _isArSupported = MutableLiveData<Boolean>(false)
    val isArSupported: LiveData<Boolean> = _isArSupported

    fun checkArSupport(context: Context) {
        val appContext = context.applicationContext
        Log.i("MainViewModel", "checkArSupport started")
        
        viewModelScope.launch {
            try {
                Log.i("MainViewModel", "Inside coroutine, calling checkAvailability")
                var availability = ArCoreApk.getInstance().checkAvailability(appContext)
                Log.i("MainViewModel", "Availability: $availability")
                
                var attempts = 0
                while (availability.isTransient && attempts < 10) {
                    Log.i("MainViewModel", "Availability is transient, waiting... (attempt $attempts)")
                    delay(500)
                    availability = ArCoreApk.getInstance().checkAvailability(appContext)
                    Log.i("MainViewModel", "New availability: $availability")
                    attempts++
                }
                
                Log.i("MainViewModel", "Final availability check: $availability")
                
                if (availability.isSupported) {
                    Log.i("MainViewModel", "AR is supported")
                    _arStatus.postValue("Device is AR compatible")
                    _isArSupported.postValue(true)
                } else {
                    Log.i("MainViewModel", "AR is NOT supported: $availability")
                    _arStatus.postValue("ARCore not supported: $availability")
                    _isArSupported.postValue(false)
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error checking AR support", e)
                _arStatus.postValue("Error: ${e.message}")
                _isArSupported.postValue(false)
            }
        }
    }
}

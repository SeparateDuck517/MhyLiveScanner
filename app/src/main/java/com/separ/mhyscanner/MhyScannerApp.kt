package com.separ.mhyscanner

import android.app.Application
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.network.LiveStreamResolver
import com.separ.mhyscanner.network.MhyApiClient
import com.separ.mhyscanner.service.ScannerController
import com.separ.mhyscanner.service.ScannerForegroundService
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MhyScannerApp : Application() {
    lateinit var apiHttpClient: OkHttpClient
        private set
    lateinit var streamHttpClient: OkHttpClient
        private set
    lateinit var accountStore: AccountStore
        private set
    lateinit var mhyApiClient: MhyApiClient
        private set
    lateinit var liveStreamResolver: LiveStreamResolver
        private set
    lateinit var scannerController: ScannerController
        private set

    override fun onCreate() {
        super.onCreate()
        ScannerForegroundService.ensureChannels(this)

        apiHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        streamHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        accountStore = AccountStore(this)
        mhyApiClient = MhyApiClient(apiHttpClient) { accountStore.settings.value.deviceId }
        liveStreamResolver = LiveStreamResolver(apiHttpClient)
        scannerController = ScannerController(
            context = this,
            accountStore = accountStore,
            mhyApi = mhyApiClient,
            streamResolver = liveStreamResolver,
            streamHttpClient = streamHttpClient
        )
    }
}

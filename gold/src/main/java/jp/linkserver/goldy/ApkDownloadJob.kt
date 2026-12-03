package jp.linkserver.goldy

import android.app.job.JobScheduler
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Observe only the connectivity reason reported by Android for an already scheduled APK job. */
@RequiresApi(34)
fun JobScheduler.observeApkDownloadNetworkWait(jobId: Int) = flow {
    while (true) {
        val reasons = if (Build.VERSION.SDK_INT >= 36) getPendingJobReasons(jobId)
        else intArrayOf(getPendingJobReason(jobId))
        emit(JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY in reasons)
        if (JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID in reasons) break
        delay(2_000)
    }
}.distinctUntilChanged().flowOn(Dispatchers.IO)

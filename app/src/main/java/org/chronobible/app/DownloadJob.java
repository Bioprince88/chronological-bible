package org.chronobible.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * A quiet background job, about every 6 hours when there is internet: downloads the next days'
 * audio from GitHub and clears out old days, even if the app isn't opened.
 */
public class DownloadJob extends JobService {
    private static final int JOB_ID = 401;

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_ID) return; // already set
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, DownloadJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 60 * 60 * 1000L)
                .setPersisted(true)
                .build();
        try { js.schedule(job); } catch (Exception ignored) { }
    }

    private volatile Thread worker;

    @Override
    public boolean onStartJob(JobParameters params) {
        worker = new Thread(() -> {
            boolean ok = true;
            try {
                if (Prefetch.downloadWindow(this, -1, null)) {
                    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                    h.post(() -> {
                        PlaybackService ps = PlaybackService.get();
                        if (ps != null) ps.onAudioReady();
                        PlaybackService.notifyListeners();
                    });
                }
            } catch (Throwable t) {
                ok = false;
            }
            jobFinished(params, !ok);
        }, "download-job");
        worker.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Thread t = worker;
        if (t != null) t.interrupt();
        return true; // try again later
    }
}

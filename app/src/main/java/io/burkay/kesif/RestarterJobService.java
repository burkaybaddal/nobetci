package io.burkay.kesif;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** JobScheduler ile periyodik olarak servisleri geri getirir. */
public class RestarterJobService extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        ServiceWatchdog.restart(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}

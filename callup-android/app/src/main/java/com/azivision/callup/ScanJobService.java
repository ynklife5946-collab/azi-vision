package com.azivision.callup;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.provider.MediaStore;

/**
 * 새 녹음 파일이 생기면 폰이 깨워 주는 일꾼.
 * 앱을 열지 않아도, 알림창에 상주 표시를 띄우지 않아도 돌아간다.
 */
public class ScanJobService extends JobService {
    private static final int JOB_WATCH = 7101;
    private static final int JOB_HOURLY = 7102;

    static void schedule(Context ctx) {
        Context c = ctx.getApplicationContext();
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        ComponentName cn = new ComponentName(c, ScanJobService.class);

        // 1) 녹음 파일이 새로 생기면 3~20초 안에 실행
        JobInfo watch = new JobInfo.Builder(JOB_WATCH, cn)
                .addTriggerContentUri(new JobInfo.TriggerContentUri(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .setTriggerContentUpdateDelay(3000)
                .setTriggerContentMaxDelay(20000)
                .build();
        js.schedule(watch);

        // 2) 혹시 놓친 것을 위해 1시간마다 한 번 더 확인
        if (js.getPendingJob(JOB_HOURLY) == null) {
            JobInfo hourly = new JobInfo.Builder(JOB_HOURLY, cn)
                    .setPeriodic(60L * 60L * 1000L)
                    .setPersisted(true)
                    .build();
            js.schedule(hourly);
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try {
                CallScanner.scan(getApplicationContext(), true);
            } finally {
                // 파일 감시는 한 번 울리면 끝나므로 다시 걸어 둔다
                if (params.getJobId() == JOB_WATCH) schedule(getApplicationContext());
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}

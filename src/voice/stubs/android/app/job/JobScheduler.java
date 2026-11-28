package android.app.job; public abstract class JobScheduler { public abstract int schedule(JobInfo j); public abstract void cancel(int id); public abstract JobInfo getPendingJob(int id); }

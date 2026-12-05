package dev.albert.llamacpp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;

/** Foreground service that keeps llama-server alive while the app is in the background. */
public final class ServerService extends Service {

    public static final String ACTION_START = "dev.albert.llamacpp.action.START";
    public static final String ACTION_STOP = "dev.albert.llamacpp.action.STOP";
    public static final String EXTRA_MODEL = "model";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_THREADS = "threads";
    public static final String EXTRA_CONTEXT = "context";

    private static final String CHANNEL_ID = "server";
    private static final int NOTIFICATION_ID = 0x1101;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable stopAfterError = this::stopFromNotification;

    private LlamaServer server;
    private PowerManager.WakeLock wakeLock;
    private boolean foregroundStarted;
    private boolean sawActive;

    private final LlamaServer.Listener serverListener = new LlamaServer.Listener() {
        @Override
        public void onState(LlamaServer.State state, String detail) {
            if (!foregroundStarted) {
                return;
            }
            if (state == LlamaServer.State.STARTING
                    || state == LlamaServer.State.RUNNING
                    || state == LlamaServer.State.STOPPING) {
                sawActive = true;
            }
            // A replayed IDLE from before this start must not tear down the new server.
            if (state == LlamaServer.State.IDLE && !sawActive) {
                return;
            }
            updateNotification();
            if (state == LlamaServer.State.ERROR) {
                main.removeCallbacks(stopAfterError);
                main.postDelayed(stopAfterError, 2000L);
            } else if (state == LlamaServer.State.IDLE) {
                stopForegroundCompat();
                stopSelf();
            }
        }

        @Override
        public void onLog(String line) {
            // The UI reads logs from LlamaServer directly.
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        server = LlamaServer.get();
        createChannel();
        server.addListener(serverListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            sawActive = true;
            server.shutdown();
            if (!foregroundStarted) {
                stopSelf();
            }
            return START_NOT_STICKY;
        }

        if (!ACTION_START.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String model = intent.getStringExtra(EXTRA_MODEL);
        int port = intent.getIntExtra(EXTRA_PORT, 8080);
        int threads = intent.getIntExtra(EXTRA_THREADS, Prefs.defaultThreads());
        int context = intent.getIntExtra(EXTRA_CONTEXT, 4096);
        if (model == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        main.removeCallbacks(stopAfterError);
        if (server.isActive()) {
            // A duplicate START must never tear down an already-running server.
            startForegroundCompat(buildNotification(getString(R.string.notification_starting)));
            updateNotification();
            return START_NOT_STICKY;
        }

        sawActive = false;
        startForegroundCompat(buildNotification(getString(R.string.notification_starting)));
        acquireWakeLock();

        try {
            server.start(this, new LlamaServer.Config(model, port, threads, context));
        } catch (Exception e) {
            updateNotification();
            main.removeCallbacks(stopAfterError);
            main.postDelayed(stopAfterError, 2000L);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app away from Recents must unload the model and stop the
        // native server, not leave an orphan holding RAM and the port.
        server.shutdown();
        releaseWakeLock();
        stopForegroundCompat();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(stopAfterError);
        server.removeListener(serverListener);
        if (server.isActive()) {
            server.shutdown();
        }
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundCompat(Notification notification) {
        int type = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // API 34+ requires the type to match the manifest and its permission.
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        foregroundStarted = true;
    }

    private void stopForegroundCompat() {
        if (!foregroundStarted) {
            return;
        }
        foregroundStarted = false;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
    }

    private void stopFromNotification() {
        stopForegroundCompat();
        stopSelf();
    }

    private Notification buildNotification(String text) {
        LlamaServer.State state = server.getState();
        // While the model is loaded, the notification should return to the chat,
        // not clear it off the stack and trigger an unload.
        Class<?> target = state == LlamaServer.State.RUNNING ? ChatActivity.class : MainActivity.class;
        Intent openIntent = new Intent(this, target)
                .addFlags(target == MainActivity.class
                        ? Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        : Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, ServerService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        boolean active = state == LlamaServer.State.STARTING
                || state == LlamaServer.State.RUNNING
                || state == LlamaServer.State.STOPPING;

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(text)
                .setContentIntent(openPending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setOngoing(active)
                .setAutoCancel(!active)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);

        if (active) {
            builder.addAction(R.drawable.ic_stop, getString(R.string.notification_stop), stopPending);
        }
        return builder.build();
    }

    private void updateNotification() {
        if (!foregroundStarted) {
            return;
        }
        LlamaServer.State state = server.getState();
        String text;
        switch (state) {
            case STARTING:
                text = getString(R.string.notification_starting);
                break;
            case RUNNING:
                text = getString(R.string.notification_running, server.getPort(), server.getModelName());
                break;
            case STOPPING:
                text = getString(R.string.notification_stopping);
                break;
            case ERROR:
                text = getString(R.string.notification_error);
                break;
            case IDLE:
            default:
                text = getString(R.string.status_stopped);
                break;
        }
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(text));
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS can be denied; the foreground service still runs.
        }
    }

    private void createChannel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_description));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        PowerManager powerManager = getSystemService(PowerManager.class);
        if (powerManager == null) {
            return;
        }
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "llamacpp:server");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }
}

package amirz.dngprocessor.util;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;

import amirz.dngprocessor.R;
import amirz.dngprocessor.MainActivity;
import amirz.dngprocessor.scheduler.ConversionStatus;

import static amirz.dngprocessor.util.Utilities.ATLEAST_OREO;

public class NotifHandler {
    private static final String TAG = "NotifHandler";
    private static final String CHANNEL = "default";
    private static final int FOREGROUND_ID = 1;
    private static Notification.Builder mBuilder;

    public static void createChannel(Context context) {
        if (ATLEAST_OREO) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.enableLights(false);
            channel.enableVibration(false);
            manager(context).createNotificationChannel(channel);
        }
    }

    public static void create(Service service, String name) {
        createChannel(service);
        ConversionStatus.begin(name);
        PendingIntent pendingIntent = PendingIntent.getActivity(service, 0,
                new Intent(service, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), 0);
        if (ATLEAST_OREO) {
            mBuilder = new Notification.Builder(service, CHANNEL);
        } else {
            mBuilder = new Notification.Builder(service);
        }

        mBuilder.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(service.getString(R.string.notification_processing, name))
                .setContentIntent(pendingIntent);

        service.startForeground(FOREGROUND_ID, mBuilder.build());
    }

    public static void progress(Context context, int max, int progress) {
        ConversionStatus.progress(progress, max);
        Notification notif = mBuilder.setProgress(max, progress, false).build();
        manager(context).notify(FOREGROUND_ID, notif);
    }

    public static void done(Service service) {
        ConversionStatus.finish();
        service.stopForeground(true);
    }

    private static NotificationManager manager(Context context) {
        return context.getSystemService(NotificationManager.class);
    }
}

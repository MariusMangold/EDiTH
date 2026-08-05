package de.messplan.app;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;

public class EDiTHApplication extends Application
        implements Application.ActivityLifecycleCallbacks {
    private int startedActivityCount;
    private MainActivity activeMainActivity;

    @Override
    public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(this);
    }

    static boolean isAppOpen(Context context) {
        Context applicationContext = context.getApplicationContext();
        return applicationContext instanceof EDiTHApplication
                && ((EDiTHApplication) applicationContext).startedActivityCount > 0;
    }

    static void notifyStatusLogoChanged(Context context) {
        Context applicationContext = context.getApplicationContext();
        if (applicationContext instanceof EDiTHApplication) {
            MainActivity activity =
                    ((EDiTHApplication) applicationContext).activeMainActivity;
            if (activity != null) {
                activity.refreshStatusLogo();
            }
        }
    }

    @Override
    public void onActivityStarted(Activity activity) {
        startedActivityCount++;
    }

    @Override
    public void onActivityStopped(Activity activity) {
        startedActivityCount = Math.max(0, startedActivityCount - 1);
        if (startedActivityCount == 0 && !activity.isChangingConfigurations()) {
            LogoStateManager.applyDeferredState(this);
        }
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        // No action needed.
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (activity instanceof MainActivity) {
            activeMainActivity = (MainActivity) activity;
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (activity == activeMainActivity) {
            activeMainActivity = null;
        }
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        // No action needed.
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        // No action needed.
    }
}

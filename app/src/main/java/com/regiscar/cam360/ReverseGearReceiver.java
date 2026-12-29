package com.regiscar.cam360;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Listens for K4811 / NWD reverse gear (backcar) and turn-signal broadcasts:
 *  - "com.android.action.ACTION_BACKCAR_STATE_CHANGE" (byte/int extra "extra_back_state": 1=R, 0=exit)
 *  - "com.nwd.action.360.lightsignals.state" (int extra "extra_turnsignals": 1=Left, 2=Right, 3=Hazard, 0=Off)
 *  - "com.percherry.roundadas.LOOK_AROUND_360_CAN" (mode="gear_box", type="R"/"D")
 *  - "com.regiscar.cam360.TEST_REVERSE" (internal test trigger)
 */
public class ReverseGearReceiver extends BroadcastReceiver {

    public static final String ACTION_NWD_BACKCAR = "com.android.action.ACTION_BACKCAR_STATE_CHANGE";
    public static final String EXTRA_NWD_BACK_STATE = "extra_back_state";
    public static final String ACTION_NWD_LIGHTSIGNALS = "com.nwd.action.360.lightsignals.state";
    public static final String EXTRA_NWD_TURNSIGNALS = "extra_turnsignals";
    public static final String ACTION_NWD_360_OUT = "com.nwd.action.360.activity.out";
    public static final String ACTION_CAN_360 = "com.percherry.roundadas.LOOK_AROUND_360_CAN";
    public static final String ACTION_TEST_REVERSE = "com.regiscar.cam360.TEST_REVERSE";
    public static final String ACTION_REVERSE_EXIT = "com.regiscar.cam360.ACTION_REVERSE_EXIT";
    public static final String ACTION_WARMUP = "com.regiscar.cam360.ACTION_WARMUP";

    public static final String EXTRA_REVERSE_TRIGGER = "extra_reverse_trigger";
    public static final String EXTRA_REVERSE_EXIT = "extra_reverse_exit";

    public interface ReverseCallback {
        void onReverseStateChanged(boolean engaged);
        void onTurnSignalChanged(int signalState); // 0=Off, 1=Left, 2=Right, 3=Hazard
    }

    private final ReverseCallback callback;

    public ReverseGearReceiver() {
        this.callback = null;
    }

    public ReverseGearReceiver(ReverseCallback cb) {
        this.callback = cb;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();

        if (ACTION_WARMUP.equals(act)) {
            final Context appCtx = context.getApplicationContext();
            new Thread(new Runnable() {
                @Override public void run() {
                    LiveCameraController.prewarmCameraCache(appCtx);
                }
            }, "RegisCar360-Warmup").start();
            return;
        }

        if (ACTION_NWD_BACKCAR.equals(act) || ACTION_TEST_REVERSE.equals(act)) {
            boolean engaged = parseBackcarEngaged(intent);
            handleReverseEvent(context, engaged);
            return;
        }

        if (ACTION_REVERSE_EXIT.equals(act)) {
            if (callback != null) callback.onReverseStateChanged(false);
            return;
        }

        if (ACTION_NWD_LIGHTSIGNALS.equals(act)) {
            int sig = intent.getIntExtra(EXTRA_NWD_TURNSIGNALS, 0);
            if (callback != null) callback.onTurnSignalChanged(sig);
            return;
        }

        if (ACTION_CAN_360.equals(act)) {
            String mode = intent.getStringExtra("mode");
            if ("gear_box".equals(mode)) {
                String type = intent.getStringExtra("type");
                if ("R".equalsIgnoreCase(type)) {
                    handleReverseEvent(context, true);
                } else if ("D".equalsIgnoreCase(type) || "P".equalsIgnoreCase(type) || "N".equalsIgnoreCase(type)) {
                    handleReverseEvent(context, false);
                }
            }
        }
    }

    private void handleReverseEvent(Context context, boolean engaged) {
        if (callback != null) {
            callback.onReverseStateChanged(engaged);
            return;
        }
        // Static receiver invocation when activity isn't currently active
        StitchConfig cfg = StitchConfig.load(context);
        if (!cfg.autoOpenOnReverse) return;

        if (engaged) {
            try { context.sendBroadcast(new Intent(ACTION_NWD_360_OUT)); } catch (Exception ignored) {}
            try {
                Intent launch = new Intent(context, MainActivity.class);
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                launch.putExtra(EXTRA_REVERSE_TRIGGER, true);
                context.startActivity(launch);
            } catch (Exception ignored) {}
        } else {
            try {
                Intent exit = new Intent(ACTION_REVERSE_EXIT);
                exit.setPackage(context.getPackageName());
                context.sendBroadcast(exit);
            } catch (Exception ignored) {}
        }
    }

    public static boolean parseBackcarEngaged(Intent intent) {
        Bundle b = intent.getExtras();
        if (b == null) return false;
        Object raw = b.get(EXTRA_NWD_BACK_STATE);
        if (raw == null) raw = b.get("state");
        if (raw == null) raw = b.get("backcar");
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Byte) return ((Byte) raw) != 0;
        if (raw instanceof Integer) return ((Integer) raw) != 0;
        if (raw instanceof String) {
            String s = ((String) raw).trim();
            return "1".equals(s) || "true".equalsIgnoreCase(s) || "R".equalsIgnoreCase(s);
        }
        return false;
    }
}

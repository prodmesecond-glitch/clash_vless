package com.clashvless;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import org.json.JSONObject;

public class VpnTileService extends TileService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean listening;
    private final Runnable updateTask = () -> { if (listening) updateTile(); };

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        updateTile();
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        listening = true;
        // The off state is local. The VPN service starts the status stream when it connects.
        Ctl.tileListener = stateChanged -> postUpdate();
        if (VpnSvc.running) {
            Ctl.start(this);
            Ctl.wake();
        }
        updateTile();
    }

    @Override
    public void onStopListening() {
        listening = false;
        Ctl.tileListener = null;
        main.removeCallbacks(updateTask);
        super.onStopListening();
    }

    private void postUpdate() {
        if (!listening) return;
        main.removeCallbacks(updateTask);
        main.post(updateTask);
    }

    @Override
    public void onClick() {
        super.onClick();
        if (VpnSvc.running) {
            applyTile(false, false);
            startService(new Intent(this, VpnSvc.class).setAction(VpnSvc.ACTION_STOP));
            return;
        }
        if (VpnService.prepare(this) != null) {
            Intent open = new Intent(this, MainActivity.class)
                    .setAction(MainActivity.ACTION_CONNECT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 3, open,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            } else {
                startActivityAndCollapse(open);
            }
            updateTile();
            return;
        }
        applyTile(true, false);
        Intent start = new Intent(this, VpnSvc.class).setAction(VpnSvc.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(start);
        else startService(start);
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean running = VpnSvc.running;
        boolean online = isOnline(running, Ctl.status);
        applyTile(running, online);
    }

    private void applyTile(boolean active, boolean online) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.clashvless_status));
        tile.setLabel("clashvless");
        tile.setState(tileState(active));
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(tileSubtitle(active, online));
            tile.setContentDescription(tileDescription(active, online));
        }
        tile.updateTile();
    }

    static boolean isOnline(boolean running, JSONObject status) {
        return isOnline(running, status != null ? status.optInt("Tier") : 0);
    }

    static boolean isOnline(boolean running, int tier) {
        return running && tier > 0;
    }

    static int tileState(boolean running) {
        return running ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
    }

    static String tileSubtitle(boolean running, boolean online) {
        return !running ? "Off" : online ? "Connected" : "Connecting";
    }

    static String tileDescription(boolean running, boolean online) {
        return "clashvless VPN, " + (!running ? "off" : online ? "connected" : "connecting");
    }

    static void refresh(Context context) {
        try {
            TileService.requestListeningState(context, new ComponentName(context, VpnTileService.class));
        } catch (Exception ignored) { }
    }
}

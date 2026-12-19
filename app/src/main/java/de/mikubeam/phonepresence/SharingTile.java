package de.mikubeam.phonepresence;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile "Sharing": turns sending to the website off and on without opening the app. */
public class SharingTile extends TileService {

    @Override
    public void onTileAdded() {
        new Settings(this).setTileAdded(true);
    }

    @Override
    public void onTileRemoved() {
        new Settings(this).setTileAdded(false);
    }

    @Override
    public void onStartListening() {
        show();
    }

    @Override
    public void onClick() {
        Settings settings = new Settings(this);
        settings.setPaused(!settings.paused());
        WatchService.poke();
        show();
    }

    private void show() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = !new Settings(this).paused();
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("Sharing");
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(on ? "Videos shown" : "Off");
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_status));
        tile.updateTile();
    }

    /** Lets the tile show a change made in the app. */
    static void refresh(Context context) {
        TileService.requestListeningState(context, new ComponentName(context, SharingTile.class));
    }
}

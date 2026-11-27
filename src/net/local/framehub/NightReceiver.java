package net.local.framehub;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Fires at each switch of the night schedule (also while the frame sleeps): sleeps or wakes the display. */
public class NightReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(final Context ctx, Intent intent) {
    final PendingResult result = goAsync();
    new Thread(new Runnable() {
      public void run() {
        try {
          Store store = new Store(ctx);
          Night.apply(ctx, store);
          Night.arm(ctx, store);
        } finally {
          result.finish();
        }
      }
    }).start();
  }
}

package com.example.call_log_manager;

import android.content.Context;

final class GhnAppLauncher {
    private GhnAppLauncher() {}

    static boolean open(Context context, String orderCode) {
        return CarrierAppLauncher.open(context, orderCode);
    }
}

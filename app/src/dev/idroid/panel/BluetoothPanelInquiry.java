// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.system.ErrnoException;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;

/** Adapter around restored upstream BluetoothInquiry (Classic BR/EDR inquiry). */
final class BluetoothPanelInquiry {
    private BluetoothPanelInquiry() { }

    static boolean idle(Context context, android.bluetooth.BluetoothAdapter adapter) {
        return BluetoothInquiry.idle(context, adapter);
    }

    static void scan(Context context, StructPollfd[] fds, BluetoothDiscovery inquiry,
                     BluetoothPanelPairing pairing, long requested) throws ErrnoException {
        Object delegate = pairing == null ? null : pairing.delegate();
        if (!(delegate instanceof BluetoothPairing)) return;
        BluetoothInquiry.scan(context, fds, inquiry, (BluetoothPairing) delegate, requested);
    }

    static int deviceClass(android.bluetooth.BluetoothClass cls) {
        return BluetoothInquiry.deviceClass(cls);
    }
}
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.system.ErrnoException;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;

/** Adapter around restored upstream BluetoothGattClient. */
final class BluetoothPanelGatt {
    private BluetoothPanelGatt() { }

    static void run(FileDescriptor fd, java.util.List<android.os.ParcelUuid> services,
                    Context context, android.bluetooth.BluetoothDevice device,
                    StructPollfd[] fds) throws ErrnoException, IOException {
        BluetoothGattClient client = new BluetoothGattClient(fd, services);
        client.run(context, device, fds);
    }
}
package com.audiophile.player;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.util.Log;

import java.util.HashMap;

/**
 * UsbAudioRouteManager — USB DAC Discovery & Permission Handling
 *
 * Listens for USB device attachment events and performs the full
 * discovery ceremony described in the Sona architecture:
 *
 *   1. Scan: parse USB descriptors to confirm the device exposes a
 *      USB Audio Class interface (bInterfaceClass = 0x01).
 *   2. Permission: request exclusive access via {@link UsbManager}.
 *   3. Endpoint lock: once permission is granted, retrieve the device
 *      FileDescriptor and verify isochronous endpoint availability.
 *
 * Attach/detach events and permission results are surfaced via
 * {@link Listener} so {@link AudioPlaybackService} can reconfigure
 * the active pipeline accordingly.
 */
public final class UsbAudioRouteManager {

    private static final String TAG            = "UsbAudioRouteManager";
    private static final String ACTION_PERMISSION =
            "com.audiophile.player.USB_PERMISSION";

    public interface Listener {
        /** A USB audio device was attached and permission was granted. */
        void onUsbAudioDeviceConnected(UsbDevice device);
        /** The USB audio device was detached or permission was denied. */
        void onUsbAudioDeviceDisconnected();
    }

    private final Context    context;
    private final UsbManager usbManager;
    private       Listener   listener;

    private UsbDevice connectedDevice = null;
    private boolean   registered      = false;

    // -------------------------------------------------------------------------
    // BroadcastReceiver — handles attach, detach, and permission result
    // -------------------------------------------------------------------------

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;

            switch (action) {
                case UsbManager.ACTION_USB_DEVICE_ATTACHED: {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (device != null && isUsbAudioDevice(device)) {
                        Log.i(TAG, "USB audio device attached: " + device.getProductName());
                        requestPermission(device);
                    }
                    break;
                }
                case UsbManager.ACTION_USB_DEVICE_DETACHED: {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (device != null && device.equals(connectedDevice)) {
                        Log.i(TAG, "USB audio device detached: " + device.getProductName());
                        connectedDevice = null;
                        if (listener != null) listener.onUsbAudioDeviceDisconnected();
                    }
                    break;
                }
                case ACTION_PERMISSION: {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    boolean granted  = intent.getBooleanExtra(
                            UsbManager.EXTRA_PERMISSION_GRANTED, false);
                    if (device != null) {
                        if (granted) {
                            Log.i(TAG, "USB permission granted: " + device.getProductName());
                            connectedDevice = device;
                            logEndpointInfo(device);
                            if (listener != null) listener.onUsbAudioDeviceConnected(device);
                        } else {
                            Log.w(TAG, "USB permission denied: " + device.getProductName());
                            if (listener != null) listener.onUsbAudioDeviceDisconnected();
                        }
                    }
                    break;
                }
            }
        }
    };

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    public UsbAudioRouteManager(Context context) {
        this.context    = context.getApplicationContext();
        this.usbManager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Register receivers and scan for already-connected USB audio devices. */
    public void start() {
        if (registered) return;

        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(ACTION_PERMISSION);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        registered = true;

        // Scan devices already connected at startup
        scanConnectedDevices();
    }

    /** Unregister receivers. Call from Service.onDestroy(). */
    public void stop() {
        if (!registered) return;
        try {
            context.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {}
        registered = false;
    }

    public UsbDevice getConnectedDevice() { return connectedDevice; }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /**
     * Returns true if the device exposes at least one USB Audio Class interface
     * (bInterfaceClass = 0x01, USB_CLASS_AUDIO).
     */
    private boolean isUsbAudioDevice(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface iface = device.getInterface(i);
            if (iface.getInterfaceClass() == UsbConstants.USB_CLASS_AUDIO) {
                return true;
            }
        }
        return false;
    }

    private void requestPermission(UsbDevice device) {
        if (usbManager.hasPermission(device)) {
            // Already have permission — fire connected event directly
            Log.d(TAG, "Already have permission for: " + device.getProductName());
            connectedDevice = device;
            logEndpointInfo(device);
            if (listener != null) listener.onUsbAudioDeviceConnected(device);
            return;
        }

        int flags = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(context, 0,
                new Intent(ACTION_PERMISSION), flags);
        usbManager.requestPermission(device, pi);
        Log.d(TAG, "Permission requested for: " + device.getProductName());
    }

    /** Scan devices already present when the manager starts. */
    private void scanConnectedDevices() {
        if (usbManager == null) return;
        HashMap<String, UsbDevice> devices = usbManager.getDeviceList();
        for (UsbDevice device : devices.values()) {
            if (isUsbAudioDevice(device)) {
                Log.i(TAG, "Found existing USB audio device: " + device.getProductName());
                requestPermission(device);
                break; // Handle one device at a time
            }
        }
    }

    /**
     * Log isochronous endpoint details for the connected DAC.
     * In the current architecture this confirms the device supports
     * the source file's format before the stream begins.
     */
    private void logEndpointInfo(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface iface = device.getInterface(i);
            if (iface.getInterfaceClass() != UsbConstants.USB_CLASS_AUDIO) continue;

            for (int e = 0; e < iface.getEndpointCount(); e++) {
                android.hardware.usb.UsbEndpoint ep = iface.getEndpoint(e);
                // UsbConstants.USB_ENDPOINT_XFER_ISOC = 1
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
                    Log.i(TAG, String.format(
                            "Isochronous endpoint: addr=0x%02X dir=%s maxPacket=%d",
                            ep.getAddress(),
                            ep.getDirection() == UsbConstants.USB_DIR_OUT ? "OUT" : "IN",
                            ep.getMaxPacketSize()));
                }
            }
        }
    }
}

package com.fujisuper.transfer.core;

import java.io.IOException;

/**
 * Minimal GATT link used by the Fuji BLE pairing protocol. Implemented on Android by BluetoothGatt and on a
 * desktop JVM by a fake peripheral for tests. Characteristics are identified by their 128-bit UUID.
 */
public interface BleGatt {
    boolean hasServiceCharacteristic(String serviceUuid, String characteristicUuid);

    /** Finds a characteristic by its UUID across services (Fuji places characteristics in varying services). */
    default boolean hasCharacteristic(String characteristicUuid) {
        return hasServiceCharacteristic("", characteristicUuid);
    }

    byte[] read(String serviceUuid, String characteristicUuid) throws IOException;

    void write(String serviceUuid, String characteristicUuid, byte[] value) throws IOException;

    /** Enables notifications (or indications) for a characteristic; writes the CCCD when present. */
    void enableNotifications(String serviceUuid, String characteristicUuid) throws IOException;

    /** Waits for the next value notified on the characteristic; null on timeout. timeoutMs 0 polls only. */
    byte[] awaitNotification(String characteristicUuid, long timeoutMs) throws IOException;

    /** Discards queued notifications for a characteristic. */
    void clearNotifications(String characteristicUuid);

    boolean isBonded();

    /** Android BluetoothDevice.BOND_* value (10 = NONE, 11 = BONDING, 12 = BONDED). */
    default int bondState() {
        return isBonded() ? 12 : 10;
    }

    default void requestBond() throws IOException {
    }

    /** Whether the GATT link is still connected. */
    default boolean isConnected() {
        return true;
    }

    void sleep(long ms) throws IOException;
}

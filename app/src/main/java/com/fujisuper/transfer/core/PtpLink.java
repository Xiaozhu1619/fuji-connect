package com.fujisuper.transfer.core;

import java.io.Closeable;
import java.io.IOException;

/** A byte stream carrying PTP containers (Fuji Wi-Fi command pipe or USB bulk). */
public interface PtpLink extends Closeable {
    void write(byte[] b, int off, int len) throws IOException;

    void readFully(byte[] b, int off, int len) throws IOException;

    /** Sets the socket read timeout for subsequent reads (FujiTcpLink maps this to Socket.setSoTimeout). */
    default void setReadTimeout(int timeoutMs) throws IOException {
    }

    @Override
    void close();
}

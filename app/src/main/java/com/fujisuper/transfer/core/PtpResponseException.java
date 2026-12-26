package com.fujisuper.transfer.core;

import java.io.IOException;

/** A PTP response code that was not OK. The connection itself is still usable. */
public class PtpResponseException extends IOException {
    private static final long serialVersionUID = 1L;
    public final int opcode;
    public final int responseCode;

    public PtpResponseException(int opcode, int responseCode) {
        super("PTP op 0x" + Integer.toHexString(opcode) + " -> " + Ptp.rcName(responseCode) + " (0x"
                + Integer.toHexString(responseCode) + ")");
        this.opcode = opcode;
        this.responseCode = responseCode;
    }
}

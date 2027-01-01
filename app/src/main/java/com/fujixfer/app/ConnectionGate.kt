package com.fujixfer.app

/** One process-wide camera owner, including the interval between cancel and the end of cleanup. */
internal class ConnectionGate {
    private var next = 0L
    private var owner = 0L
    private var closing = false

    @Synchronized fun acquire(): Long {
        if (owner != 0L) return 0
        owner = ++next
        return owner
    }

    @Synchronized fun beginClose(id: Long): Boolean {
        if (id == 0L || id != owner || closing) return false
        closing = true
        return true
    }

    @Synchronized fun release(id: Long): Boolean {
        if (id != owner || !closing) return false
        owner = 0
        closing = false
        return true
    }
}

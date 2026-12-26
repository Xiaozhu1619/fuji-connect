package com.fujisuper.transfer.core;

import java.io.IOException;
import java.net.Socket;

/** Creates an unconnected socket bound to the camera's network (or a plain one in tests). */
public interface SocketOpener {
    Socket open() throws IOException;
}

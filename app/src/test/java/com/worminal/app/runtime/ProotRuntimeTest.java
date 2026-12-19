package com.worminal.app.runtime;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.File;

public class ProotRuntimeTest {

    @Test
    public void l2sStoreIsBoundAtHostPath() {
        File l2s = new File("/data/user/0/com.worminal.app/files/usr/l2s");
        assertEquals(
            "--bind=/data/user/0/com.worminal.app/files/usr/l2s:/data/user/0/com.worminal.app/files/usr/l2s!",
            ProotRuntime.l2sBindArgument(l2s));
    }
}

package com.worminal.app.util;

import android.content.Context;
import android.os.Build;

import java.io.File;

/** Central location of Worminal's private directories and runtime prefix. */
public final class WorminalDirs {

    private WorminalDirs() {}

    public static File files(Context context) {
        File dir = context.getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Minimal Termux-like prefix: bin/proot, lib/*.so, libexec/proot/loader*, tmp */
    public static File prefix(Context context) {
        return new File(files(context), "usr");
    }

    public static File prootBin(Context context) {
        return new File(prefix(context), "bin/proot");
    }

    public static File prootLoader(Context context) {
        return new File(prefix(context), "libexec/proot/loader");
    }

    public static File prootLoader32(Context context) {
        return new File(prefix(context), "libexec/proot/loader32");
    }

    public static File prootLibDir(Context context) {
        return new File(prefix(context), "lib");
    }

    public static File prootTmp(Context context) {
        return new File(prefix(context), "tmp");
    }

    /** Shared home directory, bind-mounted to /root in every distro. */
    public static File home(Context context) {
        return new File(files(context), "home");
    }

    /** Shared guest /tmp. */
    public static File sharedTmp(Context context) {
        return new File(files(context), "tmp");
    }

    public static File sharedShm(Context context) {
        return new File(files(context), "shm");
    }

    public static File rootfsBase(Context context) {
        return new File(files(context), "rootfs");
    }

    public static File rootfs(Context context, String id) {
        return new File(rootfsBase(context), id);
    }

    public static File layersCache(Context context) {
        File dir = new File(context.getCacheDir(), "worminal-layers");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File importsCache(Context context) {
        File dir = new File(context.getCacheDir(), "worminal-imports");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File ensureDir(File dir) {
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static void ensureBaseDirs(Context context) {
        ensureDir(prootBin(context).getParentFile());
        ensureDir(prootLoader(context).getParentFile());
        ensureDir(prootLibDir(context));
        ensureDir(prootTmp(context));
        ensureDir(home(context));
        ensureDir(sharedTmp(context));
        ensureDir(sharedShm(context));
        ensureDir(rootfsBase(context));
    }

    /** First ABI in the device's preferred order that Termux ships libraries for. */
    public static String currentAbi() {
        String[] supported = Build.SUPPORTED_ABIS;
        if (supported != null) {
            for (String abi : supported) {
                if (isKnownAbi(abi)) return abi;
            }
            if (supported.length > 0) return supported[0];
        }
        return "arm64-v8a";
    }

    public static boolean isKnownAbi(String abi) {
        return "arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)
            || "x86_64".equals(abi) || "x86".equals(abi);
    }

    /** OCI/Docker platform architecture name for an Android ABI. */
    public static String ociArchitecture(String abi) {
        if ("arm64-v8a".equals(abi)) return "arm64";
        if ("armeabi-v7a".equals(abi)) return "arm";
        if ("x86_64".equals(abi)) return "amd64";
        if ("x86".equals(abi)) return "386";
        return abi;
    }

    public static String ociVariant(String abi) {
        if ("arm64-v8a".equals(abi)) return "v8";
        if ("armeabi-v7a".equals(abi)) return "v7";
        return null;
    }

    /** Termux repository architecture name for an Android ABI. */
    public static String termuxArch(String abi) {
        if ("arm64-v8a".equals(abi)) return "aarch64";
        if ("armeabi-v7a".equals(abi)) return "arm";
        if ("x86_64".equals(abi)) return "x86_64";
        if ("x86".equals(abi)) return "i686";
        return "aarch64";
    }
}

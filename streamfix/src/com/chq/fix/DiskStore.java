package com.chq.fix;

import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * One scratch file in the app's cache directory that holds downloaded chunks of the stream being
 * played, so the buffer can reach far beyond what fits in RAM. Only one stream owns it at a time;
 * claiming it for a new stream invalidates the previous owner's data, and the file is truncated
 * when its owner is disposed so it never lingers on the device.
 */
final class DiskStore {
    /** Space always left free on the device. */
    static final long KEEP_FREE = Long.getLong("chq.diskKeepFree", 2L << 30);
    /** Share of the remaining free space the buffer may use. */
    static final double MAX_SHARE = 0.6;
    static final long MAX_BYTES = 32L << 30;

    private static DiskStore instance;

    private final File file;
    private final RandomAccessFile raf;
    private final FileChannel channel;
    private volatile Object owner;

    private DiskStore(File file) throws IOException {
        this.file = file;
        this.raf = new RandomAccessFile(file, "rw");
        this.raf.setLength(0);
        this.channel = raf.getChannel();
    }

    /** Space that a claim may use, in bytes, counting what the file already takes up. */
    static long available() {
        File dir = dir();
        if (dir == null) {
            return 0;
        }
        long usable = dir.getUsableSpace();
        synchronized (DiskStore.class) {
            if (instance != null) {
                usable += instance.file.length();
            }
        }
        long allowed = Math.min(usable - KEEP_FREE, (long) (usable * MAX_SHARE));
        return Math.max(0, Math.min(MAX_BYTES, allowed));
    }

    private static File dir() {
        String tmp = System.getProperty("java.io.tmpdir"); // the app's cache dir on Android
        if (tmp == null) {
            return null;
        }
        File d = new File(tmp);
        return d.isDirectory() && d.canWrite() ? d : null;
    }

    /** Takes the store for {@code newOwner}; any earlier owner's data becomes invalid. */
    static synchronized DiskStore claim(Object newOwner) {
        try {
            if (instance == null) {
                File d = dir();
                if (d == null) {
                    return null;
                }
                instance = new DiskStore(new File(d, "chq-stream-buffer.bin"));
                removeOldCache(new File(d, "google_cdn_cache"));
            }
            synchronized (instance) {
                instance.owner = newOwner;
            }
            return instance;
        } catch (IOException e) {
            Log.w(StreamCache.TAG, "disk buffer unavailable: " + e);
            return null;
        }
    }

    /** The app's former 1.5 GB media cache, no longer used: free that space in the background. */
    private static void removeOldCache(final File dir) {
        if (!dir.isDirectory()) {
            return;
        }
        Thread t = new Thread(() -> deleteTree(dir), "chq-cache-cleanup");
        t.setDaemon(true);
        t.start();
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }

    boolean ownedBy(Object who) {
        return owner == who;
    }

    /** Writes a chunk to its slot; false if ownership moved on or the write failed. */
    boolean write(Object who, long offset, byte[] data, int len) {
        synchronized (this) {
            if (owner != who) {
                return false;
            }
            try {
                ByteBuffer b = ByteBuffer.wrap(data, 0, len);
                long pos = offset;
                while (b.hasRemaining()) {
                    pos += channel.write(b, pos);
                }
                return true;
            } catch (IOException e) {
                Log.w(StreamCache.TAG, "disk buffer write failed: " + e);
                return false;
            }
        }
    }

    /** Positional read, safe alongside writes to other slots. */
    boolean read(Object who, long offset, byte[] buf, int off, int len) {
        if (owner != who) {
            return false;
        }
        try {
            ByteBuffer b = ByteBuffer.wrap(buf, off, len);
            long pos = offset;
            while (b.hasRemaining()) {
                int n = channel.read(b, pos);
                if (n < 0) {
                    return false;
                }
                pos += n;
            }
            return owner == who;
        } catch (IOException e) {
            Log.w(StreamCache.TAG, "disk buffer read failed: " + e);
            return false;
        }
    }

    /** Called when the owning stream goes away: frees the space on the device. */
    void release(Object who) {
        synchronized (this) {
            if (owner != who) {
                return;
            }
            owner = null;
            try {
                raf.setLength(0);
            } catch (IOException ignored) {
                // the cache dir may have been cleared by the system; nothing to free then
            }
        }
    }
}

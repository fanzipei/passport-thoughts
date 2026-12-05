package io.github.passportlink.test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;

final class ThoughtInbox {
    private final File directory;

    ThoughtInbox(File directory) { this.directory = directory; }

    static String token(byte[] start) {
        if (start.length != 11) return null;
        StringBuilder id = new StringBuilder();
        for (int i = 3; i < start.length; i++) {
            int value = start[i] & 255;
            id.append(Character.forDigit(value >> 4, 16)).append(Character.forDigit(value & 15, 16));
        }
        return id.toString();
    }

    void put(String id, byte[] recording) throws IOException {
        if (!id.matches("[0-9a-f]{16}")) throw new IOException("Invalid recording ID");
        File target = new File(directory, id + ".ulaw");
        if (target.isFile()) { syncDirectory(); return; }
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Inbox unavailable");
        File pending = new File(directory, id + ".partial");
        try {
            try (FileOutputStream output = new FileOutputStream(pending)) {
                output.write(recording);
                output.getFD().sync();
            }
            if (!pending.renameTo(target)) throw new IOException("Inbox rename failed");
            syncDirectory();
        } finally {
            if (pending.exists()) pending.delete();
        }
    }

    private void syncDirectory() throws IOException {
        try {
            java.io.FileDescriptor fd = android.system.Os.open(directory.getAbsolutePath(), android.system.OsConstants.O_RDONLY, 0);
            try { android.system.Os.fsync(fd); } finally { android.system.Os.close(fd); }
        } catch (android.system.ErrnoException e) { throw new IOException("Inbox directory flush failed", e); }
    }

    File[] pending() {
        File[] files = directory.listFiles((dir, name) -> name.matches("[0-9a-f]{16}\\.ulaw"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        return files;
    }
}

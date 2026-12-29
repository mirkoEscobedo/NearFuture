package exchange.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;

final class LocalFiles {
    static final int MAX_BYTES = 1024;

    private LocalFiles() {}

    static Path directory(Path value) throws IOException {
        Path resolved = value.toAbsolutePath().normalize();
        if (resolved.toString().startsWith("\\\\") || resolved.getRoot() == null) {
            throw new IOException("A local disk directory is required");
        }
        Path component = resolved.getRoot();
        for (Path part : resolved) {
            component = component.resolve(part);
            BasicFileAttributes info = attributes(component);
            if (!info.isDirectory() || !component.equals(component.toRealPath())) {
                throw new IOException("Directory must be local and contain no links");
            }
        }
        return resolved;
    }

    static Path createDirectory(Path value) throws IOException {
        Path resolved = value.toAbsolutePath().normalize();
        directory(resolved.getParent());
        try {
            Files.createDirectory(resolved);
        } catch (java.nio.file.FileAlreadyExistsException ignored) {
            // Validate the existing entry below.
        }
        return directory(resolved);
    }

    static byte[] read(Path target) throws IOException {
        directory(target.getParent());
        BasicFileAttributes info = attributes(target);
        if (!info.isRegularFile() || info.size() > MAX_BYTES || !target.equals(target.toRealPath())) {
            throw new IOException("Expected a bounded regular file");
        }
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer data = ByteBuffer.allocate(MAX_BYTES + 1);
            while (data.hasRemaining() && channel.read(data) != -1) {
                // A concurrent replacement cannot extend the read past the fixed bound.
            }
            if (data.position() > MAX_BYTES) {
                throw new IOException("File exceeds the private exchange size limit");
            }
            return Arrays.copyOf(data.array(), data.position());
        }
    }

    static void replace(Path target, byte[] bytes) throws IOException {
        directory(target.getParent());
        try {
            if (!attributes(target).isRegularFile() || !target.equals(target.toRealPath())) {
                throw new IOException("Atomic replacement requires a regular destination");
            }
        } catch (java.nio.file.NoSuchFileException absent) {
            // An absent destination is expected on the first write.
        }
        Path temporary = Files.createTempFile(target.getParent(), ".exchange-", ".tmp");
        try {
            try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer data = ByteBuffer.wrap(bytes);
                while (data.hasRemaining()) {
                    output.write(data);
                }
                output.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }
}

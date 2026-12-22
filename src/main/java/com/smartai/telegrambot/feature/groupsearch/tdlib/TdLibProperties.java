package com.smartai.telegrambot.feature.groupsearch.tdlib;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationStyle;

@ConfigurationProperties("telegram.tdlib")
public record TdLibProperties(
        boolean enabled,
        String apiId,
        String apiHash,
        String sessionDirectory,
        String databaseKeyFile,
        String requestTimeout,
        String nativeLibrary,
        boolean interactive) {

    long timeoutMillis() {
        long millis = DurationStyle.detectAndParse(requestTimeout).toMillis();
        if (millis < 1 || millis > 300_000)
            throw new IllegalArgumentException("Invalid TDLib timeout");
        return millis;
    }

    ObjectNode parameters() throws IOException {
        int id = Integer.parseInt(apiId);
        Path directory = Path.of(sessionDirectory);
        if (id <= 0 || apiHash.isBlank() || !directory.isAbsolute() || databaseKeyFile.isBlank())
            throw new IllegalArgumentException("Missing TDLib configuration");
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            var privateMode = PosixFilePermissions.fromString("rwx------");
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(privateMode));
            if (!Files.getPosixFilePermissions(directory).equals(privateMode))
                throw new IOException("Private session directory required");
        } else {
            Files.createDirectories(directory);
        }
        if (!Files.isWritable(directory)) throw new IOException("Session directory is read-only");
        byte[] key = Files.readAllBytes(Path.of(databaseKeyFile));
        try {
            if (key.length != 32) throw new IOException("Expected a 32-byte session key");
            return JsonNodeFactory.instance
                    .objectNode()
                    .put("@type", "setTdlibParameters")
                    .put("database_directory", directory.toString())
                    .put(
                            "database_encryption_key",
                            java.util.Base64.getEncoder().encodeToString(key))
                    .put("api_id", id)
                    .put("api_hash", apiHash)
                    .put("system_language_code", "en")
                    .put("device_model", "Telegram Bot Server")
                    .put("system_version", System.getProperty("os.name"))
                    .put("application_version", "1.0");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    @Override
    public String toString() {
        return "TdLibProperties[enabled=" + enabled + "]";
    }
}

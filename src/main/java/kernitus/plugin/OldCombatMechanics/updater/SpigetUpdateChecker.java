/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.updater;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;

import java.io.*;
import java.lang.reflect.Type;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;

/**
 * Checks <a href="https://spiget.org">Spiget</a> for updates.
 */
public class SpigetUpdateChecker {

    private static final String USER_AGENT = "OldCombatMechanics";
    private static final String VERSIONS_URL = "https://api.spiget.org/v2/resources/19510/versions?size=15000";
    private static final String UPDATES_URL = "https://api.spiget.org/v2/resources/19510/updates?size=15000";
    private static final String UPDATE_URL = "https://www.spigotmc.org/resources/oldcombatmechanics.19510/update?update=";
    private static final String DOWNLOAD_URL = "https://api.spiget.org/v2/resources/19510/download";
    private String latestVersion = "";

    /**
     * Returns whether an update is available.
     *
     * @return true if an update is available
     */
    public boolean isUpdateAvailable() {
        try {
            final List<VersionPojo> versions = getVersions(VERSIONS_URL);

            if (versions.isEmpty()) return false;

            final VersionPojo currentVersion = versions.get(versions.size() - 1);
            latestVersion = currentVersion.getName();

            return VersionChecker.shouldUpdate(latestVersion);
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    /**
     * Returns the URL for the update.
     *
     * @return URL for the update
     */
    public String getUpdateURL() {
        try {
            final List<VersionPojo> versions = getVersions(UPDATES_URL);

            if (versions.isEmpty()) return "Error getting update URL";

            final VersionPojo currentVersion = versions.get(versions.size() - 1);

            return UPDATE_URL + currentVersion.getId();
        } catch (Exception e) {
            return "Error getting update URL";
        }
    }

    /**
     * Returns the latest found version. Only populated after a call to {@link #isUpdateAvailable()}.
     *
     * @return the latest found version
     */
    public String getLatestVersion() {
        return latestVersion;
    }

    /**
     * Downloads the latest version of the plugin to the specified location.
     *
     * @param updateFolderFile The location of the server's plugin update folder
     * @param fileName         The name of the JAR file to be updated
     * @return Whether the file was downloaded successfully or not
     */
    public boolean downloadLatestVersion(File updateFolderFile, String fileName) {
        final Path updateFolder = updateFolderFile.toPath().toAbsolutePath().normalize();
        final Path destination = updateFolder.resolve(fileName);
        if (!updateFolder.equals(destination.getParent()) || !fileName.endsWith(".jar")) {
            throw new IllegalArgumentException("Expected a plugin JAR filename");
        }

        try {
            Files.createDirectories(updateFolder);
            final Path staged = Files.createTempFile(updateFolder.getParent(), "ocm-update-", ".tmp");
            try {
                downloadTo(staged);
                verifyPluginJar(staged);
                // The server can discover the update directory during a restart.
                // Publish only through a single filesystem operation.
                Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException | InvalidDescriptionException | SecurityException e) {
            Messenger.warn(e, "Could not stage an OldCombatMechanics update");
            return false;
        }
    }

    private void downloadTo(Path staged) throws IOException {
        final HttpURLConnection connection = openDownloadConnection();
        try (InputStream input = openResponse(connection)) {
            final long expectedSize = connection.getContentLengthLong();
            final long downloadedSize = Files.copy(input, staged, StandardCopyOption.REPLACE_EXISTING);
            if (expectedSize >= 0 && downloadedSize != expectedSize) {
                throw new IOException("Incomplete update download");
            }
        } finally {
            connection.disconnect();
        }
    }

    protected HttpURLConnection openDownloadConnection() throws IOException {
        return openConnection(DOWNLOAD_URL);
    }

    private static void verifyPluginJar(Path staged) throws IOException, InvalidDescriptionException {
        try (JarFile jar = new JarFile(staged.toFile())) {
            final JarEntry metadata = jar.getJarEntry("plugin.yml");
            if (metadata == null) throw new IOException("Update is missing plugin.yml");

            final PluginDescriptionFile description;
            try (InputStream input = jar.getInputStream(metadata)) {
                description = new PluginDescriptionFile(input);
            }
            final JarEntry mainClass = jar.getJarEntry(description.getMain().replace('.', '/') + ".class");
            if (!"OldCombatMechanics".equals(description.getName()) || mainClass == null) {
                throw new IOException("Update is missing the OldCombatMechanics plugin entry point");
            }
            try (DataInputStream input = new DataInputStream(jar.getInputStream(mainClass))) {
                if (input.readInt() != 0xCAFEBABE) throw new IOException("Invalid plugin entry point class");
            }

            // Opening a JarFile checks its directory. Read each entry to also verify its data.
            final byte[] buffer = new byte[8192];
            final CRC32 crc = new CRC32();
            final Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                final JarEntry entry = entries.nextElement();
                crc.reset();
                long size = 0;
                try (InputStream input = jar.getInputStream(entry)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        crc.update(buffer, 0, read);
                        size += read;
                    }
                }
                if (crc.getValue() != entry.getCrc() || size != entry.getSize()) {
                    throw new IOException("Damaged update JAR entry: " + entry.getName());
                }
            }
        }
    }

    private List<VersionPojo> getVersions(String urlString) {
        try {
            final HttpURLConnection connection = openConnection(urlString);
            try (Reader reader = new InputStreamReader(openResponse(connection), StandardCharsets.UTF_8)) {
                final Type pojoType = new TypeToken<List<VersionPojo>>() {
                }.getType();
                final List<VersionPojo> parsedVersions = new Gson().fromJson(reader, pojoType);
                if (parsedVersions == null) {
                    Messenger.warn("Empty response from Spiget while checking for updates");
                    return Collections.emptyList();
                }
                return parsedVersions;
            } finally {
                connection.disconnect();
            }
        } catch (JsonSyntaxException | IOException e) {
            Messenger.warn(e, "Could not fetch OldCombatMechanics updates from Spiget");
            return Collections.emptyList();
        }
    }

    private static HttpURLConnection openConnection(String url) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.addRequestProperty("User-Agent", USER_AGENT);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        return connection;
    }

    private static InputStream openResponse(HttpURLConnection connection) throws IOException {
        final int status = connection.getResponseCode();
        if (status != HttpURLConnection.HTTP_OK) {
            throw new IOException("Spiget returned HTTP " + status);
        }
        return connection.getInputStream();
    }

    /**
     * A pojo for a version returned by Spiget.
     */
    private static class VersionPojo {
        // Created by GSON
        @SuppressWarnings("unused")
        private String name;
        @SuppressWarnings("unused")
        private String id;

        /**
         * The name. Might be null, if this was an update request.
         *
         * @return the name of this version
         */
        String getName() {
            return name;
        }

        /**
         * The id of this version.
         *
         * @return the id of this version
         */
        String getId() {
            return id;
        }
    }

}

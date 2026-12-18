package dev.vanadium.client;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** The client options in {@code config/vanadium-client.properties}. The file is written with the defaults on first start. */
public final class ClientConfig {
	private static final String SHOW_STORAGE_LINE = "showStorageLine";
	private static final String EDGE_CAMERA_TILT = "edgeCameraTilt";
	private static final Path FILE = dev.vanadium.migration.ConfigMigration.file(FabricLoader.getInstance().getConfigDir(), "client.properties");
	private static final Properties PROPERTIES = read();

	/** Show the underlying storage coordinates alongside cube coordinates on F3. */
	public static final boolean showStorageLine = Boolean.parseBoolean(PROPERTIES.getProperty(SHOW_STORAGE_LINE, "false"));

	/**
	 * Whether the camera follows the incline across the face. Off, its on-foot target stays upright until
	 * near a seam. Movement and the avatar follow the supporting ground; eye placement has its own smooth reference.
	 */
	private static boolean edgeCameraTilt = Boolean.parseBoolean(PROPERTIES.getProperty(EDGE_CAMERA_TILT, "true"));

	private ClientConfig() {
	}

	public static boolean edgeCameraTilt() {
		return edgeCameraTilt;
	}

	public static void setEdgeCameraTilt(boolean value) {
		edgeCameraTilt = value;
		PROPERTIES.setProperty(EDGE_CAMERA_TILT, Boolean.toString(value));
		store(PROPERTIES);
	}

	private static Properties read() {
		Properties properties = new Properties();
		if (Files.exists(FILE)) {
			try (Reader reader = Files.newBufferedReader(FILE)) {
				properties.load(reader);
			} catch (IOException e) {
				return properties;
			}
		}
		boolean changed = properties.putIfAbsent(SHOW_STORAGE_LINE, "false") == null;
		changed |= properties.remove("stabilizedFaceCamera") != null;
		if (changed) {
			store(properties);
		}
		return properties;
	}

	private static void store(Properties properties) {
		try (Writer writer = Files.newBufferedWriter(FILE)) {
			properties.store(writer, "Vanadium client options. showStorageLine: show the storage position on the F3 screen. edgeCameraTilt: true or false.");
		} catch (IOException ignored) {
			// The values in memory still apply when the file cannot be written.
		}
	}
}

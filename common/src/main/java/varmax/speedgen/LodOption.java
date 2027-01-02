package varmax.speedgen;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

/** The mod's settings, kept in config/varmax-speedgen.properties. Switches are 0 or 1. */
public enum LodOption {
	ENABLED(1, 0, 1),
	/** Doubles with every step, see {@link #chunks}; the last one is the whole world. */
	DISTANCE(16, 0, 16),
	/** How many pixels wide a block of distant terrain may look before it is split into finer ones. */
	PIXELS_PER_BLOCK(16, 2, 64),
	/** How long a change of detail takes, in tenths of a second. */
	FADE_TENTHS(10, 0, 50),
	/** Half the cores by default, so chunk generation and meshing keep the rest. */
	THREADS(Math.max(1, Runtime.getRuntime().availableProcessors() / 2), 1, Runtime.getRuntime().availableProcessors()),
	TREES(1, 0, 1),
	LAND_PLANTS(1, 0, 1),
	WATER_PLANTS(1, 0, 1),
	STRUCTURES(1, 0, 1),
	SMOOTH_LIGHTING(1, 0, 1),
	HAZE(1, 0, 1),
	ANTI_ALIASING(1, 0, 1);

	private static final Logger LOGGER = LogUtils.getLogger();

	public final int initial;
	public final int min;
	public final int max;
	/** Workers read this too. */
	private volatile int value;

	static {
		load();
	}

	LodOption(final int initial, final int min, final int max) {
		this.initial = initial;
		this.min = min;
		this.max = max;
		this.value = initial;
	}

	public int get() {
		return this.value;
	}

	public boolean on() {
		return this.value != 0;
	}

	public void set(final int value) {
		this.value = Math.clamp(value, this.min, this.max);
	}

	/** Chunks for a value of {@link #DISTANCE}. */
	public static int chunks(final int distance) {
		return 32 << distance;
	}

	private String key() {
		return this.name().toLowerCase(Locale.ROOT);
	}

	private static Path file() {
		return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("varmax-speedgen.properties");
	}

	public static void load() {
		if (!Files.exists(file())) {
			return;
		}
		Properties properties = new Properties();
		try (Reader reader = Files.newBufferedReader(file())) {
			properties.load(reader);
		} catch (IOException | IllegalArgumentException e) {
			LOGGER.warn("Could not read {}, using defaults", file(), e);
		}
		for (LodOption option : values()) {
			String text = properties.getProperty(option.key());
			if (text != null) {
				try {
					option.set(Integer.parseInt(text.trim()));
				} catch (NumberFormatException e) {
					LOGGER.warn("Ignoring {}={} in {}", option.key(), text, file());
				}
			}
		}
	}

	public static void save() {
		Properties properties = new Properties();
		for (LodOption option : values()) {
			properties.setProperty(option.key(), "" + option.value);
		}
		try {
			Files.createDirectories(file().getParent());
			try (Writer writer = Files.newBufferedWriter(file())) {
				properties.store(writer, null);
			}
		} catch (IOException e) {
			LOGGER.error("Could not save {}", file(), e);
		}
	}
}

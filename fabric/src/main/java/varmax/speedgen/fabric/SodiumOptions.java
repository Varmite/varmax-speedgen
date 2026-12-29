package varmax.speedgen.fabric;

import java.util.Locale;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.option.ControlValueFormatter;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import varmax.speedgen.LodOption;

/** Adds the mod's page to Sodium's video settings. */
public final class SodiumOptions implements ConfigEntryPoint {
	@Override
	public void registerConfigLate(final ConfigBuilder builder) {
		builder.registerOwnModOptions().setNonTintedIcon(Identifier.fromNamespaceAndPath("varmax_speedgen", "icon.png")).addPage(
			builder.createOptionPage()
				.setName(Component.translatable("varmax_speedgen.options.page"))
				.addOptionGroup(
					builder.createOptionGroup()
						.addOption(toggle(builder, LodOption.ENABLED, OptionImpact.HIGH))
						.addOption(slider(builder, LodOption.DISTANCE, OptionImpact.MEDIUM, value -> value == LodOption.DISTANCE.max
							? Component.translatable("varmax_speedgen.options.whole_world")
							: Component.translatable("options.chunks", LodOption.chunks(value))))
						.addOption(slider(builder, LodOption.PIXELS_PER_BLOCK, OptionImpact.HIGH, value -> Component.translatable("varmax_speedgen.options.pixels", value)))
						.addOption(slider(builder, LodOption.FADE_TENTHS, OptionImpact.LOW, value -> value == 0
							? Component.translatable("options.off")
							: Component.translatable("varmax_speedgen.options.seconds", value / 10 + "." + value % 10)))
				)
				.addOptionGroup(builder.createOptionGroup().addOption(slider(builder, LodOption.THREADS, OptionImpact.VARIES, value -> Component.literal("" + value))))
				.addOptionGroup(
					builder.createOptionGroup()
						.addOption(toggle(builder, LodOption.TREES, OptionImpact.MEDIUM))
						.addOption(toggle(builder, LodOption.LAND_PLANTS, OptionImpact.MEDIUM))
						.addOption(toggle(builder, LodOption.WATER_PLANTS, OptionImpact.MEDIUM))
						.addOption(toggle(builder, LodOption.STRUCTURES, OptionImpact.LOW))
						.addOption(toggle(builder, LodOption.SMOOTH_LIGHTING, OptionImpact.MEDIUM))
						.addOption(toggle(builder, LodOption.HAZE, OptionImpact.LOW))
						.addOption(toggle(builder, LodOption.ANTI_ALIASING, OptionImpact.MEDIUM))
				)
		);
	}

	private static OptionBuilder slider(final ConfigBuilder builder, final LodOption option, final OptionImpact impact, final ControlValueFormatter formatter) {
		return builder.createIntegerOption(id(option))
			.setName(Component.translatable(text(option)))
			.setTooltip(Component.translatable(text(option) + ".tooltip"))
			.setImpact(impact)
			.setRange(option.min, option.max, 1)
			.setDefaultValue(option.initial)
			.setValueFormatter(formatter)
			.setBinding(option::set, option::get)
			.setStorageHandler(LodOption::save);
	}

	private static OptionBuilder toggle(final ConfigBuilder builder, final LodOption option, final OptionImpact impact) {
		return builder.createBooleanOption(id(option))
			.setName(Component.translatable(text(option)))
			.setTooltip(Component.translatable(text(option) + ".tooltip"))
			.setImpact(impact)
			.setDefaultValue(option.initial != 0)
			.setBinding(value -> option.set(value ? 1 : 0), option::on)
			.setStorageHandler(LodOption::save);
	}

	private static Identifier id(final LodOption option) {
		return Identifier.fromNamespaceAndPath("varmax_speedgen", option.name().toLowerCase(Locale.ROOT));
	}

	private static String text(final LodOption option) {
		return "varmax_speedgen.options." + option.name().toLowerCase(Locale.ROOT);
	}
}

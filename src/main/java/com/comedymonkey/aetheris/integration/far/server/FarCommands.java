package com.comedymonkey.aetheris.integration.far.server;

import java.util.concurrent.CompletableFuture;

import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarStore;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * The server owner's commands for a dimension's far terrain (review FT2, FT3), for operators of level 3 and over:
 * <pre>
 * /aetheris far count &lt;dimension&gt; &lt;from&gt; &lt;to&gt;    how many tiles cover an area of columns, at each level
 * /aetheris far remove &lt;dimension&gt; &lt;from&gt; &lt;to&gt;   removes them; the coarser tiles reaching outside it are made again
 * /aetheris far remove &lt;dimension&gt; all            removes every tile of the dimension
 * /aetheris far age &lt;dimension&gt; &lt;days&gt;          removes the chunks not seen for that many days of game time
 * </pre>
 * Removing is done on the store's own threads and says how many tiles went when it is done. What is removed is made
 * again as the game captures and generates it, so removing is for terrain that should not be shown, or that a change
 * of generation has made wrong, and ageing is for keeping a long-running world's far terrain to what is still seen.
 */
final class FarCommands {
	/** A day of game time, in ticks. */
	private static final long DAY = 24_000;

	private FarCommands() {}

	static void register(RegisterCommandsEvent event) {
		event.getDispatcher().register(Commands.literal("aetheris").then(Commands.literal("far").requires(source -> source.hasPermission(3))
			.then(Commands.literal("count").then(Commands.argument("dimension", DimensionArgument.dimension())
				.then(Commands.argument("from", ColumnPosArgument.columnPos()).then(Commands.argument("to", ColumnPosArgument.columnPos()).executes(FarCommands::count)))))
			.then(Commands.literal("remove").then(Commands.argument("dimension", DimensionArgument.dimension())
				.then(Commands.literal("all").executes(FarCommands::removeAll))
				.then(Commands.argument("from", ColumnPosArgument.columnPos()).then(Commands.argument("to", ColumnPosArgument.columnPos()).executes(FarCommands::remove)))))
			.then(Commands.literal("age").then(Commands.argument("dimension", DimensionArgument.dimension())
				.then(Commands.argument("days", IntegerArgumentType.integer(1)).executes(FarCommands::age))))));
	}

	/** The dimension's store, opened if nothing has opened it yet; null, said to the source, when it has none. */
	private static FarStore store(CommandContext<CommandSourceStack> context, ServerLevel level) {
		FarStore store = FarServer.storeOf(level);
		if (store == null)
			context.getSource().sendFailure(Component.literal("There is no far terrain kept for " + level.dimension().location()));
		return store;
	}

	/** The area between two columns, either way round, as {min x, min z, max x, max z} in blocks. */
	private static int[] area(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ColumnPos from = ColumnPosArgument.getColumnPos(context, "from"), to = ColumnPosArgument.getColumnPos(context, "to");
		return new int[] { Math.min(from.x(), to.x()), Math.min(from.z(), to.z()), Math.max(from.x(), to.x()), Math.max(from.z(), to.z()) };
	}

	private static int count(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerLevel level = DimensionArgument.getDimension(context, "dimension");
		FarStore store = store(context, level);
		if (store == null)
			return 0;
		int[] area = area(context);
		StringBuilder levels = new StringBuilder();
		int total = 0;
		for (int tileLevel = 0; tileLevel <= FarTileKey.MAX_LEVEL; tileLevel++) {
			int shift = 4 + tileLevel, count = store.list(tileLevel, area[0] >> shift, area[1] >> shift, area[2] >> shift, area[3] >> shift).size();
			total += count;
			levels.append(tileLevel == 0 ? "" : ", ").append(count);
		}
		int found = total;
		context.getSource().sendSuccess(() -> Component.literal(found + " far terrain tiles cover that area in " + level.dimension().location()
			+ " (by level from chunks up: " + levels + ")"), false);
		return total;
	}

	private static int remove(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerLevel level = DimensionArgument.getDimension(context, "dimension");
		FarStore store = store(context, level);
		if (store == null)
			return 0;
		int[] area = area(context);
		return report(context, level, store.remove(area[0], area[1], area[2], area[3]), "removed from that area");
	}

	private static int removeAll(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerLevel level = DimensionArgument.getDimension(context, "dimension");
		FarStore store = store(context, level);
		if (store == null)
			return 0;
		return report(context, level, store.removeAll(), "removed: all of it");
	}

	private static int age(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerLevel level = DimensionArgument.getDimension(context, "dimension");
		FarStore store = store(context, level);
		if (store == null)
			return 0;
		int days = IntegerArgumentType.getInteger(context, "days");
		return report(context, level, store.removeOlderThan(level.getGameTime() - days * DAY), "removed, not seen for " + days + " days");
	}

	/** Says what a removal did when it is done, on the server's thread. */
	private static int report(CommandContext<CommandSourceStack> context, ServerLevel level, CompletableFuture<Integer> removal, String what) {
		CommandSourceStack source = context.getSource();
		source.sendSuccess(() -> Component.literal("Removing far terrain in " + level.dimension().location() + "..."), true);
		removal.whenComplete((count, error) -> source.getServer().execute(() -> {
			if (error != null)
				source.sendFailure(Component.literal("Removing far terrain failed: " + error.getMessage()));
			else
				source.sendSuccess(() -> Component.literal(count + " far terrain tiles " + what + " in " + level.dimension().location()), true);
		}));
		return 1;
	}
}

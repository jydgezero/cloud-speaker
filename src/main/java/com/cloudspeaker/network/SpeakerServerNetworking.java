package com.cloudspeaker.network;

import com.cloudspeaker.block.CloudSpeakerBlockEntity;
import com.cloudspeaker.item.PortableSpeakerManager;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Server-side handler for {@link SpeakerPayloads.SpeakerCommandPayload}.
 */
public final class SpeakerServerNetworking {
	private SpeakerServerNetworking() {
	}

	public static void registerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(
			SpeakerPayloads.SpeakerCommandPayload.TYPE,
			(payload, context) -> {
				ServerPlayer player = context.player();
				context.server().execute(() -> handleCommandOnServerThread(player, payload));
			}
		);
	}

	private static void handleCommandOnServerThread(ServerPlayer player, SpeakerPayloads.SpeakerCommandPayload cmd) {
		if (cmd.isPortable()) {
			PortableSpeakerManager.handleCommand(player, cmd);
			return;
		}

		BlockPos pos = cmd.blockPos();
		// Allow TRACK_FINISHED from players within hearing range, otherwise enforce interaction distance
		double maxDistSq = cmd.action() == SpeakerPayloads.CommandAction.TRACK_FINISHED
			? (128.0D * 128.0D)
			: (12.0D * 12.0D);
		if (player.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D) > maxDistSq) {
			return;
		}

		BlockEntity be = player.level().getBlockEntity(pos);
		if (be instanceof CloudSpeakerBlockEntity speakerBe) {
			speakerBe.handleCommand(cmd);
		}
	}
}

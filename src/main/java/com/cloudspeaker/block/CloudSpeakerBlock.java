package com.cloudspeaker.block;

import com.cloudspeaker.network.SpeakerPayloads;
import com.cloudspeaker.registry.ModBlockEntities;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 3D spatial speaker block ("云音响"):
 * - Right-click opens the NetEase Cloud Music speaker GUI.
 * - Shift + Right-click toggles Play/Pause immediately.
 * - Rising redstone signal toggles playback; Comparator outputs 15 while playing.
 */
public class CloudSpeakerBlock extends HorizontalDirectionalBlock implements EntityBlock {
	public static final BooleanProperty PLAYING = BooleanProperty.create("playing");
	public static final BooleanProperty POWERED = BlockStateProperties.POWERED;

	private static final VoxelShape SHAPE_NS = Block.box(2.0D, 0.0D, 2.5D, 14.0D, 15.5D, 13.5D);
	private static final VoxelShape SHAPE_EW = Block.box(2.5D, 0.0D, 2.0D, 13.5D, 15.5D, 14.0D);

	public CloudSpeakerBlock(Properties properties) {
		super(properties);
		this.registerDefaultState(
			this.stateDefinition.any()
				.setValue(FACING, Direction.NORTH)
				.setValue(PLAYING, false)
				.setValue(POWERED, false)
		);
	}

	public static int getLightEmission(BlockState state) {
		return state.getValue(PLAYING) ? 7 : 0;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING, PLAYING, POWERED);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		boolean powered = context.getLevel().hasNeighborSignal(context.getClickedPos());
		return this.defaultBlockState()
			.setValue(FACING, context.getHorizontalDirection().getOpposite())
			.setValue(PLAYING, false)
			.setValue(POWERED, powered);
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		Direction facing = state.getValue(FACING);
		return (facing == Direction.EAST || facing == Direction.WEST) ? SHAPE_EW : SHAPE_NS;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new CloudSpeakerBlockEntity(pos, state);
	}

	@Override
	public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
		Level level,
		BlockState state,
		BlockEntityType<T> type
	) {
		if (level.isClientSide() || type != ModBlockEntities.CLOUD_SPEAKER) {
			return null;
		}
		@SuppressWarnings("unchecked")
		BlockEntityTicker<T> ticker = (BlockEntityTicker<T>) (BlockEntityTicker<CloudSpeakerBlockEntity>) CloudSpeakerBlockEntity::serverTick;
		return ticker;
	}

	@Override
	protected InteractionResult useWithoutItem(
		BlockState state,
		Level level,
		BlockPos pos,
		Player player,
		BlockHitResult hitResult
	) {
		if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer) {
			BlockEntity be = level.getBlockEntity(pos);
			if (be instanceof CloudSpeakerBlockEntity speakerBe) {
				if (player.isShiftKeyDown()) {
					if (speakerBe.getSpeakerState().queue().isEmpty()) {
						serverPlayer.sendOverlayMessage(
							Component.translatable("message.cloudspeaker.empty_queue").withStyle(ChatFormatting.YELLOW)
						);
					} else {
						boolean nowPlaying = !speakerBe.getSpeakerState().playing();
						speakerBe.applyState(speakerBe.getSpeakerState().withPlaying(nowPlaying, true));
						level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.5F, nowPlaying ? 1.2F : 0.85F);
						serverPlayer.sendOverlayMessage(
							Component.translatable(
								nowPlaying ? "message.cloudspeaker.quick_play" : "message.cloudspeaker.quick_pause"
							).withStyle(nowPlaying ? ChatFormatting.GREEN : ChatFormatting.GRAY)
						);
					}
				} else {
					ServerPlayNetworking.send(
						serverPlayer,
						new SpeakerPayloads.OpenSpeakerScreenPayload(
							false,
							pos,
							-1,
							speakerBe.speakerKey(),
							speakerBe.getSpeakerState()
						)
					);
				}
			}
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	protected void neighborChanged(
		BlockState state,
		Level level,
		BlockPos pos,
		Block neighborBlock,
		Orientation orientation,
		boolean movedByPiston
	) {
		if (level.isClientSide()) {
			return;
		}
		boolean hasSignal = level.hasNeighborSignal(pos);
		boolean wasPowered = state.getValue(POWERED);
		if (hasSignal != wasPowered) {
			level.setBlock(pos, state.setValue(POWERED, hasSignal), Block.UPDATE_CLIENTS);
			if (hasSignal && level.getBlockEntity(pos) instanceof CloudSpeakerBlockEntity speakerBe) {
				speakerBe.toggleFromRedstone();
			}
		}
	}

	@Override
	protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
		// Notify all clients to stop playing audio from this destroyed block position
		String key = SpeakerPayloads.blockSpeakerKey(level.dimension().identifier().toString(), pos);
		SpeakerPayloads.StopSpeakerAudioPayload stop = new SpeakerPayloads.StopSpeakerAudioPayload(key);
		for (ServerPlayer player : level.players()) {
			ServerPlayNetworking.send(player, stop);
		}
		super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
	}

	@Override
	protected boolean hasAnalogOutputSignal(BlockState state) {
		return true;
	}

	@Override
	protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos, Direction direction) {
		return state.getValue(PLAYING) ? 15 : 0;
	}
}

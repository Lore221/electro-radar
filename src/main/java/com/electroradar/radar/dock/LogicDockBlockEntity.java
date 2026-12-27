package com.electroradar.radar.dock;

import com.electroradar.radar.RadarDiagnostics;
import com.electroradar.radar.network.EndpointKey;
import com.electroradar.radar.network.NetworkId;
import com.electroradar.radar.network.NetworkLinkTarget;
import com.electroradar.radar.network.RadarNetworkManager;
import com.electroradar.radar.network.RegistrationToken;
import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import java.util.List;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** Logic Dock block entity: card inventory, exclusive network binding and policy registration. */
public final class LogicDockBlockEntity extends SmartBlockEntity
        implements NetworkLinkTarget, IHaveGoggleInformation {
    private static final String NETWORK_ID_TAG = "electroradar_network_id";
    private static final String CARD_PRESENCE_TAG = "electroradar_card_presence";

    private final LogicDockCardInventory cards = new LogicDockCardInventory();
    private NetworkId networkId;
    private EndpointKey dockEndpoint;
    private RegistrationToken dockToken;
    private NetworkId registeredNetwork;
    private int clientCardMask;
    private boolean ownershipChecked;

    public LogicDockBlockEntity(BlockPos pos, BlockState state) {
        super(LogicDockContent.LOGIC_DOCK_ENTITY.get(), pos, state);
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
    }

    void serverTick() {
        tick();
        if (level instanceof ServerLevel world) ensureBound(world);
    }

    private void ensureBound(ServerLevel world) {
        GlobalPos self = GlobalPos.of(world.dimension(), worldPosition);
        LogicDockBindings bindings = LogicDockBindings.forServer(world.getServer());
        if (!this.ownershipChecked) {
            this.ownershipChecked = true;
            if (this.networkId != null && !bindings.claim(this.networkId, self)) {
                this.networkId = null;
                setChanged();
                sendData();
            }
        }
        if (this.networkId == null) {
            unregisterDock(world);
            return;
        }
        RadarNetworkManager manager = RadarNetworkManager.forServer(world.getServer());
        if (this.dockToken != null && this.dockEndpoint != null && this.networkId.equals(this.registeredNetwork)
                && manager.isCurrentRegistration(this.dockEndpoint, this.registeredNetwork, this.dockToken)) {
            return;
        }
        unregisterDock(world);
        EndpointKey endpoint = new EndpointKey.Static(world.dimension(), worldPosition);
        try {
            RegistrationToken token = manager.registerDock(endpoint, this.networkId, this.cards.policy());
            this.dockEndpoint = endpoint;
            this.registeredNetwork = this.networkId;
            this.dockToken = token;
        } catch (RuntimeException exception) {
            this.dockEndpoint = null;
            this.registeredNetwork = null;
            this.dockToken = null;
            RadarDiagnostics.logException("logic_dock_registration_failed", this.networkId, endpoint,
                    null, world.getGameTime(), null, exception);
        }
    }

    private void unregisterDock(ServerLevel world) {
        EndpointKey endpoint = this.dockEndpoint;
        NetworkId network = this.registeredNetwork;
        RegistrationToken token = this.dockToken;
        this.dockEndpoint = null;
        this.registeredNetwork = null;
        this.dockToken = null;
        if (endpoint == null || network == null || token == null) return;
        try {
            RadarNetworkManager.forServer(world.getServer()).unregister(endpoint, network, token);
        } catch (RuntimeException ignored) {
            // Manager is already closed during server shutdown.
        }
    }

    public boolean insertCard(RadarFilterCardItem.Kind kind, ItemStack held, Player player) {
        if (!this.cards.insert(kind, held, player)) return false;
        cardsChanged();
        return true;
    }

    public void extractCard(Player player, int requestedSlot) {
        ItemStack extracted = this.cards.extract(requestedSlot);
        if (extracted.isEmpty()) return;
        if (!player.addItem(extracted)) player.drop(extracted, false);
        cardsChanged();
    }

    public boolean hasCard(int slot) {
        if (level != null && level.isClientSide) return (this.clientCardMask & (1 << slot)) != 0;
        return this.cards.hasCard(slot);
    }

    private void cardsChanged() {
        setChanged();
        if (level instanceof ServerLevel world) {
            if (this.dockToken != null && this.dockEndpoint != null && this.registeredNetwork != null
                    && this.registeredNetwork.equals(this.networkId)) {
                try {
                    RadarNetworkManager.forServer(world.getServer()).updateDockPolicy(
                            this.dockEndpoint, this.registeredNetwork, this.dockToken, this.cards.policy());
                } catch (RuntimeException ignored) {
                    // Registration will be refreshed on the next tick.
                }
            } else {
                ensureBound(world);
            }
            sendData();
        }
    }

    private void dropCards(ServerLevel world) {
        for (int slot = 0; slot < LogicDockCardInventory.SLOT_COUNT; slot++) {
            ItemStack card = this.cards.removeExact(slot);
            if (!card.isEmpty()) {
                Containers.dropItemStack(world, this.worldPosition.getX() + 0.5D,
                        this.worldPosition.getY() + 0.5D, this.worldPosition.getZ() + 0.5D, card);
            }
        }
    }

    /** Called from the block's onRemove when the block is replaced, never on a chunk unload. */
    public void onBlockRemoved() {
        if (!(level instanceof ServerLevel world)) return;
        GlobalPos self = GlobalPos.of(world.dimension(), this.worldPosition);
        if (this.networkId != null) {
            LogicDockBindings.forServer(world.getServer()).release(this.networkId, self);
        }
        unregisterDock(world);
        dropCards(world);
        this.networkId = null;
        this.ownershipChecked = false;
    }

    @Override
    public NetworkId networkIdForLinking() {
        return this.networkId;
    }

    @Override
    public boolean reconfigureNetwork(NetworkId replacement) {
        if (Objects.equals(this.networkId, replacement)) return true;
        if (!(level instanceof ServerLevel world)) {
            this.networkId = replacement;
            this.ownershipChecked = false;
            setChanged();
            return true;
        }
        GlobalPos self = GlobalPos.of(world.dimension(), this.worldPosition);
        LogicDockBindings bindings = LogicDockBindings.forServer(world.getServer());
        if (replacement != null && !bindings.claim(replacement, self)) return false;
        if (this.networkId != null) bindings.release(this.networkId, self);
        unregisterDock(world);
        this.networkId = replacement;
        this.ownershipChecked = true;
        setChanged();
        ensureBound(world);
        sendData();
        return true;
    }

    @Override
    public String reconfigureFailureMessageKey() {
        return "dock_occupied";
    }

    @Override
    public void invalidate() {
        if (level instanceof ServerLevel world) unregisterDock(world);
        super.invalidate();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        if (this.networkId != null) tag.putUUID(NETWORK_ID_TAG, this.networkId.value());
        tag.putInt(CARD_PRESENCE_TAG, this.cards.presenceMask());
        if (!clientPacket) this.cards.write(tag, registries);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        this.networkId = tag.hasUUID(NETWORK_ID_TAG) ? new NetworkId(tag.getUUID(NETWORK_ID_TAG)) : null;
        this.ownershipChecked = false;
        this.clientCardMask = tag.getInt(CARD_PRESENCE_TAG);
        if (!clientPacket) this.cards.read(tag, registries);
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        tooltip.add(Component.literal("    ").append(
                Component.translatable("goggles.electroradar.logic_dock")));
        for (int slot = 0; slot < LogicDockCardInventory.SLOT_COUNT; slot++) {
            boolean present = hasCard(slot);
            tooltip.add(Component.literal("    ").append(Component.translatable(
                    "goggles.electroradar.logic_dock.slot." + slot,
                    Component.translatable(present
                            ? "goggles.electroradar.logic_dock.inserted"
                            : "goggles.electroradar.logic_dock.empty")
                            .withStyle(present ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY))
                    .withStyle(ChatFormatting.GRAY)));
        }
        boolean connected = this.networkId != null;
        tooltip.add(Component.literal("    ").append(Component.translatable(connected
                ? "goggles.electroradar.logic_dock.connected"
                : "goggles.electroradar.logic_dock.disconnected")
                .withStyle(connected ? ChatFormatting.GREEN : ChatFormatting.GOLD)));
        return true;
    }
}

package com.electroradar.client.dock;

import com.electroradar.radar.dock.CardOpenPayload;
import com.electroradar.radar.dock.CardSavePayload;
import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.dock.RadarFilterCardItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;

/** Configuration screen for the Allowlist Card: mode, player list and moving-structure list. */
public final class AllowlistCardScreen extends Screen {
    private static final int PANEL_WIDTH = 420;
    private static final int PANEL_HEIGHT = 290;
    private static final int LIST_HEIGHT = 96;
    private static final int LINE_HEIGHT = 11;
    private final CardOpenPayload snapshot;
    private final List<String> onlinePlayers;
    private final ArrayList<String> players;
    private final ArrayList<String> structures;
    private final List<int[]> onlineHitboxes = new ArrayList<>();
    private final List<String> onlineShown = new ArrayList<>();
    private EditBox playerBox;
    private EditBox structureBox;
    private Button blacklistButton;
    private Button whitelistButton;
    private boolean whitelist;
    private boolean stateSaved;
    private int left;
    private int top;
    private int playerScroll;
    private int structureScroll;

    public AllowlistCardScreen(CardOpenPayload snapshot) {
        super(Component.translatable("screen.electroradar.allowlist_card"));
        this.snapshot = snapshot;
        this.onlinePlayers = List.copyOf(snapshot.onlinePlayers());
        this.players = new ArrayList<>(snapshot.players());
        this.structures = new ArrayList<>(snapshot.structures());
        this.whitelist = snapshot.whitelist();
    }

    @Override
    protected void init() {
        this.left = (this.width - PANEL_WIDTH) / 2;
        this.top = Math.max(8, (this.height - PANEL_HEIGHT) / 2);
        this.blacklistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = false;
            refreshLabels();
        }).bounds(this.left + 16, this.top + 24, 138, 20).build();
        this.whitelistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = true;
            refreshLabels();
        }).bounds(this.left + 166, this.top + 24, 138, 20).build();
        addRenderableWidget(this.blacklistButton);
        addRenderableWidget(this.whitelistButton);
        this.playerBox = new EditBox(this.font, this.left + 16, this.top + 82, 124, 16,
                Component.translatable("screen.electroradar.card.players"));
        this.playerBox.setMaxLength(LogicDockPolicy.MAX_NAME_LENGTH);
        this.playerBox.setHint(Component.translatable("screen.electroradar.card.name_hint"));
        addRenderableWidget(this.playerBox);
        this.structureBox = new EditBox(this.font, this.left + 220, this.top + 82, 124, 16,
                Component.translatable("screen.electroradar.card.structures"));
        this.structureBox.setMaxLength(LogicDockPolicy.MAX_NAME_LENGTH);
        this.structureBox.setHint(Component.translatable("screen.electroradar.card.name_hint"));
        addRenderableWidget(this.structureBox);
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.add"),
                button -> addPlayer(this.playerBox.getValue())).bounds(this.left + 144, this.top + 80, 50, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.add"),
                button -> addStructure(this.structureBox.getValue())).bounds(this.left + 348, this.top + 80, 50, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.save"),
                button -> saveAndClose()).bounds(this.left + PANEL_WIDTH - 96, this.top + PANEL_HEIGHT - 30, 80, 20).build());
        refreshLabels();
    }

    private void refreshLabels() {
        this.blacklistButton.setMessage(Component.literal((this.whitelist ? "  " : "\u25cf "))
                .append(Component.translatable("screen.electroradar.card.blacklist")));
        this.whitelistButton.setMessage(Component.literal((this.whitelist ? "\u25cf " : "  "))
                .append(Component.translatable("screen.electroradar.card.whitelist")));
    }

    private void addPlayer(String raw) {
        addName(this.players, raw);
        this.playerBox.setValue("");
        clampScroll();
    }

    private void addStructure(String raw) {
        addName(this.structures, raw);
        this.structureBox.setValue("");
        clampScroll();
    }

    private static void addName(List<String> list, String raw) {
        String name = LogicDockPolicy.sanitizeName(raw);
        if (name.isEmpty() || list.size() >= RadarFilterCardItem.MAX_NAMES) return;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String existing : list) {
            if (existing.toLowerCase(Locale.ROOT).equals(lower)) return;
        }
        list.add(name);
    }

    private void clampScroll() {
        this.playerScroll = Math.max(0, Math.min(this.playerScroll,
                Math.max(0, this.players.size() - visibleLines())));
        this.structureScroll = Math.max(0, Math.min(this.structureScroll,
                Math.max(0, this.structures.size() - visibleLines())));
    }

    private static int visibleLines() {
        return LIST_HEIGHT / LINE_HEIGHT;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(this.left - 2, this.top - 2, this.left + PANEL_WIDTH + 2,
                this.top + PANEL_HEIGHT + 2, 0xFF2B3038);
        graphics.fill(this.left, this.top, this.left + PANEL_WIDTH, this.top + PANEL_HEIGHT, 0xFF3B414C);
        graphics.drawCenteredString(this.font, this.title, this.left + PANEL_WIDTH / 2, this.top + 7, 0xFFFFFFFF);
        List<FormattedCharSequence> hint = this.font.split(Component.translatable(this.whitelist
                ? "screen.electroradar.card.hint.allowlist.whitelist"
                : "screen.electroradar.card.hint.allowlist.blacklist"), PANEL_WIDTH - 32);
        for (int i = 0; i < Math.min(2, hint.size()); i++) {
            graphics.drawString(this.font, hint.get(i), this.left + 16, this.top + 44 + i * 10, 0xFFC8CDD6, false);
        }
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.players"),
                this.left + 16, this.top + 69, 0xFFE2E6EE, false);
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.structures"),
                this.left + 220, this.top + 69, 0xFFE2E6EE, false);
        drawList(graphics, this.players, this.playerScroll, this.left + 16, this.top + 104, mouseX, mouseY);
        drawList(graphics, this.structures, this.structureScroll, this.left + 220, this.top + 104, mouseX, mouseY);
        drawOnlinePlayers(graphics, mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void drawList(GuiGraphics graphics, List<String> entries, int scroll, int x, int y,
                          int mouseX, int mouseY) {
        int visible = visibleLines();
        if (entries.isEmpty()) {
            graphics.drawString(this.font, Component.translatable("screen.electroradar.card.empty_list")
                    .withStyle(ChatFormatting.DARK_GRAY), x + 2, y + 2, 0xFF8A919C, false);
            return;
        }
        for (int row = 0; row < visible && scroll + row < entries.size(); row++) {
            int index = scroll + row;
            int lineY = y + row * LINE_HEIGHT;
            boolean hovered = mouseX >= x && mouseX < x + 180 && mouseY >= lineY && mouseY < lineY + LINE_HEIGHT;
            String name = entries.get(index);
            int color = hovered ? 0xFFFF8A80 : 0xFFE2E6EE;
            graphics.drawString(this.font, this.font.plainSubstrByWidth(name, 168), x + 2, lineY, color, false);
            graphics.drawString(this.font, "x", x + 174, lineY, hovered ? 0xFFFF8A80 : 0xFF8A919C, false);
        }
    }

    private void drawOnlinePlayers(GuiGraphics graphics, int mouseX, int mouseY) {
        this.onlineHitboxes.clear();
        this.onlineShown.clear();
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.online_players"),
                this.left + 16, this.top + 210, 0xFFE2E6EE, false);
        int x = this.left + 16;
        int y = this.top + 223;
        int lineEnd = this.left + 190;
        for (String name : this.onlinePlayers) {
            if (this.onlineShown.size() >= 20) break;
            String label = "+" + name;
            int width = this.font.width(label) + 4;
            if (x + width > lineEnd) {
                x = this.left + 16;
                y += LINE_HEIGHT;
                if (y > this.top + 248) break;
            }
            boolean hovered = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + LINE_HEIGHT;
            graphics.drawString(this.font, label, x, y, hovered ? 0xFF9BE28F : 0xFF7FBF76, false);
            this.onlineShown.add(name);
            this.onlineHitboxes.add(new int[]{x, y, width});
            x += width + 4;
        }
    }

    private void removeAt(List<String> entries, int index) {
        if (index < 0 || index >= entries.size()) return;
        entries.remove(index);
        clampScroll();
    }

    private int listHit(List<String> entries, int scroll, int x, int y, double mouseX, double mouseY) {
        if (mouseX < x || mouseX >= x + 180 || mouseY < y || mouseY >= y + LIST_HEIGHT) return -1;
        int row = (int) ((mouseY - y) / LINE_HEIGHT);
        int index = scroll + row;
        return index >= 0 && index < entries.size() ? index : -1;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int playerHit = listHit(this.players, this.playerScroll, this.left + 16, this.top + 104, mouseX, mouseY);
            if (playerHit >= 0) {
                removeAt(this.players, playerHit);
                return true;
            }
            int structureHit = listHit(this.structures, this.structureScroll, this.left + 220, this.top + 104,
                    mouseX, mouseY);
            if (structureHit >= 0) {
                removeAt(this.structures, structureHit);
                return true;
            }
            for (int i = 0; i < this.onlineHitboxes.size() && i < this.onlineShown.size(); i++) {
                int[] box = this.onlineHitboxes.get(i);
                if (mouseX >= box[0] && mouseX < box[0] + box[2]
                        && mouseY >= box[1] && mouseY < box[1] + LINE_HEIGHT) {
                    addPlayer(this.onlineShown.get(i));
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= this.left + 16 && mouseX < this.left + 196
                && mouseY >= this.top + 104 && mouseY < this.top + 104 + LIST_HEIGHT) {
            this.playerScroll = scrollList(this.players, this.playerScroll, scrollY);
            return true;
        }
        if (mouseX >= this.left + 220 && mouseX < this.left + 400
                && mouseY >= this.top + 104 && mouseY < this.top + 104 + LIST_HEIGHT) {
            this.structureScroll = scrollList(this.structures, this.structureScroll, scrollY);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private static int scrollList(List<String> entries, int current, double scrollY) {
        int max = Math.max(0, entries.size() - visibleLines());
        int next = current + (scrollY < 0 ? 1 : scrollY > 0 ? -1 : 0);
        return Math.max(0, Math.min(max, next));
    }

    private void saveAndClose() {
        saveState();
        if (this.minecraft != null) this.minecraft.setScreen(null);
    }

    @Override
    public void onClose() {
        saveState();
        super.onClose();
    }

    private void saveState() {
        if (this.stateSaved) return;
        this.stateSaved = true;
        PacketDistributor.sendToServer(new CardSavePayload(this.snapshot.hand(),
                RadarFilterCardItem.Kind.ALLOWLIST, 0, this.whitelist,
                RadarFilterCardItem.sanitizeNames(this.players),
                RadarFilterCardItem.sanitizeNames(this.structures)));
    }
}
